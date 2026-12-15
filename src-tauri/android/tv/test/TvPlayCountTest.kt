package dev.psysonic.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TvPlayCountTest {
  private val half = 0.5
  private fun playing(startSecs: Double = 0.0) =
    TvPlayCount().apply { begin("0:a", startSecs, 200.0, half, 1_000) }

  @Test fun countsOnceAtTheThresholdWithTheStartTime() {
    val count = playing()
    assertNull(count.progress(1.0, 200.0, half))
    assertNull(count.progress(99.0, 200.0, half))
    assertEquals(1_000L, count.progress(100.0, 200.0, half))
    assertNull(count.progress(150.0, 200.0, half))
    assertNull(count.ended())
  }

  @Test fun aLatePositionOfTheSongBeforeDoesNotCount() {
    val count = playing()
    assertNull(count.progress(195.0, 200.0, half))
    assertNull(count.progress(0.2, 200.0, half))
    assertEquals(1_000L, count.progress(100.0, 200.0, half))
  }

  @Test fun theEndCountsWhenProgressStoppedEarly() {
    assertEquals(1_000L, playing().ended())
  }

  @Test fun aSkippedSongDoesNotCount() {
    val count = playing()
    count.progress(20.0, 200.0, half)
    count.begin("1:b", 0.0, 200.0, half, 5_000)
    count.progress(1.0, 200.0, half)
    assertEquals(5_000L, count.progress(120.0, 200.0, half))
  }

  @Test fun goingOnWithTheSamePlayDoesNotCountAgain() {
    val count = playing()
    count.progress(1.0, 200.0, half)
    count.progress(100.0, 200.0, half)
    count.begin("0:a", 40.0, 200.0, half, 9_000)
    count.progress(41.0, 200.0, half)
    assertNull(count.progress(110.0, 200.0, half))
  }

  @Test fun goingOnKeepsTheStartTime() {
    val count = playing()
    count.progress(1.0, 200.0, half)
    count.begin("0:a", 40.0, 200.0, half, 9_000)
    count.progress(41.0, 200.0, half)
    assertEquals(1_000L, count.progress(110.0, 200.0, half))
  }

  @Test fun playingTheSongAgainFromTheStartCountsAgain() {
    val count = playing()
    count.ended()
    count.begin("0:a", 0.0, 200.0, half, 9_000)
    assertEquals(9_000L, count.ended())
  }

  @Test fun aSongTakenOverPastTheThresholdWasCountedElsewhere() {
    val count = playing(startSecs = 150.0)
    assertNull(count.progress(151.0, 200.0, half))
    assertNull(count.ended())
  }

  @Test fun nothingCountsAfterClear() {
    val count = playing()
    count.clear()
    assertNull(count.ended())
  }

  @Test fun withoutALengthOnlyTheEndCounts() {
    val count = TvPlayCount().apply { begin("0:a", 0.0, 0.0, half, 1_000) }
    assertNull(count.progress(100.0, 0.0, half))
    assertEquals(1_000L, count.ended())
  }
}
