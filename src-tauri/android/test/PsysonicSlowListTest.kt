package dev.psysonic.player

import org.junit.Assert.assertEquals
import org.junit.Test

class PsysonicSlowListTest {
  private var now = 0L
  private val timers = mutableListOf<Pair<Long, () -> Unit>>()
  private val copies = mutableMapOf("home" to listOf("copy"))
  private val changed = mutableListOf<String>()
  private val shown = mutableListOf<String>()
  private var library: ((List<String>?, Boolean) -> Unit)? = null

  private val lists = PsysonicSlowList<List<String>>(
    limitMs = 4_000,
    later = { ms, run -> timers += now + ms to run },
    copy = { node, reply -> reply(copies[node]) },
    changed = { changed += it },
    now = { now },
  )

  private fun ask(node: String) = lists.ask(node, read = { done -> library = done }) { items, standIn ->
    shown += "${items?.joinToString() ?: "nothing"}${if (standIn) " (stand-in)" else ""}"
  }

  private fun waitUntil(ms: Long) {
    now = ms
    timers.filter { it.first <= now }.also(timers::removeAll).forEach { it.second() }
  }

  @Test
  fun aQuickLibraryAnswersAlone() {
    ask("home")
    library!!(listOf("library"), false)
    waitUntil(60_000)
    assertEquals(listOf("library"), shown)
    assertEquals(emptyList<String>(), changed)
  }

  @Test
  fun aColdLibraryLetsTheCopyGoFirst() {
    ask("home")
    waitUntil(3_999)
    assertEquals(emptyList<String>(), shown)
    waitUntil(4_000)
    assertEquals(listOf("copy (stand-in)"), shown)
    waitUntil(16_500)
    library!!(listOf("library"), false)
    assertEquals(listOf("home"), changed)
  }

  /** Asked again, the car gets what was read: a list that is always slow must not go round. */
  @Test
  fun theLateAnswerIsKeptForTheNextQuestion() {
    ask("home")
    waitUntil(4_000)
    library!!(listOf("library"), false)
    library = null
    ask("home")
    assertEquals(listOf("copy (stand-in)", "library"), shown)
    assertEquals(null, library)
    waitUntil(60_000)
    assertEquals(listOf("home"), changed)
    // Only once: the question after that reads anew.
    ask("home")
    library!!(listOf("newer"), false)
    assertEquals("newer", shown.last())
  }

  @Test
  fun aLateAnswerNobodyAskedForGrowsOld() {
    ask("home")
    waitUntil(4_000)
    library!!(listOf("library"), false)
    now += 60_001
    ask("home")
    library!!(listOf("newer"), false)
    assertEquals("newer", shown.last())
  }

  @Test
  fun aListWithoutACopyWaitsForTheLibrary() {
    ask("artists")
    waitUntil(9_000)
    library!!(listOf("library"), false)
    assertEquals(listOf("library"), shown)
    assertEquals(emptyList<String>(), changed)
  }

  @Test
  fun aLibraryThatFailsLateChangesNothing() {
    ask("home")
    waitUntil(4_000)
    library!!(listOf("copy"), true)
    assertEquals(listOf("copy (stand-in)"), shown)
    assertEquals(emptyList<String>(), changed)
  }
}
