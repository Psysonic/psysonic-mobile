// ⚠️ Android territory. Copied into the generated project by `patch-gen.mjs`.
//
// The copy of the car's lists the web view leaves for a car start with Psysonic closed
// (`mobileShell/android/androidAutoSnapshot.ts` explains why and what is in it): the lists by
// node, the tracks they play, and the queue to resume. Files in the app's own storage; the
// stream addresses in them carry the server login, as the web view's own storage does.
//
// With them lies the server access the core makes the car's lists and queues with
// (`mobileShell/android/androidAutoAccess.ts`, read by `src-tauri/src/car_library`); the copy
// stands in where the core has no answer.
package dev.psysonic.player

import android.content.Context
import androidx.core.content.edit
import java.io.File
import java.util.concurrent.Executors
import org.json.JSONArray
import org.json.JSONObject

object PsysonicCarSnapshot {
  private const val SNAPSHOT_FILE = "car-snapshot.json"
  private const val RESUME_FILE = "car-resume.json"
  // Named in `src-tauri/src/car_library/access.rs` too.
  private const val ACCESS_FILE = "car-access.json"
  private const val DOWNLOADS_FILE = "car-files.json"

  /** Writes leave the web view's JavaScript thread at once; a few MB take a moment. */
  private val writer = Executors.newSingleThreadExecutor()

  private val cached = PsysonicFileCache<JSONObject>()
  private val access = PsysonicFileCache<JSONObject>()

  fun saveSnapshot(ctx: Context, json: String) = write(ctx, SNAPSHOT_FILE, json, cached::replaced)

  /** The app's queue: the place the car player noted in its own no longer counts. */
  fun saveResume(ctx: Context, json: String) = write(ctx, RESUME_FILE, json) {}

  fun saveAccess(ctx: Context, json: String) = write(ctx, ACCESS_FILE, json, access::replaced)

  fun saveDownloads(ctx: Context, json: String) = write(ctx, DOWNLOADS_FILE, json) {}

  private fun access(ctx: Context): JSONObject? = access.get { read(ctx, ACCESS_FILE) }

  /** What the app left about the server address `url` belongs to. */
  private fun addressOf(ctx: Context, url: String): JSONObject? {
    val servers = access(ctx)?.optJSONArray("servers") ?: return null
    for (s in 0 until servers.length()) {
      val addresses = servers.getJSONObject(s).optJSONArray("addresses") ?: continue
      for (a in 0 until addresses.length()) {
        val address = addresses.getJSONObject(a)
        if (url.startsWith(address.optString("rest") + "/")) return address
      }
    }
    return null
  }

  /** The extra headers the server at `url` wants. */
  fun headersFor(ctx: Context, url: String): Map<String, String> {
    val headers = addressOf(ctx, url)?.optJSONObject("headers") ?: return emptyMap()
    return headers.keys().asSequence().associateWith(headers::getString)
  }

  /**
   * The stream `url` in the quality of the settings: its address's, or on a metered connection
   * the one for mobile data where there is one. A queue may have been built on another network.
   */
  fun inQuality(ctx: Context, url: String, metered: Boolean, mp3: Boolean): String {
    val address = if ("/stream.view?" in url) addressOf(ctx, url) else null
    val mobile = if (metered) address?.optJSONObject("metered") else null
    if (mp3) return PsysonicRules.asMp3(url, mobile?.optInt("maxBitRate") ?: 0)
    val quality = mobile ?: address ?: return url
    return PsysonicRules.inQuality(url, quality.optInt("maxBitRate"), quality.optString("format"))
  }

  // ── The car player's own queue, so it goes on where it was after Android stopped the service.
  // The queue is written once, its place every few seconds beside it.
  private const val PLACE_PREFS = "psysonic_car_place"

  /** `stamp` names this queue; `savePlace` with it says how far it is. */
  fun saveCarQueue(ctx: Context, stamp: Long, entries: List<JSONObject>, radio: Boolean) {
    val json = JSONObject().put("stamp", stamp).put("radio", radio).put("index", 0)
      .put("positionSecs", 0.0).put("tracks", JSONArray(entries))
    write(ctx, RESUME_FILE, json.toString()) {}
  }

  fun savePlace(ctx: Context, stamp: Long, index: Int, positionMs: Long) {
    ctx.getSharedPreferences(PLACE_PREFS, Context.MODE_PRIVATE).edit {
      putLong("stamp", stamp).putInt("index", index).putLong("positionMs", positionMs)
    }
  }

