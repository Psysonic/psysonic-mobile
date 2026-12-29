package dev.psysonic.player

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.Surface
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

// ── Stage 2: albums, album (variant 2A), artists, artist page.
// Catalog A–Z and artists come from the local index through the web side (`TvWeb`); the
// server's own rankings (newest, recent, random), top and similar songs straight from it.

/** A page opened on top of the rail page; Back closes it. */
sealed class TvDetail {
  /** [serverId]: the server it comes from when several are browsed; null = the active one. */
  class Album(val id: String, val serverId: String? = null) : TvDetail()

  class Artist(val id: String, val serverId: String? = null) : TvDetail() {
    /** The album card to focus again when coming back from an album. */
    var lastKey: String? = null
  }
}

enum class TvAlbumSort(private val text: () -> String, val serverType: String) {
  AZ({ TvText.sortAz }, "alphabeticalByName"),
  New({ TvText.sortNew }, "newest"),
  Recent({ TvText.sortRecent }, "recent"),
  Random({ TvText.sortRandom }, "random"),
  ;

  /** Read when drawn: a changed language shows at once. */
  val label: String get() = text()
}

/** A grid page's list, scroll position and last opened card, kept while other pages show. */
class TvGridMemory<T> {
  val grid = LazyGridState()
  val items = mutableStateListOf<T>()
  var hasMore by mutableStateOf(true)
  var loading by mutableStateOf(false)
  var lastKey by mutableStateOf<String?>(null)
  var sort by mutableStateOf(TvAlbumSort.AZ)
  var loadedSort: TvAlbumSort? = null
  /** Artists, albums A–Z: the whole list and the chosen letter (`items` holds what the letter lets through). */
  var all by mutableStateOf<List<T>>(emptyList())
  var filter by mutableStateOf(TV_ALL)
  /** Albums A–Z: how far the source has given (the next page starts there), and which source. */
  var fetched = 0
  var fromIndex = false
}

// ── Letter bar (desktop's `ALPHABET`: all, digits, A–Z, everything else)
const val TV_ALL = "ALL"
const val TV_OTHER = "OTHER"
val TvAlphabet = listOf(TV_ALL, "#") + ('A'..'Z').map { it.toString() } + TV_OTHER
private const val DEFAULT_IGNORED_ARTICLES = "The El La Los Las Le Les Os As O A"

/**
 * Sort key for merging A–Z lists of several servers, in Navidrome's order (measured):
 * names starting with a sign first, then digits, then letters; leading articles and accents
 * ignored.
 */
fun tvSortKey(name: String, ignoredArticles: String? = null): String {
  val articles = ignoredArticles?.trim()?.ifEmpty { null } ?: DEFAULT_IGNORED_ARTICLES
  var key = java.text.Normalizer.normalize(name.trim(), java.text.Normalizer.Form.NFD)
    .replace(Regex("\\p{Mn}+"), "").lowercase()
  for (article in articles.split(' ').filter { it.isNotEmpty() }) {
    val prefix = "${article.lowercase()} "
    if (key.startsWith(prefix)) {
      key = key.substring(prefix.length).trimStart()
      break
    }
  }
  val first = key.firstOrNull() ?: return "0"
  val group = when {
    first.isDigit() -> "1"
    first.isLetter() -> "2"
    else -> "0"
  }
  return group + key
}

/** The letter an artist sits under: leading articles skipped, as Navidrome and desktop do. */
fun tvArtistBucket(name: String, ignoredArticles: String? = null): String {
  val articles = ignoredArticles?.trim()?.ifEmpty { null } ?: DEFAULT_IGNORED_ARTICLES
  var key = name.trim()
  for (article in articles.split(' ').filter { it.isNotEmpty() }) {
    val prefix = "$article "
    if (key.length >= prefix.length && key.regionMatches(0, prefix, 0, prefix.length, ignoreCase = true)) {
      key = key.substring(prefix.length).trimStart()
      break
    }
  }
  val first = key.firstOrNull() ?: return TV_OTHER
  if (first in '0'..'9') return "#"
  val up = first.lowercaseChar().uppercaseChar()
  return if (up in 'A'..'Z') up.toString() else TV_OTHER
}

/** What a letter lets through, in the list's order. */
fun <T> tvLetterShown(all: List<T>, filter: String, letterOf: (T) -> String): List<T> =
  if (filter == TV_ALL) all else all.filter { letterOf(it) == filter }

/**
 * A letter can be chosen when it has entries, or while the list still loads (it may get some).
 * The chosen one keeps the focus, also when it ends up empty.
 */
fun tvLetterUsable(count: Int, complete: Boolean, selected: Boolean) = count > 0 || !complete || selected

/** The most albums a Subsonic server gives per page; A–Z loads the whole list in these. */
const val TV_AZ_PAGE = 500

/** One page of the whole A–Z list and where it came from. [done]: nothing comes after it. */
class TvAzPage(val albums: List<TvAlbum>, val fromIndex: Boolean, val done: Boolean)

/**
 * The next page of the A–Z list from [offset]. The server first; the local index only when the
 * server fails on the first page (its order differs, so one list never mixes both). Null: the
 * page failed, the load pauses and the next visit asks again.
 */
suspend fun tvAzPage(
  offset: Int,
  fromIndex: Boolean,
  server: suspend (offset: Int, size: Int) -> List<TvAlbum>,
  index: suspend (offset: Int, size: Int) -> Pair<List<TvAlbum>, Boolean>,
  retryDelayMs: Long = 1000,
): TvAzPage? {
  if (!fromIndex) {
    val page = tvAttempt(retries = 1, retryDelayMs = retryDelayMs) { server(offset, TV_AZ_PAGE) }.getOrNull()
    if (page != null) return TvAzPage(page, fromIndex = false, done = page.size < TV_AZ_PAGE)
    if (offset > 0) return null
  }
  val (page, more) = tvAttempt { index(offset, TV_AZ_PAGE) }.getOrNull() ?: return null
  return TvAzPage(page, fromIndex = true, done = !more || page.isEmpty())
}

