package dev.psysonic.player

import kotlinx.coroutines.launch

/**
 * Android TV build only: the queue's decisions, free of Android and Compose objects so the
 * unit tests (`src-tauri/android/tv/test`) run them on the JVM.
 */
object TvRules {

  /** Songs in a row that may fail before the queue stops (a dead network fails them all). */
  const val MAX_FAILURES_IN_ROW = 3

  /** How long a failed song's notice stays before the next song starts (as on the phone). */
  const val SKIP_AFTER_FAILURE_MS = 1500L

  /** Where the hub and its setup guide live (Settings › Hub › "What is the hub?"). */
  const val HUB_GUIDE_URL = "https://github.com/Psysonic/psysonic-hub"
  const val HUB_GUIDE_SHOWN = "github.com/Psysonic/psysonic-hub"

  enum class AfterFailure { SkipToNext, Stop }

  /**
   * A song could not be played: like the phone, the queue moves on to the next one, unless
   * this was its last song or several failed one after another.
   */
  fun afterFailure(failuresInRow: Int, hasNext: Boolean): AfterFailure =
    if (hasNext && failuresInRow < MAX_FAILURES_IN_ROW) AfterFailure.SkipToNext else AfterFailure.Stop

  enum class Toggle { Pause, Resume, Restart, Hold, Release }

  /**
   * Play/Pause. The engine holds nothing to resume after a failed song or for a queue taken
   * from the server ([needsStart]): Play then starts the song anew at its position.
   * While a song loads ([starting]) a pause holds it: the engine would start it anyway once
   * loaded (and a station started meanwhile played alongside). [held]: Play lets it go.
   */
  fun toggle(playing: Boolean, needsStart: Boolean, starting: Boolean = false, held: Boolean = false): Toggle = when {
    held -> Toggle.Release
    starting -> Toggle.Hold
    playing -> Toggle.Pause
    needsStart -> Toggle.Restart
    else -> Toggle.Resume
  }

  /**
   * Letting a held song go. [loaded]: the engine brought it in spite of the pause and holds
   * it. Otherwise the pause made the engine give it up (it does so with a song that still
   * waits for the network), and there is nothing to resume.
   */
  fun release(loaded: Boolean): Toggle = if (loaded) Toggle.Resume else Toggle.Restart

  /**
   * Play (a remote's, the session's, a hub handover's): what it does, or null when nothing is
   * to do. Never a pause: a song that loads starts by itself. As a toggle it held that song,
   * and a fresh handover (a desktop's card Play aimed at this TV) starts the song and then
   * says Play: the album sat paused until Play came a second time.
   */
  fun play(playing: Boolean, needsStart: Boolean, starting: Boolean = false, held: Boolean = false): Toggle? = when {
    held -> Toggle.Release
    starting || playing -> null
    needsStart -> Toggle.Restart
    else -> Toggle.Resume
  }

  /**
   * Where "play next" goes in the queue. In gapless the engine already holds the next song
   * ([chained]) once the playing one is in its last 30 s and plays it whatever the queue says;
   * the new songs then follow that one, so the screen shows what is heard.
   */
  fun insertNextAt(index: Int, chained: Int, size: Int): Int =
    (if (chained == index + 1) index + 2 else index + 1).coerceIn(0, size)

  /** The Lucky Mix note: while it builds; a failure only while nothing plays to show instead. */
  fun showLuckyNote(building: Boolean, failed: Boolean, hasSong: Boolean): Boolean =
    building || (failed && !hasSong)

  /**
   * Removing a server stops the queue when it plays from that server, its own or a song of
   * it mixed in: the songs could no longer load, and the queue sync would go on with the
   * removed server's sign-in.
   */
  fun removalStopsQueue(removedId: String, queueServerId: String?, songServerIds: List<String?>): Boolean =
    queueServerId == removedId || songServerIds.any { it == removedId }

