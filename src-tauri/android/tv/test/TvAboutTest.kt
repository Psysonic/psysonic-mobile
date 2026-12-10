package dev.psysonic.player

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Settings › Info: the facts on the page itself, no sheet. The
 * layout needs a running UI, which these JVM tests do not have; where it matters the source is
 * checked.
 */
class TvAboutTest {
  private fun source(name: String) = File("src/main/java/dev/psysonic/player/$name").readText()

  @Test fun theDevelopersAreTheMaintainersInTheirOrder() {
    val credits = TvAbout.credits(listOf("maintainer-a", " maintainer-b "), 37)!!
    assertEquals("maintainer-a · maintainer-b", TvAbout.developers(credits))
    assertEquals(37, credits.contributors)
  }

  @Test fun noMaintainerMeansNoLineAndNoNegativeCount() {
    assertNull(TvAbout.credits(listOf("", " "), 5))
    assertEquals(0, TvAbout.credits(listOf("maintainer-a"), -3)!!.contributors)
  }

  @Test fun thePlatformsAreOneLineEachEndingWithTheTv() {
    val list = TvAbout.platforms("Android with Android Auto", "iPhone and iPad with CarPlay")
    assertEquals(listOf("Windows · macOS · Linux", "Android with Android Auto", "iPhone and iPad with CarPlay", "Android TV"), list)
  }

  @Test fun theQrCodeLeadsToTheMainRepository() {
    assertEquals("https://github.com/Psysonic/psysonic", TvAbout.REPO_URL)
    assertTrue(TvAbout.REPO_URL.endsWith(TvAbout.REPO_SHOWN))
    assertTrue(source("TvAbout.kt").contains("TvQrCode(TvAbout.REPO_URL"))
  }

  @Test fun theFactsStandOnThePageWithoutASheet() {
    val settings = source("TvSettings.kt")
    assertTrue(settings.contains("TvAboutGroup(version, credits, rowsFocus)"))
    assertTrue(settings.contains("tvCreditsOf(answer)?.let { credits = it }"))
    assertFalse(settings.contains("TvSheet.About"))
    assertFalse(source("TvAbout.kt").contains("fun TvAboutInfo("))
  }

  @Test fun theFactsAreReadWholeAndNothingIsCutShort() {
    val about = source("TvAbout.kt")
    val group = about.substring(about.indexOf("fun TvAboutGroup("), about.indexOf("private fun TvFact("))
    // One focusable block, read whole, where Down from the tabs lands.
    assertTrue(group.contains(".focusRequester(entry)"))
    assertTrue(group.contains(".semantics(mergeDescendants = true) {}"))
    val fact = about.substring(about.indexOf("private fun TvFact("))
    assertFalse(fact.contains("maxLines"))
    assertFalse(fact.contains("Ellipsis"))
  }

  @Test fun theWelcomeSheetOpensFromInfo() {
    val about = source("TvAbout.kt")
    assertTrue(about.contains("TvText.introRow, TvText.introRowNote, arrow = true"))
    assertTrue(about.contains("TvIntro.show(introFocus)"))
  }
}
