// ⚠️ Android territory. Copied into the generated project by `patch-gen.mjs`.
package dev.psysonic.player

/**
 * A car list that does not wait for a cold library. After a night or a restart nothing of the
 * library is in memory, and the first Start list took over sixteen seconds (S22, 29.12.); the
 * car gives up after about ten. Past `limitMs` the copy the app left goes out, and once the
 * library has answered the car is told, once, that the list changed.
 *
 * Everything runs on one thread, the callbacks too.
 */
class PsysonicSlowList<T : Any>(
  private val limitMs: Long,
  private val later: (ms: Long, run: () -> Unit) -> Unit,
  private val copy: (node: String, reply: (T?) -> Unit) -> Unit,
  private val changed: (node: String) -> Unit,
  private val now: () -> Long,
) {
  /** Answers that came after the copy, for the car's next question. */
  private val late = HashMap<String, Pair<Long, T>>()

  fun ask(
    node: String,
    read: (done: (items: T?, standIn: Boolean) -> Unit) -> Unit,
    reply: (items: T?, standIn: Boolean) -> Unit,
  ) {
    late.remove(node)?.let { (at, items) ->
      if (now() - at <= KEEP_MS) return reply(items, false)
    }
    var answered = false
    read { items, standIn ->
      if (!answered) {
        answered = true
        reply(items, standIn)
      } else if (items != null && !standIn) {
        late[node] = now() to items
        changed(node)
      }
    }
    later(limitMs) {
      if (!answered) {
        copy(node) { items ->
          // Without a copy the library's answer is still better late than never.
          if (!answered && items != null) {
            answered = true
            reply(items, true)
          }
        }
      }
    }
  }

  private companion object {
    const val KEEP_MS = 60_000L
  }
}