  /**
   * Whether a paused TV takes the queue another device left on the server (desktop's idle
   * pull). Not the TV's own (saved here: the server's copy can lag behind the pause), not a
   * finished one (its last song at the end: nothing to go on with, and taking it brought the
   * album back to "continue listening"), and not over a paused queue of another server.
   */
  fun adoptsServerQueue(
    playing: Boolean,
    savedHere: Boolean,
    finished: Boolean,
    ownQueueEmpty: Boolean,
    ownServerId: String?,
    serverId: String,
  ): Boolean = when {
    playing || savedHere || finished -> false
    ownQueueEmpty -> true
    else -> ownServerId == null || ownServerId == serverId
  }

  /** A saved queue at the end of its last song (within 2 s) is a finished one. */
  fun queueFinished(index: Int, size: Int, positionSecs: Double, durationSecs: Double): Boolean =
    size > 0 && index == size - 1 && durationSecs > 0 && positionSecs >= durationSecs - 2

  /**
   * The server a playing song belongs to: its own (a mixed queue), else the queue's, and the
   * active server only without a queue. The active server can be another one by then (the
   * source switched while a queue played): favorites, lyrics, covers and waveforms went there.
   */
  fun songServerId(songServerId: String?, queueServerId: String?, activeServerId: String): String =
    songServerId ?: queueServerId ?: activeServerId

  /**
   * A fetched song goes into the hot cache only as real audio, and whole: Subsonic answers an
   * error (a missing song, a lapsed sign-in) with status 200 and an XML or JSON body, which the
   * cache then preferred over the stream on every play. [expectedBytes]: -1 when unknown.
   */
  fun cacheable(status: Int, contentType: String?, expectedBytes: Long, writtenBytes: Long): Boolean {
    if (status !in 200..299 || writtenBytes <= 0) return false
    val type = contentType.orEmpty().lowercase()
    if (type.startsWith("text/") || "xml" in type || "json" in type) return false
    return expectedBytes < 0 || expectedBytes == writtenBytes
  }

  enum class CoverStep { Swing, Settle, Nod }

  /**
   * The tilted cover on a new song: a new album swings the sleeve out and the new one in, the
   * same album nods. A swing cut short by a quick "next" ([atRest] false) is brought to rest
   * first: a nod alone left the sleeve half turned and faded until the album changed.
   */
  fun coverStep(artChanged: Boolean, atRest: Boolean): CoverStep = when {
    artChanged -> CoverStep.Swing
    !atRest -> CoverStep.Settle
    else -> CoverStep.Nod
  }

  /** The backdrop cache's budget: 12 pictures of 960 × 540 (ARGB, 4 bytes a pixel). */
  const val BACKDROP_CACHE_BYTES = 12 * 960 * 540 * 4

  /** Bytes of a decoded picture as the cache counts it (ARGB_8888); at least 1. */
  fun bitmapBytes(width: Int, height: Int): Int =
    (width.toLong() * height * 4).coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()

  /**
   * A radio station's address as the server lists it: only http(s) with a host. Anyone with
   * the server's admin rights can enter a station; `file://` or `content://` would reach the
   * app's own files.
   */
  fun webStream(url: String): Boolean {
    val m = Regex("^(https?)://([^/?#]+)", RegexOption.IGNORE_CASE).find(url.trim()) ?: return false
    return m.groupValues[2].isNotBlank()
  }

  /** What TalkBack reads for a row: its label and its note, the empty parts left out. */
  fun spoken(vararg parts: String?): String = parts.filterNot { it.isNullOrBlank() }.joinToString(", ")

  /** Bytes for decoded covers: an eighth of the app's memory class (MB), 16 to 48 MiB. */
  fun coverCacheBytes(memoryClassMb: Int): Int = (memoryClassMb / 8).coerceIn(16, 48) * 1024 * 1024

  /** The cover size to ask the server for: the shown size in pixels, rounded up to 40 px steps. */
  fun coverRequestPx(shownPx: Int): Int = ((shownPx.coerceAtLeast(1) + 39) / 40) * 40

  /** A text from the web side, or [fallback] (a resource) before the web side sent its texts. */
  fun orFallback(text: String, fallback: String): String = text.ifBlank { fallback }


