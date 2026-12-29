package dev.psysonic.player

import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Android TV build only: the queue. On a TV the native screens own it, the web side keeps
 * none (`features/tvNative/TvNativeApp.tsx`), so this is the one place that starts tracks.
 * The engine itself stays the Rust core's (`TvCore`); its events come in four times a second.
 */
object TvPlayer {
  data class State(
    val queue: List<TvSong> = emptyList(),
    val index: Int = -1,
    val playing: Boolean = false,
    val position: Double = 0.0,
    val duration: Double = 0.0,
    val buffering: Boolean = false,
    val error: String? = null,
    /** The song was sent to the engine and has not sounded yet. */
    val starting: Boolean = false,
  ) {
    val current: TvSong? get() = queue.getOrNull(index)

    /** The listener wants music: it plays, or its song is on its way. */
    val wanted: Boolean get() = playing || starting

    /** Music is wanted, but its data is not there: before the first sound or in the middle. */
    val waiting: Boolean get() = starting || (playing && buffering)

    fun loading(index: Int, position: Double, duration: Double) =
      copy(index = index, position = position, duration = duration, buffering = true, error = null, starting = true)

    fun sounding(duration: Double) =
      copy(playing = true, error = null, duration = if (duration > 0) duration else this.duration, starting = false)

    fun progressed(position: Double, duration: Double, waiting: Boolean) =
      copy(position = position, duration = if (duration > 0) duration else this.duration, buffering = waiting)

    /** Paused before the first sound, failed or taken away: nothing is on its way any more. */
    fun held(error: String? = null) = copy(playing = false, buffering = false, error = error, starting = false)
  }

  /**
   * The playback settings the queue needs per song (from the web side's `settings`).
   * [transition]: off, gapless, crossfade or autodj. [levelling]: off, track, album or auto
   * (ReplayGain), or loudness (the engine takes each song's measured gain itself).
   */
  data class Audio(
    val transition: String = "off",
    val crossfadeSecs: Double = 3.0,
    val levelling: String = "off",
    val preGainDb: Double = 0.0,
    val fallbackDb: Double = 0.0,
    /** The share of a song after which it counts as heard. */
    val countAt: Double = 0.5,
  )

  /**
   * AutoDJ's plan for the song at [index] (web side `tvAutodjPlan`). [drive]: the TV starts the
   * next song at [triggerAt] with [overlap] / [outgoingFade]; otherwise the engine crossfades.
   * [startSecs]: where the next song starts, past its quiet head.
   */
  private data class Plan(
    val index: Int,
    val drive: Boolean,
    val triggerAt: Double,
    val overlap: Double,
    val outgoingFade: Double,
    val startSecs: Double,
  )

  /** The album or playlist the queue was started from, in order (a shuffled start has none). */
  data class Source(val kind: String, val id: String, val name: String)

  /**
   * Writes (`resumeSave`) or drops (`resumeRemove`) the "continue listening" point of a list,
   * on the web side's store as on desktop; set by the home screen, which has the web side.
   */
  @Volatile var resumeSink: (suspend (String, JSONObject) -> Unit)? = null
  /** Asks the web side to have the engine analyse a song ahead (`analyzeAhead`). */
  @Volatile var aheadSink: (suspend (JSONObject) -> Unit)? = null
  /** Reports a song that counts as heard (`played`); set by the home screen. */
  @Volatile var playedSink: (suspend (JSONObject) -> Unit)? = null
  private val playCount = TvPlayCount()
  /** Takes each finished listen, for the library's play history and the hub. */
  @Volatile var listenedSink: (suspend (JSONObject) -> Unit)? = null
  private val listen = TvListen(System::currentTimeMillis, SystemClock::elapsedRealtime)
  /** The queue index whose analysis was asked for ahead of its turn, or -1. */
  @Volatile private var analysedAhead = -1
  /** Called before the queue plays (the home screen stops the internet radio there). */
  @Volatile var beforePlay: (() -> Unit)? = null
  @Volatile private var source: Source? = null

  /** The album or playlist the queue plays from, null for a mixed queue. */
  val currentSource: Source? get() = source
  /** The list has played: leaving it leaves a point. */
  @Volatile private var qualified = false
  /** The queue came from the server and the engine has not loaded it yet: Play starts it there. */
  @Volatile private var prepared = false
  /** The current song failed: the engine holds nothing, Play starts it anew. */
  @Volatile private var failed = false
  /** Songs that failed one after another (reset once one plays). */
  @Volatile private var failuresInRow = 0
  /** Paused while its song loaded: the engine's start is paused again when it comes. */
  @Volatile private var heldStart = false
  /** The held start came and was paused: Play resumes the engine. */
  @Volatile private var heldPaused = false
  /** The next song after a failed one, started once the notice was seen. */
  private var skipJob: Job? = null
  private var syncJob: Job? = null
  private var lastResumeWrite = 0L
  private var lastSync = 0L

