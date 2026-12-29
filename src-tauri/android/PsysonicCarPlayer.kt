// ⚠️ Android territory. Copied into the generated project by `patch-gen.mjs`.
//
// The car's own player, for a car start with Psysonic closed: there is no web view then, and
// with it no player (`mobileShell/android/androidAutoSnapshot.ts`). It plays what the core
// (PsysonicCarLibrary) or the web view's copy (PsysonicCarSnapshot) gives it with Media3's
// ExoPlayer and reports through PsysonicMedia's
// session (car screen, lock screen, notification), as the web view does. Once the app is open
// the web view takes over its queue and position (`handover`): this player holds still from then
// on, goes once the web view is heard, and plays on if it is not (`finishHandover`).
// Plain playback: no crossfade, no loudness levelling, no gapless chaining.
package dev.psysonic.player

import android.content.Context
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.webkit.WebSettings
import androidx.annotation.OptIn
import androidx.core.content.edit
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

object PsysonicCarPlayer {
  private const val TAG = "PsysonicCarPlayer"
  private const val LOCAL_PREFIX = "psysonic-local://"
  /** Media3 waits eight seconds; at home and away one of the two addresses often stays silent. */
  private const val CONNECT_MS = 4000
  /** A play counts once half the song (at most four minutes) was heard, as in the app. */
  private const val SCROBBLE_MAX_MS = 4 * 60 * 1000L

  private var player: ExoPlayer? = null
  /** The playing list, as the copy holds it (`CarSnapshotTrack`). */
  private var queue: List<JSONObject> = emptyList()
  private var radio = false
  /** Songs heard far enough to count, for the app to scrobble after the handover. */
  private val played = JSONArray()
  private var heardMs = 0L
  private var heardSince = 0L
  private var trackStartedAt = 0L

  /** The web view has the queue and is starting it; this player keeps it until that worked. */
  private var held = false
  private var playIfReturned = false

  /** This player has a queue: commands and the handover are its. */
  val active: Boolean get() = player != null && queue.isNotEmpty() && !held

  // ── A song that does not load: tried again, in turn on the server's two addresses.
  private val main = Handler(Looper.getMainLooper())
  private var retries = 0
  private var skips = 0
  private var retryPending = false
  private val retry = Runnable {
    retryPending = false
    player?.prepare()
    report()
  }

  /** Streams of the queue on the server's other address; read on the loading thread. */
  @Volatile private var otherAddress: Map<String, String> = emptyMap()
  @Volatile private var onOtherAddress = false

  /**
   * ExoPlayer asks for a stream four times before it reports an error. Each of these goes to
   * the address that did not just fail, or a silent one held the first song up for all four.
   */
  @OptIn(UnstableApi::class)
  private val turnToOtherAddress = object : DefaultLoadErrorHandlingPolicy() {
    override fun getRetryDelayMsFor(info: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
      generateSequence<Throwable>(info.exception) { it.cause }
        .filterIsInstance<HttpDataSource.HttpDataSourceException>().firstOrNull()
        ?.let { onOtherAddress = PsysonicRules.otherAddressAfter(it.dataSpec.uri.toString(), otherAddress, onOtherAddress) }
      return super.getRetryDelayMsFor(info)
    }
  }

  /** Songs whose format Android cannot play (ALAC, APE, …): their stream, asked for as MP3. */
  private val asMp3 = java.util.concurrent.ConcurrentHashMap<String, String>()

  /** Over which songs the quality for mobile data stands. */
  private val meteredSongs = PsysonicMeteredSongs {
    appContext?.getSystemService(ConnectivityManager::class.java)
      ?.let { cm -> cm.activeNetwork?.let { cm.isActiveNetworkMetered } }
  }
  private var heardItem: String? = null

  /** Loads the current song again as MP3 from the server; false when that was tried already. */
  private fun convert(p: Player): Boolean {
    val item = p.currentMediaItem?.localConfiguration?.uri?.toString() ?: return false
    val stream = queue.getOrNull(p.currentMediaItemIndex)?.optString("stream")?.ifEmpty { null }
    if (radio || stream == null || asMp3.putIfAbsent(item, stream) != null) return false
    android.util.Log.i(TAG, "format not on this phone, asking for MP3")
    p.stop()
    retryPending = true
    main.post(retry)
    return true
  }