  /**
   * Where a handed-over song goes on: the server only has the position the other device last
   * saved, the hub where it stopped (plus the time since, if it played). Only for the same song,
   * not for a fresh start; null keeps the server's position (as the app's `handleTakeover`).
   */
  fun handoverPosition(
    fresh: Boolean,
    hubTrackId: String?,
    hubSec: Double?,
    hubPlaying: Boolean,
    ageMs: Long,
    trackId: String?,
    duration: Double,
  ): Double? {
    if (fresh || hubTrackId == null || hubTrackId != trackId || hubSec == null || hubSec.isNaN() || duration <= 0) return null
    val sec = hubSec + if (hubPlaying) ageMs.coerceAtLeast(0) / 1000.0 else 0.0
    return sec.coerceIn(0.0, duration - 0.5)
  }

  enum class HubPoll { Done, NewCode, Wait }

  /** How long the "connected" page stays: long enough for a screen reader to read it out. */
  fun hubDoneMs(screenReader: Boolean): Long = if (screenReader) 5_000 else 1_200

  /**
   * One poll of the hub code page. A code past its time is replaced even without the hub's
   * answer: offline every poll only says "pending", and the page polled forever on a dead code.
   */
  fun hubPoll(status: String?, now: Long, expiresAt: Long): HubPoll = when {
    status == "approved" -> HubPoll.Done
    status == "expired" || status == "none" || now > expiresAt -> HubPoll.NewCode
    else -> HubPoll.Wait
  }

  enum class AgoUnit { JustNow, Minutes, Hours, Days }

  /** How long ago a sync was, in the unit the settings show it ([AgoUnit], and the count). */
  fun syncAgo(elapsedMs: Long): Pair<AgoUnit, Int> {
    val min = (elapsedMs.coerceAtLeast(0) / 60_000).toInt()
    return when {
      min < 1 -> AgoUnit.JustNow to 0
      min < 60 -> AgoUnit.Minutes to min
      min < 24 * 60 -> AgoUnit.Hours to min / 60
      else -> AgoUnit.Days to min / (24 * 60)
    }
  }

  enum class Session { ShowStation, ShowSong, Paused }

  /**
   * What the media session shows when the radio starts or stops: the station while it plays
   * (that keeps the service, the wake lock and the remote's buttons), else the queue's song
   * if that took over, else a pause.
   */
  fun session(radioOn: Boolean, queuePlaying: Boolean): Session = when {
    radioOn -> Session.ShowStation
    queuePlaying -> Session.ShowSong
    else -> Session.Paused
  }

  enum class Command { StopRadio, Queue, Ignore }

  /**
   * A button of the media session (Google Assistant) or a media key of the remote: radio has
   * only "stop". Play/Pause on the remote ("toggle") stops a station; it started the paused
   * queue before, and a station without a queue could not be paused at all.
   */
  fun command(name: String, radioOn: Boolean): Command = when {
    !radioOn -> Command.Queue
    name == "pause" || name == "stop" || name == "toggle" -> Command.StopRadio
    // Next or previous have no meaning for a station; play is what already happens.
    else -> Command.Ignore
  }

  /**
   * The width in dp of a box with text at the user's font size: [textPart] of [base] holds
   * text and grows with the font (up to double), the rest (icons, padding) stays.
   */
  fun textWidth(base: Float, textPart: Float, fontScale: Float): Float =
    base + textPart * (fontScale.coerceIn(1f, 2f) - 1f)

  /**
   * How many lines a note under a setting may take: two at the normal size, more as the user's
   * font grows, so the same text still fits instead of ending in an ellipsis.
   */
  fun noteLines(fontScale: Float): Int =
    kotlin.math.ceil(2f * fontScale.coerceIn(1f, 2f) - 0.01f).toInt()

  /**
   * The language tag TalkBack gets for the app's texts: the app's language as a BCP 47 tag
   * (`pt_BR` becomes `pt-BR`), or null while there is none, so the system voice stays.
   */
  fun speechLanguage(lang: String): String? {
    val tag = lang.trim().replace('_', '-')
    if (tag.isEmpty()) return null
    val locale = java.util.Locale.forLanguageTag(tag)
    return locale.toLanguageTag().takeIf { locale.language.isNotEmpty() }
  }

  /** A text field's label (its description or hint) is tagged with the app's language; other nodes carry it themselves. */
  fun fieldSpeechLanguage(editable: Boolean, lang: String): String? = if (editable) speechLanguage(lang) else null