  /** Asks the web side for AutoDJ's plan; set by the home screen, which has the web side. */
  @Volatile var planner: (suspend (JSONObject) -> JSONObject?)? = null
  @Volatile private var plan: Plan? = null
  @Volatile private var planAsked = -1
  @Volatile private var preloaded = -1
  @Volatile private var triggered = -1
  @Volatile private var suppressSent = false

  @Volatile var audio = Audio()
    private set

  /** Takes the playback part of a `settings` answer. */
  fun applySettings(o: JSONObject?) {
    if (o == null || !o.has("transition")) return
    audio = Audio(
      transition = o.optString("transition", "off"),
      crossfadeSecs = o.optDouble("crossfadeSecs", 3.0),
      levelling = o.optString("levelling", "off"),
      preGainDb = o.optDouble("replayGainPreGainDb", 0.0),
      fallbackDb = o.optDouble("replayGainFallbackDb", 0.0),
      countAt = o.optDouble("countAtPercent", 50.0) / 100,
    )
  }

  /** Counts the starts: a song that a newer one replaced while it loaded must not sound. */
  @Volatile private var starts = 0

  /** Gapless: the queue index handed to the engine to follow the playing song, or -1. */
  @Volatile private var chained = -1

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private val _state = MutableStateFlow(State())
  val state: StateFlow<State> = _state
  private var server: TvServer? = null
  /** The server the queue plays from (for the system's now-playing cover). */
  val currentServer: TvServer? get() = server
  private var started = false

  fun start() {
    if (started) return
    started = true
    scope.launch {
      while (true) {
        for (e in runCatching { TvCore.events() }.getOrDefault(emptyList())) onEvent(e)
        everyFewSeconds()
        delay(250)
      }
    }
  }

  private fun onEvent(e: JSONObject) {
    when (e.optString("event")) {
      "audio:playing" -> if (heldStart) {
        // Paused while it loaded: the engine started it anyway, so it pauses here.
        heldPaused = true
        scope.launch { tvAttempt { TvCore.call("pause", JSONObject()) } }
        _state.update { it.held() }
      } else {
        _state.update { s ->
          failuresInRow = 0
          s.sounding(e.optDouble("payload", 0.0))
        }
        listenTo(_state.value)
      }
      "audio:progress" -> e.optJSONObject("payload")?.let { p ->
        _state.update { s ->
          s.progressed(p.optDouble("current_time", s.position), p.optDouble("duration", 0.0), p.optBoolean("buffering", false))
        }
        _state.value.let { s ->
          listen.progress(s.position, s.duration, sounding = s.playing && !s.buffering)
          if (!s.buffering) reportPlayed(s, playCount.progress(s.position, s.duration, audio.countAt))
        }
        maybeChainNext()
        maybeBlendNext()
        maybeAnalyseNext()
        maybePrefetch()
      }
      "audio:ended" -> {
        val s = _state.value
        reportPlayed(s, playCount.ended())
        reportListened("ended")
        android.util.Log.i("PsysonicTv", "track ended at ${s.index + 1}/${s.queue.size}")
        // The queue's own next song: with crossfade on, the engine ends the song early and
        // fades the next one in. AutoDJ without its own handoff still skips the quiet head.
        val head = plan?.takeIf { it.index == s.index && audio.transition == "autodj" }?.copy(drive = false)
        if (s.index + 1 < s.queue.size) {
          playAt(s.index + 1, manual = false, blend = head)
        } else {
          _state.update { it.copy(playing = false, position = it.duration) }
          // The list ran out: nothing left to continue.
          dropResumePoint()
          syncSoon()
        }
      }
      "audio:track_switched" -> {
        val next = chained
        chained = -1
        val s = _state.value
        if (next == s.index + 1 && next < s.queue.size) {
          reportPlayed(s, playCount.ended())
          reportListened("switch")
          val d = e.optDouble("payload", 0.0)
          android.util.Log.i("PsysonicTv", "gapless switch to ${next + 1}/${s.queue.size}")
          _state.update { it.copy(index = next, position = 0.0, duration = if (d > 0) d else it.queue[next].duration) }
          countFrom(next, 0.0)
          listenTo(_state.value)
          writeResumePoint()
          syncSoon()
        }
      }
      "audio:error" -> onFailure(e.opt("payload")?.toString())
    }
  }

