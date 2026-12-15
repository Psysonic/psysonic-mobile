package dev.psysonic.player

/**
 * Android TV build only: decides when the playing song counts as heard, once per play, by the
 * rule of the web player (`audioEventHandlers`): at the set share of the song, or at its end.
 */
class TvPlayCount {
  private var key: String? = null
  private var startedAtMs = 0L
  private var counted = true
  /** A position before the threshold was seen: the engine reports this song, not the one before. */
  private var armed = false

  /**
   * The song at [key] (its place in the queue) starts at [startSecs]. Going on with the same
   * play stays that play. A start past the threshold was heard elsewhere (another device handed
   * the song over), and counted there.
   */
  @Synchronized
  fun begin(key: String, startSecs: Double, duration: Double, threshold: Double, nowMs: Long) {
    if (key == this.key && startSecs > 0) return
    this.key = key
    startedAtMs = nowMs
    armed = false
    counted = duration > 0 && startSecs / duration >= threshold
  }

  /** The start time of the play when this position makes it count, else null. */
  @Synchronized
  fun progress(position: Double, duration: Double, threshold: Double): Long? {
    if (counted || duration <= 0) return null
    if (position / duration < threshold) {
      armed = true
      return null
    }
    return if (armed) count() else null
  }

  /** The song ran to its end, also when its progress stopped early. */
  @Synchronized
  fun ended(): Long? = if (counted) null else count()

  /** Nothing plays any more, or another queue begins. */
  @Synchronized
  fun clear() {
    key = null
    counted = true
    armed = false
  }

  private fun count(): Long {
    counted = true
    return startedAtMs
  }
}