  /**
   * How long a line that does not fit takes to glide to its end (and back): slow enough to read,
   * [dpPerSecond] at the screen's density, never under 3 s (30 dp/s is too fast to read).
   */
  fun glideMillis(overflowPx: Int, density: Float, dpPerSecond: Float = 12f): Int =
    maxOf(3000, (overflowPx / density / dpPerSecond * 1000f).toInt())

  /**
   * How strongly a gliding line fades at its left and right edge (0 = not, 1 = fully): only on a
   * side where text runs on out of sight, growing over the first [fadePx] so it never pops.
   */
  fun glideFades(shift: Float, overflowPx: Int, fadePx: Float): Pair<Float, Float> {
    if (overflowPx <= 0 || fadePx <= 0f) return 0f to 0f
    val left = if (shift < 0f) (-shift / fadePx).coerceAtMost(1f) else 0f // never -0f
    val right = ((overflowPx + shift) / fadePx).coerceIn(0f, 1f)
    return left to right
  }

  /** Where a text field sits on the screen, under the [key] its label is kept by. */
  data class FieldPlace(val key: Any, val left: Int, val top: Int, val right: Int, val bottom: Int)

  /** The field whose place holds the point (an editable node's centre), the smallest if nested. */
  fun fieldAt(places: Collection<FieldPlace>, x: Int, y: Int): Any? =
    places.filter { x >= it.left && x < it.right && y >= it.top && y < it.bottom }
      .minByOrNull { (it.right - it.left).toLong() * (it.bottom - it.top) }?.key

  /** Whether leaving the rail goes to the page's remembered card (5.4): only to the right. */
  fun railExitTarget(right: Boolean, remembered: String?): Boolean = right && remembered != null

  /**
   * The arrows that leave a form's text field with the keyboard closed: Up and Down, to the
   * field or button above or below. A one-line text field would keep them for its cursor, so
   * Down stayed in the field (measured on the projector); Left and Right still move the cursor.
   */
  fun formFieldMove(keyCode: Int): androidx.compose.ui.focus.FocusDirection? = when (keyCode) {
    android.view.KeyEvent.KEYCODE_DPAD_DOWN -> androidx.compose.ui.focus.FocusDirection.Down
    android.view.KeyEvent.KEYCODE_DPAD_UP -> androidx.compose.ui.focus.FocusDirection.Up
    else -> null
  }

  /**
   * How many songs the genre page's mix button promises: the mix takes up to [mixSize], and a
   * smaller genre gives all of its songs. A count the server does not give (0) leaves [mixSize].
   */
  fun genreMixSongs(songCount: Int, mixSize: Int = TV_GENRE_MIX_SIZE): Int =
    if (songCount in 1 until mixSize) songCount else mixSize

  /** The start page's album rows that come from the server. */
  enum class StartList { Recent, Newest, Random }

  /**
   * The rows the start page loads as it shows. The first time for a server and source: all of
   * them. On a return (from an album, the player or another page): Recently played and New
   * again, which change with listening and with a scan, not the random row, which would
   * reshuffle under the remote.
   */
  fun startListsToLoad(loadedFor: String?, loadKey: String): Set<StartList> =
    if (loadedFor != loadKey) StartList.entries.toSet() else setOf(StartList.Recent, StartList.Newest)

  /**
   * Down from a wide "Continue listening" card: the album below whose left edge is nearest the
   * card's left edge, both measured from the start of their rows. A card is more than twice as
   * wide as an album, and Compose's own search compares centres, so it took the album further
   * right. Null when the row below shows no album.
   */
  fun albumBelowCard(cardLeft: Int, albumLefts: List<Pair<String, Int>>): String? =
    albumLefts.minByOrNull { kotlin.math.abs(it.second - cardLeft) }?.first

  /** Where Right from the rail's player block goes once the block has no button further right. */
  enum class RailBlockRight { RememberedCard, ParkedControl, ViaEntry }

