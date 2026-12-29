package dev.psysonic.player

import dev.psysonic.player.TvRules.Toggle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A song that waits for the network, before its first sound or in the middle. */
class TvWaitingTest {
  private val song = TvSong("s1", "Song", "Band", "Album", "a1", null, 240.0, "flac")
  private val loading = TvPlayer.State(queue = listOf(song)).loading(0, 0.0, song.duration)
  private val stalled = loading.sounding(240.0).progressed(67.0, 240.0, waiting = true)

  private fun toggleOf(s: TvPlayer.State) = TvRules.toggle(s.playing, needsStart = false, starting = s.starting)

  @Test
  fun aSongThatRunsDryIsPausedAndGoesOnLikeAnyOther() {
    // As a song that had not started yet, Pause held it and Play then did nothing.
    assertEquals(Toggle.Pause, toggleOf(stalled))
    assertEquals(Toggle.Resume, toggleOf(stalled.copy(playing = false)))
    assertEquals(Toggle.Resume, TvRules.play(playing = false, needsStart = false, starting = stalled.copy(playing = false).starting))
  }

  @Test
  fun aSongOnItsWayIsHeld() {
    assertEquals(Toggle.Hold, toggleOf(loading))
    assertFalse(loading.held().starting)
  }

  @Test
  fun aHeldSongStartsAnewUnlessTheEngineBroughtItMeanwhile() {
    assertEquals(Toggle.Restart, TvRules.release(loaded = false))
    assertEquals(Toggle.Resume, TvRules.release(loaded = true))
  }

  @Test
  fun waitingShowsBeforeTheFirstSoundAndInTheMiddle() {
    assertTrue(loading.waiting)
    assertTrue(stalled.waiting)
    assertFalse(stalled.progressed(67.2, 240.0, waiting = false).waiting)
  }

  @Test
  fun aPausedSongDoesNotWait() {
    assertFalse(stalled.copy(playing = false).waiting)
    assertFalse(loading.held().waiting)
  }

  @Test
  fun theButtonOffersPauseWhileASongIsOnItsWay() {
    assertTrue(loading.wanted)
    assertFalse(loading.held().wanted)
  }
}
