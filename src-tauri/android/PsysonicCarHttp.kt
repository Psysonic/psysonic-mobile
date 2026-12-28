// ⚠️ Android territory. Copied into the generated project by `patch-gen.mjs`.
//
// The car service's own requests to the servers while Psysonic is closed: playlists, stations
// and missing covers. Addresses carry the login, so none is ever logged.
package dev.psysonic.player

import android.content.Context
import android.webkit.WebSettings
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

object PsysonicCarHttp {
  /** Short: the car gives a list about ten seconds, and there may be a second address. */
  private const val CONNECT_MS = 2500
  private const val READ_MS = 4000

  /** Start of the address that answered last (`http://host/rest/`), asked first from then on. */
  @Volatile private var answering = ""

  /** Whether `url` is on the address that answered last. */
  fun answers(url: String): Boolean = answering.isNotEmpty() && url.startsWith(answering)

  /** The text behind the first of `urls` that answers, or null. */
  fun text(ctx: Context, urls: List<String>): String? =
    first(ctx, urls) { it.inputStream.bufferedReader().readText() }

  enum class Picture { Here, None, NoAnswer }

  /** Fetches a picture into `file`. */
  fun picture(ctx: Context, urls: List<String>, file: File): Picture = first(ctx, urls) { connection ->
    // A server says "no such cover" with a text.
    if (connection.contentType?.startsWith("image/") != true) return@first Picture.None
    file.parentFile?.mkdirs()
    val part = File(file.path + ".part")
    connection.inputStream.use { input -> part.outputStream().use(input::copyTo) }
    if (part.renameTo(file)) Picture.Here else Picture.None
  } ?: Picture.NoAnswer

  private fun <T : Any> first(ctx: Context, urls: List<String>, read: (HttpURLConnection) -> T): T? {
    for (url in urls.sortedByDescending(::answers)) {
      val connection = runCatching { URL(url).openConnection() as HttpURLConnection }.getOrNull() ?: continue
      try {
        connection.connectTimeout = CONNECT_MS
        connection.readTimeout = READ_MS
        connection.setRequestProperty("User-Agent", WebSettings.getDefaultUserAgent(ctx))
        PsysonicCarSnapshot.headersFor(ctx, url).forEach(connection::setRequestProperty)
        if (connection.responseCode != HttpURLConnection.HTTP_OK) continue
        val result = read(connection)
        answering = url.substringBefore("/rest/") + "/rest/"
        return result
      } catch (e: java.io.IOException) {
        android.util.Log.w("PsysonicCarHttp", "no answer: ${e.javaClass.simpleName}")
      } finally {
        connection.disconnect()
      }
    }
    return null
  }
}
