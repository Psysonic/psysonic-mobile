package dev.psysonic.player

import android.provider.Settings
import androidx.compose.animation.core.spring
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.alpha
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.onPreviewKeyEvent
import android.view.KeyEvent
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.foundation.focusable
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.Surface
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.isActive
import org.json.JSONArray
import org.json.JSONObject

// The label is read when drawn, so a changed language reaches the rail at once (an enum's
// arguments are evaluated only once).
enum class TvPage(private val text: () -> String, val icon: String) {
  Start({ TvText.start }, TvIconPaths.Start),
  Search({ TvText.search }, TvIconPaths.Search),
  NowPlaying({ TvText.nowPlaying }, TvIconPaths.Now),
  RandomMix({ TvText.randomMix }, TvIconPaths.Shuffle),
  Lucky({ TvText.luckyMix }, TvIconPaths.Lucky),
  New({ TvText.newReleases }, TvIconPaths.Fresh),
  Favorites({ TvText.favorites }, TvIconPaths.Favorites),
  Albums({ TvText.albums }, TvIconPaths.Albums),
  Artists({ TvText.artists }, TvIconPaths.Artists),
  Genres({ TvText.genres }, TvIconPaths.Genres),
  Playlists({ TvText.playlists }, TvIconPaths.Playlists),
  Radio({ TvText.radio }, TvIconPaths.Radio),
  Settings({ TvText.settings }, TvIconPaths.Settings),
  ;

  val label: String get() = text()
}

private val RailClosed = 56.dp
internal val RailOpen = 210.dp

/**
 * The rail's measures (as drafted): logo, the Search and Settings tiles, the
 * entries and the now-playing block fit on a 540 dp screen without scrolling (TvRailTest).
 */
object TvRail {
  val header = 36.dp
  val padding = 14.dp
  val tile = 32.dp
  val tileGap = 9.dp
  val tilesTop = 6.dp
  val tilesBottom = 10.dp
  val gap = 2.dp
  val itemHeight = 29.dp
  /** The open rail's now-playing block: heading, song line and the buttons (TvNowBarView). */
  val nowBlock = 108.dp
  val nowGap = 6.dp
  /** Left and right of the rail's content. */
  val side = 12.dp
  /** Inside the now-playing block, and between its buttons: closer than elsewhere to fit. */
  val nowPadding = 8.dp
  val nowButtonGap = 4.dp

  /** The open rail's height with [entries] entries and the now-playing block. */
  fun height(entries: Int) =
    padding * 2 + header + tilesTop + tile + tilesBottom + itemHeight * entries + gap * (entries - 1) + nowGap + nowBlock
}