  /**
   * The page starts behind the open rail, at the closed rail's width. The rail entries reach
   * further left than that edge, so Compose finds the page to their right; the player block's
   * buttons sit right of it, so from there Compose finds nothing and the focus stays put. The
   * block sends the focus on itself: to the page's remembered card, else to the control the page
   * parked, else across from the first rail entry, as Right from an entry does.
   */
  fun railBlockRight(remembered: String?, parked: Boolean): RailBlockRight = when {
    remembered != null -> RailBlockRight.RememberedCard
    parked -> RailBlockRight.ParkedControl
    else -> RailBlockRight.ViaEntry
  }

  /**
   * Whether the focus resting on a rail entry opens its page: not the page
   * already open, and not Lucky Mix, which would start playing.
   */
  fun dwellOpens(entry: TvPage, page: TvPage): Boolean = entry != page && entry != TvPage.Lucky

  /**
   * Whether a move leaves the rail. Up past the Search tile and Down past the player block stay
   * in it (measured: Up at the top jumped to the genre page's mix button, OK started a
   * mix); only Right, or Left back from a page, goes across.
   */
  /**
   * The tiles under the logo, left to right. The closed rail shows only the first: Search, or
   * Settings while that page is open, so the rail always shows where one is.
   */
  fun railTiles(open: Boolean, page: TvPage): List<TvPage> =
    if (!open && page == TvPage.Settings) listOf(TvPage.Settings, TvPage.Search) else listOf(TvPage.Search, TvPage.Settings)

  fun railLetsGo(direction: androidx.compose.ui.focus.FocusDirection): Boolean =
    direction != androidx.compose.ui.focus.FocusDirection.Up && direction != androidx.compose.ui.focus.FocusDirection.Down

  /**
   * Leaving the settings' choice column (draft B): Left returns to the setting it belongs to;
   * Up, Down and Right stay in it (Up would land on another tab, Down and Right lead nowhere).
   * A focus moved by the app itself (back to the setting, into a page) goes through.
   */
  fun detailExit(direction: androidx.compose.ui.focus.FocusDirection): TvDetailExit = when (direction) {
    androidx.compose.ui.focus.FocusDirection.Left -> TvDetailExit.Back
    androidx.compose.ui.focus.FocusDirection.Up,
    androidx.compose.ui.focus.FocusDirection.Down,
    androidx.compose.ui.focus.FocusDirection.Right -> TvDetailExit.Stay
    else -> TvDetailExit.Let
  }

  /** The choice column before the focus is in it: shown, but quieter than the settings. */
  const val DETAIL_PREVIEW_ALPHA = 0.6f

  /** The frame on the setting whose choice the focus is in: there, but no second focus. */
  const val DETAIL_OWNER_FRAME_ALPHA = 0.5f

  /** A setting's value box: at most this wide (dp), of which the text part grows with the font. */
  const val SETTING_VALUE_MAX_DP = 170f
  const val SETTING_VALUE_TEXT_DP = 90f

  /**
   * Back on the page level: on a page first into the rail, from the rail to the start page.
   * The player opened from a page goes back there. Null: the start page with the rail open,
   * where the activity's own Back sends the app to the background.
   */
  fun backStep(page: TvPage, railOpen: Boolean, playerFrom: TvPage?): TvBack? = when {
    page == TvPage.NowPlaying && playerFrom != null && !railOpen -> TvBack.Page(playerFrom)
    !railOpen -> TvBack.Rail
    page != TvPage.Start -> TvBack.Page(TvPage.Start)
    else -> null
  }

  /** How long the hint "press Back again to quit" stays; a second Back in that time quits. */
  const val EXIT_HINT_MS = 2_000L

  /**
   * The outermost Back (start page, rail open). With music the question stays; without music
   * the first Back shows the hint and a second one while it shows quits ([doubleBack] on),
   * or one Back quits at once ([doubleBack] off). [hintSince]: when the hint was shown.
   */
  fun outermostBack(playing: Boolean, doubleBack: Boolean, hintSince: Long?, now: Long): TvExit = when {
    playing -> TvExit.Ask
    !doubleBack -> TvExit.Quit
    hintSince != null && now - hintSince <= EXIT_HINT_MS -> TvExit.Quit
    else -> TvExit.Hint
  }
}

/** What the outermost Back does: ask (music plays), show the hint, or quit. */
enum class TvExit { Ask, Hint, Quit }