  /**
   * The song could not be played (not loadable, the network gone). As on the phone: the
   * failure shows, and after a moment the next song starts; several in a row stop the queue.
   * The engine's text can carry URLs with credentials, so it is kept but never logged.
   */
  private fun onFailure(detail: String?) {
    failed = true
    failuresInRow++
    val s = _state.value
    // A cached copy that does not play (from before the cache checked its answers) goes:
    // Play or the next attempt takes the stream.
    val song = s.current
    val at = server
    if (song != null && at != null) TvHotCache.drop(at.forItem(song.serverId), song)
    _state.update { it.held(error = detail ?: "") }
    listen.pause()
    val step = TvRules.afterFailure(failuresInRow, hasNext = s.index + 1 < s.queue.size)
    android.util.Log.w("PsysonicTv", "song ${s.index + 1}/${s.queue.size} failed ($failuresInRow in a row): $step")
    skipJob?.cancel()
    if (step != TvRules.AfterFailure.SkipToNext) return
    val index = s.index
    skipJob = scope.launch {
      delay(TvRules.SKIP_AFTER_FAILURE_MS)
      // Moved on meanwhile (another song picked): nothing to skip.
      if (failed && _state.value.index == index) playAt(index + 1, manual = false)
    }
  }

  /**
   * [source]: the album or playlist this plays in order, for "continue listening".
   * [startSecs]: where the first song starts (a resumed point).
   */
  fun playQueue(
    server: TvServer,
    songs: List<TvSong>,
    start: Int = 0,
    source: Source? = null,
    startSecs: Double = 0.0,
  ) {
    if (songs.isEmpty()) return
    // Leaving a list writes where it stood (as desktop's resume tracker does).
    writeResumePoint()
    this.server = server
    this.source = source
    // A list counts as begun as soon as it plays (desktop waits for a song's end).
    qualified = source != null
    prepared = false
    analysedAhead = -1
    prefetchedFor = -1
    playCount.clear()
    _state.value = State(queue = songs, index = start.coerceIn(0, songs.lastIndex))
    playAt(_state.value.index, startSecs = startSecs)
  }

  /** Songs at the end of the queue (the rest of a Lucky Mix while its first song plays). */
  fun append(songs: List<TvSong>) {
    if (songs.isEmpty()) return
    _state.update { s ->
      val known = s.queue.mapTo(HashSet()) { it.id }
      s.copy(queue = s.queue + songs.filter { known.add(it.id) })
    }
    syncSoon()
  }

  /** Songs right after the current one (a remote's "play next"). */
  fun insertNext(songs: List<TvSong>) {
    if (songs.isEmpty()) return
    _state.update { s ->
      if (s.queue.isEmpty()) return@update s
      val at = TvRules.insertNextAt(s.index, chained, s.queue.size)
      s.copy(queue = s.queue.take(at) + songs + s.queue.drop(at))
    }
    syncSoon()
  }

  /**
   * The queue and position to the server right now, for a handoff (`yield`). False when it
   * could not be saved, also for a queue that mixes servers (the other server's ids would be lost).
   */
  suspend fun saveQueueNow(): Boolean {
    val server = server ?: return false
    val s = _state.value
    if (s.queue.isEmpty()) return false
    if (s.queue.any { it.serverId != null && it.serverId != server.id }) return false
    syncJob?.cancel()
    lastSync = System.currentTimeMillis()
    return runCatching {
      TvSubsonic.savePlayQueue(server, s.queue.map { it.id }, s.current?.id, (s.position * 1000).toLong())
    }.isSuccess
  }

  /**
   * The queue another device left on the server (`getPlayQueue`), loaded paused at its position
   * when nothing plays here; Play starts it from there. Same queue as here: left alone.
   */
  suspend fun adoptServerQueue(server: TvServer) {
    val s = _state.value
    if (s.playing) return
    val saved = tvAttempt { TvSubsonic.playQueue(server) }.getOrNull() ?: return
    val songs = saved.songs
    if (songs.isEmpty()) return
    val index = songs.indexOfFirst { it.id == saved.current }.coerceAtLeast(0)
    val savedSecs = saved.positionMs / 1000.0
    val adopt = TvRules.adoptsServerQueue(
      playing = _state.value.playing,
      savedHere = saved.savedHere,
      finished = TvRules.queueFinished(index, songs.size, savedSecs, songs[index].duration),
      ownQueueEmpty = s.queue.isEmpty(),
      ownServerId = this.server?.id,
      serverId = server.id,
    )
    if (!adopt) return
    takeQueue(server, songs, index, savedSecs)
  }