  // ── Where the queue is, kept for the next start: Android may stop the service at any time.
  private const val PLACE_EVERY_MS = 10_000L
  private var stamp = 0L

  private val notePlace = object : Runnable {
    override fun run() {
      savePlace()
      if (player?.isPlaying == true) main.postDelayed(this, PLACE_EVERY_MS)
    }
  }

  private fun savePlace() {
    val p = player ?: return
    val ctx = appContext ?: return
    if (held || queue.isEmpty()) return
    PsysonicCarSnapshot.savePlace(ctx, stamp, p.currentMediaItemIndex, if (radio) 0 else p.currentPosition)
  }

  /** Now, and from here on every few seconds while it plays. */
  private fun notePlaceNow() {
    main.removeCallbacks(notePlace)
    notePlace.run()
  }

  private fun cancelRetry() {
    main.removeCallbacks(retry)
    retryPending = false
  }

  /** Music is heard, or the listener chose: failures count from here again. */
  private fun forgetFailures() {
    cancelRetry()
    retries = 0
    skips = 0
  }

  private var appContext: Context? = null

  // The songs to scrobble are kept on disk too: in RAM only, they were lost when Android
  // stopped the process before the app took the queue over.
  private const val PLAYED_PREFS = "psysonic_car_played"
  private const val PLAYED_KEY = "played"

  private fun savePlayed() {
    appContext?.getSharedPreferences(PLAYED_PREFS, Context.MODE_PRIVATE)
      ?.edit { putString(PLAYED_KEY, played.toString()) }
  }

  private fun storedPlayed(ctx: Context): JSONArray = runCatching {
    JSONArray(ctx.getSharedPreferences(PLAYED_PREFS, Context.MODE_PRIVATE).getString(PLAYED_KEY, null) ?: "[]")
  }.getOrDefault(JSONArray())

  private fun clearPlayed(ctx: Context?) {
    ctx?.getSharedPreferences(PLAYED_PREFS, Context.MODE_PRIVATE)?.edit { remove(PLAYED_KEY) }
  }

  private fun ensurePlayer(ctx: Context): ExoPlayer = player ?: run {
    // A new player after the process was stopped: the songs heard before still count.
    if (played.length() == 0) {
      val stored = storedPlayed(ctx.applicationContext)
      for (i in 0 until stored.length()) played.put(stored.get(i))
    }
    newPlayer(ctx)
  }

  @OptIn(UnstableApi::class)
  private fun newPlayer(ctx: Context): ExoPlayer = ExoPlayer.Builder(ctx.applicationContext.also { appContext = it })
    // The web view's User-Agent, not Android's default `Dalvik/…`: Navidrome keys its players on
    // user + client + User-Agent, so the default would list the car as a player of its own.
    .setMediaSourceFactory(
      DefaultMediaSourceFactory(ctx.applicationContext).setDataSourceFactory(
        ResolvingDataSource.Factory(
          DefaultDataSource.Factory(
            ctx.applicationContext,
            DefaultHttpDataSource.Factory()
              .setConnectTimeoutMs(CONNECT_MS)
              .setUserAgent(WebSettings.getDefaultUserAgent(ctx.applicationContext))
              .setContentTypePredicate { it == null || PsysonicRules.mayBeMusic(it) },
          ),
        ) { spec ->
          val item = spec.uri.toString()
          val stream = asMp3[item]
          val url = (stream ?: item).let { if (onOtherAddress) otherAddress[it] ?: it else it }
          val metered = meteredSongs.meteredFor(item)
          val asked = PsysonicCarSnapshot.inQuality(ctx.applicationContext, url, metered, mp3 = stream != null)
          val at = if (asked != item) spec.withUri(Uri.parse(asked)) else spec
          at.withAdditionalHeaders(PsysonicCarSnapshot.headersFor(ctx.applicationContext, asked))
        },
      ).setLoadErrorHandlingPolicy(turnToOtherAddress),
    )
    // PsysonicMedia asks for audio focus and answers its loss, as for the web view's player.
    .setAudioAttributes(
      AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
      false,
    )
    .setWakeMode(C.WAKE_MODE_NETWORK)
    .build()
    .also { p ->
      p.addListener(listener)
      player = p
    }

