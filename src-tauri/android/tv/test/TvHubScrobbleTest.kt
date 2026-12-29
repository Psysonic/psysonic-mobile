package dev.psysonic.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Settings › Hub › "Scrobble here": what the row says, as the phone's card does. */
class TvHubScrobbleTest {
  private val on = TvHubScrobble(on = true, problem = "", waiting = 0, rejected = 0, question = 0)

  @Test fun offAndAllWellSayWhatItIs() {
    assertEquals(TvHubScrobble.Note.What, on.note)
    assertEquals(TvHubScrobble.Note.What, on.copy(on = false, problem = "outdated", waiting = 3).note)
  }

  @Test fun aProblemComesBeforeWaitingListens() {
    assertEquals(TvHubScrobble.Note.Outdated, on.copy(problem = "outdated", waiting = 3).note)
    assertEquals(TvHubScrobble.Note.NoDataDir, on.copy(problem = "noDataDir").note)
    assertEquals(TvHubScrobble.Note.Waiting, on.copy(waiting = 3, rejected = 2).note)
    assertEquals(TvHubScrobble.Note.Rejected, on.copy(rejected = 2).note)
  }

  @Test fun theQuestionIsOnlyAskedWhileItIsOn() {
    assertNull(on.asked)
    assertEquals(12, on.copy(question = 12).asked)
    assertNull(on.copy(on = false, question = 12).asked)
  }
}