  /**
   * A hub handover: the queue the other device just saved, whatever the idle pull's rules say
   * (that device wants this TV to go on with it). False when it could not be loaded or is
   * empty; the caller then tells the hub instead of playing the TV's own old queue.
   */
  suspend fun takeOverServerQueue(server: TvServer): Boolean {
    val saved = tvAttempt(retries = 1) { TvSubsonic.playQueue(server) }.getOrNull() ?: return false
    val songs = saved.songs
    if (songs.isEmpty()) return false
    val index = songs.indexOfFirst { it.id == saved.current }.coerceAtLeast(0)
    takeQueue(server, songs, index, saved.positionMs / 1000.0)
    return true
  }

  /** Makes [songs] the paused queue at [index] and [savedSecs] (the start after a song's end). */
  private fun takeQueue(server: TvServer, songs: List<TvSong>, index: Int, savedSecs: Double) {
    val s = _state.value
    val position = if (songs[index].duration > 0 && savedSecs >= songs[index].duration - 2) 0.0 else savedSecs
    val same = s.queue.map { it.id } == songs.map { it.id } && s.index == index && kotlin.math.abs(s.position - position) < 3
    if (same) return
    android.util.Log.i("PsysonicTv", "queue from server: ${songs.size} songs, at ${index + 1}")
    writeResumePoint()
    this.server = server
    // A queue of one album is that album: playing on from it keeps a "continue listening"
    // point, as when it was started from the album, rather than
    // vanishing from the row once another album starts. A mixed queue has no list to return to.
    val albumId = songs.first().albumId
    source = if (albumId != null && songs.all { it.albumId == albumId }) {
      Source("album", albumId, songs.first().album)
    } else {
      null
    }
    qualified = source != null
    prepared = true
    playCount.clear()
    reportListened("stop")
    _state.value = State(queue = songs, index = index, position = position, duration = songs[index].duration)
  }

  /** While a list plays: its point every 15 s; the server's queue every 30 s (both on change too). */
  private fun everyFewSeconds() {
    val s = _state.value
    if (!s.playing) return
    val now = System.currentTimeMillis()
    if (now - lastResumeWrite > 15_000) writeResumePoint()
    if (now - lastSync > 30_000) syncSoon(0)
  }

  /** The queue to the server a moment after a change (desktop waits 5 s as well). */
  private fun syncSoon(waitMs: Long = 5000) {
    lastSync = System.currentTimeMillis()
    syncJob?.cancel()
    syncJob = scope.launch {
      delay(waitMs)
      val server = server ?: return@launch
      val s = _state.value
      if (prepared) return@launch
      // Songs of another server mixed in: that server's ids mean nothing to this one.
      if (s.queue.any { it.serverId != null && it.serverId != server.id }) return@launch
      lastSync = System.currentTimeMillis()
      runCatching {
        TvSubsonic.savePlayQueue(server, s.queue.map { it.id }, s.current?.id, (s.position * 1000).toLong())
      }.onFailure { android.util.Log.w("PsysonicTv", "queue sync failed: ${it.javaClass.simpleName}") } // the message holds the URL with the sign-in
    }
  }

  private fun writeResumePoint() {
    val src = source ?: return
    if (!qualified) return
    val server = server ?: return
    val s = _state.value
    val song = s.current ?: return
    if (s.position <= 0 && s.index == 0) return
    lastResumeWrite = System.currentTimeMillis()
    android.util.Log.i("PsysonicTv", "resume point ${src.kind} at ${s.index + 1}/${s.queue.size}, ${s.position.toInt()} s")
    val point = JSONObject()
      .put("serverId", server.id)
      .put("kind", src.kind)
      .put("id", src.id)
      .put("name", src.name.ifEmpty { song.album })
      .put("trackId", song.id)
      .put("trackIndex", s.index)
      .put("trackCount", s.queue.size)
      .put("positionSec", s.position)
      .put("durationSec", if (s.duration > 0) s.duration else song.duration)
      .put("albumId", song.albumId ?: JSONObject.NULL)
      .put("coverArt", song.coverArt ?: JSONObject.NULL)
    val sink = resumeSink ?: return
    scope.launch { runCatching { sink("resumeSave", point) } }
  }