  /** The login the copy was made with is gone: its lists and stream addresses go with it. */
  fun clear(ctx: Context) {
    val dir = ctx.applicationContext.filesDir
    writer.execute {
      for (name in listOf(SNAPSHOT_FILE, RESUME_FILE, ACCESS_FILE, DOWNLOADS_FILE)) File(dir, name).delete()
      cached.replaced()
      access.replaced()
    }
  }

  private fun write(ctx: Context, name: String, json: String, done: () -> Unit) {
    val dir = ctx.applicationContext.filesDir
    writer.execute {
      runCatching {
        val tmp = File(dir, "$name.tmp")
        tmp.writeText(json)
        if (!tmp.renameTo(File(dir, name))) tmp.delete()
        done()
      }.onFailure { android.util.Log.w("PsysonicAuto", "car copy: $name not written: $it") }
    }
  }

  private fun read(ctx: Context, name: String): JSONObject? = runCatching {
    val file = File(ctx.applicationContext.filesDir, name)
    if (file.exists()) JSONObject(file.readText()) else null
  }.getOrNull()

  private fun snapshot(ctx: Context): JSONObject? = cached.get { read(ctx, SNAPSHOT_FILE) }

  /**
   * A list as the web view sent it (`carListJson`), for `PsysonicMedia.carItems`. The first call
   * reads and parses the whole copy (a few MB): not for the main thread.
   */
  fun list(ctx: Context, node: String): String? =
    snapshot(ctx)?.optJSONObject("lists")?.optJSONObject(node)?.toString()

  /** Title and subtitle of the row that says where the lists missing from the copy are. */
  fun hint(ctx: Context): JSONObject? =
    snapshot(ctx)?.optJSONObject("hint")?.takeIf { it.optString("title").isNotEmpty() }

  /** The tracks behind a list node, `random`, `favorites` or `offline|<n>`. */
  fun plays(ctx: Context, key: String): JSONArray? =
    snapshot(ctx)?.optJSONObject("plays")?.optJSONArray(key)?.takeIf { it.length() > 0 }

  fun station(ctx: Context, index: String): JSONObject? =
    snapshot(ctx)?.optJSONObject("stations")?.optJSONObject(index)

  /** Every list, to look a spoken name up in. */
  fun lists(ctx: Context): JSONObject? = snapshot(ctx)?.optJSONObject("lists")

  /** The queue to resume, at the place it was last heard. */
  fun resume(ctx: Context): JSONObject? {
    val resume = read(ctx, RESUME_FILE) ?: return null
    val place = ctx.getSharedPreferences(PLACE_PREFS, Context.MODE_PRIVATE)
    if (resume.optLong("stamp") != 0L && resume.optLong("stamp") == place.getLong("stamp", 0)) {
      resume.put("index", place.getInt("index", 0))
      resume.put("positionSecs", place.getLong("positionMs", 0) / 1000.0)
    }
    return resume
  }

  /**
   * The song to carry on with, as the core puts it on the Start tab; null when there is none.
   * Waits for a queue that is just being saved: not for the main thread.
   */
  fun resumeSong(ctx: Context): JSONObject? {
    val resume = writer.submit(java.util.concurrent.Callable { resume(ctx) }).get() ?: return null
    val entry = resume.optJSONArray("tracks")?.optJSONObject(resume.optInt("index")) ?: return null
    val track = entry.optJSONObject("track") ?: JSONObject()
    return JSONObject()
      .put("title", if (resume.optBoolean("radio")) entry.optString("name") else track.optString("title"))
      .put("artist", track.optString("artist"))
      .put("genre", track.optString("genre"))
      .put("cover", entry.optString("cover").ifEmpty { fetchedCover(entry) })
  }

  /** The cover the car fetched for the song meanwhile, or ''. */
  private fun fetchedCover(entry: JSONObject): String =
    entry.optJSONObject("coverFetch")?.optString("file")?.takeIf { File(it).exists() } ?: ""

  /** The cover an album row of the copy shows, by album id, or null. */
  fun albumCover(ctx: Context, albumId: String): String? {
    if (albumId.isEmpty()) return null
    val lists = lists(ctx) ?: return null
    for (key in lists.keys()) {
      val sections = lists.getJSONObject(key).optJSONArray("sections") ?: continue
      for (s in 0 until sections.length()) {
        val rows = sections.getJSONObject(s).optJSONArray("items") ?: continue
        for (r in 0 until rows.length()) {
          val row = rows.getJSONObject(r)
          val node = row.optString("node")
          if (node.startsWith("album|") && android.net.Uri.decode(node.substringAfterLast('|')) == albumId) {
            row.optString("image").takeIf { it.isNotEmpty() }?.let { return it }
          }
        }
      }
    }
    return null
  }
}
