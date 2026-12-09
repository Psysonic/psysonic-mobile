package dev.psysonic.player

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The suite's motto stands under the wordmark on the sign-in screen and above the version in
 * Settings › About, from the one untranslated resource, read out in English. Compose layout
 * needs a running UI, which these JVM tests do not have, so this checks the source.
 */
class TvMottoTest {
  private fun source(name: String) = File("src/main/java/dev/psysonic/player/$name").readText()

  @Test fun theMottoComesFromTheUntranslatedResourceInEnglish() {
    val ui = source("TvUi.kt")
    val start = ui.indexOf("fun TvMotto(")
    assertTrue(start >= 0)
    val body = ui.substring(start, ui.indexOf("\n}", start))
    assertTrue(body.contains("stringResource(R.string.tv_motto)"))
    assertTrue(body.contains("spokenLabel(motto, \"en\")"))
  }

  @Test fun theSignInShowsItUnderTheWordmark() {
    val login = source("TvLogin.kt")
    val mark = login.indexOf("Image(TvWordmark")
    assertTrue(mark >= 0)
    val next = login.indexOf("TvMotto()", mark)
    assertTrue(next > mark && next - mark < 200)
  }

  @Test fun aboutShowsItAboveTheVersion() {
    val settings = source("TvSettings.kt")
    val about = settings.indexOf("TvSettingsGroup.About -> {")
    val motto = settings.indexOf("TvMotto(", about)
    val version = settings.indexOf("TvText.versionRow", about)
    assertTrue(about >= 0 && motto in about..version)
  }
}