  private fun dropResumePoint() {
    val src = source ?: return
    val server = server ?: return
    val sink = resumeSink ?: return
    source = null
    qualified = false
    val point = JSONObject().put("serverId", server.id).put("kind", src.kind).put("id", src.id)
    scope.launch { runCatching { sink("resumeRemove", point) } }
  }

  /** A play of the song at [index] begins, or goes on at [startSecs]. */
  private fun countFrom(index: Int, startSecs: Double) {
    val song = _state.value.queue.getOrNull(index) ?: return
    playCount.begin("$index:${song.id}", startSecs, song.duration, audio.countAt, System.currentTimeMillis())
  }

  private fun listenKey(index: Int, song: TvSong) = "$index:${song.id}"

  /** The current song of [s] sounds: its listen begins, or goes on. */
  private fun listenTo(s: State) {
    val song = s.current ?: return
    val server = server ?: return
    listen.begin(listenKey(s.index, song), song.id, server.forItem(song.serverId).id, if (s.duration > 0) s.duration else song.duration)
  }

  /** The listen is over: on its way to the library, or null when there was none to keep. */
  private fun reportListened(reason: String): Job? {
    val heard = listen.finish(reason) ?: return null
    val sink = listenedSink ?: return null
    val o = JSONObject()
      .put("serverId", heard.serverId)
      .put("trackId", heard.trackId)
      .put("startedAtMs", heard.startedAtMs)
      .put("listenedSec", heard.listenedSec)
      .put("positionMaxSec", heard.positionMaxSec)
      .put("durationSec", heard.durationSec)
      .put("reason", heard.reason)
    return scope.launch { runCatching { sink(o) } }
  }

  /** The app closes: returns once the last listen is stored. */
  suspend fun closeListen() {
    reportListened("close")?.join()
  }

  /** Reports the current song of [s] as heard; [startedAtMs] is null when it does not count (again). */
  private fun reportPlayed(s: State, startedAtMs: Long?) {
    val song = s.current
    val server = server
    val sink = playedSink
    if (startedAtMs == null || song == null || server == null || sink == null) return
    val play = JSONObject()
      .put("trackId", song.id)
      .put("serverId", server.forItem(song.serverId).id)
      .put("title", song.title)
      .put("artist", song.artist)
      .put("artists", org.json.JSONArray(song.artists))
      .put("album", song.album)
      .put("albumId", song.albumId ?: JSONObject.NULL)
      .put("duration", if (s.duration > 0) s.duration else song.duration)
      .put("startedAtMs", startedAtMs)
    android.util.Log.i("PsysonicTv", "song ${s.index + 1}/${s.queue.size} counts as heard")
    scope.launch { runCatching { sink(play) } }
  }

  /**
   * [manual]: a pick, which starts at once; the queue running on passes false.
   * [blend]: AutoDJ's plan for the song before: where this one starts and, when AutoDJ
   * drives the handoff, how long the fade over is.
   */
  private fun playAt(index: Int, manual: Boolean = true, blend: Plan? = null, startSecs: Double = 0.0) {
    val server = server ?: return
    val song = _state.value.queue.getOrNull(index) ?: return
    prepared = false
    failed = false
    heldStart = false
    heldPaused = false
    skipJob?.cancel()
    beforePlay?.invoke()
    chained = -1
    plan = null
    planAsked = -1
    triggered = -1
    preloaded = -1
    setSuppress(false)
    // Going on with the same song (the output was lost, a resumed point) stays one listen.
    if (startSecs > 0 && listen.isOpen(listenKey(index, song))) listen.pause() else reportListened("skip")
    _state.update { it.loading(index, startSecs, song.duration) }
    countFrom(index, startSecs)
    val args = withAnalysis(withGain(JSONObject(), index), index)
      .put("url", TvHotCache.urlFor(server.forItem(song.serverId), song))
      .put("duration", song.duration)
      .put("suffix", song.suffix ?: JSONObject.NULL)
      .put("manual", manual)
    if (startSecs > 0.05) args.put("startSecs", startSecs)
    if (blend != null) {
      if (blend.startSecs > 0.05) args.put("startSecs", blend.startSecs)
      if (blend.drive) args.put("overlapSecs", blend.overlap).put("outgoingFadeSecs", blend.outgoingFade)
    }
    val start = ++starts
    val fromTheMiddle = startSecs > 0.05 && blend == null
    scope.launch {
      runCatching {
        if (!fromTheMiddle) {
          TvCore.call("play", args)
        } else {
          val held = JSONObject(args.toString()).put("holdAtStart", true)
          tvResumeAt(
            isCurrent = { starts == start && !heldStart },
            load = { TvCore.call("play", held) },
            resume = { TvCore.call("resume") },
            plain = { TvCore.call("play", args) },
          )
        }
      }.onFailure { err -> if (_state.value.index == index) onFailure(err.message) }
    }
    writeResumePoint()
    syncSoon()
  }

