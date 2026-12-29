package dev.psysonic.player

import android.content.pm.ActivityInfo
import android.media.AudioManager
import dev.psysonic.player.PsysonicRules.FocusAnswer
import dev.psysonic.player.PsysonicRules.IdleRelease
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PsysonicRulesTest {

  // ── Idle release of the media service (a long call).

  @Test
  fun aCallHoldingThePauseKeepsTheService() {
    assertEquals(IdleRelease.Postpone, PsysonicRules.idleRelease(playing = false, resumeOnFocusGain = true))
  }

  @Test
  fun aPlainLongPauseReleasesTheService() {
    assertEquals(IdleRelease.Release, PsysonicRules.idleRelease(playing = false, resumeOnFocusGain = false))
  }

  @Test
  fun playingMusicIsNeverReleased() {
    assertEquals(IdleRelease.Skip, PsysonicRules.idleRelease(playing = true, resumeOnFocusGain = false))
    assertEquals(IdleRelease.Skip, PsysonicRules.idleRelease(playing = true, resumeOnFocusGain = true))
  }

  // ── Audio focus request.

  private fun answer(result: Int) = PsysonicRules.focusAnswer(
    result,
    granted = AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
    delayed = AudioManager.AUDIOFOCUS_REQUEST_DELAYED,
  )

  @Test
  fun grantedFocusPlays() {
    assertEquals(FocusAnswer.Play, answer(AudioManager.AUDIOFOCUS_REQUEST_GRANTED))
  }

  @Test
  fun delayedFocusDuringACallWaitsAndThenPlays() {
    assertEquals(FocusAnswer.WaitForCall, answer(AudioManager.AUDIOFOCUS_REQUEST_DELAYED))
  }

  @Test
  fun refusedFocusPauses() {
    assertEquals(FocusAnswer.Pause, answer(AudioManager.AUDIOFOCUS_REQUEST_FAILED))
  }

  @Test
  fun onlyAShortLossDuringPlaybackResumes() {
    assertTrue(PsysonicRules.resumeAfterLoss(transient = true, playing = true))
    assertFalse(PsysonicRules.resumeAfterLoss(transient = true, playing = false))
    assertFalse(PsysonicRules.resumeAfterLoss(transient = false, playing = true))
  }

  // ── Who may browse the car service.

  private val own = "dev.psysonic.player"
  private val cars = setOf("com.google.android.projection.gearhead", "com.android.car.media")

  private fun trusted(client: String, uid: Int, systemApp: Boolean = false) =
    PsysonicRules.trustedBrowser(client, uid, own, ownUid = 10100, systemUid = 1000, carClients = cars) { systemApp }

  @Test
  fun theCarAndTheAppBrowse() {
    assertTrue(trusted("com.google.android.projection.gearhead", 10200))
    assertTrue(trusted(own, 10100))
  }

  @Test
  fun systemAppsBrowse() {
    assertTrue(trusted("android", 1000))
    assertTrue(trusted("com.android.systemui", 10300, systemApp = true))
  }

  @Test
  fun anyOtherAppGetsNoLists() {
    assertFalse(trusted("com.example.reader", 10400))
  }

  // ── Widget and tile actions.

  @Test
  fun anActionNeedsTheInstallationToken() {
    assertTrue(PsysonicRules.actionAllowed("secret", "secret"))
    assertFalse(PsysonicRules.actionAllowed(null, "secret"))
    assertFalse(PsysonicRules.actionAllowed("guess", "secret"))
    assertFalse(PsysonicRules.actionAllowed("", ""))
  }

  // ── Screen orientation (phones, tablets, foldables).

  private val free = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
  private val user = ActivityInfo.SCREEN_ORIENTATION_USER
  private val portrait = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT

  private fun orientation(smallestWidthDp: Int, landscapeAllowed: Boolean) =
    PsysonicRules.screenOrientation(smallestWidthDp, landscapeAllowed, free, user, portrait)

  @Test
  fun aPhoneStaysUprightOutsideThePlayer() {
    assertEquals(portrait, orientation(smallestWidthDp = 360, landscapeAllowed = false))
  }

  @Test
  fun thePlayerLetsAPhoneTurn() {
    assertEquals(user, orientation(smallestWidthDp = 360, landscapeAllowed = true))
  }

  @Test
  fun aLargeScreenTurnsFreelyEverywhere() {
    assertEquals(free, orientation(smallestWidthDp = 600, landscapeAllowed = false))
    assertEquals(free, orientation(smallestWidthDp = 800, landscapeAllowed = true))
  }

  @Test
  fun aFoldableFollowsTheScreenItIsOn() {
    // Started unfolded (no lock), then folded: the phone screen is locked upright again.
    assertEquals(free, orientation(smallestWidthDp = 707, landscapeAllowed = false))
    assertEquals(portrait, orientation(smallestWidthDp = 360, landscapeAllowed = false))
    // And unfolded again: the lock is lifted.
    assertEquals(free, orientation(smallestWidthDp = 707, landscapeAllowed = false))
  }

  @Test
  fun justBelowTheLineIsAPhone() {
    assertEquals(portrait, orientation(smallestWidthDp = PsysonicRules.LARGE_SCREEN_DP - 1, landscapeAllowed = false))
  }

  // ── The car, connected or gone.

  @Test
  fun theCarIsGoneOnceAndroidSaysSoThoughItsListsAreStillServed() {
    val car = PsysonicRules.CarPresence()
    car.browsing = true
    car.onType(2)
    assertEquals(true, car.connected)
    car.onType(0)
    assertEquals(false, car.connected)
    // The next drive may use the same service.
    car.onType(2)
    assertEquals(true, car.connected)
  }

  @Test
  fun aCarThatReadsTheListsCountsWhereAndroidNeverSaysAnything() {
    val car = PsysonicRules.CarPresence()
    car.onType(0)
    assertEquals(false, car.connected)
    car.browsing = true
    assertEquals(true, car.connected)
  }

  @Test
  fun aPhoneInACarThatDoesNotShowPsysonicKeepsItsSettings() {
    val car = PsysonicRules.CarPresence()
    car.onType(2)
    assertEquals(false, car.connected)
  }

  // ── The car player when a song fails.

  private fun step(passing: Boolean = true, retries: Int = 0, skips: Int = 0, hasNext: Boolean = true, noAnswer: Boolean = false) =
    PsysonicRules.carErrorStep(passing, retries, skips, hasNext, noAnswer)

  @Test
  fun aNetworkErrorTriesTheSameSongAgainWithGrowingWaits() {
    val waits = PsysonicRules.CAR_RETRY_WAITS_MS
    waits.forEachIndexed { retries, wait -> assertEquals(PsysonicRules.CarErrorStep.Retry(wait), step(retries = retries)) }
    assertEquals(waits.sorted(), waits)
  }

  @Test
  fun aSongThatStaysAwayIsSkippedThreeTimesInARowAtMost() {
    val given = PsysonicRules.CAR_RETRY_WAITS_MS.size
    assertEquals(PsysonicRules.CarErrorStep.Skip, step(retries = given, skips = 0))
    assertEquals(PsysonicRules.CarErrorStep.Skip, step(retries = given, skips = 2))
    assertEquals(PsysonicRules.CarErrorStep.Stop, step(retries = given, skips = 3))
    assertEquals(PsysonicRules.CarErrorStep.Stop, step(retries = given, hasNext = false))
  }

  @Test
  fun aSongWaitsForTheNetworkAsLongAsItIsAway() {
    val longest = PsysonicRules.CarErrorStep.Retry(PsysonicRules.CAR_RETRY_WAITS_MS.last())
    assertEquals(longest, step(retries = PsysonicRules.CAR_RETRY_WAITS_MS.size, noAnswer = true))
    assertEquals(longest, step(retries = 5_000, hasNext = false, noAnswer = true))
  }

  @Test
  fun aBrokenSongIsSkippedAtOnce() {
    assertEquals(PsysonicRules.CarErrorStep.Skip, step(passing = false))
  }

  @Test
  fun networkAndServerErrorsPassMissingFilesDoNot() {
    assertEquals(true, PsysonicRules.passingFailure(errorCode = 2001, httpStatus = null))
    assertEquals(true, PsysonicRules.passingFailure(errorCode = 2004, httpStatus = 502))
    assertEquals(false, PsysonicRules.passingFailure(errorCode = 2004, httpStatus = 404))
    assertEquals(false, PsysonicRules.passingFailure(errorCode = 2005, httpStatus = null))
    assertEquals(false, PsysonicRules.passingFailure(errorCode = 4001, httpStatus = null))
  }

  @Test
  fun aSilentAddressHandsOverToTheOtherOneAtItsFirstFailure() {
    val others = mapOf("http://192.168.1.5/rest/stream.view?id=1" to "https://music.example/rest/stream.view?id=1")
    val home = "http://192.168.1.5/rest/stream.view?id=1&format=mp3"
    val away = "https://music.example/rest/stream.view?id=2"
    assertEquals(true, PsysonicRules.otherAddressAfter(home, others, onOther = false))
    // The next song, loaded ahead, failed on the same address: that does not turn back to it.
    assertEquals(true, PsysonicRules.otherAddressAfter(home, others, onOther = true))
    assertEquals(false, PsysonicRules.otherAddressAfter(away, others, onOther = true))
    assertEquals(false, PsysonicRules.otherAddressAfter(home, emptyMap(), onOther = false))
    assertEquals(true, PsysonicRules.otherAddressAfter("https://radio.example/live", others, onOther = true))
  }

  @Test
  fun aFormatThePhoneCannotPlayIsNotAPassingError() {
    for (code in listOf(3003, 4001, 4003, 4005)) assertTrue("$code", PsysonicRules.unplayableFormat(code))
    for (code in listOf(2001, 2004, 1004)) assertFalse("$code", PsysonicRules.unplayableFormat(code))
  }

  @Test
  fun aServersErrorTextIsNoMusic() {
    for (type in listOf("application/json", "application/xml; charset=utf-8", "text/xml", "text/html")) {
      assertFalse(type, PsysonicRules.mayBeMusic(type))
    }
    for (type in listOf("audio/flac", "application/octet-stream", "application/ogg", "application/vnd.apple.mpegurl", "")) {
      assertTrue(type, PsysonicRules.mayBeMusic(type))
    }
  }

  @Test
  fun theServerIsAskedForMp3InsteadOfTheFormatOfTheSettings() {
    assertEquals(
      "https://home.example/rest/stream.view?id=a1&u=user&t=tok&format=mp3&maxBitRate=320",
      PsysonicRules.asMp3("https://home.example/rest/stream.view?id=a1&maxBitRate=192&format=opus&u=user&t=tok"),
    )
    assertEquals(
      "http://lan.example/rest/stream.view?id=a1&u=user&format=mp3&maxBitRate=320",
      PsysonicRules.asMp3("http://lan.example/rest/stream.view?id=a1&u=user&format=raw"),
    )
  }

  @Test
  fun aStreamIsAskedForInTheQualityOfTheConnection() {
    val built = "https://home.example/rest/stream.view?id=a1&maxBitRate=256&format=mp3&u=user&t=tok"
    assertEquals(
      "https://home.example/rest/stream.view?id=a1&u=user&t=tok&maxBitRate=96&format=opus",
      PsysonicRules.inQuality(built, 96, "opus"),
    )
    assertEquals("https://home.example/rest/stream.view?id=a1&u=user&t=tok", PsysonicRules.inQuality(built, 0, "auto"))
    // Built on mobile data, loaded on Wi-Fi.
    assertEquals(
      "http://lan.example/rest/stream.view?id=a1&u=user&maxBitRate=128",
      PsysonicRules.inQuality("http://lan.example/rest/stream.view?id=a1&u=user&format=opus&maxBitRate=96", 128, "auto"),
    )
  }

  @Test
  fun mp3KeepsToTheCapOfMobileData() {
    assertEquals(
      "https://home.example/rest/stream.view?id=a1&u=user&format=mp3&maxBitRate=96",
      PsysonicRules.asMp3("https://home.example/rest/stream.view?id=a1&u=user&format=opus", 96),
    )
    assertEquals(
      "https://home.example/rest/stream.view?id=a1&u=user&format=mp3&maxBitRate=320",
      PsysonicRules.asMp3("https://home.example/rest/stream.view?id=a1&u=user", 0),
    )
  }

  /** A song asks the server again after a seek or a break: in another quality, the bytes would not fit. */
  @Test
  fun theQualityIsChosenAsASongLoadsAndKeptWhileItPlays() {
    var metered: Boolean? = false
    val songs = PsysonicMeteredSongs { metered }
    assertFalse(songs.meteredFor("one"))
    metered = true
    assertFalse(songs.meteredFor("one"))
    assertTrue(songs.meteredFor("two"))
    metered = false
    assertTrue(songs.meteredFor("two"))
    songs.left("one")
    // Without a network there is nothing to choose yet.
    metered = null
    assertFalse(songs.meteredFor("one"))
    metered = true
    assertTrue(songs.meteredFor("one"))
  }

  @Test
  fun loadingIsNotReportedAsPlaying() {
    assertEquals(PsysonicRules.Sound.Buffering, PsysonicRules.sound(wanted = true, heard = false))
    assertEquals(PsysonicRules.Sound.Playing, PsysonicRules.sound(wanted = true, heard = true))
    assertEquals(PsysonicRules.Sound.Paused, PsysonicRules.sound(wanted = false, heard = false))
  }

  // ── The web view's reports while the car player has the session.

  @Test
  fun aWebViewThatDoesNotPlayLeavesTheCarPlayersSessionAlone() {
    assertEquals(PsysonicRules.WebReport.Ignore, PsysonicRules.webReport(carPlayerActive = true, webPlays = false))
    assertEquals(PsysonicRules.WebReport.StopCarPlayer, PsysonicRules.webReport(carPlayerActive = true, webPlays = true))
    assertEquals(PsysonicRules.WebReport.Accept, PsysonicRules.webReport(carPlayerActive = false, webPlays = false))
    assertEquals(PsysonicRules.WebReport.Accept, PsysonicRules.webReport(carPlayerActive = false, webPlays = true))
  }

  // ── The cover on the lock screen and in the car.

  @Test
  fun aSongWithoutACoverKeepsTheOneOfItsAlbum() {
    assertEquals(true, PsysonicRules.keepCover(path = "", album = "Album", shownAlbum = "Album"))
    assertEquals(false, PsysonicRules.keepCover(path = "", album = "Other", shownAlbum = "Album"))
    assertEquals(false, PsysonicRules.keepCover(path = "", album = null, shownAlbum = null))
    assertEquals(false, PsysonicRules.keepCover(path = "/covers/a.jpg", album = "Album", shownAlbum = "Album"))
  }

  // ── Android Auto's lists.

  @Test
  fun theLibraryAnswersItsOwnLists() {
    for (node in listOf("tabs", "artists", "artists|B|200", "album|srv|1", "genre|Rock")) {
      assertTrue(node, PsysonicRules.carLibraryNode(node))
    }
    // The server or the open app has these.
    for (node in listOf("playlists", "playlist|srv|1", "radio", "downloads", "queue", "current")) {
      assertFalse(node, PsysonicRules.carLibraryNode(node))
    }
  }
}
