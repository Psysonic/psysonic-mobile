package dev.psysonic.player

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom

data class TvAlbum(
  val id: String,
  val name: String,
  val artist: String,
  val coverArt: String?,
  val songCount: Int,
  val duration: Double,
  val artistId: String? = null,
  val year: Int? = null,
  val starred: Boolean = false,
  /** The server it comes from when several are browsed; null = the active one. */
  val serverId: String? = null,
) {
  /** Unique across servers (ids of two servers can match). */
  val key get() = "${serverId.orEmpty()}:$id"

  /** The albums page's letter: the one an artist of that name would sit under. */
  val letter: String = tvArtistBucket(name)
}

/** The saved servers by id (the sign-in state), for items that carry another server's id. */
object TvServers {
  @Volatile var byId: Map<String, TvServer> = emptyMap()
}

/** The server [song] plays from, with this one as the active server ([TvRules.songServerId]). */
fun TvServer.forSong(song: TvSong?): TvServer {
  val queue = TvPlayer.currentServer
  val id = TvRules.songServerId(song?.serverId, queue?.id, this.id)
  return when (id) {
    this.id -> this
    queue?.id -> queue
    else -> TvServers.byId[id] ?: this
  }
}

/** The server an item comes from: its own when it carries one, else this one. */
fun TvServer.forItem(serverId: String?): TvServer =
  serverId?.takeIf { it != id }?.let { TvServers.byId[it] } ?: this

data class TvGenre(val name: String, val songCount: Int, val albumCount: Int)

data class TvStation(val id: String, val name: String, val streamUrl: String, val homePage: String?, val coverArt: String?)

data class TvSong(
  val id: String,
  val title: String,
  val artist: String,
  val album: String,
  val albumId: String?,
  val coverArt: String?,
  val duration: Double,
  val suffix: String?,
  val track: Int? = null,
  val starred: Boolean = false,
  /** ReplayGain in dB from the tags, when the server knows them. */
  val gainTrack: Double? = null,
  val gainAlbum: Double? = null,
  val gainPeak: Double? = null,
  /** The server it streams from when it is not the queue's; null = the queue's. */
  val serverId: String? = null,
  /** For the artist's photo behind the full-screen player. */
  val artistId: String? = null,
  /** The single artists, main artist first, when the server names them. */
  val artists: List<String> = emptyList(),
)

/**
 * The few Subsonic calls the TV screens make themselves: the server's own album lists
 * (newest, recent, random: rankings the library index does not keep), popular and similar
 * songs (enrichment the index has no data for), cover and stream addresses. Everything the index has comes through the web side instead (`TvWeb`).
 * Nothing here stores or logs the sign-in.
 */
object TvSubsonic {
  private const val API = "1.16.1"
  private const val CLIENT = "psysonic-tv"

  private fun auth(server: TvServer): String {
    val salt = ByteArray(8).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
    val token = MessageDigest.getInstance("MD5")
      .digest((server.password + salt).toByteArray())
      .joinToString("") { "%02x".format(it) }
    val user = URLEncoder.encode(server.username, "UTF-8")
    return "u=$user&t=$token&s=$salt&v=$API&c=$CLIENT"
  }

  private fun base(server: TvServer): String =
    (if (server.url.startsWith("http")) server.url else "http://${server.url}").trimEnd('/')

  private fun enc(value: String) = URLEncoder.encode(value, "UTF-8")

  /**
   * The libraries browsed per server (the source panel); missing or empty = all. Lists ask
   * the server for these only, as desktop does with `musicFolderId`.
   */
  @Volatile var folders: Map<String, List<String>> = emptyMap()

  /**
   * The servers browsed (source panel), the active one first. With more than one, the lists
   * below ask each and merge the answers; items carry their server.
   */
  @Volatile var browsed: List<TvServer> = emptyList()

  private fun fanOut(server: TvServer): List<TvServer> =
    browsed.takeIf { list -> list.size > 1 && list.any { it.id == server.id } } ?: listOf(server)

  /** True when lists merge several servers: their pages then come one after the other. */
  fun fansOut(server: TvServer): Boolean = fanOut(server).size > 1