/** What leaving the settings' choice column does: back to the setting, stay, or let it go. */
enum class TvDetailExit { Back, Stay, Let }

/**
 * When the TV reports its player to the hub link: a new song, play/pause, a jump in the song,
 * a changed queue, and every 5 s while it plays (the remotes' position).
 */
class TvHubReport {
  /** One report; [withQueue]: it carries the whole queue. */
  data class Report(val withQueue: Boolean, val seeked: Boolean, internal val queueIds: List<String>)

  private var lastKey = ""
  private var lastQueue: List<String>? = null
  private var lastPos = 0.0
  private var lastAt = 0L
  private var lastSent = 0L

  fun decide(songId: String?, playing: Boolean, index: Int, queueIds: List<String>, position: Double, now: Long): Report? {
    val key = "$songId|$playing|$index"
    val queueChanged = queueIds != lastQueue
    val expected = lastPos + if (playing && lastAt > 0) (now - lastAt) / 1000.0 else 0.0
    val seeked = key == lastKey && kotlin.math.abs(position - expected) > 3
    lastPos = position
    lastAt = now
    if (key == lastKey && !queueChanged && !seeked && !(playing && now - lastSent > 5000)) return null
    lastKey = key
    lastSent = now
    return Report(queueChanged, seeked, queueIds)
  }

  /**
   * The web side took [report]: only now does its queue count as known there. A report that
   * failed (no answer, a reloaded page) carries the queue again next time; before, the queue
   * counted as sent at once and the remotes kept the old one until it changed again.
   */
  fun delivered(report: Report) {
    if (report.withQueue) lastQueue = report.queueIds
  }

  /** A new web view (the activity was recreated): it knows nothing, the next report is whole. */
  fun reset() {
    lastKey = ""
    lastQueue = null
    lastPos = 0.0
    lastAt = 0L
    lastSent = 0L
  }
}

/**
 * Runs the hub's commands one after another, in the order they came. Each had its own
 * coroutine before: a "takeover" overtook the "yield" still saving the queue, and the TV took
 * back a queue it was handing away. A failing command does not stop the ones after it.
 */
class TvSerial(scope: kotlinx.coroutines.CoroutineScope, private val onError: (Throwable) -> Unit = {}) {
  private val queue = kotlinx.coroutines.channels.Channel<suspend () -> Unit>(kotlinx.coroutines.channels.Channel.UNLIMITED)
  private val worker = scope.launch {
    for (block in queue) {
      try {
        block()
      } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
      } catch (e: Throwable) {
        onError(e)
      }
    }
  }

  fun submit(block: suspend () -> Unit) {
    queue.trySend(block)
  }

  fun close() {
    queue.close()
    worker.cancel()
  }
}

/** One run at a time (main thread): a second press while the first still works is dropped. */
class TvOnce {
  private var busy = false

  /** Runs [block] unless a run is going on; false when it was dropped. */
  suspend fun run(block: suspend () -> Unit): Boolean {
    if (busy) return false
    busy = true
    try {
      block()
    } finally {
      busy = false
    }
    return true
  }
}

/**
 * Another device takes over: pause here, the queue and position to the server, answer the hub.
 * When the queue could not be saved, the other device cannot go on from it: the TV plays on
 * (it stayed paused before, and the music stopped everywhere).
 */
suspend fun tvYield(
  wasPlaying: Boolean,
  pause: () -> Unit,
  save: suspend () -> Boolean,
  resume: () -> Unit,
  answer: suspend (Boolean) -> Unit,
) {
  pause()
  val ok = save()
  if (!ok && wasPlaying) resume()
  answer(ok)
}

/**
 * The hub hands playback to this TV: load the queue the other device saved, then play. A
 * queue that did not load is reported to the hub; before, the TV played its own old queue
 * without a word, and the other device thought the handover had worked.
 */
suspend fun tvTakeover(
  fresh: Boolean,
  load: suspend () -> Boolean,
  hasSong: () -> Boolean,
  loadedIndex: () -> Int,
  startAt: (Int) -> Unit,
  play: () -> Unit,
  fail: suspend (String) -> Unit,
) {
  if (!load() || !hasSong()) {
    fail("queue_unavailable")
    return
  }
  // Fresh (a remote picked something to play here): the song the saved queue stands on, from
  // its start, as the phone does. Not the queue's first song: a click on the 5th song of an
  // album played the 1st.
  if (fresh) startAt(loadedIndex())
  play()
}

