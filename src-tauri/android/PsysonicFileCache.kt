// ⚠️ Android territory. Copied into the generated project by `patch-gen.mjs`.
package dev.psysonic.player

/**
 * What a file holds, read once and kept until the file is replaced. A read that began before a
 * replacement returns its value but does not keep it, or the old content would stay for good.
 * Free of Android objects, so the unit tests can run it.
 */
class PsysonicFileCache<T : Any> {
  private var value: T? = null
  private var version = 0

  fun get(read: () -> T?): T? {
    val before = synchronized(this) {
      value?.let { return it }
      version
    }
    val fresh = read() ?: return null
    synchronized(this) { if (version == before) value = fresh }
    return fresh
  }

  /** The file has new content. */
  @Synchronized
  fun replaced() {
    version++
    value = null
  }
}