  private fun folderQuery(server: TvServer, only: List<String>? = null): String =
    (only ?: folders[server.id].orEmpty()).joinToString("") { "&musicFolderId=${enc(it)}" }

  private suspend fun get(server: TvServer, method: String, query: String): JSONObject = withContext(Dispatchers.IO) {
    val conn = URL("${base(server)}/rest/$method?$query&f=json&${auth(server)}").openConnection() as HttpURLConnection
    try {
      conn.connectTimeout = 8000
      conn.readTimeout = 15000
      val body = conn.inputStream.bufferedReader().use { it.readText() }
      val reply = JSONObject(body).getJSONObject("subsonic-response")
      if (reply.optString("status") != "ok") {
        throw IllegalStateException(reply.optJSONObject("error")?.optString("message") ?: "server error")
      }
      reply
    } finally {
      conn.disconnect()
    }
  }

  /**
   * The queue other devices see and continue (`savePlayQueue`, as desktop and phone keep it).
   * A form POST, so a long queue does not overflow the address; GET when the server refuses it.
   * [positionMs]: where the current song stands.
   */
  suspend fun savePlayQueue(server: TvServer, ids: List<String>, current: String?, positionMs: Long) = withContext(Dispatchers.IO) {
    val body = buildString {
      append(auth(server)).append("&f=json")
      for (id in ids) append("&id=").append(enc(id))
      if (current != null) append("&current=").append(enc(current)).append("&position=").append(positionMs)
    }
    val conn = URL("${base(server)}/rest/savePlayQueue.view").openConnection() as HttpURLConnection
    val posted = try {
      conn.connectTimeout = 8000
      conn.readTimeout = 15000
      conn.requestMethod = "POST"
      conn.doOutput = true
      conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
      conn.outputStream.use { it.write(body.toByteArray()) }
      val reply = JSONObject(conn.inputStream.bufferedReader().use { it.readText() }).getJSONObject("subsonic-response")
      reply.optString("status") == "ok"
    } catch (_: Exception) {
      false
    } finally {
      conn.disconnect()
    }
    if (!posted) get(server, "savePlayQueue.view", body.substringAfter("&f=json").trimStart('&'))
  }

  /** The queue as another device left it (`getPlayQueue`): songs, current song id, position in ms. */
  /** A saved queue; [changedBy]: the client that saved it last (`c`, ours is [CLIENT]). */
  data class SavedQueue(val songs: List<TvSong>, val current: String?, val positionMs: Long, val changedBy: String?) {
    val savedHere: Boolean get() = changedBy == CLIENT
  }

  suspend fun playQueue(server: TvServer): SavedQueue {
    val q = get(server, "getPlayQueue.view", "").optJSONObject("playQueue") ?: return SavedQueue(emptyList(), null, 0L, null)
    return SavedQueue(
      songsOf(q.optJSONArray("entry")),
      q.optString("current").ifEmpty { null },
      q.optLong("position", 0L),
      q.optString("changedBy").ifEmpty { null },
    )
  }

  /**
   * `type`: newest, recent, frequent, random, starred … (`getAlbumList2`). Several servers: the
   * pages merge (A–Z by name, the rankings in turns), [offset] continues the merged list.
   */
  suspend fun albumList(server: TvServer, type: String, size: Int = 20, offset: Int = 0, genre: String? = null): List<TvAlbum> {
    val servers = fanOut(server)
    if (servers.size == 1) return albumListOne(server, type, size, offset, genre)
    val key = "$type|${genre.orEmpty()}|${servers.joinToString(",") { it.id }}|${folders.hashCode()}"
    val pager = synchronized(pagers) {
      pagers[key]?.takeIf { offset > 0 && it.emitted == offset }
        ?: AlbumPager(servers, type, genre).also { pagers[key] = it }
    }
    if (pager.emitted < offset) pager.next(offset - pager.emitted)
    return pager.next(size)
  }

  private val pagers = HashMap<String, AlbumPager>()

  /** Merges several servers' album lists; each server is asked page by page as needed. */
  private class AlbumPager(val servers: List<TvServer>, val type: String, val genre: String?) {
    private val sorted = type.startsWith("alphabetical")
    private val buffers = servers.associate { it.id to ArrayDeque<TvAlbum>() }
    private val offsets = servers.associate { it.id to 0 }.toMutableMap()
    private val done = HashSet<String>()
    private var turn = 0
    @Volatile var emitted = 0

