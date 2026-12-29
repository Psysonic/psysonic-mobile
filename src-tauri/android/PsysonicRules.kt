package dev.psysonic.player

/**
 * The decisions behind playback, focus and access, free of Android objects so the unit tests
 * (`src-tauri/android/test`) can run them on the JVM. The callers pass Android's values in.
 */
object PsysonicRules {

  enum class IdleRelease { Skip, Postpone, Release }

  /**
   * A pause long past releases the media service. Not while music plays, and not while a call
   * holds the pause: released then, the service could not start again from the background
   * when the call ended, and the music played on without its notification.
   */
  fun idleRelease(playing: Boolean, resumeOnFocusGain: Boolean): IdleRelease = when {
    playing -> IdleRelease.Skip
    resumeOnFocusGain -> IdleRelease.Postpone
    else -> IdleRelease.Release
  }

  enum class FocusAnswer { Play, WaitForCall, Pause }

  /**
   * What the answer to a focus request means for playback. `delayed` comes during a call:
   * focus follows when the call ends, until then the music waits. Anything else refused it.
   */
  fun focusAnswer(result: Int, granted: Int, delayed: Int): FocusAnswer = when (result) {
    granted -> FocusAnswer.Play
    delayed -> FocusAnswer.WaitForCall
    else -> FocusAnswer.Pause
  }

  /** A lost focus resumes on its return only if it was a short loss (a call) during playback. */
  fun resumeAfterLoss(transient: Boolean, playing: Boolean): Boolean = transient && playing

  /**
   * Who may browse the car service's lists: the car, the app itself and system apps (the
   * system's media resumption). Any other app gets an empty root and can only control.
   */
  fun trustedBrowser(
    client: String,
    clientUid: Int,
    ownPackage: String,
    ownUid: Int,
    systemUid: Int,
    carClients: Set<String>,
    isSystemApp: () -> Boolean,
  ): Boolean = when {
    client == ownPackage || client in carClients -> true
    clientUid == systemUid || clientUid == ownUid -> true
    else -> isSystemApp()
  }

  /** A widget or tile action runs only with the installation's own token. */
  fun actionAllowed(given: String?, expected: String): Boolean =
    given != null && expected.isNotEmpty() && given == expected

  /** Android's line between a phone and a large screen (tablet, unfolded foldable). */
  const val LARGE_SCREEN_DP = 600

  /**
   * The orientation the activity asks for. A large screen turns freely, as the iPad does
   * (Android 16 ignores a lock there anyway). A phone stays upright unless the web layer
   * allows landscape (the full-screen player). Checked again on every screen change, so a
   * foldable gets the right one folded and unfolded.
   */
  fun screenOrientation(smallestWidthDp: Int, landscapeAllowed: Boolean, free: Int, user: Int, portrait: Int): Int =
    when {
      smallestWidthDp >= LARGE_SCREEN_DP -> free
      landscapeAllowed -> user
      else -> portrait
    }

  /**
   * Whether the car counts as connected: it reads the lists (`browsing`) and Android does not
   * say it is gone. The service that serves the lists can outlive the drive (other clients keep
   * it), and then the phone kept the car's settings. Without a word from Android so far (an
   * Android Auto too old to tell), browsing alone decides.
   */
  class CarPresence {
    var browsing = false
    private var type = CAR_NOT_CONNECTED
    private var told = false

    /** `CarConnection.CONNECTION_TYPE_*`. */
    fun onType(next: Int) {
      type = next
      if (next != CAR_NOT_CONNECTED) told = true
    }

    val connected: Boolean get() = browsing && (type != CAR_NOT_CONNECTED || !told)
  }

  /** `CarConnection.CONNECTION_TYPE_NOT_CONNECTED`. */
  private const val CAR_NOT_CONNECTED = 0

  // ── The car's own player (PsysonicCarPlayer).

  sealed interface CarErrorStep {
    /** The same song again after `waitMs`. */
    data class Retry(val waitMs: Long) : CarErrorStep
    data object Skip : CarErrorStep
    data object Stop : CarErrorStep
  }

  /** Waits before the same song is tried again: about 30 s in all, enough for a tunnel or a change of network. */
  val CAR_RETRY_WAITS_MS = listOf(500L, 1_000L, 2_000L, 4_000L, 8_000L, 15_000L)

  /** Songs skipped in a row before the player gives up: without a network it raced through the whole queue. */
  private const val CAR_MAX_SKIPS = 3

  /**
   * What follows a failed song; `retries` and `skips` count since music was last heard.
   * `noAnswer`: nothing answered at all, a dead spot. The song then keeps its place for as long
   * as that lasts; a server that answers with an error gets the waits above and no more.
   */
  fun carErrorStep(passing: Boolean, retries: Int, skips: Int, hasNext: Boolean, noAnswer: Boolean): CarErrorStep {
    val wait = when {
      !passing -> null
      noAnswer -> CAR_RETRY_WAITS_MS.getOrElse(retries) { CAR_RETRY_WAITS_MS.last() }
      else -> CAR_RETRY_WAITS_MS.getOrNull(retries)
    }
    return when {
      wait != null -> CarErrorStep.Retry(wait)
      hasNext && skips < CAR_MAX_SKIPS -> CarErrorStep.Skip
      else -> CarErrorStep.Stop
    }
  }

