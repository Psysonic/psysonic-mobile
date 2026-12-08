package dev.psysonic.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The outermost Back (start page, rail open). With music the question stays; without music a
 * first Back shows a hint at the bottom and a second one within the hint's time quits. The
 * setting turns the hint off: then one Back quits.
 */
class TvExitBackTest {
  @Test fun musicPlayingAsksAsBefore() {
    assertEquals(TvExit.Ask, TvRules.outermostBack(playing = true, doubleBack = true, hintSince = null, now = 0))
    assertEquals(TvExit.Ask, TvRules.outermostBack(playing = true, doubleBack = false, hintSince = 1_000, now = 1_500))
  }

  @Test fun firstBackShowsTheHint() {
    assertEquals(TvExit.Hint, TvRules.outermostBack(playing = false, doubleBack = true, hintSince = null, now = 10_000))
  }

  @Test fun secondBackWhileTheHintShowsQuits() {
    assertEquals(TvExit.Quit, TvRules.outermostBack(playing = false, doubleBack = true, hintSince = 10_000, now = 11_900))
  }

  @Test fun aBackAfterTheHintWentShowsItAgain() {
    val late = 10_000 + TvRules.EXIT_HINT_MS + 1
    assertEquals(TvExit.Hint, TvRules.outermostBack(playing = false, doubleBack = true, hintSince = 10_000, now = late))
  }

  @Test fun settingOffQuitsAtOnce() {
    assertEquals(TvExit.Quit, TvRules.outermostBack(playing = false, doubleBack = false, hintSince = null, now = 0))
  }

  @Test fun theHintStaysLongEnoughToRead() {
    assertTrue(TvRules.EXIT_HINT_MS in 1_500L..3_000L)
  }

  @Test fun theOutermostBackGoesThroughTheRule() {
    val text = java.io.File("src/main/java/dev/psysonic/player/TvNative.kt").readText()
    assertTrue(Regex("""TvRules\.outermostBack\(""").containsMatchIn(text))
    assertTrue(Regex("""TvLook\.doubleBackExit""").containsMatchIn(text))
  }
}
