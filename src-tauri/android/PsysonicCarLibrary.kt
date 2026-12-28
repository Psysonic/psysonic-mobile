// ⚠️ Android territory. Copied into the generated project by `patch-gen.mjs`.
//
// The car's lists and queues out of the library index, made by the Rust core
// (`src-tauri/src/car_library`), also while Psysonic is closed. Never open the index with
// Android's own SQLite: two copies of SQLite in one process do not see each other's locks and
// can damage the library.
//
// Everything here blocks while it reads or asks a server: not for the main thread.
package dev.psysonic.player

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

object PsysonicCarLibrary {
  private const val TAG = "PsysonicCarLibrary"

  init {
    System.loadLibrary("psysonic_lib")
  }

  @JvmStatic private external fun ask(dataDir: String, name: String, args: String): String

  /** Null when the core has no answer for it; throws with the core's message. */
  private fun ask(ctx: Context, name: String, args: JSONObject): Any? {
    val reply = JSONObject(ask(ctx.dataDir.path, name, args.toString()))
    if (reply.has("error")) throw IllegalStateException(reply.getString("error"))
    return reply.opt("ok").takeUnless { it == JSONObject.NULL }
  }

  /** The node's own requests, answered by the servers: a playlist, the stations. */
  private fun withReplies(ctx: Context, node: String): JSONObject {
    val args = JSONObject().put("node", node)
    PsysonicCarSnapshot.resumeSong(ctx)?.let { args.put("resume", it) }
    val requests = ask(ctx, "requests", args) as? JSONArray ?: return args
    val replies = JSONArray()
    for (i in 0 until requests.length()) {
      val request = requests.getJSONObject(i)
      val body = PsysonicCarHttp.text(ctx, strings(request.getJSONArray("urls"))) ?: continue
      replies.put(JSONObject().put("server", request.getString("server")).put("body", body))
    }
    return args.put("replies", replies)
  }

  private fun strings(array: JSONArray): List<String> = (0 until array.length()).map(array::getString)

  // Exception messages stay out of the log beyond the core's own: they may name an address.
  private fun <T> orNull(what: String, read: () -> T?): T? = runCatching(read).getOrElse { e ->
    android.util.Log.w(TAG, "$what: ${(e as? IllegalStateException)?.message ?: e.javaClass.simpleName}")
    null
  }

  /** The list behind `node` in the shape `carListJson` sends, or null. */
  fun list(ctx: Context, node: String): JSONObject? = orNull("list") {
    ask(ctx, "list", withReplies(ctx, node)) as? JSONObject
  }

  /** What a tapped row plays: `{tracks, index}` or `{station}`, or null. */
  fun play(ctx: Context, node: String): JSONObject? = orNull("play") {
    ask(ctx, "play", withReplies(ctx, node)) as? JSONObject
  }

  /** What a spoken request plays, as `play`, or null. */
  fun search(ctx: Context, request: JSONObject, wantsPlaylist: Boolean): JSONObject? = orNull("search") {
    if (wantsPlaylist) request.put("replies", withReplies(ctx, "playlists").optJSONArray("replies"))
    val found = ask(ctx, "search", request) as? JSONObject
    found?.optString("node")?.ifEmpty { null }?.let { play(ctx, it) } ?: found?.takeIf { it.has("tracks") }
  }

  /** The car is gone: let go of the index. */
  fun close(ctx: Context) {
    orNull("close") { ask(ctx, "close", JSONObject()) }
  }
}
