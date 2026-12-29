package dev.psysonic.player

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The hot cache's downloads leave the line to the song that plays. */
class TvSideLoadTest {
  private var clock = 0L
  private val begun = mutableListOf<Long>()
  private val finished = mutableListOf<Long>()

  /** A download of [ms] that looks every 100 ms whether it has to end. */
  private fun load(ms: Long): (() -> Boolean) -> Unit = { stop ->
    val start = clock
    begun += start
    var ended = false
    while (!ended && clock < start + ms) {
      clock += 100
      ended = stop()
    }
    if (!ended) finished += clock
  }

  private fun run(wanted: (Long) -> Boolean, needed: (Long) -> Boolean = { true }, ms: Long = 20_000) =
    runBlocking {
      TvSideLoad({ wanted(clock) }, { clock }, { clock += it }).run({ needed(clock) }, load(ms))
    }

  @Test
  fun waitsUntilThePlayingSongIsLoaded() {
    run(wanted = { it < 60_000 })
    assertEquals(1, begun.size)
    assertTrue("began at ${begun[0]}", begun[0] in 60_000L..65_000L)
    assertEquals(1, finished.size)
  }

  @Test
  fun givesTheLineToASongThatBeginsToLoadAndBeginsAgain() {
    run(wanted = { it in 10_000L..40_000L })
    assertEquals(2, begun.size)
    assertTrue("began again at ${begun[1]}", begun[1] > 40_000)
    assertEquals(listOf(begun[1] + 20_000), finished)
  }

  @Test
  fun aShortBreakBetweenTwoSongsIsNoFreeLine() {
    run(wanted = { it < 10_000 || it in 11_000L..30_000L })
    assertEquals(1, begun.size)
    assertTrue(begun[0] > 30_000)
  }

  @Test
  fun aSongNobodyNeedsAnymoreIsLeft() {
    run(wanted = { true }, needed = { it < 5_000 })
    assertEquals(emptyList<Long>(), begun)
    clock = 0
    run(wanted = { false }, needed = { it < 10_000 })
    assertEquals(1, begun.size)
    assertEquals(emptyList<Long>(), finished)
  }

  @Test
  fun aStoppedCopySaysSo() {
    val bytes = ByteArray(200_000) { it.toByte() }
    val whole = ByteArrayOutputStream()
    assertEquals(200_000L, TvSideLoad.copy(ByteArrayInputStream(bytes), whole) { false })
    assertTrue(bytes.contentEquals(whole.toByteArray()))
    var looks = 0
    val part = ByteArrayOutputStream()
    assertEquals(-1L, TvSideLoad.copy(ByteArrayInputStream(bytes), part) { ++looks > 1 })
    assertTrue(part.size() < bytes.size)
  }

  @Test
  fun onlyTheSongsAfterThePlayingOneAreAhead() {
    val queue = (1..6).map { TvSong("s$it", "Song", "Band", "Album", "a1", null, 240.0, "flac") }
    assertFalse(TvSideLoad.isAhead(queue, 1, "s2", 3))
    assertTrue(TvSideLoad.isAhead(queue, 1, "s3", 3))
    assertTrue(TvSideLoad.isAhead(queue, 1, "s5", 3))
    assertFalse(TvSideLoad.isAhead(queue, 1, "s6", 3))
  }
}