/**
 * [runCatching] for the screens' loads: a failure comes back as a [Result], but the
 * coroutine's own cancellation (the page was left while it loaded) is passed on. Caught, it
 * looked like an empty answer, and the page kept "nothing yet" until the app restarted.
 * [retries]: further tries after a failure, [retryDelayMs] apart (one network hiccup no
 * longer ends a list).
 *
 * A call that gave up waiting (`withTimeout` inside [block], as in `TvWeb.call`) is a failure
 * like any other: it is a CancellationException too, but the caller still runs. Passed on, it
 * ended the caller; the hub reports stopped for good after the first one at start-up.
 */
suspend inline fun <T> tvAttempt(retries: Int = 0, retryDelayMs: Long = 1000, block: () -> T): Result<T> {
  var left = retries
  while (true) {
    try {
      return Result.success(block())
    } catch (e: kotlinx.coroutines.CancellationException) {
      if (e !is kotlinx.coroutines.TimeoutCancellationException || kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]?.isActive == false) throw e
      if (left-- <= 0) return Result.failure(e)
      kotlinx.coroutines.delay(retryDelayMs)
    } catch (e: Throwable) {
      if (left-- <= 0) return Result.failure(e)
      kotlinx.coroutines.delay(retryDelayMs)
    }
  }
}

/**
 * What a log line may say about a failure: its kind, never its text. Exception messages and
 * the web side's errors carry request URLs, and those hold the server address and sign-in.
 */
fun tvLogReason(error: Throwable?): String = when (error) {
  null -> "no answer"
  is kotlinx.coroutines.TimeoutCancellationException -> "no answer"
  else -> error.javaClass.simpleName.ifEmpty { "error" }
}

/**
 * A message from the web side through the message listener (`tvNativeHost.ts`): the call's
 * name and its arguments, joined by [SEP]. Only the bridge's own calls with their argument
 * count pass; anything else is dropped.
 */
object TvBridge {
  const val SEP = '\u001f'
  private val ARITY = mapOf("reply" to 2, "changed" to 1, "hub" to 1, "log" to 1, "radioGone" to 0)

  data class Call(val name: String, val args: List<String>)

  fun parse(message: String?): Call? {
    if (message.isNullOrEmpty()) return null
    val parts = message.split(SEP)
    val name = parts.first()
    val args = parts.drop(1)
    return if (ARITY[name] == args.size) Call(name, args) else null
  }
}

/**
 * Where a seek step lands. The engine reports the new position only after a moment, so a step
 * pressed before that counts from the last step's target, not from the stale position.
 */
class TvSeekAim(private val holdMs: Long = 1_500) {
  private var target: Double? = null
  private var at = 0L

  fun next(position: Double, step: Double, duration: Double, now: Long): Double {
    val base = target?.takeIf { now - at < holdMs } ?: position
    val t = (base + step).coerceIn(0.0, if (duration > 0) duration else Double.MAX_VALUE)
    target = t
    at = now
    return t
  }
}

/**
 * The seek bar's state for a screen reader. TalkBack announces a focused node again whenever
 * its state changes; the time moving on by itself must not count as a change.
 */
class TvSpokenClock {
  private var fixed: String? = null

  /** The bar gained focus or the user moved it: speak [text] from now on. */
  fun renew(text: String) {
    fixed = text
  }

  fun spoken(current: String): String = fixed ?: current
}

/** What Back does on the page level, with no album or artist open. */
sealed interface TvBack {
  /** The focus goes into the rail. */
  data object Rail : TvBack
  data class Page(val page: TvPage) : TvBack
}

/** The card that last had the focus on a page, by key (5.4): the rail returns there. */
class TvFocusMemory {
  // State, so the card that takes the focus composes again and carries the requester.
  private val current = androidx.compose.runtime.mutableStateOf<String?>(null)
  val key: String? get() = current.value

  fun focused(key: String) {
    current.value = key
  }

  fun holds(key: String): Boolean = current.value == key
}