  private val listener = object : Player.Listener {
    override fun onIsPlayingChanged(isPlaying: Boolean) {
      val now = SystemClock.elapsedRealtime()
      if (isPlaying) forgetFailures()
      if (isPlaying) heardSince = now else if (heardSince > 0) { heardMs += now - heardSince; heardSince = 0 }
      notePlaceNow()
      report()
    }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
      val item = mediaItem?.localConfiguration?.uri?.toString()
      heardItem?.let { if (it != item) meteredSongs.left(it) }
      heardItem = item
      countHeard()
      trackStartedAt = System.currentTimeMillis()
      metadata()
      notePlaceNow()
      report()
      // The Start tab names the song to carry on with.
      PsysonicAutoService.listsChanged(listOf("home", "mix"))
    }

    override fun onPlaybackStateChanged(state: Int) {
      if (state == Player.STATE_ENDED) countHeard()
      report()
    }

    override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) = report()

    /** A known file with a codec the phone lacks plays on without a sound, and without an error. */
    override fun onTracksChanged(tracks: Tracks) {
      val p = player ?: return
      if (tracks.containsType(C.TRACK_TYPE_AUDIO) && !tracks.isTypeSupported(C.TRACK_TYPE_AUDIO)) convert(p)
    }

    override fun onPlayerError(error: PlaybackException) {
      android.util.Log.w(TAG, "song failed: ${error.errorCodeName}")
      val p = player ?: return
      if (PsysonicRules.unplayableFormat(error.errorCode) && convert(p)) return report()
      val status = generateSequence<Throwable>(error) { it.cause }
        .filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()?.responseCode
      val passing = PsysonicRules.passingFailure(error.errorCode, status)
      // Paused meanwhile: nothing is asked for any more, and Play tries again.
      val step = if (!p.playWhenReady) {
        PsysonicRules.CarErrorStep.Stop
      } else {
        PsysonicRules.carErrorStep(passing, retries, skips, p.hasNextMediaItem(), noAnswer = status == null)
      }
      when (step) {
        is PsysonicRules.CarErrorStep.Retry -> {
          retries++
          // A station goes on live, a song from where it stopped.
          if (radio) p.seekToDefaultPosition()
          retryPending = true
          main.postDelayed(retry, step.waitMs)
        }
        PsysonicRules.CarErrorStep.Skip -> {
          skips++
          retries = 0
          p.seekToNextMediaItem()
          p.prepare()
        }
        // The queue stays, and Play tries again.
        PsysonicRules.CarErrorStep.Stop -> {
          val gaveUp = p.playWhenReady
          p.pause()
          report()
          if (gaveUp) sayFailed()
          return
        }
      }
      report()
    }
  }

  private fun sayFailed() {
    val entry = player?.let { queue.getOrNull(it.currentMediaItemIndex) } ?: return
    val title = if (radio) entry.optString("name") else entry.optJSONObject("track")?.optString("title")
    appContext?.let { PsysonicMedia.showError(it.getString(R.string.car_play_failed, title ?: "")) }
  }

  /** The song that just ended or was left counts once it was heard far enough. */
  private fun countHeard() {
    val p = player ?: return
    if (radio || trackStartedAt == 0L) return
    val now = SystemClock.elapsedRealtime()
    val heard = heardMs + if (heardSince > 0) now - heardSince else 0
    heardMs = 0
    heardSince = if (p.isPlaying) now else 0
    val entry = lastTrack ?: return
    val durationMs = (entry.optJSONObject("track")?.optDouble("duration", 0.0) ?: 0.0) * 1000
    val needed = if (durationMs > 0) minOf(durationMs.toLong() / 2, SCROBBLE_MAX_MS) else SCROBBLE_MAX_MS
    if (heard >= needed) {
      played.put(JSONObject().put("track", entry.getJSONObject("track")).put("startedAtMs", trackStartedAt))
      savePlayed()
    }
  }

  /** The song whose time `heardMs` counts: the one before the transition. */
  private var lastTrack: JSONObject? = null

  private fun metadata() {
    val p = player ?: return
    val entry = queue.getOrNull(p.currentMediaItemIndex) ?: return
    lastTrack = entry
    val track = entry.optJSONObject("track") ?: JSONObject()
    entry.optJSONObject("coverFetch")?.let { fetch ->
      entry.remove("coverFetch")
      appContext?.let { ctx ->
        PsysonicMedia.fetchCarPicture(ctx, fetch) { file ->
          entry.put("cover", file)
          if (lastTrack === entry && !held) {
            metadata()
            PsysonicAutoService.listsChanged(listOf("home"))
          }
        }
      }
    }
    PsysonicMedia.showNative(
      title = if (radio) entry.optString("name") else track.optString("title"),
      artist = track.optString("artist"),
      album = track.optString("album"),
      durationSecs = track.optDouble("duration", 0.0),
      // The queue to resume carries no covers; the copy's album rows usually do.
      coverPath = entry.optString("cover").ifEmpty {
        appContext?.let { PsysonicCarSnapshot.albumCover(it, track.optString("albumId")) } ?: ""
      },
    )
  }

  /** The listener wants music: also while a song loads or waits to be tried again. */
  private fun wanted(p: Player): Boolean = p.playWhenReady && p.playbackState != Player.STATE_ENDED &&
    (p.playbackState != Player.STATE_IDLE || retryPending)

  private fun report() {
    val p = player ?: return
    if (held) return
    PsysonicMedia.reportNative(wanted(p), p.currentPosition, buffering = !p.isPlaying)
  }

  private fun uriFor(entry: JSONObject): Uri {
    val url = entry.optString("url")
    if (url.startsWith(LOCAL_PREFIX)) {
      val file = File(url.removePrefix(LOCAL_PREFIX))
      if (file.exists()) return Uri.fromFile(file)
      return Uri.parse(entry.optString("stream"))
    }
    return Uri.parse(url)
  }

  private fun start(ctx: Context, entries: List<JSONObject>, index: Int, positionMs: Long = 0, isRadio: Boolean = false): Boolean {
    if (entries.isEmpty()) return false
    val p = ensurePlayer(ctx)
    countHeard()
    forgetFailures()
    held = false
    otherAddress = entries.mapNotNull { entry ->
      entry.optString("alt").ifEmpty { null }?.let { entry.optString("stream") to it }
    }.toMap()
    // Away from home the first address would cost its whole timeout on the first song.
    onOtherAddress = entries.first().optString("alt").let { it.isNotEmpty() && PsysonicCarHttp.answers(it) }
    asMp3.clear()
    meteredSongs.clear()
    queue = entries
    radio = isRadio
    lastTrack = null
    trackStartedAt = 0
    p.setMediaItems(entries.map { MediaItem.fromUri(uriFor(it)) }, index.coerceIn(0, entries.size - 1), positionMs)
    p.prepare()
    p.play()
    trackStartedAt = System.currentTimeMillis()
    stamp = trackStartedAt
    PsysonicCarSnapshot.saveCarQueue(ctx, stamp, entries, isRadio)
    PsysonicCarSnapshot.savePlace(ctx, stamp, p.currentMediaItemIndex, positionMs)
    metadata()
    android.util.Log.i(TAG, "playing ${entries.size} songs from ${index.coerceIn(0, entries.size - 1)}")
    return true
  }

  private fun entries(array: JSONArray?): List<JSONObject> =
    array?.let { a -> (0 until a.length()).map(a::getJSONObject) } ?: emptyList()

  /** What the core made of a tapped row or a spoken request (`PsysonicCarLibrary.play`). */
  fun playMade(ctx: Context, made: JSONObject): Boolean {
    val station = made.optJSONObject("station")
      ?: return start(ctx, entries(made.optJSONArray("tracks")), made.optInt("index"))
    return start(ctx, listOf(station), 0, isRadio = true)
  }

  private val nodeKind = { node: String -> node.substringBefore('|') }
  private val nodeParts = { node: String -> node.split('|').drop(1).map(Uri::decode) }

  /** A row the car tapped, from the copy. False when the copy cannot play it. */
  fun playNode(ctx: Context, mediaId: String): Boolean {
    val parts = nodeParts(mediaId)
    val first = parts.firstOrNull() ?: ""
    return when (nodeKind(mediaId)) {
      "playall" -> start(ctx, entries(PsysonicCarSnapshot.plays(ctx, first)), 0)
      "shuffle" -> start(ctx, entries(PsysonicCarSnapshot.plays(ctx, first)).shuffled(), 0)
      "track" -> start(ctx, entries(PsysonicCarSnapshot.plays(ctx, first)), parts.getOrNull(1)?.toIntOrNull() ?: 0)
      "random", "luckymix" -> start(ctx, entries(PsysonicCarSnapshot.plays(ctx, "random")).shuffled(), 0)
      "favplay" -> start(ctx, entries(PsysonicCarSnapshot.plays(ctx, "favorites")).shuffled(), 0)
      "offline" -> start(ctx, entries(PsysonicCarSnapshot.plays(ctx, mediaId)), 0)
      "radio" -> PsysonicCarSnapshot.station(ctx, first)?.let { station ->
        start(ctx, listOf(JSONObject().put("id", station.optString("id")).put("url", station.optString("url")).put("name", station.optString("name"))), 0, isRadio = true)
      } ?: false
      else -> resume(ctx)
    }
  }

  /** The queue the app last played, from where it stopped. */
  fun resume(ctx: Context): Boolean {
    if (active) {
      playOn()
      return true
    }
    val resume = PsysonicCarSnapshot.resume(ctx) ?: return false
    val positionMs = (resume.optDouble("positionSecs", 0.0) * 1000).toLong()
    return start(
      ctx, entries(resume.optJSONArray("tracks")), resume.optInt("index"), positionMs,
      isRadio = resume.optBoolean("radio"),
    )
  }

  /**
   * "Play … on Psysonic" with the app closed: an album or playlist of the copy by its name,
   * then a song by its title; anything else resumes.
   */
  fun search(ctx: Context, query: String?, extras: Bundle?) {
    val wanted = listOfNotNull(
      extras?.getString(MediaStore.EXTRA_MEDIA_PLAYLIST),
      extras?.getString(MediaStore.EXTRA_MEDIA_ALBUM),
      extras?.getString(MediaStore.EXTRA_MEDIA_TITLE),
      query,
    ).map { it.trim().lowercase() }.filter { it.isNotEmpty() }
    val lists = PsysonicCarSnapshot.lists(ctx)
    if (lists != null) {
      for (name in wanted) {
        for (key in lists.keys()) {
          val sections = lists.getJSONObject(key).optJSONArray("sections") ?: continue
          for (s in 0 until sections.length()) {
            val rows = sections.getJSONObject(s).optJSONArray("items") ?: continue
            for (r in 0 until rows.length()) {
              val row = rows.getJSONObject(r)
              val node = row.optString("node")
              val kind = nodeKind(node)
              if ((kind == "album" || kind == "playlist") && row.optString("title").lowercase() == name &&
                PsysonicCarSnapshot.plays(ctx, node) != null
              ) {
                start(ctx, entries(PsysonicCarSnapshot.plays(ctx, node)), 0)
                return
              }
            }
          }
        }
        for (key in lists.keys()) {
          val tracks = entries(PsysonicCarSnapshot.plays(ctx, key))
          val at = tracks.indexOfFirst { it.optJSONObject("track")?.optString("title")?.lowercase() == name }
          if (at >= 0) {
            start(ctx, tracks, at)
            return
          }
        }
      }
    }
    resume(ctx)
  }

  /**
   * Play the queue this player holds. After a failed last song the player sits idle, and
   * `play()` alone does nothing there: it has to prepare again.
   */
  private fun playOn() {
    val p = player ?: return
    forgetFailures()
    if (p.playbackState == Player.STATE_IDLE) p.prepare()
    // At the end of the queue `play()` did nothing and the car's Play button seemed dead:
    // start the queue again from its first song.
    if (p.playbackState == Player.STATE_ENDED) p.seekToDefaultPosition(0)
    p.play()
  }

  /** A button from the car, the lock screen or a headset. */
  fun command(ctx: Context, name: String, seconds: Double) {
    val p = player
    when (name) {
      "play" -> if (active) playOn() else resume(ctx)
      "pause", "stop" -> {
        cancelRetry()
        p?.pause()
        report()
      }
      "next" -> if (p?.hasNextMediaItem() == true) {
        p.seekToNextMediaItem()
        loadPicked(p)
      }
      "prev" -> p?.let {
        if (it.currentPosition > 3000 || !it.hasPreviousMediaItem()) it.seekTo(0) else it.seekToPreviousMediaItem()
        loadPicked(it)
      }
      "seek" -> p?.seekTo((seconds * 1000).toLong())
    }
  }

  /** A song picked while the one before failed: a failed player only moves on once prepared. */
  private fun loadPicked(p: Player) {
    forgetFailures()
    if (p.playWhenReady && p.playbackState == Player.STATE_IDLE) p.prepare()
  }

  /**
   * The app is open: its player takes the queue or station from here. Returns what it needs
   * (where it stood, whether it played, the songs to scrobble). This player holds still from now
   * on, so the two never play at once, and goes with `finishHandover`.
   */
  fun handover(ctx: Context? = null): String? {
    val p = player ?: return storedHandover(ctx)
    if (held) return null
    if (queue.isEmpty()) {
      release()
      return null
    }
    val playing = wanted(p)
    val json = JSONObject()
      .put("tracks", if (radio) JSONArray() else JSONArray(queue.map { it.getJSONObject("track") }))
      .put("index", p.currentMediaItemIndex)
      .put("positionSecs", p.currentPosition / 1000.0)
      .put("playing", playing)
      .put("played", JSONArray(played.toString()))
    if (radio) {
      val station = queue.first()
      json.put(
        "station",
        JSONObject().put("id", station.optString("id")).put("name", station.optString("name"))
          .put("url", station.optString("url")),
      )
    }
    savePlace()
    // The app scrobbles these now; given back, this player counts from here.
    forgetPlayed()
    cancelRetry()
    held = true
    playIfReturned = playing
    p.pause()
    PsysonicMedia.reportNative(playing, p.currentPosition, buffering = true)
    main.postDelayed(returnUnanswered, HANDOVER_LIMIT_MS)
    return json.toString()
  }

  /** The web view never said how it went (it was stopped, or an error got in the way). */
  private val returnUnanswered = Runnable { finishHandover(false) }

  /** Longer than the web view gives itself (`HANDOVER_START_TIMEOUT_MS` in androidAutoHandover.ts). */
  private const val HANDOVER_LIMIT_MS = 30_000L

  /** `taken`: the app plays, this player goes. Otherwise it carries on where it stood. */
  fun finishHandover(taken: Boolean) {
    main.removeCallbacks(returnUnanswered)
    if (taken) {
      release()
      return
    }
    if (!held) return
    held = false
    android.util.Log.w(TAG, "the app did not take over, playing on")
    metadata()
    if (playIfReturned) playOn()
    report()
  }

  /** A button pressed while the app takes over: it counts if the queue comes back. */
  fun commandWhileHeld(name: String) {
    if (!held) return
    when (name) {
      "play" -> playIfReturned = true
      "pause", "stop" -> playIfReturned = false
    }
  }

  /**
   * No player (the process was stopped since): only the songs heard before, for the app to
   * scrobble; an empty queue plays nothing (`applyCarHandover`).
   */
  private fun storedHandover(ctx: Context?): String? {
    val context = ctx ?: appContext ?: return null
    val stored = storedPlayed(context)
    if (stored.length() == 0) return null
    clearPlayed(context)
    return JSONObject()
      .put("tracks", JSONArray())
      .put("index", 0)
      .put("positionSecs", 0.0)
      .put("playing", false)
      .put("played", stored)
      .toString()
  }

  /**
   * The app plays something of its own: this player stops, its queue is dropped. The songs
   * heard stay on disk for the app to scrobble (`storedHandover`).
   */
  fun stop() {
    val p = player ?: return
    // While held, the app has the current song and counts it itself.
    if (!held) {
      savePlace()
      countHeard()
      PsysonicMedia.reportNative(false, p.currentPosition)
    }
    release(keepPlayed = true)
  }

  private fun forgetPlayed() {
    while (played.length() > 0) played.remove(0)
    clearPlayed(appContext)
  }

  private fun release(keepPlayed: Boolean = false) {
    main.removeCallbacks(returnUnanswered)
    main.removeCallbacks(notePlace)
    forgetFailures()
    held = false
    otherAddress = emptyMap()
    onOtherAddress = false
    player?.removeListener(listener)
    player?.release()
    player = null
    queue = emptyList()
    radio = false
    lastTrack = null
    heardMs = 0
    heardSince = 0
    trackStartedAt = 0
    // In memory only: the next player reads what is on disk again.
    if (keepPlayed) while (played.length() > 0) played.remove(0) else forgetPlayed()
  }
}