    private suspend fun fill(server: TvServer, chunk: Int) {
      val buffer = buffers.getValue(server.id)
      if (server.id in done || buffer.isNotEmpty()) return
      val page = runCatching { albumListOne(server, type, chunk, offsets.getValue(server.id), genre) }.getOrDefault(emptyList())
      offsets[server.id] = offsets.getValue(server.id) + page.size
      // A short page is the end; random lists are one batch each.
      if (page.size < chunk || type == "random") done += server.id
      buffer.addAll(page)
    }

    suspend fun next(n: Int): List<TvAlbum> {
      val out = ArrayList<TvAlbum>(n)
      val chunk = n.coerceIn(20, 100)
      while (out.size < n) {
        for (s in servers) fill(s, chunk)
        val ready = servers.filter { buffers.getValue(it.id).isNotEmpty() }
        if (ready.isEmpty()) break
        val pick = if (sorted) {
          ready.minBy { tvSortKey(buffers.getValue(it.id).first().name) }
        } else {
          ready[turn++ % ready.size]
        }
        out += buffers.getValue(pick.id).removeFirst()
      }
      emitted += out.size
      return out
    }
  }

  private suspend fun albumListOne(server: TvServer, type: String, size: Int, offset: Int, genre: String?): List<TvAlbum> {
    val tag = server.id.takeIf { browsed.size > 1 }
    val extra = if (genre != null) "&genre=${enc(genre)}" else ""
    val reply = get(server, "getAlbumList2", "type=${enc(type)}&size=$size&offset=$offset$extra${folderQuery(server)}")
    val list = reply.optJSONObject("albumList2")?.optJSONArray("album") ?: return emptyList()
    return List(list.length()) { i ->
      val a = list.getJSONObject(i)
      TvAlbum(
        id = a.getString("id"),
        name = a.optString("name", a.optString("title")),
        artist = a.optString("artist"),
        coverArt = a.optString("coverArt").ifEmpty { null },
        songCount = a.optInt("songCount"),
        duration = a.optDouble("duration", 0.0),
        serverId = tag,
      )
    }
  }

  /** All artists A–Z (`getArtists`); several servers merged back into A–Z, each with its server. */
  suspend fun artists(server: TvServer): List<TvArtist> {
    val servers = fanOut(server)
    if (servers.size == 1) return artistsOne(server)
    return servers.flatMap { s -> runCatching { artistsOne(s) }.getOrDefault(emptyList()).map { it.copy(serverId = s.id) } }
      .sortedWith(compareBy({ TvAlphabet.indexOf(it.letter) }, { it.name.lowercase() }))
  }

  private suspend fun artistsOne(server: TvServer): List<TvArtist> {
    // Several libraries: one answer each, merged (many servers ignore a repeated id here, as
    // desktop notes), back in A–Z order.
    val picked = folders[server.id].orEmpty()
    if (picked.size > 1) {
      val seen = HashSet<String>()
      return picked.flatMap { artistsIn(server, listOf(it)) }
        .filter { seen.add(it.id) }
        .sortedWith(compareBy({ TvAlphabet.indexOf(it.letter) }, { it.name.lowercase() }))
    }
    return artistsIn(server, picked)
  }

  private suspend fun artistsIn(server: TvServer, only: List<String>): List<TvArtist> {
    val root = get(server, "getArtists", folderQuery(server, only).removePrefix("&")).optJSONObject("artists")
    val indexes = root?.optJSONArray("index") ?: return emptyList()
    val articles = root.optString("ignoredArticles").ifEmpty { null }
    val out = ArrayList<TvArtist>()
    for (i in 0 until indexes.length()) {
      val list = indexes.getJSONObject(i).optJSONArray("artist") ?: continue
      for (j in 0 until list.length()) {
        val a = list.getJSONObject(j)
        out.add(
          TvArtist(
            id = a.getString("id"),
            name = a.optString("name"),
            coverArt = a.optString("coverArt").ifEmpty { null },
            albumCount = a.optInt("albumCount"),
            letter = tvArtistBucket(a.optString("name"), articles),
          ),
        )
      }
    }
    return out
  }

