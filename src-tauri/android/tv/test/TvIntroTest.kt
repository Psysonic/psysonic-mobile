package dev.psysonic.player

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The welcome sheet: once after the first sign-in, then only when asked for in Settings › Info. */
class TvIntroTest {
  private fun source(name: String) = File("src/main/java/dev/psysonic/player/$name").readText()

  @Test fun itOpensOnceAfterTheFirstSignIn() {
    assertTrue(TvIntro.visible(loggedIn = true, seen = false, asked = false))
    assertFalse(TvIntro.visible(loggedIn = true, seen = true, asked = false))
  }

  @Test fun neverOnTheSignInScreen() {
    assertFalse(TvIntro.visible(loggedIn = false, seen = false, asked = false))
    assertFalse(TvIntro.visible(loggedIn = false, seen = true, asked = true))
  }

  @Test fun infoOpensItAgain() {
    assertTrue(TvIntro.visible(loggedIn = true, seen = true, asked = true))
    assertTrue(source("TvAbout.kt").contains("TvIntro.show(introFocus)"))
  }

  @Test fun closingMarksItSeenForGood() {
    val intro = source("TvIntro.kt")
    val close = intro.substring(intro.indexOf("fun close()"))
    assertTrue(close.substring(0, close.indexOf("}")).contains("TvLook.setIntroSeen()"))
    // Until the saved answer is read, nothing opens (no flash before the preferences load).
    assertTrue(source("TvLook.kt").contains("private val _introSeen = MutableStateFlow(true)"))
    assertTrue(source("TvLook.kt").contains("prefs.getBoolean(\"introSeen\", false)"))
  }

  @Test fun theRootShowsItOverEveryPage() {
    val root = source("TvNative.kt")
    assertTrue(root.contains("TvIntro.visible(loggedIn = s?.loggedIn == true && server != null, seen = introSeen, asked = introAsked)"))
    assertTrue(root.contains("TvIntroSheet {"))
  }
}