/** Signed in: the rail on the left, the chosen page beside it. */
@Composable
fun TvHome(web: TvWeb, server: TvServer) {
  // While music plays the screen stays on, whatever page is in front;
  // a station counts as music too.
  val hostView = LocalView.current
  LaunchedEffect(hostView) {
    combine(TvPlayer.state.map { it.playing }, TvRadio.current.map { it != null }) { song, radio -> song || radio }
      .distinctUntilChanged()
      .collect { hostView.keepScreenOn = it }
  }
  DisposableEffect(hostView) { onDispose { hostView.keepScreenOn = false } }
  var page by remember { mutableStateOf(TvPage.Start) }
  var railOpen by remember { mutableStateOf(false) }
  // A page the rail opened because the focus rested on its entry: the focus stays in the rail
  // until the user steps in (Right or OK). Any other way of opening a page takes the focus.
  var dwelled by remember { mutableStateOf<TvPage?>(null) }
  val pageEntry = remember(page, dwelled) { TvPageEntry(takeFocus = dwelled != page) }
  val railLayout by TvLook.rail.collectAsState()
  val playOn by TvHubBridge.playOn.collectAsState()
  val focusManager = LocalFocusManager.current
  // The player opened from a page (Play on a playlist): Back returns there, not to the start page.
  var playerFrom by remember { mutableStateOf<TvPage?>(null) }
  var playerOverDetail by remember { mutableStateOf(false) }
  // Lucky Mix needs AudioMuse on the server, as on desktop: without it the rail leaves it out.
  var luckyAvailable by remember { mutableStateOf(false) }
  /** While a Lucky Mix is put together (or failed): the player page says so. */
  var luckyNote by remember { mutableStateOf<String?>(null) }
  val player by TvPlayer.state.collectAsState()
  // A failure note goes by itself after a moment, or when something starts playing.
  LaunchedEffect(luckyNote, player.current?.id) {
    if (luckyNote != TvText.luckyMixFailed) return@LaunchedEffect
    if (player.current != null) {
      luckyNote = null
      return@LaunchedEffect
    }
    delay(LUCKY_FAILED_SHOWN_MS)
    if (luckyNote == TvText.luckyMixFailed) luckyNote = null
  }
  val radioLost by TvRadio.lost.collectAsState()
  var radioLostShown by remember { mutableStateOf(false) }
  LaunchedEffect(radioLost) {
    // Only a fresh loss: the page coming back shows no old one.
    if (System.currentTimeMillis() - radioLost > RADIO_LOST_SHOWN_MS) return@LaunchedEffect
    radioLostShown = true
    delay(RADIO_LOST_SHOWN_MS)
    radioLostShown = false
  }
  val scope = rememberCoroutineScope()

  // Pages opened from a page (album, artist) stack up; the lists keep their place meanwhile.
  val details = remember { mutableStateListOf<TvDetail>() }
  // The libraries browsed (source panel). A changed choice starts the lists afresh.
  var source by remember { mutableStateOf<TvSource?>(null) }
  var sourceOpen by remember { mutableStateOf(false) }
  var addingServer by remember { mutableStateOf(false) }
  var scopeKey by remember { mutableStateOf("") }
  val sourceChipFocus = remember { FocusRequester() }
  // The start page keeps its memory when the first choice arrives after a cold start (else the
  // continue row would empty for a moment and drop the focus to the rail); only a changed
  // choice starts it afresh. Its album rows load again for the choice (`listsScope`).
  var startKey by remember { mutableStateOf(0) }
  val startMemory = remember(startKey) { TvStartMemory() }
  val albumsMemory = remember(scopeKey) { TvGridMemory<TvAlbum>() }
  val artistsMemory = remember(scopeKey) { TvGridMemory<TvArtist>() }
  val searchMemory = remember(scopeKey) { TvSearchMemory() }
  val favoritesMemory = remember(scopeKey) { TvFavoritesMemory() }
  val playlistsMemory = remember { TvPlaylistsMemory() }
  val newMemory = remember(scopeKey) { TvGridMemory<TvAlbum>() }
  val genresMemory = remember(scopeKey) { TvGenresMemory() }
  val randomMixMemory = remember(scopeKey) { TvRandomMixMemory() }
  // Stations belong to the active server: another server lists its own.
  val radioMemory = remember(server.id) { TvRadioMemory() }

  // The queue picks transition and ReplayGain per song from these; the settings page keeps them current.
  LaunchedEffect(Unit) {
    TvPlayer.planner = { args -> web.call("autodjPlan", args) as? JSONObject }
    TvPlayer.resumeSink = { name, args -> web.call(name, args) }
    TvPlayer.aheadSink = { args -> web.call("analyzeAhead", args) }
    TvPlayer.playedSink = { args -> web.call("played", args) }
    TvPlayer.listenedSink = { args -> web.call("listened", args) }
    // Queue and radio never play at once: the queue starting stops the station.
    TvPlayer.beforePlay = { if (TvRadio.current.value != null) scope.launch { TvRadio.stop(web) } }
    runCatching { TvPlayer.applySettings(web.call("settings") as? JSONObject) }
  }
  // The queue another device left on the server, whenever nothing plays here (desktop's idle
  // pull): at start and then every minute, so the TV picks up where the phone stopped.
  fun applySource(next: TvSource?) {
    source = next
    if (next == null) return
    TvSubsonic.folders = next.groups.associate { it.serverId to it.scope }
    // The active server first; a browsed server not (yet) in the sign-in state is left out.
    TvSubsonic.browsed = next.groups.mapNotNull { g -> if (g.serverId == server.id) server else TvServers.byId[g.serverId] }
    if (scopeKey.isNotEmpty() && scopeKey != next.key) startKey++
    scopeKey = next.key
    startMemory.listsScope = next.key
  }
  LaunchedEffect(server.id) {
    applySource(TvSource.of(runCatching { web.call("sourceState") }.getOrNull()))
  }
  LaunchedEffect(server.id, scopeKey) {
    luckyAvailable = runCatching { web.call("luckyMixAvailable", JSONObject().put("serverId", server.id)) == true }.getOrDefault(false)
  }
  LaunchedEffect(server.id) {
    while (true) {
      TvPlayer.adoptServerQueue(server)
      delay(60_000)
    }
  }

  // Back on a page moves the focus into the rail first (5.8), from the rail to the start
  // page; on the start page with the rail open the activity's own Back (TvNative) sends the
  // app to the background, playback goes on. Back anywhere in the start page's rows opens the
  // rail at once, instead of scrolling all the way back to the left.
  val railFocus = remember { FocusRequester() }
  // The card the page last had the focus on, per page and level (5.4).
  val pageFocus = remember(page, details.size) { TvFocusReturn(TvFocusMemory(), FocusRequester()) }
  val backStep = TvRules.backStep(page, railOpen, playerFrom)
  BackHandler(enabled = details.isEmpty() && backStep != null) {
    when (val step = backStep) {
      // The open page's entry may be hidden in the rail: then the rail's first entry.
      TvBack.Rail -> if (!runCatching { railFocus.requestFocus() }.getOrDefault(false)) focusManager.moveFocus(FocusDirection.Left)
      is TvBack.Page -> {
        page = step.page
        playerFrom = null
      }
      null -> {}
    }
  }
  // Back on an opened album or artist: one level up, the focus back on the card it came from.
  BackHandler(enabled = details.isNotEmpty()) { details.removeAt(details.lastIndex) }
  BackHandler(enabled = playerOverDetail) { playerOverDetail = false }

  /**
   * Lucky Mix as on desktop: the player opens at once, the first song plays as soon as it is
   * picked, the rest of the 50 follows into the queue.
   */
  fun startLucky() {
    if (luckyNote == TvText.luckyMixBuilding) return
    luckyNote = TvText.luckyMixBuilding
    scope.launch {
      val started = tvAttempt { web.call("luckyMixStart", JSONObject().put("serverId", server.id)) as? JSONObject }.getOrNull()
      val first = started?.optJSONObject("first")
      if (started == null || first == null) {
        android.util.Log.w("PsysonicTv", "lucky mix failed: ${started?.optString("failed") ?: "no answer"}")
        luckyNote = TvText.luckyMixFailed
        return@launch
      }
      TvPlayer.playQueue(server, listOf(tvSongOf(first)))
      luckyNote = null
      val rest = tvAttempt {
        (web.call("luckyMixFill", JSONObject().put("runId", started.optInt("runId"))) as? JSONArray).mapObjects(::tvSongOf)
      }.getOrDefault(emptyList())
      // Only if the mix is still what plays (not replaced by another pick meanwhile).
      if (TvPlayer.state.value.queue.firstOrNull()?.id == first.optString("id")) TvPlayer.append(rest)
    }
  }

  /** A page from the rail: by OK it takes the focus, by the focus resting on its entry it does not. */
  fun open(next: TvPage, takeFocus: Boolean) {
    details.clear()
    playerOverDetail = false
    playerFrom = null
    dwelled = if (takeFocus) null else next
    if (next == TvPage.Lucky) {
      startLucky()
      page = TvPage.NowPlaying
    } else {
      luckyNote = null
      page = next
    }
  }

  /**
   * A "continue listening" point: its list again, from the song and second it stood at.
   * [then] runs once the list plays (the start page opens the player there).
   */
  fun resume(point: TvResumePoint, then: () -> Unit = {}) {
    scope.launch {
      val songs = runCatching {
        if (point.kind == "album") {
          tvAlbumTracks(web, server, point.id)
        } else {
          (web.call("playlist", JSONObject().put("serverId", server.id).put("playlistId", point.id)) as? JSONArray).mapObjects(::tvSongOf)
        }
      }.getOrNull().orEmpty()
      if (songs.isEmpty()) return@launch
      val byId = songs.indexOfFirst { it.id == point.trackId }
      val index = if (byId >= 0) byId else point.trackIndex.coerceIn(0, songs.lastIndex)
      val at = if (byId >= 0 || songs[index].id == point.trackId) point.positionSec else 0.0
      TvPlayer.playQueue(server, songs, index, source = TvPlayer.Source(point.kind, point.id, point.name), startSecs = at)
      then()
    }
  }

  Box(Modifier.fillMaxSize().background(TvColors.Base)) {
    // From the rail to the right the focus returns to the card it came from (5.4).
    // In the page, the focus is the user's again: what opens next takes the focus as usual.
    Box(Modifier.fillMaxSize().padding(start = RailClosed).onFocusChanged { if (it.hasFocus) dwelled = null }) {
      CompositionLocalProvider(LocalTvFocusReturn provides pageFocus, LocalTvPageEntry provides pageEntry) {
      val detail = details.lastOrNull()
      // From the player to the song's artist or album: the page opens over it, Back returns.
      val openArtistFromPlayer: (String, String) -> Unit = { id, serverId ->
        playerOverDetail = false
        details.add(TvDetail.Artist(id, serverId))
      }
      val openAlbumFromPlayer: (String, String) -> Unit = { id, serverId ->
        playerOverDetail = false
        details.add(TvDetail.Album(id, serverId))
      }
      if (detail != null && playerOverDetail) {
        // Opened from an album: the player on top, Back returns to the album.
        TvNowPlaying(web, server, player, openArtistFromPlayer, openAlbumFromPlayer)
      } else if (detail != null) {
        key(detail) {
          when (detail) {
            is TvDetail.Album -> {
              val at = server.forItem(detail.serverId)
              TvAlbumPage(
                web, at, detail.id, player,
                onOpenArtist = { details.add(TvDetail.Artist(it, detail.serverId)) },
                onOpenPlayer = { playerOverDetail = true },
              )
            }
            is TvDetail.Artist -> {
              val at = server.forItem(detail.serverId)
              TvArtistPage(web, at, detail, player, onOpenAlbum = { details.add(TvDetail.Album(it.id, detail.serverId)) })
            }
          }
        }
      } else {
        when (page) {
          TvPage.Start -> TvStart(
            server,
            player,
            startMemory,
            web,
            source = source?.takeIf { it.worthShowing },
            sourceChipFocus = sourceChipFocus,
            onOpenSource = { sourceOpen = true },
            // A continue card plays its list and opens the player, like the card of what plays.
            onResume = { point -> resume(point) { page = TvPage.NowPlaying } },
            onOpenAlbum = { details.add(TvDetail.Album(it.id, it.serverId)) },
            onOpenPlayer = { page = TvPage.NowPlaying },
          )
          TvPage.NowPlaying -> {
            val note = luckyNote
            // A failed mix says so while nothing plays; it never hides a song that does.
            val showNote = note != null && TvRules.showLuckyNote(
              building = note == TvText.luckyMixBuilding,
              failed = note == TvText.luckyMixFailed,
              hasSong = player.current != null,
            )
            if (showNote) TvCenteredNote(note!!) else TvNowPlaying(web, server, player, openArtistFromPlayer, openAlbumFromPlayer)
          }
          TvPage.Albums -> TvAlbumsPage(web, server, albumsMemory, onOpen = { details.add(TvDetail.Album(it.id, it.serverId)) })
          TvPage.Settings -> TvSettingsPage(web, server)
          TvPage.Artists -> TvArtistsPage(web, server, artistsMemory, onOpen = { details.add(TvDetail.Artist(it.id, it.serverId)) })
          TvPage.Search -> TvSearchPage(
            web, server, player, searchMemory,
            onOpenAlbum = { details.add(TvDetail.Album(it.id, it.serverId)) },
            onOpenArtist = { details.add(TvDetail.Artist(it.id, it.serverId)) },
          )
          TvPage.Favorites -> TvFavoritesPage(
            web, server, player, favoritesMemory,
            onOpenAlbum = { details.add(TvDetail.Album(it.id, it.serverId)) },
            onOpenArtist = { details.add(TvDetail.Artist(it.id, it.serverId)) },
          )
          TvPage.Playlists -> TvPlaylistsPage(web, server, player, playlistsMemory, onOpenPlayer = {
            playerFrom = TvPage.Playlists
            page = TvPage.NowPlaying
          })
          TvPage.New -> TvNewPage(server, newMemory, onOpen = { details.add(TvDetail.Album(it.id, it.serverId)) })
          TvPage.Genres -> TvGenresPage(
            web, server, genresMemory,
            onOpenAlbum = { details.add(TvDetail.Album(it.id, it.serverId)) },
            onOpenPlayer = {
              playerFrom = TvPage.Genres
              page = TvPage.NowPlaying
            },
          )
          TvPage.RandomMix -> TvRandomMixPage(web, server, player, randomMixMemory, onOpenPlayer = {
            playerFrom = TvPage.RandomMix
            page = TvPage.NowPlaying
          })
          TvPage.Radio -> TvRadioPage(web, server, radioMemory)
          else -> TvNotBuilt(page)
        }
      }
    } }
    val shown = source
    if (sourceOpen && shown != null) {
      TvSourcePanel(
        shown,
        onServer = { id, included ->
          scope.launch { source = TvSource.of(web.call("sourceServer", JSONObject().put("serverId", id).put("included", included))) ?: source }
        },
        onToggle = { sid, id ->
          scope.launch { source = TvSource.of(web.call("sourceToggle", JSONObject().put("serverId", sid).put("libraryId", id))) ?: source }
        },
        onAll = { sid -> scope.launch { source = TvSource.of(web.call("sourceAll", JSONObject().put("serverId", sid))) ?: source } },
        onAddServer = {
          sourceOpen = false
          addingServer = true
        },
        onClose = {
          sourceOpen = false
          // The lists follow the new choice once the panel closes, not on every tick.
          applySource(source)
          scope.launch { focusWhenReady(sourceChipFocus) }
        },
      )
    }
    if (railOpen) Box(Modifier.fillMaxSize().background(TvColors.RailScrim))
    TvRail(
      page = page,
      entries = railLayout.shown(luckyAvailable),
      activeFocus = railFocus,
      open = railOpen,
      nowBar = tvNowBarOf(player.current, player.playing, playOn),
      onNowAction = { action ->
        if (playOn.activeName != null) {
          scope.launch { tvAttempt { web.call("hubRemote", JSONObject().put("action", action.hub)) } }
        } else when (action) {
          TvNowAction.Previous -> TvPlayer.previous()
          TvNowAction.Toggle -> TvPlayer.toggle()
          TvNowAction.Next -> TvPlayer.next()
        }
      },
      onOpenChange = { railOpen = it },
      onLeave = { right ->
        if (TvRules.railExitTarget(right, pageFocus.memory.key)) runCatching { pageFocus.requester.requestFocus() }
        // A page the rail opened by itself: in at the control it wanted the focus on.
        else if (right) pageEntry.parked?.let { runCatching { it.requestFocus() } }
      },
      onBlockRight = {
        val parked = pageEntry.parked
        when (TvRules.railBlockRight(pageFocus.memory.key, parked != null)) {
          TvRules.RailBlockRight.RememberedCard -> runCatching { pageFocus.requester.requestFocus() }.getOrDefault(false)
          TvRules.RailBlockRight.ParkedControl -> runCatching { parked?.requestFocus() ?: false }.getOrDefault(false)
          TvRules.RailBlockRight.ViaEntry -> false
        }
      },
      onPick = { next ->
        // OK on the page that is already open (the rail opened it while the focus rested
        // there) steps into it.
        if (next == page && details.isEmpty() && !playerOverDetail) focusManager.moveFocus(FocusDirection.Right)
        else open(next, takeFocus = true)
      },
      onDwell = { next -> open(next, takeFocus = false) },
    )
    // A song that could not be played says so (the phone shows a toast); the queue moves on.
    // A station that failed or went away says so too; the radio page shows Play again.
    if (player.error != null) TvNotice(TvText.playFailed, player.current?.title)
    else if (radioLostShown) TvNotice(TvText.radioLost, null)
    // On top of everything, rail included: the sign-in form for another server.
    if (addingServer) {
      BackHandler { addingServer = false }
      TvLogin(web, onAdded = {
        addingServer = false
        scope.launch { applySource(TvSource.of(runCatching { web.call("sourceState") }.getOrNull())) }
      })
    }
  }
}

