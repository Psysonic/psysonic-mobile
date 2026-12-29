package dev.psysonic.player

import android.content.Context
import android.os.StatFs
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Android TV only: the hot cache. The next songs of the queue are fetched
 * to the app's cache folder ahead of their turn, and the engine plays them from there
 * (`psysonic-local://`), so a song change does not wait for the network. Oldest songs go
 * first once the limit is reached. The loudness measured ahead does not depend on it.
 */
object TvHotCache {
  /** The limits the settings step through, in MB. */
  val LIMITS = listOf(256, 512, 1024, 2048, 4096, 8192)
  private const val AHEAD = 3
  private const val DEFAULT_MAX_MB = 2048
  private const val LOW_FREE_MB = 1024L
  private const val PREFS = "psysonic_tv_hot_cache"

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val fetching = Mutex()
  private var dir: File? = null
  private var prefsContext: Context? = null

  private val _enabled = MutableStateFlow(false)
  val enabled: StateFlow<Boolean> = _enabled
  private val _limitMb = MutableStateFlow(DEFAULT_MAX_MB)
  val limitMb: StateFlow<Int> = _limitMb
  private val _usedBytes = MutableStateFlow(0L)
  val usedBytes: StateFlow<Long> = _usedBytes

  fun init(context: Context) {
    if (dir != null) return
    val app = context.applicationContext
    prefsContext = app
    dir = File(app.cacheDir, "tv-hot").apply { mkdirs() }
    val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    val freeMb = freeMb(app)
    // First start: on when there is room, the limit 5 % of the free space (at most 2 GB).
    _enabled.value = prefs.getBoolean("enabled", freeMb >= LOW_FREE_MB)
    _limitMb.value = prefs.getInt("limitMb", defaultLimit(freeMb))
    scope.launch { measure() }
  }

  private fun freeMb(context: Context): Long =
    runCatching { StatFs(context.cacheDir.absolutePath).availableBytes / (1024 * 1024) }.getOrDefault(0L)

  private fun defaultLimit(freeMb: Long): Int {
    val want = (freeMb / 20).coerceAtMost(DEFAULT_MAX_MB.toLong()).toInt()
    return LIMITS.lastOrNull { it <= want } ?: LIMITS.first()
  }

  fun setEnabled(on: Boolean) {
    _enabled.value = on
    save()
    // Off frees the space at once.
    if (!on) scope.launch { fetching.withLock { dir?.listFiles()?.forEach { it.delete() } }; measure() }
  }

  fun setLimit(mb: Int) {
    if (mb !in LIMITS) return
    _limitMb.value = mb
    save()
    scope.launch { fetching.withLock { evict(emptySet()) } }
  }

  private fun save() {
    prefsContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.edit()
      ?.putBoolean("enabled", _enabled.value)?.putInt("limitMb", _limitMb.value)?.apply()
  }

  private fun fileOf(serverId: String, songId: String): File? {
    val d = dir ?: return null
    val name = "${serverId}_$songId".replace(Regex("[^A-Za-z0-9._-]"), "_")
    return File(d, name)
  }

  /** The engine's address for [song]: from the cache when it is there, else the stream. */
  fun urlFor(server: TvServer, song: TvSong): String {
    if (_enabled.value) {
      val file = fileOf(server.id, song.id)
      if (file != null && file.isFile && file.length() > 0) {
        file.setLastModified(System.currentTimeMillis())
        return "psysonic-local://${file.absolutePath}"
      }
    }
    return TvSubsonic.streamUrl(server, song)
  }

  /** Forgets [song]'s cached copy (it failed to play: the stream is tried instead). */
  fun drop(server: TvServer, song: TvSong) {
    fileOf(server.id, song.id)?.takeIf { it.isFile }?.let {
      it.delete()
      android.util.Log.i("PsysonicTv", "hot cache: dropped a song that failed")
    }
  }

  /** The file being fetched right now. */
  @Volatile private var loading: File? = null

  /** Whether [song] is on its way into the cache at this moment. */
  fun isLoading(server: TvServer, song: TvSong): Boolean = loading.let { it != null && it == fileOf(server.id, song.id) }

  /**
   * Fetches the songs after [index] that are not cached yet, one at a time, while no song needs
   * the line ([lineWanted]). A song [isAhead] no longer names is left out.
   */
  fun prefetch(
    server: TvServer,
    queue: List<TvSong>,
    index: Int,
    lineWanted: () -> Boolean,
    isAhead: (TvSong, Int) -> Boolean,
  ) {
    if (!_enabled.value) return
    val ahead = queue.drop(index + 1).take(AHEAD)
    if (ahead.isEmpty()) return
    val keep = (listOfNotNull(queue.getOrNull(index)) + ahead).mapNotNull { s ->
      fileOf(server.forItem(s.serverId).id, s.id)?.name
    }.toSet()
    scope.launch {
      fetching.withLock {
        for (song in ahead) {
          if (!_enabled.value) return@withLock
          val at = server.forItem(song.serverId)
          val file = fileOf(at.id, song.id) ?: continue
          if (file.isFile && file.length() > 0) continue
          TvSideLoad(lineWanted).run({ _enabled.value && isAhead(song, AHEAD) }) { stop ->
            loading = file
            try {
              fetch(TvSubsonic.streamUrl(at, song), file, stop)
            } finally {
              loading = null
            }
          }
        }
        evict(keep)
      }
    }
  }

  private fun fetch(url: String, file: File, stop: () -> Boolean) {
    val part = File(file.parentFile, file.name + ".part")
    val conn = URL(url).openConnection() as HttpURLConnection
    try {
      conn.connectTimeout = 8000
      conn.readTimeout = 20000
      val status = conn.responseCode
      if (status !in 200..299) return
      val type = conn.contentType
      if (!TvRules.cacheable(status, type, -1, 1)) {
        android.util.Log.w("PsysonicTv", "hot cache: not audio ($type), not kept")
        return
      }
      val written = conn.inputStream.use { input -> part.outputStream().use { TvSideLoad.copy(input, it, stop) } }
      if (written < 0) {
        part.delete()
        return
      }
      if (!TvRules.cacheable(status, type, conn.contentLengthLong, written)) {
        android.util.Log.w("PsysonicTv", "hot cache: incomplete ($written of ${conn.contentLengthLong} bytes), not kept")
        part.delete()
        return
      }
      if (!part.renameTo(file)) part.delete()
    } catch (e: Exception) {
      // The address holds the sign-in: only the error type goes to the log.
      android.util.Log.w("PsysonicTv", "hot cache fetch failed: ${e.javaClass.simpleName}")
      part.delete()
    } finally {
      conn.disconnect()
    }
  }

  /** Oldest first until the cache fits its limit; the playing and next songs stay. */
  private fun evict(keep: Set<String>) {
    val files = dir?.listFiles()?.filter { it.isFile && !it.name.endsWith(".part") }.orEmpty()
    var total = files.sumOf { it.length() }
    val limit = _limitMb.value.toLong() * 1024 * 1024
    for (f in files.sortedBy { it.lastModified() }) {
      if (total <= limit) break
      if (f.name in keep) continue
      total -= f.length()
      f.delete()
    }
    _usedBytes.value = total
  }

  private fun measure() {
    _usedBytes.value = dir?.listFiles()?.filter { it.isFile }?.sumOf { it.length() } ?: 0L
  }
}
