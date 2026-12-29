package dev.psysonic.player

/**
 * Starts a song in the middle. A plain start only tries for the position and plays from the
 * beginning when the stream is not that far yet. So the song is loaded there paused ([load])
 * and heard ([resume]) once it stands at its place, as on the phone.
 *
 * A seek that failed gets one fresh load, then the [plain] start, so a song that cannot seek
 * still plays. Any other failure is the song's own and goes to the caller. [isCurrent] turns
 * false when the listener paused or moved on meanwhile: then nothing more happens.
 */
suspend fun tvResumeAt(
  isCurrent: () -> Boolean,
  load: suspend () -> Unit,
  resume: suspend () -> Unit,
  plain: suspend () -> Unit,
) {
  repeat(2) {
    try {
      load()
      if (isCurrent()) resume()
      return
    } catch (e: IllegalStateException) {
      if (!isCurrent()) return
      if (SEEK_FAILURES.none { it in e.message.orEmpty() }) throw e
    }
  }
  plain()
}

/** How the engine words a start position it could not reach. */
private val SEEK_FAILURES = listOf("cold resume", "audio seek", "audio sink not ready")