@Composable
private fun TvRail(
  page: TvPage,
  entries: List<TvPage>,
  activeFocus: FocusRequester,
  open: Boolean,
  nowBar: TvNowBar?,
  onNowAction: (TvNowAction) -> Unit,
  onOpenChange: (Boolean) -> Unit,
  onLeave: (right: Boolean) -> Unit,
  /** Right from the player block with no button further right: true if the page took the focus. */
  onBlockRight: () -> Boolean,
  onPick: (TvPage) -> Unit,
  onDwell: (TvPage) -> Unit,
) {
  val width by animateDpAsState(if (open) textWidth(RailOpen, 150.dp) else RailClosed, label = "rail")
  val currentPage by rememberUpdatedState(page)
  val dwell by rememberUpdatedState(onDwell)
  // The focus resting on an entry opens its page; moving on before that
  // cancels it, so scrolling through the rail loads nothing. Only a move inside the rail counts:
  // the entry the focus lands on when coming in from the page never opens anything by itself.
  var resting by remember { mutableStateOf<TvPage?>(null) }
  val dwellGuard = remember { TvRailDwell() }
  // Up from the first entry goes to Search, the tile with the first focus (as drafted).
  val searchFocus = remember { FocusRequester() }
  val firstEntryFocus = remember { FocusRequester() }
  val focusManager = LocalFocusManager.current
  fun focusedInRail(entry: TvPage?) {
    resting = dwellGuard.focused(entry)
  }
  // Right in the player block: on to its next button; past the last one into the page, which
  // Compose does not find from there (TvRules.railBlockRight).
  fun blockRight(): Boolean {
    if (focusManager.moveFocus(FocusDirection.Right)) return true
    val toPage = onBlockRight() ||
      (runCatching { firstEntryFocus.requestFocus() }.getOrDefault(false) && focusManager.moveFocus(FocusDirection.Right))
    android.util.Log.i("PsysonicTv", "rail player block: nothing to the right, into the page: $toPage")
    return true
  }
  LaunchedEffect(resting) {
    val entry = resting ?: return@LaunchedEffect
    if (!TvRules.dwellOpens(entry, currentPage)) return@LaunchedEffect
    delay(TV_RAIL_DWELL_MS)
    if (resting == entry && TvRules.dwellOpens(entry, currentPage)) dwell(entry)
  }
  Column(
    Modifier
      .width(width)
      .fillMaxHeight()
      .background(TvColors.Mantle)
      // The closed rail cuts off what only the open one shows (the Settings tile).
      .clipToBounds()
      .padding(horizontal = TvRail.side, vertical = TvRail.padding)
      .semantics { spokenLabel(TvText.library) }
      .onFocusChanged {
        onOpenChange(it.hasFocus)
        if (!it.hasFocus) {
          resting = null
          dwellGuard.left()
        }
      }
      .focusProperties {
        onExit = {
          if (TvRules.railLetsGo(requestedFocusDirection)) onLeave(requestedFocusDirection == FocusDirection.Right)
          else cancelFocusChange()
        }
        // In at the open page's entry, never at the one last left there.
        // The player's entry is the block's "open player" button, there in the closed rail too.
        onEnter = { runCatching { activeFocus.requestFocus() } }
      }
      .focusGroup(),
  ) {
    Box(Modifier.height(TvRail.header).padding(start = 4.dp), contentAlignment = Alignment.CenterStart) {
      if (open) Image(TvWordmark, contentDescription = "Psysonic", modifier = Modifier.width(125.dp))
      else Image(TvMark, contentDescription = "Psysonic", modifier = Modifier.width(22.dp))
    }
    // Search and Settings as two tiles under the logo. The closed rail is too narrow for the
    // second one: it waits there unseen, so nothing below moves when the rail opens.
    Row(
      Modifier.padding(top = TvRail.tilesTop, bottom = TvRail.tilesBottom).wrapContentWidth(Alignment.Start, unbounded = true),
      horizontalArrangement = Arrangement.spacedBy(TvRail.tileGap),
    ) {
      // The closed rail has room for one tile: Search, or Settings while that page is open.
      val tiles = TvRules.railTiles(open, page)
      tiles.forEachIndexed { i, tile ->
        key(tile) {
          val active = tile == page
          var base = Modifier.onFocusChanged { if (it.isFocused) focusedInRail(null) }
            // The other tile waits there unseen.
            .alpha(if (open || i == 0) 1f else 0f)
          if (tile == TvPage.Search) base = base.focusRequester(searchFocus)
          TvRailTile(tile, active, if (active) base.focusRequester(activeFocus) else base) { onPick(tile) }
        }
      }
    }
    // With large text the entries are taller than their space: the focus scrolls them along.
    Column(
      Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
      verticalArrangement = Arrangement.spacedBy(TvRail.gap),
    ) {
      entries.forEachIndexed { i, entry ->
        key(entry) {
          val active = entry == page
          val shape = RoundedCornerShape(8.dp)
          Surface(
            onClick = { onPick(entry) },
            modifier = Modifier
              .fillMaxWidth()
              .then(if (active) Modifier.focusRequester(activeFocus) else Modifier)
              .then(if (i == 0) Modifier.focusRequester(firstEntryFocus).focusProperties { up = searchFocus } else Modifier)
              .onFocusChanged {
                if (it.isFocused) focusedInRail(entry) else if (resting == entry) resting = null
              }
              // The open page is "selected" for TalkBack, not only coloured.
              .speaks(entry.label) { selected = active },
            shape = ClickableShape(8),
            colors = TvFocus.colors(
              container = if (active) TvColors.Mauve.copy(alpha = 0.18f) else androidx.compose.ui.graphics.Color.Transparent,
              content = if (active) TvColors.Mauve else TvColors.Subtext,
            ),
            border = TvFocus.border(shape),
            scale = TvFocus.scale(),
          ) {
            Row(
              // The row carries the height, so icon and label sit in the middle of the pill,
              // not at its top.
              Modifier.fillMaxWidth().silent().heightIn(min = TvRail.itemHeight).padding(horizontal = 8.dp, vertical = 3.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
              TvIcon(entry.icon, tint = LocalContentColor.current, size = 18.dp)
              if (open) TvLabel(entry.label, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
          }
        }
      }
    }
    // Always at the bottom while something plays, here or on another device of the hub: the
    // music is controlled from the rail, the full-screen player opens from its last button.
    if (nowBar != null) {
      Spacer(Modifier.height(TvRail.nowGap))
      // Open or closed, the same block: closed it shows only its "open player" button.
      TvNowBarView(
        modifier = Modifier
          .onFocusChanged { if (it.hasFocus) focusedInRail(null) }
          .onPreviewKeyEvent { event ->
            val key = event.nativeKeyEvent
            key.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && key.action == KeyEvent.ACTION_DOWN && blockRight()
          },
        bar = nowBar,
        right = null,
        onAction = onNowAction,
        onOpenPlayer = { onPick(TvPage.NowPlaying) },
        background = TvColors.Base,
        padding = TvRail.nowPadding,
        gap = TvRail.nowButtonGap,
        openPlayerFocus = if (page == TvPage.NowPlaying) activeFocus else null,
        collapsed = !open,
      )
    }
  }
}

/** Search or Settings as a tile under the logo. */
@Composable
private fun TvRailTile(target: TvPage, active: Boolean, modifier: Modifier, onClick: () -> Unit) {
  val shape = RoundedCornerShape(6.dp)
  Surface(
    onClick = onClick,
    modifier = modifier.size(TvRail.tile).speaks(target.label) { selected = active },
    shape = ClickableShape(6),
    colors = TvFocus.colors(
      container = if (active) TvColors.Mauve.copy(alpha = 0.18f) else TvColors.Surface0,
      content = if (active) TvColors.Mauve else TvColors.Subtext,
    ),
    border = TvFocus.border(shape),
    scale = TvFocus.scale(),
  ) {
    Box(Modifier.fillMaxSize().silent(), contentAlignment = Alignment.Center) {
      TvIcon(target.icon, tint = LocalContentColor.current, size = 17.dp)
    }
  }
}

/**
 * The start page's rows, scroll positions and last opened card, kept while an album is open:
 * Back lands on the card it came from, and "Random" does not roll again.
 */
/** A "continue listening" point from the web side's store (`resumePoints`). */
data class TvResumePoint(
  val kind: String,
  val id: String,
  val name: String,
  val trackId: String,
  val trackIndex: Int,
  val trackCount: Int,
  val positionSec: Double,
  val durationSec: Double,
  val coverArt: String?,
)

class TvStartMemory {
  var loadedFor: String? = null
  var listsScope by mutableStateOf("")
  var points by mutableStateOf<List<TvResumePoint>>(emptyList())
  var recent by mutableStateOf<List<TvAlbum>?>(null)
  var newest by mutableStateOf<List<TvAlbum>?>(null)
  var random by mutableStateOf<List<TvAlbum>?>(null)
  val column = LazyListState()
  val rows = mutableMapOf<String, LazyListState>()
  var lastKey: String? = null
}

// ── Start, version B: "Continue listening" as a row of wide cards, then rows of albums.
// "Continue listening" plays at once; an album in the rows below opens its page, so browsing
// never interrupts what is playing.
@Composable
private fun TvStart(
  server: TvServer,
  player: TvPlayer.State,
  memory: TvStartMemory,
  web: TvWeb,
  source: TvSource?,
  sourceChipFocus: FocusRequester,
  onOpenSource: () -> Unit,
  onResume: (TvResumePoint) -> Unit,
  onOpenAlbum: (TvAlbum) -> Unit,
  onOpenPlayer: () -> Unit,
) {
  // The points change while something plays: read them every time the page shows.
  LaunchedEffect(server.id, player.current?.id, memory) {
    val list = runCatching { web.call("resumePoints", JSONObject().put("serverId", server.id)) as? JSONArray }.getOrNull()
      // No answer (or this run was replaced by a newer one, which runCatching would swallow):
      // keep the cards that are there. An emptied row drops the focus to the rail.
      ?: return@LaunchedEffect
    memory.points = list.mapObjects {
      TvResumePoint(
        kind = it.optString("kind"),
        id = it.optString("id"),
        name = it.optString("name"),
        trackId = it.optString("trackId"),
        trackIndex = it.optInt("trackIndex"),
        trackCount = it.optInt("trackCount"),
        positionSec = it.optDouble("positionSec", 0.0),
        durationSec = it.optDouble("durationSec", 0.0),
        coverArt = it.optString("coverArt").ifEmpty { null }.takeIf { _ -> !it.isNull("coverArt") },
      )
    }
    // Which lists the row holds and which one the "now" card stands for (a list missing from
    // the row can be traced in logcat).
    val playingAlbum = player.current?.albumId
    android.util.Log.i(
      "PsysonicTv",
      "continue row: ${memory.points.size} points " +
        memory.points.joinToString(" ") { "${it.kind}@${it.trackIndex + 1}/${it.trackCount}${if (it.kind == "album" && it.id == playingAlbum) "(now)" else ""}" },
    )
  }
  // Every time the page shows (TvRules.startListsToLoad). A list loaded again keeps what it
  // showed until the new one is there, and keeps it if the server does not answer.
  LaunchedEffect(server.id, memory, memory.listsScope) {
    val loadKey = "${server.id}|${memory.listsScope}"
    val lists = TvRules.startListsToLoad(memory.loadedFor, loadKey)
    val again = memory.loadedFor == loadKey
    memory.loadedFor = loadKey
    suspend fun load(type: String): List<TvAlbum>? =
      runCatching { TvSubsonic.albumList(server, type, 24) }.getOrElse { if (!isActive || again) null else emptyList() }
    if (TvRules.StartList.Recent in lists) launch { load("recent")?.let { memory.recent = it } }
    if (TvRules.StartList.Newest in lists) launch { load("newest")?.let { memory.newest = it } }
    if (TvRules.StartList.Random in lists) launch { load("random")?.let { memory.random = it } }
  }
  val recent = memory.recent
  val firstFocus = remember { FocusRequester() }
  val returnFocus = remember { FocusRequester() }
  // The New albums by id: Down from a continue card picks one of them (TvRules.albumBelowCard).
  val newFocus = remember { mutableMapOf<String, FocusRequester>() }
  var focusedOnce by remember { mutableStateOf(false) }
  val hasFirst = player.current != null || memory.points.isNotEmpty() || !recent.isNullOrEmpty()
  // Opened by the focus resting on its rail entry, the page keeps its first focus for later.
  val entry = LocalTvPageEntry.current
  LaunchedEffect(hasFirst) {
    if (hasFirst && !focusedOnce) {
      focusedOnce = true
      val back = memory.lastKey != null && entry.focus(returnFocus, tries = 10)
      // Back on its card once; from then on the plain column rule applies again.
      memory.lastKey = null
      if (!back) entry.focus(firstFocus)
    }
  }
  val openFromRow = { rowId: String, album: TvAlbum ->
    memory.lastKey = "$rowId:${album.key}"
    onOpenAlbum(album)
  }

  LazyColumn(
    Modifier.fillMaxSize(),
    state = memory.column,
    contentPadding = PaddingValues(top = 14.dp, bottom = 27.dp),
    verticalArrangement = Arrangement.spacedBy(20.dp),
  ) {
    item {
      Row(Modifier.fillMaxWidth().padding(end = 24.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { TvRowTitle(TvText.continueListening) }
        if (source != null) TvSourceChip(source, Modifier.padding(bottom = 6.dp).focusRequester(sourceChipFocus), onOpenSource)
      }
      // The lists left unfinished (as desktop's "Continue listening"), not the list now playing.
      val playingAlbum = player.current?.albumId
      val continuePoints = memory.points.filter { !(it.kind == "album" && it.id == playingAlbum) }
      // The "now playing" card joins at the front: show it instead of leaving it cut off
      // at the left edge, where Left would land on it instead of reaching the rail.
      val rowState = rememberLazyListState()
      val playingNow = player.current != null
      LaunchedEffect(playingNow) { if (playingNow) rowState.scrollToItem(0) }
      // Down from a card: the New album under its left edge, where the rows stand now. False
      // leaves the key to Compose's own search (New shows no album yet).
      fun downFrom(cardKey: String): Boolean {
        val card = rowState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == cardKey } ?: return false
        val shown = memory.rows["new"]?.layoutInfo?.visibleItemsInfo.orEmpty()
        val target = TvRules.albumBelowCard(card.offset, shown.map { it.key.toString() to it.offset }) ?: return false
        val moved = runCatching { newFocus[target]?.requestFocus() == true }.getOrDefault(false)
        android.util.Log.i("PsysonicTv", "continue card ${card.index} down: album ${shown.first { it.key.toString() == target }.index}, moved $moved")
        return moved
      }
      // A continue card that starts its album goes away (that album is now the "now" card):
      // the focus follows to the now card instead of getting lost.
      var focusNowCard by remember { mutableStateOf(false) }
      // The card that last had the focus. When its album starts playing without a click (the
      // queue taken from the server after a cold start), the card goes away as well; the focus
      // would then fall to the rail and open it.
      var focusedPoint by remember { mutableStateOf<String?>(null) }
      LaunchedEffect(focusNowCard, player.current?.albumId) {
        val hidden = playingAlbum != null && focusedPoint == "album-$playingAlbum"
        if ((focusNowCard || hidden) && player.current != null) {
          focusWhenReady(firstFocus)
          focusNowCard = false
          focusedPoint = null
        }
      }
      TvSnapRow(rowState, count = continuePoints.size + (if (player.current != null) 1 else 0), itemWidth = 270.dp) {
        val current = player.current
        val nowSource = TvPlayer.currentSource
        if (current != null) {
          item(key = "now") {
            TvContinueCard(
              server = server.forSong(current),
              coverArt = current.coverArt,
              // Like the continue cards: the list, its kind and how far in.
              title = nowSource?.name?.ifEmpty { null } ?: current.album.ifEmpty { current.title },
              // The card of what plays says so; the icon tells album or playlist.
              subtitle = if (player.playing) TvText.cardPlaying else TvText.cardPaused,
              kindIcon = if (nowSource?.kind == "album") TvIconPaths.Albums else TvIconPaths.Playlists,
              share = run {
                val part = if (player.duration > 0) (player.position / player.duration).coerceIn(0.0, 1.0) else 0.0
                ((player.index + part) / player.queue.size.coerceAtLeast(1)).toFloat()
              },
              line = TvText.trackOf(player.index + 1, player.queue.size),
              rememberKey = "now",
              modifier = Modifier.focusRequester(firstFocus),
              onDown = { downFrom("now") },
              onClick = {
                memory.lastKey = null
                // "Continue listening" continues: a paused song plays on as the player opens.
                TvPlayer.play()
                onOpenPlayer()
              },
            )
          }
        }
        itemsIndexed(continuePoints, key = { _, p -> "c-${p.kind}-${p.id}" }) { index, point ->
          val part = if (point.durationSec > 0) (point.positionSec / point.durationSec).coerceIn(0.0, 1.0) else 0.0
          TvContinueCard(
            server = server,
            coverArt = point.coverArt,
            title = point.name,
            subtitle = if (point.kind == "album") TvText.kindAlbum else TvText.kindPlaylist,
            share = if (point.trackCount > 0) ((point.trackIndex + part) / point.trackCount).toFloat() else null,
            line = TvText.trackOf(point.trackIndex + 1, point.trackCount),
            kindIcon = if (point.kind == "album") TvIconPaths.Albums else TvIconPaths.Playlists,
            rememberKey = "c-${point.kind}-${point.id}",
            modifier = (if (current == null && index == 0) Modifier.focusRequester(firstFocus) else Modifier)
              .onFocusChanged { if (it.isFocused) focusedPoint = "${point.kind}-${point.id}" },
            onDown = { downFrom("c-${point.kind}-${point.id}") },
            onClick = {
              memory.lastKey = null
              focusNowCard = true
              onResume(point)
            },
          )
        }
      }
      if (continuePoints.isEmpty() && player.current == null) TvEmpty(TvText.nothingYet)
    }
    item { TvAlbumRow("new", TvText.newReleases, server, memory.newest, memory, returnFocus, openFromRow, focusById = newFocus) }
    item { TvAlbumRow("recent", TvText.recentlyPlayed, server, recent, memory, returnFocus, openFromRow) }
    item { TvAlbumRow("random", TvText.random, server, memory.random, memory, returnFocus, openFromRow) }
  }
}

/**
 * A start page row that only ever scrolls by whole cards, at its end too (the end padding is
 * sized for that), so the rows' cards always stand in one grid above each other and Up/Down
 * meets the card straight above or below (rows scrolled to their end would otherwise
 * stand offset to the others, and the focus would jump sideways).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TvSnapRow(
  state: LazyListState,
  count: Int,
  itemWidth: Dp,
  spacing: Dp = 16.dp,
  start: Dp = 24.dp,
  content: LazyListScope.() -> Unit,
) {
  BoxWithConstraints(Modifier.fillMaxWidth()) {
    val width = maxWidth
    val pitch = itemWidth + spacing
    val excess = start + pitch * count - spacing + start - width
    val end = if (excess <= 0.dp) start else start + ((pitch.value - excess.value % pitch.value) % pitch.value).dp
    val density = LocalDensity.current
    val spec = remember(width, pitch, start, spacing, density) {
      with(density) { cardSnapSpec(start.toPx(), pitch.toPx(), spacing.toPx(), width.toPx()) }
    }
    CompositionLocalProvider(LocalBringIntoViewSpec provides spec) {
      LazyRow(
        state = state,
        contentPadding = PaddingValues(start = start, end = end, top = 6.dp, bottom = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(spacing),
        content = content,
      )
    }
  }
}

/** Scroll only when the focused card is not fully in one of the whole-card slots, and then
 *  by whole cards: the card goes to the first slot (moving left) or the last one (right). */
private fun cardSnapSpec(start: Float, pitch: Float, spacing: Float, width: Float) = object : BringIntoViewSpec {
  private val slots = ((width - start + spacing) / pitch).toInt().coerceAtLeast(1)

  override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float = when {
    offset < start - 1f -> offset - start
    offset + size > start + slots * pitch - spacing + 1f -> offset - (start + (slots - 1) * pitch)
    else -> 0f
  }
}

@Composable
private fun TvRowTitle(text: String) {
  TvLabel(
    text,
    fontSize = 17.sp,
    fontWeight = FontWeight.SemiBold,
    fontFamily = TvFonts.Display,
    color = TvColors.Text,
    modifier = Modifier.padding(start = 24.dp, bottom = 6.dp).semantics { heading() },
  )
}

@Composable
private fun TvEmpty(text: String) {
  TvLabel(text, fontSize = 13.sp, color = TvColors.Subtext, modifier = Modifier.padding(start = 24.dp))
}

@Composable
private fun TvContinueCard(
  server: TvServer,
  coverArt: String?,
  title: String,
  subtitle: String,
  share: Float?,
  line: String,
  kindIcon: String,
  rememberKey: String,
  modifier: Modifier,
  onDown: () -> Boolean,
  onClick: () -> Unit,
) {
  val shape = RoundedCornerShape(12.dp)
  Surface(
    onClick = onClick,
    modifier = modifier.tvRemembered(rememberKey)
      // Down goes to the album under the card's left edge (TvRules.albumBelowCard).
      .onPreviewKeyEvent { event ->
        val key = event.nativeKeyEvent
        key.keyCode == KeyEvent.KEYCODE_DPAD_DOWN && key.action == KeyEvent.ACTION_DOWN && onDown()
      }
      .width(textWidth(270.dp, 150.dp)).heightIn(min = 100.dp).speaks(TvRules.spoken(title, subtitle, line)),
    shape = ClickableShape(12),
    colors = TvFocus.colors(container = TvColors.Surface0),
    border = TvFocus.border(shape),
    scale = TvFocus.scale(),
  ) {
    val content = LocalContentColor.current
    val focusedLook = content == TvColors.Base
    Row(Modifier.fillMaxWidth().silent().padding(8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
      TvCover(server, coverArt, coverPx(84.dp), RoundedCornerShape(8.dp), null, Modifier.size(84.dp))
      Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        TvLabel(title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        TvLabel(subtitle, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, color = if (focusedLook) TvColors.Surface1 else TvColors.Subtext)
        if (share != null) {
          Box(Modifier.padding(vertical = 3.dp).fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(if (focusedLook) TvColors.Overlay2 else TvColors.Surface1)) {
            Box(Modifier.fillMaxWidth(share.coerceIn(0f, 1f)).height(4.dp).background(if (focusedLook) TvColors.MauveDeep else TvColors.Mauve))
          }
        }
        // Album or playlist at a glance, the rail's own icons: at the end of
        // the last line, where the title cannot run into it.
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
          TvLabel(line, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, color = if (focusedLook) TvColors.Surface1 else TvColors.Subtext, modifier = Modifier.weight(1f))
          TvIcon(kindIcon, tint = if (focusedLook) TvColors.Surface1 else TvColors.Subtext, size = 14.dp)
        }
      }
    }
  }
}

@Composable
private fun TvAlbumRow(
  rowId: String,
  title: String,
  server: TvServer,
  albums: List<TvAlbum>?,
  memory: TvStartMemory,
  returnFocus: FocusRequester,
  onOpen: (String, TvAlbum) -> Unit,
  // Requesters by album id, for a row above that sends the focus to a given album.
  focusById: MutableMap<String, FocusRequester>? = null,
) {
  Column {
    TvRowTitle(title)
    when {
      albums == null -> TvEmpty(TvText.loading)
      albums.isEmpty() -> TvEmpty(TvText.nothingYet)
      else -> {
        // Up and Down keep the column (choice A): no restorer, the focus
        // takes the card straight above or below, and the rows stay where they are.
        TvSnapRow(memory.rows.getOrPut(rowId) { LazyListState() }, count = albums.size, itemWidth = 124.dp) {
          itemsIndexed(albums, key = { _, a -> a.id }) { index, album ->
            val back = if (memory.lastKey == "$rowId:${album.key}") Modifier.focusRequester(returnFocus) else Modifier
            // The card's requester stands in the map only while the card is composed: a row
            // above never asks one that belongs to no card.
            val requester = remember(album.id) { FocusRequester() }
            if (focusById != null) {
              DisposableEffect(album.id, focusById) {
                focusById[album.id] = requester
                onDispose { focusById.remove(album.id) }
              }
            }
            val modifier = if (focusById == null) back else back.focusRequester(requester)
            TvAlbumCard(server, album, modifier, rememberKey = "$rowId:${album.key}") { onOpen(rowId, album) }
          }
        }
      }
    }
  }
}

@Composable
fun TvAlbumCard(server: TvServer, album: TvAlbum, modifier: Modifier, subtitle: String = album.artist, rememberKey: String = album.key, onClick: () -> Unit) {
  val shape = RoundedCornerShape(10.dp)
  Surface(
    onClick = onClick,
    modifier = modifier.tvRemembered(rememberKey).width(124.dp).speaks(TvRules.spoken(album.name, subtitle)),
    shape = ClickableShape(10),
    colors = TvFocus.colors(),
    border = TvFocus.border(shape),
    scale = TvFocus.scale(),
  ) {
    val focusedLook = LocalContentColor.current == TvColors.Base
    Column(Modifier.silent().padding(4.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
      TvCover(server.forItem(album.serverId), album.coverArt, coverPx(116.dp), RoundedCornerShape(8.dp), null, Modifier.size(116.dp))
      TvLabel(album.name, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 2.dp))
      TvLabel(subtitle, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, color = if (focusedLook) TvColors.Surface1 else TvColors.Subtext, modifier = Modifier.padding(horizontal = 2.dp, vertical = 0.dp))
    }
  }
}

// ── Placeholders until their stage: the player (stage "Player") and the other pages.
// Now playing only (draft C): the cover stands at a slant in space, like a
// sleeve leaned against a shelf. A new album: the old sleeve swings away, the new one (already
// loaded) swings in. A new track of the same album: a short nod. Never in the grids.
private const val TILT_Y = 16f
private const val TILT_X = 3f
internal const val COVER_PX = 600

@Composable
fun TvTiltedCover(server: TvServer, song: TvSong?, coverSize: Dp = 260.dp) {
  val context = LocalContext.current
  var shownArt by remember { mutableStateOf<String?>(null) }
  var shown by remember { mutableStateOf<ImageBitmap?>(null) }
  val enter = remember { Animatable(1f) } // 0 = turned away on the left, 1 = at rest
  val leave = remember { Animatable(0f) } // 0 = at rest, 1 = gone to the back on the right
  val nod = remember { Animatable(0f) } // extra turn in degrees, springs back to 0
  LaunchedEffect(song?.id) {
    val reduced = Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    val art = song?.coverArt
    val step = TvRules.coverStep(artChanged = art != shownArt || shown == null, atRest = leave.value == 0f && enter.value == 1f)
    if (step == TvRules.CoverStep.Swing) {
      val next = art?.let { TvCovers.load(server, it, COVER_PX) } // the swing waits for the picture
      if (reduced) {
        shown = next
        shownArt = art
        leave.snapTo(0f)
        enter.snapTo(1f)
        return@LaunchedEffect
      }
      if (shown != null) leave.animateTo(1f, tween(500, easing = CubicBezierEasing(0.5f, 0f, 0.9f, 0.6f)))
      shown = next
      shownArt = art
      enter.snapTo(0f)
      leave.snapTo(0f)
      enter.animateTo(1f, tween(1100, easing = CubicBezierEasing(0.2f, 0.8f, 0.25f, 1f)))
    } else if (step == TvRules.CoverStep.Settle || reduced) {
      // A swing a quick "next" cut short: the sleeve comes back to rest, no nod on top.
      leave.snapTo(0f)
      nod.snapTo(0f)
      if (reduced) enter.snapTo(1f) else enter.animateTo(1f, tween(400, easing = CubicBezierEasing(0.2f, 0.8f, 0.25f, 1f)))
    } else {
      nod.snapTo(10f)
      nod.animateTo(0f, spring(dampingRatio = 0.45f, stiffness = 120f))
    }
  }
  val visible = { (enter.value / 0.3f).coerceAtMost(1f) * (1f - leave.value) }
  Box(
    // Soft shadow on the "floor", a little to the far side: a flattened radial gradient.
    Modifier.drawBehind {
      val c = Offset(size.width / 2 + 14.dp.toPx(), size.height + 10.dp.toPx())
      val r = size.width * 0.55f
      scale(scaleX = 1f, scaleY = 0.11f, pivot = c) {
        drawCircle(
          Brush.radialGradient(listOf(Color.Black.copy(alpha = 0.55f * visible()), Color.Transparent), center = c, radius = r),
          radius = r,
          center = c,
        )
      }
    },
  ) {
    Box(
      Modifier
        .size(coverSize)
        .graphicsLayer {
          val t = enter.value
          val u = leave.value
          val settle = (t / 0.55f).coerceAtMost(1f)
          // In: from turned away (−35°) past the rest angle (+4°), then settle. Out: on to 75°.
          val inY = if (t < 0.55f) lerp(-35f, TILT_Y + 4f, t / 0.55f) else lerp(TILT_Y + 4f, TILT_Y, (t - 0.55f) / 0.45f)
          rotationY = lerp(inY, 75f, u) + nod.value
          rotationX = lerp(1f, TILT_X, settle)
          translationX = lerp(-32.dp.toPx(), 0f, settle) + lerp(0f, 40.dp.toPx(), u)
          alpha = visible()
          cameraDistance = 5f * density
        }
        .clip(RoundedCornerShape(14.dp))
        .background(Brush.linearGradient(listOf(TvColors.Surface1, TvColors.Surface0)))
        .semantics { spokenLabel(song?.album ?: "") },
    ) {
      shown?.let { Image(it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
    }
  }
}

private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t

@Composable
private fun TvNotBuilt(page: TvPage) {
  Column(Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 14.dp)) {
    TvLabel(page.label, fontSize = 24.sp, fontWeight = FontWeight.SemiBold, fontFamily = TvFonts.Display, color = TvColors.Text, modifier = Modifier.semantics { heading() })
    Spacer(Modifier.height(8.dp))
    TvLabel(TvText.notBuilt, fontSize = 14.sp, color = TvColors.Subtext)
  }
}

fun clock(secs: Double): String {
  val s = secs.toInt().coerceAtLeast(0)
  return "%d:%02d".format(s / 60, s % 60)
}

/** One line in the middle of the page (Lucky Mix being put together). */
@Composable
private fun TvCenteredNote(text: String) {
  // Takes the focus, so the rail closes and Back works while the mix is put together.
  val focus = remember { FocusRequester() }
  LaunchedEffect(Unit) { focusWhenReady(focus) }
  Box(Modifier.fillMaxSize().focusRequester(focus).focusable(), contentAlignment = Alignment.Center) {
    TvLabel(text, fontSize = 18.sp, color = TvColors.Subtext, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
  }
}

/** Bottom notice (a failed song or station); never takes focus, read out by screen readers. */
@Composable
private fun TvNotice(text: String, title: String?) {
  Box(Modifier.fillMaxSize().padding(bottom = 28.dp), contentAlignment = Alignment.BottomCenter) {
    Row(
      Modifier
        .clip(RoundedCornerShape(12.dp))
        .background(TvColors.Mantle)
        .border(2.dp, TvColors.Red, RoundedCornerShape(12.dp))
        .padding(horizontal = 18.dp, vertical = 10.dp)
        .semantics { liveRegion = LiveRegionMode.Polite },
      verticalAlignment = Alignment.CenterVertically,
    ) {
      TvLabel(text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = TvColors.Text)
      if (!title.isNullOrBlank()) {
        TvLabel(" · $title", fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, color = TvColors.Subtext)
      }
    }
  }
}

private const val RADIO_LOST_SHOWN_MS = 4000L
private const val LUCKY_FAILED_SHOWN_MS = 5000L