  private fun songsOf(list: org.json.JSONArray?): List<TvSong> =
    if (list == null) emptyList() else List(list.length()) { i ->
      val s = list.getJSONObject(i)
      TvSong(
        id = s.getString("id"),
        title = s.optString("title"),
        artist = s.optString("artist"),
        album = s.optString("album"),
        albumId = s.optString("albumId").ifEmpty { null },
        coverArt = s.optString("coverArt").ifEmpty { null },
        duration = s.optDouble("duration", 0.0),
        suffix = s.optString("suffix").ifEmpty { null },
        track = s.optInt("track").takeIf { it > 0 },
        starred = s.has("starred"),
        gainTrack = s.optJSONObject("replayGain")?.takeIf { it.has("trackGain") }?.optDouble("trackGain"),
        gainAlbum = s.optJSONObject("replayGain")?.takeIf { it.has("albumGain") }?.optDouble("albumGain"),
        gainPeak = s.optJSONObject("replayGain")?.takeIf { it.has("trackPeak") }?.optDouble("trackPeak"),
        artistId = s.optString("artistId").ifEmpty { null },
        artists = s.optJSONArray("artists").mapObjects { it.optString("name") }.filter { it.isNotEmpty() },
      )
    }

  /** The genres with their song and album counts (`getGenres`); several servers added up by name. */
  suspend fun genres(server: TvServer): List<TvGenre> {
    val servers = fanOut(server)
    if (servers.size == 1) return genresOne(server)
    return servers.flatMap { runCatching { genresOne(it) }.getOrDefault(emptyList()) }
      .groupBy { it.name }
      .map { (name, list) -> TvGenre(name, list.sumOf { it.songCount }, list.sumOf { it.albumCount }) }
  }

  private suspend fun genresOne(server: TvServer): List<TvGenre> {
    val list = get(server, "getGenres", "").optJSONObject("genres")?.optJSONArray("genre") ?: return emptyList()
    return List(list.length()) { i ->
      val g = list.getJSONObject(i)
      TvGenre(g.optString("value"), g.optInt("songCount"), g.optInt("albumCount"))
    }.filter { it.name.isNotBlank() && it.songCount > 0 }
  }

  /** The server's internet radio stations (`getInternetRadioStations`). */
  suspend fun radioStations(server: TvServer): List<TvStation> {
    val list = get(server, "getInternetRadioStations", "").optJSONObject("internetRadioStations")
      ?.optJSONArray("internetRadioStation") ?: return emptyList()
    return List(list.length()) { i ->
      val s = list.getJSONObject(i)
      TvStation(
        id = s.optString("id"),
        name = s.optString("name").trim(),
        streamUrl = s.optString("streamUrl").trim(),
        homePage = s.optString("homePageUrl").ifEmpty { null },
        coverArt = s.optString("coverArt").ifEmpty { null },
      )
    }.filter { TvRules.webStream(it.streamUrl) }
  }

  /** The server's popular songs of an artist (`getTopSongs`, from Last.fm on Navidrome). */
  suspend fun topSongs(server: TvServer, artist: String, count: Int): List<TvSong> =
    songsOf(get(server, "getTopSongs", "artist=${enc(artist)}&count=$count").optJSONObject("topSongs")?.optJSONArray("song"))

  /** Songs similar to an artist (`getSimilarSongs2`). */
  suspend fun similarSongs(server: TvServer, artistId: String, count: Int): List<TvSong> =
    songsOf(get(server, "getSimilarSongs2", "id=${enc(artistId)}&count=$count").optJSONObject("similarSongs2")?.optJSONArray("song"))

  fun coverUrl(server: TvServer, coverArt: String, size: Int): String =
    "${base(server)}/rest/getCoverArt?id=${enc(coverArt)}&size=$size&${auth(server)}"

  /** `stream.view` like the app: the engine's analysis checks the original by this path. */
  fun streamUrl(server: TvServer, song: TvSong): String =
    "${base(server)}/rest/stream.view?id=${enc(song.id)}&${auth(server)}"
}
