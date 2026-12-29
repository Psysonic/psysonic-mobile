package dev.psysonic.player

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** A song that starts in the middle: loaded there paused, heard only once it stands there. */
class TvResumeAtTest {
  private val steps = mutableListOf<String>()

  private fun run(loads: List<String?>, current: () -> Boolean = { true }) = runBlocking {
    val answers = loads.iterator()
    tvResumeAt(
      current,
      load = { steps += "load"; answers.next()?.let { throw IllegalStateException(it) } },
      resume = { steps += "resume" },
      plain = { steps += "plain" },
    )
  }

  @Test
  fun itSoundsOnceItStandsAtItsPlace() {
    run(listOf(null))
    assertEquals(listOf("load", "resume"), steps)
  }

  @Test
  fun aSeekThatTookTooLongIsTriedOnceMore() {
    run(listOf("cold resume source seek timeout", null))
    assertEquals(listOf("load", "load", "resume"), steps)
  }

  @Test
  fun aSongThatCannotSeekStillPlays() {
    run(listOf("cold resume source is not seekable", "cold resume source is not seekable"))
    assertEquals(listOf("load", "load", "plain"), steps)
  }

  @Test
  fun aSongThatCannotBeLoadedFailsAsEver() {
    assertThrows(IllegalStateException::class.java) { run(listOf("404 Not Found")) }
    assertEquals(listOf("load"), steps)
  }

  @Test
  fun aPauseMeanwhileKeepsItQuiet() {
    run(listOf(null)) { "load" !in steps }
    assertEquals(listOf("load"), steps)
  }
}
