package dev.psysonic.player

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A "continue listening" card plays its list and opens the full-screen player once the list
 * plays (not before, or the player would show the song played before for a moment). Compose
 * needs a running UI, which these JVM tests do not have, so this checks the wiring in the
 * source; the behaviour itself is checked on the projector.
 */
class TvContinueOpensPlayerTest {
  private val home = File("src/main/java/dev/psysonic/player/TvHome.kt").readText()

  /** The text from `fun name(` to the next top-level or local declaration. */
  private fun body(function: String): String {
    val start = home.indexOf("fun $function(")
    assertTrue("$function not found", start >= 0)
    val next = Regex("\n\\s*(@Composable|fun |private fun |object |class )").find(home, start + 1)
    return home.substring(start, next?.range?.first ?: home.length)
  }

  @Test fun resumingOpensThePlayerAfterTheQueueStarts() {
    val resume = body("resume")
    val play = resume.indexOf("TvPlayer.playQueue(")
    val then = resume.indexOf("then()")
    assertTrue("the player opens only after the list plays", play >= 0 && then > play)
  }

  @Test fun theStartPageOpensThePlayerFromAContinueCard() {
    assertTrue(Regex("""onResume = \{ point -> resume\(point\) \{ page = TvPage\.NowPlaying \} \}""").containsMatchIn(home))
  }
}
