package dev.psysonic.player

import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.delay

/**
 * Downloads beside the music. On a line about as fast as the song, a second download took part
 * of it and the music ran dry, so these load only while no song needs the line ([wanted], asked
 * of the audio core), as `song_line::beside_songs` does for the core's own.
 */
class TvSideLoad(
  private val wanted: () -> Boolean,
  private val now: () -> Long = { System.nanoTime() / 1_000_000 },
  private val pause: suspend (Long) -> Unit = { delay(it) },
) {
  /** Runs [download], which ends early once the function it is given says so. */
  suspend fun run(needed: () -> Boolean, download: (stop: () -> Boolean) -> Unit) {
    while (untilFree(needed)) {
      var taken = false
      var looked = now()
      download {
        if (!taken && now() - looked >= LOOK_EVERY_MS) {
          looked = now()
          taken = wanted()
        }
        taken || !needed()
      }
      if (!taken) return
    }
  }

  /** Waits for a free line; false once nobody needs the download anymore. */
  private suspend fun untilFree(needed: () -> Boolean): Boolean {
    var quiet = 0
    while (needed()) {
      quiet = if (wanted()) 0 else quiet + 1
      if (quiet > FREE_LOOKS) return true
      pause(LOOK_EVERY_MS)
    }
    return false
  }

  companion object {
    private const val LOOK_EVERY_MS = 500L
    /** The line has to stay free this many looks: between two songs nobody asks for it for a moment. */
    private const val FREE_LOOKS = 4

    /** Copies all of [from]; -1 when [stop] ended it. */
    fun copy(from: InputStream, to: OutputStream, stop: () -> Boolean): Long {
      val buffer = ByteArray(64 * 1024)
      var written = 0L
      while (true) {
        if (stop()) return -1
        val n = from.read(buffer)
        if (n < 0) return written
        to.write(buffer, 0, n)
        written += n
      }
    }

    /** Whether the song [id] is one of the [ahead] songs after the one that plays at [index]. */
    fun isAhead(queue: List<TvSong>, index: Int, id: String, ahead: Int): Boolean =
      queue.drop(index + 1).take(ahead).any { it.id == id }
  }
}