  /**
   * Crossfade and AutoDJ, on every progress tick: the next song's bytes into the engine ahead
   * of the fade; AutoDJ also asks for its plan in the last 45 s and, when it drives the
   * handoff, starts the next song at the planned moment (as `audioEventHandlers` does).
   */
  private fun maybeBlendNext() {
    val a = audio
    if (a.transition != "crossfade" && a.transition != "autodj") return
    val s = _state.value
    val next = s.index + 1
    val remaining = s.duration - s.position
    if (next >= s.queue.size || s.buffering || !s.playing || remaining <= 0) return
    val server = server ?: return
    val nextSong = s.queue[next]
    // AutoDJ fetches earlier: the next song's analysis (a few seconds) must be done before
    // the plan is asked at 45 s, so its quiet head counts.
    val preloadAt = if (a.transition == "autodj") 75.0 else a.crossfadeSecs + 35
    if (preloaded != next && remaining < preloadAt && !TvHotCache.isLoading(server.forItem(nextSong.serverId), nextSong)) {
      preloaded = next
      val args = withAnalysis(JSONObject(), next)
        .put("url", TvHotCache.urlFor(server.forItem(nextSong.serverId), nextSong))
        .put("duration", nextSong.duration)
      scope.launch { runCatching { TvCore.call("preload", args) } }
    }
    if (a.transition != "autodj") return
    val ask = planner
    if (ask != null && planAsked != s.index && remaining < 45) {
      planAsked = s.index
      val index = s.index
      val song = s.queue[index]
      val args = JSONObject()
        .put("serverKey", server.forItem(song.serverId).indexKey)
        .put("trackId", song.id)
        .put("duration", s.duration)
        .put("nextTrackId", nextSong.id)
        .put("nextDuration", nextSong.duration)
      android.util.Log.i("PsysonicTv", "autodj asks for ${index + 1} with ${"%.1f".format(remaining)} s left")
      scope.launch {
        val asked = System.currentTimeMillis()
        val answer = runCatching { ask(args) }
        val o = answer.getOrNull()
        if (o == null) {
          android.util.Log.w("PsysonicTv", "autodj plan for ${index + 1}: no answer (${tvLogReason(answer.exceptionOrNull())}) after ${System.currentTimeMillis() - asked} ms")
          return@launch
        }
        if (_state.value.index != index) {
          android.util.Log.w("PsysonicTv", "autodj plan for ${index + 1} came after the song (${System.currentTimeMillis() - asked} ms)")
          return@launch
        }
        val p = Plan(
          index = index,
          drive = o.optBoolean("drive"),
          triggerAt = o.optDouble("triggerAt", 0.0),
          overlap = o.optDouble("overlapSecs", 0.0),
          outgoingFade = o.optDouble("outgoingFadeSecs", 0.0),
          startSecs = o.optDouble("startSecs", 0.0),
        )
        plan = p
        android.util.Log.i("PsysonicTv", "autodj plan for ${index + 1}: drive=${p.drive} at=${"%.1f".format(p.triggerAt)} overlap=${"%.1f".format(p.overlap)} head=${"%.1f".format(p.startSecs)}")
        setSuppress(p.drive)
      }
    }
    val p = plan ?: return
    if (p.index == s.index && p.drive && triggered != s.index && s.position >= p.triggerAt) {
      triggered = s.index
      android.util.Log.i("PsysonicTv", "autodj handoff to ${next + 1} at ${"%.1f".format(s.position)}")
      playAt(next, manual = false, blend = p)
    }
  }

  /** AutoDJ drives the handoff: the engine's own early crossfade stays off meanwhile. */
  private fun setSuppress(enabled: Boolean) {
    if (suppressSent == enabled) return
    suppressSent = enabled
    scope.launch { runCatching { TvCore.call("autodjSuppress", JSONObject().put("enabled", enabled)) } }
  }