/**
 * How many A–Z pages are asked for at once. Measured on a 32-bit projector against Navidrome
 * with a large library: 7.0 s one page at a time, 3.7 s two and 2.2 s four at a time.
 */
const val TV_AZ_SIDE = 4

/**
 * Asks for the A–Z pages from [offset] on, up to [side] at once, and hands each to [take] in the
 * list's order. Ends after the last page, when a page fails (null: the pages after it are
 * dropped, the next visit asks again from there) or when [take] says to stop.
 */
suspend fun tvAzPagesInOrder(
  offset: Int,
  side: Int,
  fetch: suspend (offset: Int) -> TvAzPage?,
  take: (TvAzPage) -> Boolean,
) = coroutineScope {
  val asked = ArrayDeque<Deferred<TvAzPage?>>()
  var next = offset
  fun ask() {
    val at = next
    next += TV_AZ_PAGE
    asked.addLast(async { fetch(at) })
  }
  repeat(side.coerceAtLeast(1)) { ask() }
  try {
    while (true) {
      val page = asked.removeFirst().await() ?: break
      if (!take(page) || page.done) break
      ask()
    }
  } finally {
    asked.forEach { it.cancel() }
  }
}

private const val PAGE = 60
/** Three rows of six; pressing the chip again shuffles a new set. */
private const val RANDOM_SIZE = 18

// ── JSON from the web side
fun tvAlbumOf(o: JSONObject) = TvAlbum(
  id = o.getString("id"),
  name = o.optString("name"),
  artist = o.optString("artist"),
  coverArt = o.optString("coverArt").ifEmpty { null }.takeIf { !o.isNull("coverArt") },
  songCount = o.optInt("songCount"),
  duration = o.optDouble("duration", 0.0),
  artistId = o.optString("artistId").ifEmpty { null }.takeIf { !o.isNull("artistId") },
  year = if (o.isNull("year")) null else o.optInt("year").takeIf { it > 0 },
  starred = o.optBoolean("starred"),
  serverId = o.optString("serverId").ifEmpty { null }.takeIf { !o.isNull("serverId") },
)

fun tvSongOf(o: JSONObject) = TvSong(
  id = o.getString("id"),
  title = o.optString("title"),
  artist = o.optString("artist"),
  album = o.optString("album"),
  albumId = o.optString("albumId").ifEmpty { null }.takeIf { !o.isNull("albumId") },
  coverArt = o.optString("coverArt").ifEmpty { null }.takeIf { !o.isNull("coverArt") },
  duration = o.optDouble("duration", 0.0),
  suffix = o.optString("suffix").ifEmpty { null }.takeIf { !o.isNull("suffix") },
  track = if (o.isNull("track")) null else o.optInt("track").takeIf { it > 0 },
  starred = o.optBoolean("starred"),
  gainTrack = o.optNumber("gainTrack"),
  gainAlbum = o.optNumber("gainAlbum"),
  gainPeak = o.optNumber("gainPeak"),
  serverId = o.optString("serverId").ifEmpty { null }.takeIf { !o.isNull("serverId") },
  artistId = o.optString("artistId").ifEmpty { null }.takeIf { !o.isNull("artistId") },
  artists = o.optJSONArray("artists")?.let { a -> List(a.length()) { a.optString(it) } }.orEmpty(),
)

private fun JSONObject.optNumber(key: String): Double? =
  if (!has(key) || isNull(key)) null else optDouble(key).takeIf { !it.isNaN() }

fun <T> JSONArray?.mapObjects(f: (JSONObject) -> T): List<T> =
  if (this == null) emptyList() else List(length()) { f(getJSONObject(it)) }

suspend fun tvAlbumTracks(web: TvWeb, server: TvServer, albumId: String): List<TvSong> =
  (web.call("albumTracks", JSONObject().put("serverId", server.id).put("albumId", albumId)) as? JSONArray).mapObjects(::tvSongOf)

