package dev.psysonic.player

/**
 * Android TV build only: measures how long the playing song is really heard, by the rules of
 * the web player (`playListenSession`). One listen lasts from the first sound of a song until
 * something else follows; pauses and waiting for data do not count.
 */
class TvListen(private val wallMs: () -> Long, private val uptimeMs: () -> Long) {
  data class Heard(
    val serverId: String,
    val trackId: String,
    val startedAtMs: Long,
    val listenedSec: Double,
    val positionMaxSec: Double,
    /** The longest length anyone named, for a song the library knows none of. */
    val durationSec: Double,
    /** ended, skip, stop, switch or close, as the web player names them. */
    val reason: String,
  )

  private class Open(val key: String, val trackId: String, val serverId: String, val startedAtMs: Long, var durationSec: Double, var lastMs: Long) {
    var listenedMs = 0L
    var positionMaxSec = 0.0
    var paused = false
  }

  private var open: Open? = null

  /** The song at [key] (its place in the queue) sounds. One that is open already goes on. */
  @Synchronized
  fun begin(key: String, trackId: String, serverId: String, durationSec: Double) {
    if (open?.key == key) return
    open = Open(key, trackId, serverId, wallMs(), durationSec, uptimeMs())
  }

  @Synchronized
  fun isOpen(key: String): Boolean = open?.key == key

  /** The engine reports [positionSec]; [sounding] is false while paused or waiting for data. */
  @Synchronized
  fun progress(positionSec: Double, durationSec: Double, sounding: Boolean) {
    val o = open ?: return
    val now = uptimeMs()
    if (durationSec > o.durationSec) o.durationSec = durationSec
    if (sounding) {
      // The first report after a pause only sets the clock again.
      if (!o.paused) o.listenedMs += now - o.lastMs
      o.paused = false
      if (positionSec > o.positionMaxSec) o.positionMaxSec = positionSec
    }
    o.lastMs = now
  }

  /** Counts up to now, then stands still until the next report of a sounding song. */
  @Synchronized
  fun pause() {
    val o = open ?: return
    if (o.paused) return
    o.listenedMs += uptimeMs() - o.lastMs
    o.paused = true
  }

  /** Ends the listen. Null when there was none, or one too short to be kept. */
  @Synchronized
  fun finish(reason: String): Heard? {
    val o = open ?: return null
    open = null
    if (o.listenedMs <= MIN_LISTENED_MS) return null
    return Heard(o.serverId, o.trackId, o.startedAtMs, o.listenedMs / 1000.0, o.positionMaxSec, o.durationSec, reason)
  }

  companion object {
    /** The library keeps no listen of ten seconds or less. */
    private const val MIN_LISTENED_MS = 10_000L
  }
}
