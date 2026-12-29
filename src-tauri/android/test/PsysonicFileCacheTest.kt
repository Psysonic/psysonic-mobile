package dev.psysonic.player

import org.junit.Assert.assertEquals
import org.junit.Test

class PsysonicFileCacheTest {

  @Test
  fun readsOnceUntilTheFileIsReplaced() {
    val cache = PsysonicFileCache<String>()
    var reads = 0
    val read = { reads++; "copy $reads" }
    assertEquals("copy 1", cache.get(read))
    assertEquals("copy 1", cache.get(read))
    cache.replaced()
    assertEquals("copy 2", cache.get(read))
  }

  @Test
  fun aReadOvertakenByAReplacementIsNotKept() {
    val cache = PsysonicFileCache<String>()
    cache.get {
      cache.replaced()
      "old"
    }
    assertEquals("new", cache.get { "new" })
  }
}
