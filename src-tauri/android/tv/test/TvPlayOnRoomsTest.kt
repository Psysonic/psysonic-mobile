package dev.psysonic.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TvPlayOnRoomsTest {

  private fun device(id: String, active: Boolean = false, blocked: Boolean = false, elsewhere: Boolean = false) =
    TvPlayOnDevice(id, id, "desktop", active, self = id == "tv", castFrom = null, blocked = blocked, elsewhere = elsewhere)

  private val numbered: (String, Int) -> String = { name, n -> "$name ($n)" }

  @Test
  fun headingIsTheServersNameElseTheWordForMusicServer() {
    assertEquals("Collection", tvPlayOnHeading("Collection", null, "Music server", numbered))
    assertEquals("Music server", tvPlayOnHeading(null, null, "Music server", numbered))
    assertEquals("Music server", tvPlayOnHeading(" ", null, "Music server", numbered))
  }

  @Test
  fun repeatedNamesAreNumbered() {
    assertEquals("Collection (2)", tvPlayOnHeading("Collection", 2, "Music server", numbered))
    assertEquals("Music server (2)", tvPlayOnHeading(null, 2, "Music server", numbered))
  }

  @Test
  fun focusSkipsAnotherServersPlayers() {
    val list = listOf(device("tv", active = true), device("phone", elsewhere = true), device("desk"))
    assertEquals(2, tvPlayOnStartAt(list))
  }

  @Test
  fun focusStartsAtTheTopWhenNothingCanTakeTheMusic() {
    assertEquals(0, tvPlayOnStartAt(listOf(device("tv", active = true), device("phone", elsewhere = true))))
  }

  @Test
  fun aPickOfAnotherServersPlayerDoesNothing() {
    assertTrue(tvPlayOnPickIgnored(device("phone", elsewhere = true), TvPlayOn()))
    assertFalse(tvPlayOnPickIgnored(device("desk"), TvPlayOn()))
    assertTrue(tvPlayOnPickIgnored(device("desk"), TvPlayOn(transferTo = "other")))
  }
}