  /** The song's id and its server, under which the engine analyses it (AutoDJ's waveforms). */
  private fun withAnalysis(o: JSONObject, index: Int): JSONObject {
    val song = _state.value.queue.getOrNull(index) ?: return o
    val key = server?.forItem(song.serverId)?.indexKey?.ifEmpty { null } ?: return o.put("trackId", song.id)
    return o.put("trackId", song.id).put("serverKey", key)
  }

  /**
   * The next song's analysis (waveform and loudness) once the playing one is 20 s in, past its
   * own analysis: when it starts, its measured gain is there from the first second, as desktop's
   * hot cache gives it. One song ahead, to spare a small TV's memory.
   */
  private fun maybeAnalyseNext() {
    val s = _state.value
    val next = s.index + 1
    if (!s.playing || s.buffering || s.position < 20 || next >= s.queue.size || analysedAhead == next) return
    val server = server ?: return
    val sink = aheadSink ?: return
    analysedAhead = next
    val song = s.queue[next]
    val key = server.forItem(song.serverId).indexKey.ifEmpty { null } ?: return
    val args = JSONObject().put("trackId", song.id).put("serverKey", key)
      .put("url", TvSubsonic.streamUrl(server.forItem(song.serverId), song))
    scope.launch { runCatching { sink(args) } }
  }

  @Volatile private var prefetchedFor = -1

  /** Hot cache: the next songs onto the device once the playing one is 10 s in, once per song. */
  private fun maybePrefetch() {
    val s = _state.value
    if (!s.playing || s.buffering || s.position < 10 || prefetchedFor == s.index) return
    if (s.index + 1 >= s.queue.size) return
    val server = server ?: return
    prefetchedFor = s.index
    TvHotCache.prefetch(server, s.queue, s.index, ::lineWanted) { song, ahead ->
      _state.value.let { TvSideLoad.isAhead(it.queue, it.index, song.id, ahead) }
    }
  }

  /** The gapless chain fetches the next song itself. */
  @Volatile private var chaining = false

  /** Whether the playing or the next song needs the line, as the audio core sees it. */
  private fun lineWanted(): Boolean =
    chaining || runCatching { TvCore.call("lineWanted") == true }.getOrDefault(false)

  /** Gapless: in the last 30 s, hands the next song to the engine once. */
  private fun maybeChainNext() {
    if (audio.transition != "gapless") return
    val s = _state.value
    val next = s.index + 1
    val remaining = s.duration - s.position
    if (next >= s.queue.size || chained == next || remaining <= 0 || remaining >= 30 || s.buffering) return
    val server = server ?: return
    val song = s.queue[next]
    // On its way into the hot cache: chained from there, not fetched twice.
    if (TvHotCache.isLoading(server.forItem(song.serverId), song)) return
    chained = next
    scope.launch {
      chaining = true
      runCatching {
        TvCore.call(
          "chain",
          withAnalysis(withGain(JSONObject(), next), next)
            .put("url", TvHotCache.urlFor(server.forItem(song.serverId), song))
            .put("duration", song.duration),
        )
      }.onFailure { chained = -1 }
      chaining = false
    }
  }

  /**
   * ReplayGain for the song at [index], as the web player picks it (`resolveReplayGainDb`):
   * album gain on "album", and on "auto" when a neighbour in the queue is from the same album.
   */
  private fun withGain(o: JSONObject, index: Int): JSONObject {
    val a = audio
    val queue = _state.value.queue
    val song = queue.getOrNull(index) ?: return o
    if (a.levelling == "off" || a.levelling == "loudness") return o
    val useAlbum = when (a.levelling) {
      "album" -> true
      "track" -> false
      else -> song.albumId != null &&
        (queue.getOrNull(index - 1)?.albumId == song.albumId || queue.getOrNull(index + 1)?.albumId == song.albumId)
    }
    val db = if (useAlbum) song.gainAlbum ?: song.gainTrack else song.gainTrack
    db?.let { o.put("gainDb", it) }
    song.gainPeak?.let { o.put("gainPeak", it) }
    return o.put("preGainDb", a.preGainDb).put("fallbackDb", a.fallbackDb)
  }

  /** Plays the queue's song at [index] (a pick in the queue). */
  fun jumpTo(index: Int) {
    if (index in _state.value.queue.indices) playAt(index)
  }

  fun toggle() {
    val s = _state.value
    if (s.current == null) return
    // A queue taken from the server, or a song that failed: the engine has nothing to
    // resume, so the song starts anew at its position.
    carryOut(
      TvRules.toggle(s.playing, needsStart = prepared || failed, starting = s.starting, held = heldStart),
      s,
    )
  }