  /**
   * Whether an error may pass by itself (network, busy server) rather than sit in the song.
   * The codes are Media3's `PlaybackException.ERROR_CODE_IO_*`.
   */
  fun passingFailure(errorCode: Int, httpStatus: Int?): Boolean = when (errorCode) {
    2000, 2001, 2002 -> true
    2004 -> httpStatus == null || httpStatus >= 500 || httpStatus == 408 || httpStatus == 429
    else -> false
  }

  /**
   * Whether to load from the servers' other addresses (`others`: stream to its other address)
   * after `failed` did not load. The address that failed decides: with two songs loading at
   * once, the second failure would otherwise turn back to the first address.
   */
  fun otherAddressAfter(failed: String, others: Map<String, String>, onOther: Boolean): Boolean {
    val server = failed.substringBefore("/rest/")
    return when {
      others.keys.any { it.substringBefore("/rest/") == server } -> true
      others.values.any { it.substringBefore("/rest/") == server } -> false
      else -> onOther
    }
  }

  /**
   * Whether the phone lacks the format (Media3's `ERROR_CODE_PARSING_CONTAINER_*` and
   * `ERROR_CODE_DECOD*`): the app's own engine plays more than Android does.
   */
  fun unplayableFormat(errorCode: Int): Boolean = errorCode in setOf(3001, 3003, 4001, 4003, 4004, 4005)

  /** A server without the song answers with a message: that is no format to convert. */
  fun mayBeMusic(contentType: String): Boolean {
    val type = contentType.substringBefore(';').trim().lowercase()
    return !type.startsWith("text/") && type != "application/json" && type != "application/xml"
  }

  private fun withoutQuality(streamUrl: String): String = streamUrl.replace(Regex("&(maxBitRate|format)=[^&]*"), "")

  /** The same song from the server as MP3, at most at `cap` where there is one (0: none). */
  fun asMp3(streamUrl: String, cap: Int = 0): String =
    withoutQuality(streamUrl) + "&format=mp3&maxBitRate=${if (cap > 0) cap else 320}"

  /** The stream in this quality instead of the one its address was built with. */
  fun inQuality(streamUrl: String, maxBitRate: Int, format: String): String =
    withoutQuality(streamUrl) +
      (if (maxBitRate > 0) "&maxBitRate=$maxBitRate" else "") +
      (if (format.isNotEmpty() && format != "auto") "&format=$format" else "")

  enum class Sound { Playing, Buffering, Paused }

  /** What the session shows: `wanted` is the listener's wish, `heard` whether sound comes out. */
  fun sound(wanted: Boolean, heard: Boolean): Sound = when {
    !wanted -> Sound.Paused
    heard -> Sound.Playing
    else -> Sound.Buffering
  }

  enum class WebReport { Accept, Ignore, StopCarPlayer }

  /**
   * The web view reports its restored, paused queue as it starts, while the car player still
   * plays: the session stays the car player's. Once the web view plays, the car player stops.
   */
  fun webReport(carPlayerActive: Boolean, webPlays: Boolean): WebReport = when {
    !carPlayerActive -> WebReport.Accept
    webPlays -> WebReport.StopCarPlayer
    else -> WebReport.Ignore
  }

  /** A song reported without a cover keeps the one shown when it is from the same album. */
  fun keepCover(path: String, album: String?, shownAlbum: String?): Boolean =
    path.isEmpty() && album != null && album == shownAlbum

  // ── Android Auto's nodes (`kind|part|part`, `mobileShell/car/carplayContent.ts`).

  private val LIBRARY_LISTS = setOf(
    "tabs", "home", "library", "mix", "feed", "artists", "artist", "albums", "album", "genres", "genre", "favorites",
  )

  /** Lists the library index has: always read from it, so they are the same with the app closed. */
  fun carLibraryNode(node: String): Boolean = node.substringBefore('|') in LIBRARY_LISTS

  /** "Continue listening". */
  fun carResumeNode(node: String): Boolean = node == "resume"
}

/**
 * Which songs of the queue load over a metered connection. That is settled as a song first
 * loads and stays until it is over: after a seek or a break the server is asked for the rest of
 * the same bytes, and in another quality they would not fit.
 *
 * `metered` is null without a network. Asked on the player's loading threads.
 */
class PsysonicMeteredSongs(private val metered: () -> Boolean?) {
  private val chosen = HashMap<String, Boolean>()

  @Synchronized
  fun meteredFor(song: String): Boolean =
    chosen[song] ?: metered()?.also { chosen[song] = it } ?: false

  /** The song is over: the next time, it is settled anew. */
  @Synchronized
  fun left(song: String) {
    chosen.remove(song)
  }

  @Synchronized
  fun clear() = chosen.clear()
}
