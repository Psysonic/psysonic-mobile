package dev.psysonic.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TvListenTest {
  private var uptime = 0L
  private val listen = TvListen(wallMs = { 1_000_000 + uptime }, uptimeMs = { uptime })
  private fun begin(key: String = "0:a", duration: Double = 200.0) = listen.begin(key, key.substringAfter(':'), "srv", duration)

  /** [secs] of music, reported four times a second from [from] on. */
  private fun play(from: Double, secs: Int, sounding: Boolean = true) {
    for (i in 1..secs * 4) {
      uptime += 250
      listen.progress(from + i / 4.0, 200.0, sounding)
    }
  }

  @Test fun aListenHoldsStartTimeLengthAndEnd() {
    uptime = 5_000
    begin()
    play(0.0, 40)
    assertEquals(TvListen.Heard("srv", "a", 1_005_000, 40.0, 40.0, 200.0, "ended"), listen.finish("ended"))
  }

  @Test fun itIsHandedOutOnce() {
    begin()
    play(0.0, 40)
    listen.finish("skip")
    assertNull(listen.finish("close"))
  }

  @Test fun aSongSkippedBeforeTheScrobbleShareIsAListenToo() {
    begin()
    play(0.0, 11)
    assertEquals("skip", listen.finish("skip")?.reason)
  }

  @Test fun tenSecondsOrLessAreNone() {
    begin()
    play(0.0, 10)
    assertNull(listen.finish("skip"))
  }

  @Test fun aPauseIsNotListened() {
    begin()
    play(0.0, 20)
    listen.pause()
    uptime += 600_000
    play(20.0, 20)
    // The first report after the pause only sets the clock again.
    assertEquals(40.0, listen.finish("ended")!!.listenedSec, 0.3)
  }

  @Test fun theBitBeforeThePauseCounts() {
    begin()
    play(0.0, 20)
    uptime += 200
    listen.pause()
    assertEquals(20.2, listen.finish("stop")!!.listenedSec, 0.001)
  }

  @Test fun waitingForDataIsNotListened() {
    begin()
    play(0.0, 20)
    play(20.0, 30, sounding = false)
    play(20.0, 5)
    assertEquals(25.0, listen.finish("ended")!!.listenedSec, 0.001)
  }

  @Test fun seekingBackKeepsTheFurthestPosition() {
    begin()
    play(100.0, 20)
    play(5.0, 20)
    val heard = listen.finish("ended")!!
    assertEquals(120.0, heard.positionMaxSec, 0.001)
    assertEquals(40.0, heard.listenedSec, 0.001)
  }

  @Test fun theSameSongSoundingAgainGoesOn() {
    begin()
    play(0.0, 20)
    begin()
    play(20.0, 20)
    val heard = listen.finish("ended")!!
    assertEquals(1_000_000L, heard.startedAtMs)
    assertEquals(40.0, heard.listenedSec, 0.001)
  }

  @Test fun progressWithoutASongIsNothing() {
    play(190.0, 20)
    assertNull(listen.finish("ended"))
    assertFalse(listen.isOpen("0:a"))
    begin()
    assertTrue(listen.isOpen("0:a"))
  }

  @Test fun theLongerDurationIsTheHint() {
    begin(duration = 0.0)
    play(0.0, 20)
    assertEquals(200.0, listen.finish("ended")!!.durationSec, 0.0)
  }
}