// ── Albums
@Composable
fun TvAlbumsPage(web: TvWeb, server: TvServer, memory: TvGridMemory<TvAlbum>, onOpen: (TvAlbum) -> Unit) {
  val scope = rememberCoroutineScope()
  val sortFocus = remember { FocusRequester() }
  // The running load: a new sort stops it, so an old page never lands in the new list.
  val running = remember { arrayOfNulls<Job>(1) }

  // A–Z loads the whole list (the letter bar needs every album; the server has no letter
  // filter), page by page, and the grid fills while the rest comes in.
  suspend fun loadAz() {
    val started = System.currentTimeMillis()
    var pages = 0
    suspend fun fetch(offset: Int) = tvAzPage(
      offset,
      memory.fromIndex,
      server = { at, size -> TvSubsonic.albumList(server, TvAlbumSort.AZ.serverType, size, at) },
      index = { at, size ->
        val o = web.call("albums", JSONObject().put("serverId", server.id).put("offset", at).put("size", size)) as? JSONObject
        o?.optJSONArray("albums").mapObjects(::tvAlbumOf) to (o?.optBoolean("hasMore") ?: false)
      },
    )
    // True: go on with the next page.
    fun take(page: TvAzPage): Boolean {
      if (memory.sort != TvAlbumSort.AZ) return false
      pages++
      memory.fetched += page.albums.size
      memory.fromIndex = page.fromIndex
      val known = memory.all.mapTo(HashSet()) { it.key }
      val fresh = page.albums.filter { known.add(it.key) }
      memory.all = memory.all + fresh
      memory.items.addAll(tvLetterShown(fresh, memory.filter) { it.letter })
      memory.hasMore = !page.done
      return memory.hasMore
    }
    if (memory.sort != TvAlbumSort.AZ || !memory.hasMore) return
    // The first page alone, so the grid fills as soon as it can; it also tells where the list
    // comes from. The rest four at a time from one server (the server's answers were 96 % of
    // the time); the local index and several servers merged into one list go one by one.
    if (memory.fetched == 0 && !take(fetch(0) ?: return)) return
    val side = if (memory.fromIndex || TvSubsonic.fansOut(server)) 1 else TV_AZ_SIDE
    tvAzPagesInOrder(memory.fetched, side, fetch = { fetch(it) }, take = { take(it) })
    if (!memory.hasMore) {
      android.util.Log.i(
        "PsysonicTv",
        "albums A–Z: ${memory.all.size} in ${System.currentTimeMillis() - started} ms, $pages pages, $side at a time (index: ${memory.fromIndex})",
      )
    }
  }

  // The rankings page as the grid scrolls.
  suspend fun loadPage(sort: TvAlbumSort) {
    val offset = memory.items.size
    val size = if (sort == TvAlbumSort.Random) RANDOM_SIZE else PAGE
    val page = tvAttempt(retries = 1) { TvSubsonic.albumList(server, sort.serverType, size, offset) }.getOrDefault(emptyList())
    if (sort != memory.sort) return
    val known = memory.items.mapTo(HashSet()) { it.key }
    memory.items.addAll(page.filter { known.add(it.key) })
    memory.hasMore = sort != TvAlbumSort.Random && page.size == size
  }

  fun loadMore() {
    if (memory.loading || !memory.hasMore) return
    memory.loading = true
    val sort = memory.sort
    running[0] = scope.launch {
      // Left while loading: the next visit loads again instead of finding it "busy" forever.
      try {
        if (sort == TvAlbumSort.AZ) loadAz() else loadPage(sort)
      } finally {
        // A load stopped by a new sort leaves the flag to the one that replaced it.
        if (running[0] === currentCoroutineContext()[Job]) memory.loading = false
      }
    }
  }

  fun pick(sort: TvAlbumSort) {
    // Random again: a new set of 18.
    if (sort == memory.sort && memory.loadedSort == sort && sort != TvAlbumSort.Random) return
    running[0]?.cancel()
    memory.sort = sort
    memory.loadedSort = sort
    memory.items.clear()
    memory.all = emptyList()
    memory.filter = TV_ALL
    memory.fetched = 0
    memory.fromIndex = false
    memory.hasMore = true
    memory.loading = false
    memory.lastKey = null
    scope.launch { memory.grid.scrollToItem(0) }
    loadMore()
  }

  fun pickLetter(letter: String) {
    if (letter == memory.filter) return
    memory.filter = letter
    memory.lastKey = null
    memory.items.clear()
    memory.items.addAll(tvLetterShown(memory.all, letter) { it.letter })
    scope.launch { memory.grid.scrollToItem(0) }
  }

  LaunchedEffect(Unit) {
    // Left during the A–Z load: it carries on where it stopped.
    if (memory.loadedSort == null) pick(memory.sort) else if (memory.sort == TvAlbumSort.AZ) loadMore()
  }
  LaunchedEffect(memory) {
    snapshotFlow { memory.grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
      .collect { last -> if (last >= memory.items.size - 18) loadMore() }
  }

  val az = memory.sort == TvAlbumSort.AZ
  val chosenFocus = remember { FocusRequester() }
  val allFocus = remember { FocusRequester() }
  var barHasFocus by remember { mutableStateOf(false) }
  // With a letter chosen, Back first goes up to that letter, then back to all albums.
  BackHandler(enabled = az && memory.filter != TV_ALL) {
    if (!barHasFocus) {
      runCatching { chosenFocus.requestFocus() }
    } else {
      runCatching { allFocus.requestFocus() }
      pickLetter(TV_ALL)
    }
  }
  val counts = remember(memory.all) { memory.all.groupingBy { it.letter }.eachCount() }
  val shownLabel = if (memory.filter == TV_ALL) TvText.allLetters else tvLetterLabel(memory.filter)
  val letter = if (az && memory.all.isNotEmpty()) "$shownLabel · ${TvText.albumCount(memory.items.size)}" else null
  val empty = when {
    memory.loading || (az && memory.hasMore) -> TvText.loading
    az && memory.filter != TV_ALL -> TvText.noAlbums
    else -> TvText.nothingYet
  }

  TvGridPage(
    title = TvText.albums,
    chips = {
      // Coming up from the grid lands on the chosen sort, not the nearest chip (which would
      // switch it, since the sort follows the focus).
      Row(Modifier.focusRestorer(sortFocus).focusGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (sort in TvAlbumSort.entries) {
          val random = sort == TvAlbumSort.Random
          Box(if (sort == memory.sort) Modifier.focusRequester(sortFocus) else Modifier) {
            TvChip(
              sort.label,
              selected = sort == memory.sort,
              selectOnFocus = true,
              focusedLabel = if (random) TvText.reshuffle else null,
              focusedIcon = if (random) TvIconPaths.Refresh else null,
            ) { pick(sort) }
          }
        }
      }
    },
    letter = letter,
    memory = memory,
    keyOf = { it.key },
    empty = empty,
    bar = if (!az || memory.all.isEmpty()) null else {
      {
        Box(Modifier.onFocusChanged { barHasFocus = it.hasFocus }) {
          TvLetterBar(
            memory.filter, counts, memory.all.size, chosenFocus, allFocus,
            complete = !memory.hasMore,
            countText = TvText::albumCount,
            emptyText = TvText.noAlbums,
            onPick = ::pickLetter,
          )
        }
      }
    },
  ) { album, modifier ->
    TvAlbumCard(server, album, modifier) {
      memory.lastKey = album.key
      onOpen(album)
    }
  }
}

// ── Artists
@Composable
fun TvArtistsPage(web: TvWeb, server: TvServer, memory: TvGridMemory<TvArtist>, onOpen: (TvArtist) -> Unit) {
  val scope = rememberCoroutineScope()

  // The letter bar filters like desktop's: only the chosen letter's artists stay in the grid.
  fun show() {
    val f = memory.filter
    memory.items.clear()
    memory.items.addAll(if (f == TV_ALL) memory.all else memory.all.filter { it.letter == f })
  }

  fun pick(letter: String) {
    if (letter == memory.filter) return
    memory.filter = letter
    memory.lastKey = null
    show()
    scope.launch { memory.grid.scrollToItem(0) }
  }

  fun loadMore() {
    if (memory.loading || !memory.hasMore) return
    memory.loading = true
    val offset = memory.all.size
    scope.launch {
      // Left while loading: the next visit loads again instead of finding it "busy" forever.
      try {
        // The server answers the whole list at once; the local index (slow on a weak TV CPU)
        // only steps in when the server cannot be reached.
        val fromServer = if (offset == 0) tvAttempt(retries = 1) { TvSubsonic.artists(server) }.getOrNull() else null
        if (fromServer != null) {
          memory.all = fromServer
          show()
          memory.hasMore = false
          return@launch
        }
        val o = tvAttempt {
          web.call("artists", JSONObject().put("serverId", server.id).put("offset", offset).put("size", PAGE)) as? JSONObject
        }.getOrNull()
        val page = o?.optJSONArray("artists").mapObjects {
          TvArtist(
            id = it.getString("id"),
            name = it.optString("name"),
            coverArt = it.optString("coverArt").ifEmpty { null }.takeIf { _ -> !it.isNull("coverArt") },
            albumCount = it.optInt("albumCount"),
          )
        }
        val known = memory.all.mapTo(HashSet()) { it.key }
        memory.all = memory.all + page.filter { known.add(it.key) }
        show()
        memory.hasMore = (o?.optBoolean("hasMore") ?: false) && page.isNotEmpty()
      } finally {
        memory.loading = false
      }
    }
  }

  LaunchedEffect(Unit) {
    if (memory.loadedSort == null) {
      memory.loadedSort = TvAlbumSort.AZ
      loadMore()
    }
  }
  LaunchedEffect(memory) {
    snapshotFlow { memory.grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
      .collect { last -> if (last >= memory.items.size - 18) loadMore() }
  }
  val chosenFocus = remember { FocusRequester() }
  val allFocus = remember { FocusRequester() }
  var barHasFocus by remember { mutableStateOf(false) }
  // With a letter chosen, Back first goes up to that letter, then back to all artists.
  BackHandler(enabled = memory.filter != TV_ALL) {
    if (!barHasFocus) {
      runCatching { chosenFocus.requestFocus() }
    } else {
      runCatching { allFocus.requestFocus() }
      pick(TV_ALL)
    }
  }

  val counts = remember(memory.all) { memory.all.groupingBy { it.letter }.eachCount() }
  val shownLabel = if (memory.filter == TV_ALL) TvText.allLetters else tvLetterLabel(memory.filter)

  TvGridPage(
    title = TvText.artists,
    chips = {},
    letter = if (memory.all.isEmpty()) null else "$shownLabel · ${TvText.artistCount(memory.items.size)}",
    memory = memory,
    keyOf = { it.key },
    empty = if (memory.loading) TvText.loading else TvText.nothingYet,
    entryFocus = chosenFocus,
    bar = if (memory.all.isEmpty()) null else {
      {
        Box(Modifier.onFocusChanged { barHasFocus = it.hasFocus }) {
          TvLetterBar(
            memory.filter, counts, memory.all.size, chosenFocus, allFocus,
            complete = true,
            countText = TvText::artistCount,
            emptyText = TvText.noArtists,
            onPick = ::pick,
          )
        }
      }
    },
  ) { artist, modifier ->
    TvArtistCard(server, artist, modifier) {
      memory.lastKey = artist.key
      onOpen(artist)
    }
  }
}

private fun tvLetterLabel(key: String) = when (key) {
  TV_ALL -> TvText.allLetters
  TV_OTHER -> TvText.otherLetters
  else -> key
}

/**
 * Alle · # · A–Z · Andere. The letter follows the focus; letters without entries are skipped
 * once the list is [complete] (while it loads, a letter may still get some).
 */
@Composable
private fun TvLetterBar(
  chosen: String,
  counts: Map<String, Int>,
  total: Int,
  chosenFocus: FocusRequester,
  allFocus: FocusRequester,
  complete: Boolean,
  countText: (Int) -> String,
  emptyText: String,
  onPick: (String) -> Unit,
) {
  // Coming up from the grid lands on the chosen letter, not the one above the card.
  Row(
    Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 4.dp, bottom = 2.dp)
      .focusRestorer(chosenFocus).focusGroup(),
    horizontalArrangement = Arrangement.spacedBy(3.dp),
  ) {
    for (key in TvAlphabet) {
      val count = if (key == TV_ALL) total else counts[key] ?: 0
      val wide = key == TV_ALL || key == TV_OTHER
      val weighted = Modifier.weight(if (wide) 2.4f else 1f)
      val base = if (key == TV_ALL) weighted.focusRequester(allFocus) else weighted
      TvLetterKey(
        label = tvLetterLabel(key),
        count = count,
        selected = key == chosen,
        complete = complete,
        countText = countText,
        emptyText = emptyText,
        modifier = if (key == chosen) base.focusRequester(chosenFocus) else base,
      ) { onPick(key) }
    }
  }
}

@Composable
private fun TvLetterKey(
  label: String,
  count: Int,
  selected: Boolean,
  complete: Boolean,
  countText: (Int) -> String,
  emptyText: String,
  modifier: Modifier,
  onClick: () -> Unit,
) {
  val shape = RoundedCornerShape(14.dp)
  var focused by remember { mutableStateOf(false) }
  val pick by rememberUpdatedState(onClick)
  val usable = tvLetterUsable(count, complete, selected)
  val spoken = when {
    count > 0 -> countText(count)
    !complete -> TvText.loading
    else -> emptyText
  }
  LaunchedEffect(focused, selected) {
    if (focused && !selected) {
      delay(250)
      pick()
    }
  }
  Surface(
    onClick = onClick,
    modifier = modifier.height(28.dp)
      .focusProperties { canFocus = usable }
      .onFocusChanged { focused = it.isFocused }
      // TalkBack says which letter is chosen; the colour alone said it before.
      .speaks(label, spoken) { this.selected = selected },
    shape = ClickableShape(14),
    colors = TvFocus.colors(
      container = if (selected) TvColors.Mauve.copy(alpha = 0.22f) else TvColors.Surface0,
      content = when {
        selected -> TvColors.Mauve
        count > 0 -> TvColors.Text
        else -> TvColors.Text.copy(alpha = 0.35f)
      },
    ),
    border = TvFocus.border(shape),
    scale = TvFocus.scale(),
  ) {
    Box(Modifier.fillMaxSize().silent(), contentAlignment = Alignment.Center) {
      TvLabel(label, fontSize = 12.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium, maxLines = 1)
    }
  }
}

data class TvArtist(
  val id: String,
  val name: String,
  val coverArt: String?,
  val albumCount: Int,
  val letter: String = tvArtistBucket(name),
  /** The server it comes from when several are browsed; null = the active one. */
  val serverId: String? = null,
) {
  /** Unique across servers (ids of two servers can match). */
  val key get() = "${serverId.orEmpty()}:$id"
}

/** Title and chips on one line, then six cards per row. The focus comes back to the last card. */
@Composable
fun <T> TvGridPage(
  title: String,
  chips: @Composable () -> Unit,
  letter: String?,
  memory: TvGridMemory<T>,
  keyOf: (T) -> String,
  empty: String,
  bar: (@Composable () -> Unit)? = null,
  /** Where the focus lands on entering the page (the letter bar); a card opened before wins. */
  entryFocus: FocusRequester? = null,
  card: @Composable (T, Modifier) -> Unit,
) {
  val target = remember { FocusRequester() }
  // The list arrives late (a cold index can take seconds): it takes the focus only if the
  // page has none yet, never away from a chip the user is already on.
  var pageHasFocus by remember { mutableStateOf(false) }
  // Opened by the focus resting on its rail entry, the page keeps its first focus for later.
  val entry = LocalTvPageEntry.current
  LaunchedEffect(Unit) {
    snapshotFlow { memory.items.isNotEmpty() }.first { it }
    if (!pageHasFocus) {
      val toBar = entryFocus != null && memory.lastKey == null
      if (!(toBar && entry.focus(entryFocus!!))) entry.focus(target)
    }
  }
  val targetKey = memory.lastKey?.takeIf { key -> memory.items.any { keyOf(it) == key } }
    ?: memory.items.firstOrNull()?.let(keyOf)
  Column(Modifier.fillMaxSize().onFocusChanged { pageHasFocus = it.hasFocus }) {
    Row(
      Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 14.dp, bottom = 4.dp).focusGroup(),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      TvLabel(title, fontSize = 24.sp, fontWeight = FontWeight.SemiBold, fontFamily = TvFonts.Display, color = TvColors.Text, modifier = Modifier.semantics { heading() })
      Spacer(Modifier.weight(1f))
      chips()
      if (letter != null) TvLabel(letter, fontSize = 14.sp, color = TvColors.Overlay2, modifier = Modifier.padding(start = 8.dp))
    }
    bar?.invoke()
    if (memory.items.isEmpty()) {
      TvLabel(empty, fontSize = 13.sp, color = TvColors.Subtext, modifier = Modifier.padding(start = 24.dp, top = 12.dp))
    } else {
      LazyVerticalGrid(
        columns = GridCells.Fixed(6),
        state = memory.grid,
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 27.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
      ) {
        itemsIndexed(memory.items, key = { _, item -> keyOf(item) }) { _, item ->
          Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            card(item, if (keyOf(item) == targetKey) Modifier.focusRequester(target) else Modifier)
          }
        }
      }
    }
  }
}

