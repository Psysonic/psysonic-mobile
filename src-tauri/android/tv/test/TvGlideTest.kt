package dev.psysonic.player

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

class TvGlideTest {

  @Test
  fun aLongLineGlidesSlowly() {
    // 240 px on a 2x screen = 120 dp at 12 dp/s = 10 s; a short overflow still takes 3 s.
    assertEquals(10000, TvRules.glideMillis(240, 2f))
    assertEquals(3000, TvRules.glideMillis(10, 2f))
  }

  @Test
  fun theEdgeFadesOnlyWhereTextRunsOn() {
    // At the start only the right side hides text; at the end only the left; in between both.
    assertEquals(0f to 1f, TvRules.glideFades(0f, 300, 60f))
    assertEquals(1f to 0f, TvRules.glideFades(-300f, 300, 60f))
    assertEquals(1f to 1f, TvRules.glideFades(-150f, 300, 60f))
    // Half a fade width in: half strength, no popping.
    assertEquals(0.5f to 1f, TvRules.glideFades(-30f, 300, 60f))
    // A line that fits does not fade.
    assertEquals(0f to 0f, TvRules.glideFades(0f, 0, 60f))
  }

  @Test
  fun thePlayersLinesGlide() {
    val player = File("src/main/java/dev/psysonic/player/TvNowPlaying.kt").readText()
    val title = player.substringAfter("private fun TvSongTitle(").substringBefore("\n}\n")
    assertEquals(2, Regex("""TvGlidingLabel\(""").findAll(title).count())
  }

  @Test
  fun listsStayStill() {
    // Only the full-screen player glides (its title and the band and album under it, in
    // TvSongLinks.kt); in lists it would be too restless.
    val users = File("src/main/java/dev/psysonic/player").listFiles { f -> f.name.endsWith(".kt") }!!
      .filter { it.readText().contains("TvGlidingLabel(") }.map { it.name }.sorted()
    assertEquals(listOf("TvGlide.kt", "TvNowPlaying.kt", "TvSongLinks.kt"), users)
  }
}