  fun play() {
    val s = _state.value
    if (s.current == null) return
    val action = TvRules.play(s.playing, needsStart = prepared || failed, starting = s.starting, held = heldStart)
    android.util.Log.i("PsysonicTv", "play: playing=${s.playing} starting=${s.starting} held=$heldStart -> ${action ?: "nothing"}")
    action?.let { carryOut(it, s) }
  }

  private fun carryOut(action: TvRules.Toggle, s: State) {
    when (action) {
      TvRules.Toggle.Restart -> {
        playAt(s.index, startSecs = s.position)
        return
      }
      TvRules.Toggle.Hold -> {
        heldStart = true
        heldPaused = false
        _state.update { it.held() }
        listen.pause()
        scope.launch { tvAttempt { TvCore.call("pause", JSONObject()) } }
        writeResumePoint()
        syncSoon()
        return
      }
      TvRules.Toggle.Release -> {
        heldStart = false
        beforePlay?.invoke()
        // Paused once it came: resume it. Otherwise the pause made the engine give the song
        // up, so it starts anew.
        val resumable = TvRules.release(loaded = heldPaused) == TvRules.Toggle.Resume
        heldPaused = false
        if (!resumable) {
          playAt(s.index, startSecs = s.position)
          return
        }
        scope.launch {
          tvAttempt { TvCore.call("resume", JSONObject()) }
            .onSuccess { _state.update { it.copy(playing = true) } }
            .onFailure { if (_state.value.index == s.index) playAt(s.index, startSecs = _state.value.position) }
        }
        syncSoon()
        return
      }
      TvRules.Toggle.Pause, TvRules.Toggle.Resume -> {}
    }
    val pausing = action == TvRules.Toggle.Pause
    if (!pausing) beforePlay?.invoke()
    scope.launch {
      runCatching { TvCore.call(if (pausing) "pause" else "resume", JSONObject()) }
        .onSuccess {
          _state.update { it.copy(playing = !pausing) }
          if (pausing) listen.pause()
        }
        // Nothing left to resume (the output was released): start the song there instead.
        .onFailure { if (!pausing && _state.value.index == s.index) playAt(s.index, startSecs = _state.value.position) }
    }
    if (pausing) writeResumePoint()
    syncSoon()
  }

  /**
   * Signed out, or the queue's server removed: music off and the queue gone. Nothing more
   * goes to the server (the sync would run on with the old sign-in), nothing is saved.
   */
  fun stop() {
    skipJob?.cancel()
    syncJob?.cancel()
    server = null
    source = null
    qualified = false
    prepared = false
    failed = false
    failuresInRow = 0
    heldStart = false
    heldPaused = false
    chained = -1
    plan = null
    playCount.clear()
    reportListened("stop")
    starts++
    _state.value = State()
    scope.launch { tvAttempt { TvCore.call("pause", JSONObject()) } }
    android.util.Log.i("PsysonicTv", "queue stopped")
  }

  /** The queue's server and the servers of the songs in it (see [TvRules.removalStopsQueue]). */
  fun stopIfFrom(serverId: String) {
    val s = _state.value
    if (TvRules.removalStopsQueue(serverId, server?.id, s.queue.map { it.serverId })) stop()
  }

  /** Also while a song loads: it must not start after the pause (a station would play alongside). */
  fun pause() {
    val s = _state.value
    if (heldStart) return
    if (s.wanted && s.current != null) toggle()
  }

  /** Jumps [seconds] forward (or back when negative) within the song. */
  /** The target it seeks to, or null without a song. */
  fun skipBy(seconds: Double): Double? {
    val s = _state.value
    if (s.current == null) return null
    return seekAim.next(s.position, seconds, s.duration, SystemClock.elapsedRealtime()).also(::seek)
  }

  /** Fast steps add up before the engine reports where the last one landed (5.7). */
  private val seekAim = TvSeekAim()

  fun next() {
    val s = _state.value
    if (s.index + 1 < s.queue.size) playAt(s.index + 1)
  }

  fun previous() {
    val s = _state.value
    if (s.position > 3 || s.index == 0) seek(0.0) else playAt(s.index - 1)
  }

  fun seek(seconds: Double) {
    if (prepared) {
      _state.update { it.copy(position = seconds.coerceAtLeast(0.0)) }
      return
    }
    scope.launch { runCatching { TvCore.call("seek", JSONObject().put("seconds", seconds.coerceAtLeast(0.0))) } }
    syncSoon()
  }
}