@Composable
fun TvChip(
  label: String,
  selected: Boolean,
  selectOnFocus: Boolean = false,
  focusedLabel: String? = null,
  focusedIcon: String? = null,
  // What the focus resting on it does; without it the same as OK. A tab row whose OK goes
  // further (into the tab's content) only selects here, so the focus stays on the tab.
  onSelect: (() -> Unit)? = null,
  onClick: () -> Unit,
) {
  val shape = RoundedCornerShape(16.dp)
  var focused by remember { mutableStateOf(false) }
  val pick by rememberUpdatedState(onSelect ?: onClick)
  // A tab or sort follows the focus (a short pause, so passing over it loads nothing).
  LaunchedEffect(focused, selected) {
    if (focused && selectOnFocus && !selected) {
      delay(250)
      pick()
    }
  }
  val swapped = focused && selected && focusedLabel != null
  val shown = if (swapped) focusedLabel!! else label
  Surface(
    onClick = onClick,
    modifier = Modifier.height(30.dp).onFocusChanged { focused = it.isFocused }.speaks(shown) { this.selected = selected },
    shape = ClickableShape(16),
    colors = TvFocus.colors(
      container = if (selected) TvColors.Mauve.copy(alpha = 0.22f) else TvColors.Surface0,
      content = if (selected) TvColors.Mauve else TvColors.Text,
    ),
    border = TvFocus.border(shape),
    scale = TvFocus.scale(),
  ) {
    Row(
      Modifier.fillMaxHeight().silent().padding(horizontal = 14.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      if (swapped && focusedIcon != null) TvIcon(focusedIcon, LocalContentColor.current, size = 14.dp)
      TvLabel(shown, fontSize = 13.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium)
    }
  }
}

@Composable
fun TvArtistCard(server: TvServer, artist: TvArtist, modifier: Modifier, onClick: () -> Unit) {
  val shape = RoundedCornerShape(10.dp)
  Surface(
    onClick = onClick,
    modifier = modifier.width(124.dp).speaks(TvRules.spoken(artist.name, if (artist.albumCount > 0) TvText.albumCount(artist.albumCount) else null)),
    shape = ClickableShape(10),
    colors = TvFocus.colors(),
    border = TvFocus.border(shape),
    scale = TvFocus.scale(),
  ) {
    val focusedLook = LocalContentColor.current == TvColors.Base
    Column(Modifier.silent().padding(6.dp).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp)) {
      TvCover(server.forItem(artist.serverId), artist.coverArt, coverPx(108.dp), CircleShape, null, Modifier.size(108.dp))
      TvLabel(artist.name, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
      // Search answers may come without a count; no "0 albums" then.
      TvLabel(if (artist.albumCount > 0) TvText.albumCount(artist.albumCount) else "", fontSize = 12.sp, maxLines = 1, color = if (focusedLook) TvColors.Surface1 else TvColors.Subtext)
    }
  }
}

// ── Album (variant 2A): cover and buttons on the left, the track list on the right.
@Composable
fun TvAlbumPage(
  web: TvWeb,
  server: TvServer,
  albumId: String,
  player: TvPlayer.State,
  onOpenArtist: (String) -> Unit,
  onOpenPlayer: () -> Unit,
) {
  var album by remember { mutableStateOf<TvAlbum?>(null) }
  val songs = remember { mutableStateListOf<TvSong>() }
  var failed by remember { mutableStateOf(false) }
  val scope = rememberCoroutineScope()
  val playFocus = remember { FocusRequester() }

  LaunchedEffect(albumId) {
    val o = tvAttempt { web.call("album", JSONObject().put("serverId", server.id).put("albumId", albumId)) as? JSONObject }.getOrNull()
    if (o == null) {
      failed = true
      return@LaunchedEffect
    }
    album = tvAlbumOf(o.getJSONObject("album"))
    songs.clear()
    songs.addAll(o.optJSONArray("songs").mapObjects(::tvSongOf))
  }
  LaunchedEffect(album != null) { if (album != null) focusWhenReady(playFocus) }

  // Fixed paths between the two halves: Right from the buttons enters the
  // list on track 1 (or the playing one; later the last one chosen), never on the track that
  // happens to sit beside the button. Left and Back from any track go to Play, not the rail.
  val listFocus = remember { FocusRequester() }
  val entryFocus = remember { FocusRequester() }
  var inList by remember { mutableStateOf(false) }
  BackHandler(enabled = inList) { playFocus.requestFocus() }

  val a = album
  if (a == null) {
    TvLabel(if (failed) TvText.nothingYet else TvText.loading, fontSize = 13.sp, color = TvColors.Subtext, modifier = Modifier.padding(24.dp))
    return
  }
  Row(Modifier.fillMaxSize().padding(start = 24.dp, end = 24.dp, top = 20.dp), horizontalArrangement = Arrangement.spacedBy(32.dp)) {
    Column(Modifier.width(208.dp).focusGroup(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
      TvCover(server, a.coverArt, coverPx(208.dp), RoundedCornerShape(10.dp), a.name, Modifier.size(208.dp))
      Spacer(Modifier.height(4.dp))
      TvLabel(a.name, fontSize = 17.sp, lineHeight = 21.sp, fontWeight = FontWeight.SemiBold, fontFamily = TvFonts.Display, color = TvColors.Text, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.semantics { heading() })
      tvAlbumMeta(a.artist, a.year, TvText.tracks(songs.size), TvText.minutes(songs.sumOf { it.duration })).forEach { line ->
        TvLabel(line, fontSize = 12.sp, color = TvColors.Subtext, maxLines = 1, overflow = TextOverflow.Ellipsis)
      }
      Spacer(Modifier.height(6.dp))
      // The album's own buttons stay the same whatever plays (draft B); what
      // plays is controlled in the "Jetzt läuft" bar below them.
      // One row of icons: Play is the mauve one, the artist sits next to the
      // heart. No words, so the row fits in every language; TalkBack reads each button's name.
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TvRoundButton(TvText.play, TvIconPaths.Play, Modifier.focusRequester(playFocus), filledIcon = true, accent = true) { TvPlayer.playQueue(server, songs.toList(), source = TvPlayer.Source("album", a.id, a.name)) }
        TvRoundButton(TvText.shuffle, TvIconPaths.Shuffle) { TvPlayer.playQueue(server, songs.shuffled()) }
        TvRoundButton(
          if (a.starred) TvText.unfavorite else TvText.favorite,
          TvIconPaths.Favorites,
          if (a.artistId == null) Modifier.focusProperties { right = listFocus } else Modifier,
          filledIcon = a.starred,
        ) {
          val next = !a.starred
          album = a.copy(starred = next)
          scope.launch {
            val ok = tvAttempt { web.call("setAlbumStarred", JSONObject().put("serverId", server.id).put("albumId", a.id).put("starred", next)) }.isSuccess
            if (!ok) album = album?.copy(starred = !next)
          }
        }
        if (a.artistId != null) {
          TvRoundButton(TvText.toArtist, TvIconPaths.Artists, Modifier.focusProperties { right = listFocus }) { onOpenArtist(a.artistId) }
        }
      }
      val playOn by TvHubBridge.playOn.collectAsState()
      tvNowBarOf(player.current, player.playing, playOn)?.let { bar ->
        Spacer(Modifier.height(4.dp))
        TvNowBarView(
          bar,
          right = listFocus,
          onAction = { action ->
            if (bar is TvNowBar.Elsewhere) {
              scope.launch { tvAttempt { web.call("hubRemote", JSONObject().put("action", action.hub)) } }
            } else when (action) {
              TvNowAction.Previous -> TvPlayer.previous()
              TvNowAction.Toggle -> TvPlayer.toggle()
              TvNowAction.Next -> TvPlayer.next()
            }
          },
          onOpenPlayer = onOpenPlayer,
        )
      }
    }
    val entryIndex = songs.indexOfFirst { it.id == player.current?.id }.coerceAtLeast(0)
    LazyColumn(
      Modifier
        .weight(1f)
        .fillMaxHeight()
        .onFocusChanged { inList = it.hasFocus }
        .focusRequester(listFocus)
        .focusRestorer(entryFocus),
      contentPadding = PaddingValues(bottom = 27.dp),
      verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
      itemsIndexed(songs, key = { i, s -> "${s.id}-$i" }) { index, song ->
        TvTrackRow(
          number = (song.track ?: (index + 1)).toString(),
          title = song.title,
          duration = song.duration,
          playing = player.current?.id == song.id,
          modifier = Modifier
            .then(if (index == entryIndex) Modifier.focusRequester(entryFocus) else Modifier)
            .focusProperties { left = playFocus },
        ) { TvPlayer.playQueue(server, songs.toList(), index, source = TvPlayer.Source("album", a.id, a.name)) }
      }
    }
  }
}

// ── Artist page: buttons, the albums as a row, then popular songs.
@Composable
fun TvArtistPage(web: TvWeb, server: TvServer, detail: TvDetail.Artist, player: TvPlayer.State, onOpenAlbum: (TvAlbum) -> Unit) {
  var name by remember { mutableStateOf<String?>(null) }
  val albums = remember { mutableStateListOf<TvAlbum>() }
  val top = remember { mutableStateListOf<TvSong>() }
  var failed by remember { mutableStateOf(false) }
  var busy by remember { mutableStateOf(false) }
  val scope = rememberCoroutineScope()
  val firstFocus = remember { FocusRequester() }
  val albumFocus = remember { FocusRequester() }

  LaunchedEffect(detail.id) {
    val o = tvAttempt { web.call("artist", JSONObject().put("serverId", server.id).put("artistId", detail.id)) as? JSONObject }.getOrNull()
    if (o == null) {
      failed = true
      return@LaunchedEffect
    }
    albums.clear()
    albums.addAll(o.optJSONArray("albums").mapObjects(::tvAlbumOf).sortedByDescending { it.year ?: 0 })
    name = o.optString("name")
    top.clear()
    top.addAll(tvAttempt { TvSubsonic.topSongs(server, o.optString("name"), 5) }.getOrDefault(emptyList()))
  }
  LaunchedEffect(name != null) {
    if (name == null) return@LaunchedEffect
    focusWhenReady(if (detail.lastKey != null && albums.any { it.id == detail.lastKey }) albumFocus else firstFocus)
  }

  fun playAll(shuffle: Boolean) {
    if (busy) return
    busy = true
    scope.launch {
      val all = mutableListOf<TvSong>()
      for (album in albums.take(30)) all += tvAttempt { tvAlbumTracks(web, server, album.id) }.getOrDefault(emptyList())
      if (all.isNotEmpty()) TvPlayer.playQueue(server, if (shuffle) all.shuffled() else all)
      busy = false
    }
  }

  val n = name
  if (n == null) {
    TvLabel(if (failed) TvText.nothingYet else TvText.loading, fontSize = 13.sp, color = TvColors.Subtext, modifier = Modifier.padding(24.dp))
    return
  }
  // Whether the artist is kept from the scrobble services and the hub; null until known.
  var excluded by remember(n) { mutableStateOf<Boolean?>(null) }
  var excludedHint by remember { mutableStateOf("") }
  var hintShown by remember { mutableStateOf(false) }
  LaunchedEffect(n) { excluded = runCatching { web.call("isExcluded", JSONObject().put("name", n)) == true }.getOrNull() }
  LaunchedEffect(excluded, hintShown) {
    if (!hintShown) return@LaunchedEffect
    delay(TvRules.EXIT_HINT_MS)
    hintShown = false
  }
  fun exclude(next: Boolean) {
    scope.launch {
      runCatching { web.call("setExcluded", JSONObject().put("name", n).put("excluded", next)) }.onSuccess {
        excluded = next
        excludedHint = if (next) TvText.dontScrobbleDone(n) else TvText.scrobbleAgainDone(n)
        hintShown = true
      }
    }
  }
  Box(Modifier.fillMaxSize()) {
    LazyColumn(
      Modifier.fillMaxSize(),
      contentPadding = PaddingValues(top = 14.dp, bottom = 27.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      item {
        TvLabel(n, fontSize = 24.sp, fontWeight = FontWeight.SemiBold, fontFamily = TvFonts.Display, color = TvColors.Text, modifier = Modifier.padding(start = 24.dp).semantics { heading() })
      }
      item {
        Row(Modifier.padding(horizontal = 24.dp).focusGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          TvPill(TvText.playAll, TvIconPaths.Play, Modifier.focusRequester(firstFocus), filledIcon = true) { playAll(false) }
          TvPill(TvText.shuffle, TvIconPaths.Shuffle, Modifier) { playAll(true) }
          TvPill(TvText.similar, TvIconPaths.Radio, Modifier) {
            scope.launch {
              val songs = tvAttempt { TvSubsonic.similarSongs(server, detail.id, 50) }.getOrDefault(emptyList())
              if (songs.isNotEmpty()) TvPlayer.playQueue(server, songs)
            }
          }
          excluded?.let { out ->
            TvPill(if (out) TvText.scrobbleAgain else TvText.dontScrobble, TvIconPaths.Ban, Modifier) { exclude(!out) }
          }
        }
      }
      if (albums.isNotEmpty()) {
        item { TvSectionTitle(TvText.albums) }
        item {
          val targetKey = detail.lastKey?.takeIf { key -> albums.any { it.id == key } } ?: albums.first().id
          LazyRow(
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
          ) {
            itemsIndexed(albums, key = { _, a -> a.id }) { _, album ->
              TvAlbumCard(server, album, if (album.id == targetKey) Modifier.focusRequester(albumFocus) else Modifier, subtitle = album.year?.toString() ?: "") {
                detail.lastKey = album.id
                onOpenAlbum(album)
              }
            }
          }
        }
      }
      if (top.isNotEmpty()) {
        item { TvSectionTitle(TvText.popular) }
        itemsIndexed(top, key = { i, s -> "top-${s.id}-$i" }) { index, song ->
          Box(Modifier.padding(horizontal = 24.dp)) {
            TvTrackRow(
              number = (index + 1).toString(),
              title = song.title,
              duration = song.duration,
              playing = player.current?.id == song.id,
              modifier = Modifier.focusProperties { left = firstFocus },
            ) { TvPlayer.playQueue(server, top.toList(), index) }
          }
        }
      }
    }
    TvHintPill(excludedHint, visible = hintShown, modifier = Modifier.align(Alignment.BottomCenter))
  }
}

@Composable
fun TvSectionTitle(text: String) {
  TvLabel(
    text.uppercase(),
    fontSize = 12.sp,
    fontWeight = FontWeight.SemiBold,
    letterSpacing = 1.2.sp,
    color = TvColors.Subtext,
    modifier = Modifier.padding(start = 24.dp, top = 6.dp).semantics { heading() },
  )
}

@Composable
fun TvTrackRow(
  number: String,
  title: String,
  duration: Double,
  playing: Boolean,
  modifier: Modifier = Modifier,
  detail: String? = null,
  onClick: () -> Unit,
) {
  val shape = RoundedCornerShape(8.dp)
  Surface(
    onClick = onClick,
    // Number, title, album and length are all read; the playing song says so, not only by its colour.
    modifier = modifier.fillMaxWidth().height(36.dp)
      .speaks(TvRules.spoken(number, title, detail, clock(duration)), if (playing) TvText.nowPlaying else null),
    shape = ClickableShape(8),
    colors = TvFocus.colors(),
    border = TvFocus.border(shape),
    scale = ClickableSurfaceScaleNone(),
  ) {
    val focusedLook = LocalContentColor.current == TvColors.Base
    val dim = if (focusedLook) TvColors.Surface1 else TvColors.Overlay2
    Row(Modifier.fillMaxSize().silent().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
      TvLabel(number, fontSize = 13.sp, color = dim, textAlign = TextAlign.End, modifier = Modifier.width(24.dp))
      TvLabel(
        title,
        fontSize = 14.sp,
        fontWeight = if (playing) FontWeight.SemiBold else FontWeight.Normal,
        color = if (playing) (if (focusedLook) TvColors.MauveDeep else TvColors.Mauve) else LocalContentColor.current,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.weight(1f),
      )
      // Songs from several albums (search, favorites, playlists) say whose they are.
      if (detail != null) {
        TvLabel(detail, fontSize = 13.sp, color = dim, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(0.8f))
      }
      TvLabel(clock(duration), fontSize = 13.sp, color = dim)
    }
  }
}

/**
 * The lines under an album's title:
 * the artist on its own line, then year, tracks and length. No part is ever split, a long
 * artist name is cut at the end of its line instead.
 */
fun tvAlbumMeta(artist: String, year: Int?, tracks: String, minutes: String): List<String> {
  val details = listOfNotNull(year?.toString(), tracks, minutes).filter { it.isNotEmpty() }.joinToString(" · ") { it.replace(' ', ' ') }
  return listOf(artist, details).filter { it.isNotEmpty() }
}

/** A labelled button: icon and text in a pill. */
@Composable
fun TvPill(label: String, icon: String, modifier: Modifier, filledIcon: Boolean = false, onClick: () -> Unit) {
  val shape = RoundedCornerShape(18.dp)
  Surface(
    onClick = onClick,
    modifier = modifier.height(36.dp).speaks(label),
    shape = ClickableShape(18),
    colors = TvFocus.colors(container = TvColors.Surface0),
    border = TvFocus.border(shape),
    scale = TvFocus.scale(),
  ) {
    Row(Modifier.fillMaxHeight().silent().padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
      TvIcon(icon, tint = LocalContentColor.current, size = 16.dp, filled = filledIcon)
      TvLabel(label, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
  }
}

/** An icon-only round button; its name is read out by the screen reader. [accent]: the page's main action, in mauve. */
@Composable
fun TvRoundButton(label: String, icon: String, modifier: Modifier = Modifier, filledIcon: Boolean = false, accent: Boolean = false, onClick: () -> Unit) {
  Surface(
    onClick = onClick,
    modifier = modifier.size(TvButtonSize.round).speaks(label),
    shape = ClickableShape(18),
    colors = when {
      accent -> TvFocus.colors(container = TvColors.Accent, content = TvColors.OnAccent)
      else -> TvFocus.colors(container = TvColors.Surface0, content = if (filledIcon) TvColors.Mauve else TvColors.Text)
    },
    border = if (accent) TvFocus.ring(CircleShape) else TvFocus.border(CircleShape),
    scale = TvFocus.scale(),
  ) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
      TvIcon(icon, tint = LocalContentColor.current, size = 16.dp, filled = filledIcon)
    }
  }
}

@Composable
private fun ClickableSurfaceScaleNone() = androidx.tv.material3.ClickableSurfaceDefaults.scale(focusedScale = 1f)
