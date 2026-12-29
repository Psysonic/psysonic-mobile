package dev.psysonic.player

import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What the Now Playing screen shows beside the controls (draft A for the queue, B for the lyrics). */
private enum class TvNowView { Plain, Queue, Lyrics }

/**
 * Now Playing. At rest: the tilted cover, the song and the controls. The list button slides
 * the queue in from the right (draft A); the lyrics button turns the screen into a stage with
 * the lyrics running across the full width and the song small at the top (draft B).
 */
/**
 * The full-screen player. [onOpenArtist] and [onOpenAlbum] (id, server id) open the song's
 * artist or album page; the names under the title and the "Mehr" sheet lead there.
 */
@Composable
fun TvNowPlaying(
  web: TvWeb,
  active: TvServer,
  player: TvPlayer.State,
  onOpenArtist: (String, String) -> Unit = { _, _ -> },
  onOpenAlbum: (String, String) -> Unit = { _, _ -> },
) {
  var view by remember { mutableStateOf(TvNowView.Plain) }
  val current = player.current
  // Everything here belongs to the song's server, not the one the lists show now.
  val server = active.forSong(current)
  // Where the names lead: only what the song knows (a station has neither).
  val links = TvSongLinks.of(current, server.id, onOpenArtist, onOpenAlbum)
  val scope = rememberCoroutineScope()
  val toggleFocus = remember { FocusRequester() }
  val lyricsFocus = remember { FocusRequester() }
  val moreFocus = remember { FocusRequester() }
  // "Mehr": the sound settings over the player; closing returns the focus to its button.
  var more by remember { mutableStateOf(false) }
  // "Wiedergeben auf": the hub's players; the button is there only while the TV is connected.
  val playOn by TvHubBridge.playOn.collectAsState()
  val playOnFocus = remember { FocusRequester() }
  var playOnOpen by remember { mutableStateOf(false) }
  if (!playOn.connected && playOnOpen) playOnOpen = false

  // Switching to or from the stage builds a new screen: the focus goes to the lyrics button there.
  var focusAfterSwitch by remember { mutableStateOf<FocusRequester?>(null) }
  LaunchedEffect(view) {
    focusAfterSwitch?.let { focusWhenReady(it) }
    focusAfterSwitch = null
  }

  // Favorite per song: what the server said, then what was set here.
  val starred = remember { mutableStateMapOf<String, Boolean>() }
  val isStarred = current?.let { starred[it.id] ?: it.starred } ?: false
  fun toggleStar() {
    val song = current ?: return
    val next = !isStarred
    starred[song.id] = next
    scope.launch { if (!tvSetSongStarred(web, server.forItem(song.serverId), song.id, next)) starred[song.id] = !next }
  }

  // Lyrics: asked for once per song, only while the lyrics are shown.
  val lyrics = remember { mutableStateMapOf<String, TvLyrics>() }
  LaunchedEffect(view, current?.id) {
    val song = current ?: return@LaunchedEffect
    if (view == TvNowView.Lyrics && lyrics[song.id] == null) lyrics[song.id] = tvLyrics(web, server.forItem(song.serverId), song)
  }

  // Back closes the queue or the lyrics first, then (TvHome) goes to the start page.
  BackHandler(enabled = view != TvNowView.Plain) {
    if (view == TvNowView.Lyrics) focusAfterSwitch = toggleFocus else runCatching { toggleFocus.requestFocus() }
    view = TvNowView.Plain
  }
  LaunchedEffect(Unit) { focusWhenReady(toggleFocus) }

  val controls: @Composable (Modifier) -> Unit = { mod ->
    TvTransport(
      player = player,
      starred = isStarred,
      view = view,
      toggleFocus = toggleFocus,
      lyricsFocus = lyricsFocus,
      moreFocus = moreFocus,
      playOn = playOn,
      playOnFocus = playOnFocus,
      modifier = mod,
      onPlayOn = { playOnOpen = true },
      onMore = { more = true },
      onStar = ::toggleStar,
      onQueue = { view = if (view == TvNowView.Queue) TvNowView.Plain else TvNowView.Queue },
      onLyrics = {
        focusAfterSwitch = lyricsFocus
        view = if (view == TvNowView.Lyrics) TvNowView.Plain else TvNowView.Lyrics
      },
    )
  }

  Box(Modifier.fillMaxSize()) {
    // The backdrop the settings chose (Personalisierung): blurred cover, band photo or grey.
    val look by TvLook.backdrop.collectAsState()
    if (look != TvLook.Backdrop.Off) {
      TvCoverBackdrop(server, current?.coverArt, COVER_PX, current?.artistId, artistPhoto = look == TvLook.Backdrop.Artist)
    }
    // Playing on another device while the TV is quiet: the title says where.
    val elsewhere = playOn.activeName?.takeIf { !player.playing }
    TvNowPlayingBody(server, player, view, current, lyrics, toggleFocus, controls, rememberTvWaveform(web, server, current), elsewhere, eightButtons = playOn.connected, links = links)
    if (playOnOpen) {
      TvPlayOnSheet(web, playOn) {
        playOnOpen = false
        scope.launch { focusWhenReady(playOnFocus) }
      }
    }
    if (more) {
      TvSoundSheet(web, goTo = links.goTo()) {
        more = false
        scope.launch { focusWhenReady(moreFocus) }
      }
    }
  }
}

@Composable
private fun TvNowPlayingBody(
  server: TvServer,
  player: TvPlayer.State,
  view: TvNowView,
  current: TvSong?,
  lyrics: Map<String, TvLyrics>,
  toggleFocus: FocusRequester,
  controls: @Composable (Modifier) -> Unit,
  wave: List<Float>?,
  elsewhere: String? = null,
  eightButtons: Boolean = false,
  links: TvSongLinks = TvSongLinks.None,
) {
  if (view == TvNowView.Lyrics) {
    TvLyricsStage(server, player, current?.let { lyrics[it.id] }, controls)
  } else {
    // With the queue in, cover and song move closer together to give the list room (draft A).
    // The info column keeps the width of the buttons (seven, eight with "Wiedergeben auf").
    val queue = view == TvNowView.Queue
    val extra = if (eightButtons) 52.dp else 0.dp
    val coverSize by animateDpAsState(if (queue) 170.dp - extra / 2 else 260.dp, label = "cover")
    val infoWidth by animateDpAsState((if (queue) 384.dp else 392.dp) + extra, label = "info")
    Row(
      Modifier.fillMaxSize().padding(start = 40.dp, end = if (queue) 24.dp else 40.dp, top = 27.dp, bottom = 27.dp),
      // Without the queue, cover and song sit centred in the free area.
      horizontalArrangement = if (queue) Arrangement.spacedBy(24.dp) else Arrangement.spacedBy(32.dp, Alignment.CenterHorizontally),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      TvTiltedCover(server, current, coverSize)
      Column(Modifier.width(infoWidth), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (elsewhere != null) TvPlayingElsewhere(elsewhere)
        TvSongTitle(current, big = true, links = links)
        // The waveform (draft B) gets more air above and below than the plain line.
        TvSeekBar(player, Modifier.padding(top = if (wave != null) 18.dp else 8.dp).fillMaxWidth(), wave = wave)
        controls(Modifier.padding(top = 8.dp))
      }
      AnimatedVisibility(
        visible = view == TvNowView.Queue,
        modifier = Modifier.weight(1f).fillMaxHeight(),
        enter = slideInHorizontally { it / 3 } + fadeIn(),
        exit = slideOutHorizontally { it / 3 } + fadeOut(),
      ) {
        TvQueuePanel(player, onLeave = toggleFocus)
      }
    }
  }
}

/** "Spielt auf <Gerät>" above the title while the music plays elsewhere; Play here takes it back. */
@Composable
private fun TvPlayingElsewhere(name: String) {
  Row(
    Modifier.clip(RoundedCornerShape(50)).background(TvColors.Mantle).padding(horizontal = 12.dp, vertical = 5.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    TvIcon(TvIconPaths.PlayOn, tint = TvColors.Mauve, size = 16.dp)
    TvLabel(TvText.playOnPlayingOn(name), fontSize = 14.sp, color = TvColors.Subtext, maxLines = 1, overflow = TextOverflow.Ellipsis)
  }
}

@Composable
private fun TvSongTitle(song: TvSong?, big: Boolean, links: TvSongLinks = TvSongLinks.None) {
  Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
    TvGlidingLabel(
      song?.title ?: TvText.nothingYet,
      fontSize = if (big) 28.sp else 20.sp,
      lineHeight = if (big) 34.sp else 25.sp,
      fontWeight = FontWeight.SemiBold,
      fontFamily = TvFonts.Display,
      color = TvColors.Text,
    )
    if (song != null && links.any) {
      TvSongLinkRow(song, links)
    } else TvGlidingLabel(
      song?.let { "${it.artist} · ${it.album}" } ?: "",
      fontSize = 15.sp,
      color = TvColors.Subtext,
    )
  }
}

private const val WAITING_SHOWN_AFTER_MS = 800L

/** The progress line. With the focus on it, left and right jump ten seconds. */
@Composable
private fun TvSeekBar(player: TvPlayer.State, modifier: Modifier = Modifier, seekable: Boolean = true, wave: List<Float>? = null) {
  var focused by remember { mutableStateOf(false) }
  // Spoken only on focus and on the user's own steps (4.4): TalkBack re-announces every change.
  val spokenClock = remember { TvSpokenClock() }
  val clockText = "${clock(player.position)} / ${clock(player.duration)}"
  val share = if (player.duration > 0) (player.position / player.duration).toFloat().coerceIn(0f, 1f) else 0f
  // Said only when the data stays away for a moment: every song loads briefly.
  var showWaiting by remember { mutableStateOf(false) }
  LaunchedEffect(player.waiting) {
    if (player.waiting) delay(WAITING_SHOWN_AFTER_MS)
    showWaiting = player.waiting
  }
  Column(
    modifier
      .onFocusChanged {
        if (it.isFocused && !focused) spokenClock.renew(clockText)
        focused = it.isFocused
      }
      .onKeyEvent { e ->
        if (!seekable || e.type != KeyEventType.KeyDown) return@onKeyEvent false
        when (e.key) {
          Key.DirectionLeft, Key.DirectionRight -> {
            TvPlayer.skipBy(if (e.key == Key.DirectionLeft) -10.0 else 10.0)
              ?.let { spokenClock.renew("${clock(it)} / ${clock(player.duration)}") }
            true
          }
          else -> false
        }
      }
      .semantics {
        spokenLabel("${TvText.seekBar}. ${TvText.seekHint}")
        // Times only ("1:20 / 4:05"): the same in every language, read out as they change.
        stateDescription = spokenClock.spoken(clockText)
      }
      .focusable(seekable),
    verticalArrangement = Arrangement.spacedBy(if (wave != null) 14.dp else 6.dp),
  ) {
    val height = if (focused) 9.dp else 5.dp
    if (wave != null) {
      TvWaveformBar(wave, share, focused)
    } else Box(
      Modifier
        .fillMaxWidth()
        .height(height)
        .clip(RoundedCornerShape(5.dp))
        .background(if (focused) TvColors.Overlay2 else TvColors.Surface1),
    ) {
      Box(Modifier.fillMaxWidth(share).height(height).background(TvColors.Mauve))
    }
    TvLabel(
      if (showWaiting) "$clockText · ${TvText.loading}" else clockText,
      fontSize = 13.sp,
      color = if (focused) TvColors.Text else TvColors.Subtext,
    )
  }
}

/** Previous, play or pause, next; then favorite, queue and lyrics. The focused button's name stands below. */
@Composable
private fun TvTransport(
  player: TvPlayer.State,
  starred: Boolean,
  view: TvNowView,
  toggleFocus: FocusRequester,
  lyricsFocus: FocusRequester,
  moreFocus: FocusRequester,
  playOn: TvPlayOn,
  playOnFocus: FocusRequester,
  modifier: Modifier,
  onPlayOn: () -> Unit,
  onMore: () -> Unit,
  onStar: () -> Unit,
  onQueue: () -> Unit,
  onLyrics: () -> Unit,
) {
  // The focused button by place, so its name follows when it changes (Pause → Weiter).
  var focusedSlot by remember { mutableStateOf(-1) }
  val labels = mutableListOf<String>()
  Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Row(
      Modifier.onFocusChanged { if (!it.hasFocus) focusedSlot = -1 },
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      fun Modifier.named(label: String): Modifier {
        val slot = labels.size
        labels += label
        return onFocusChanged { if (it.isFocused) focusedSlot = slot }
      }
      val playLabel = if (player.wanted) TvText.pause else TvText.resume
      TvPlayerButton(TvText.previous, TvIconPaths.SkipBack, Modifier.named(TvText.previous)) { TvPlayer.previous() }
      TvPlayerButton(playLabel, if (player.wanted) TvIconPaths.Pause else TvIconPaths.Play, Modifier.focusRequester(toggleFocus).named(playLabel), filled = true, big = true, accent = true) { TvPlayer.toggle() }
      TvPlayerButton(TvText.next, TvIconPaths.SkipForward, Modifier.named(TvText.next)) { TvPlayer.next() }
      val starLabel = if (starred) TvText.unfavorite else TvText.favorite
      TvPlayerButton(starLabel, TvIconPaths.Favorites, Modifier.padding(start = 10.dp).named(starLabel), filled = starred, on = starred, state = if (starred) TvText.on else TvText.off, onClick = onStar)
      val queueLabel = if (view == TvNowView.Queue) TvText.hideQueue else TvText.showQueue
      TvPlayerButton(queueLabel, TvIconPaths.Queue, Modifier.named(queueLabel), on = view == TvNowView.Queue, onClick = onQueue)
      val lyricsLabel = if (view == TvNowView.Lyrics) TvText.hideLyrics else TvText.showLyrics
      TvPlayerButton(lyricsLabel, TvIconPaths.Lyrics, Modifier.focusRequester(lyricsFocus).named(lyricsLabel), on = view == TvNowView.Lyrics, onClick = onLyrics)
      if (playOn.connected) {
        // The name says where it plays when that is another device ("Wiedergeben auf · PC").
        val playOnLabel = playOn.activeName?.let { "${TvText.playOn} · $it" } ?: TvText.playOn
        TvPlayerButton(playOnLabel, TvIconPaths.PlayOn, Modifier.focusRequester(playOnFocus).named(playOnLabel), on = playOn.activeName != null, onClick = onPlayOn)
      }
      TvPlayerButton(TvText.more, TvIconPaths.More, Modifier.focusRequester(moreFocus).named(TvText.more), onClick = onMore)
    }
    TvLabel(labels.getOrElse(focusedSlot) { "" }, fontSize = 13.sp, color = TvColors.Subtext, modifier = Modifier.padding(start = 4.dp))
  }
}

/**
 * A round icon button. [on] marks a switched-on toggle with a Mauve icon and a dot; [accent]
 * fills it in Mauve as the main action (Play in the "Jetzt läuft" block and
 * the full-screen player, like the desktop's `.fs-btn-play`).
 */
@Composable
internal fun TvPlayerButton(
  label: String,
  icon: String,
  modifier: Modifier = Modifier,
  filled: Boolean = false,
  big: Boolean = false,
  on: Boolean = false,
  accent: Boolean = false,
  state: String? = null,
  onClick: () -> Unit,
) {
  val size = if (big) TvButtonSize.playerBig else TvButtonSize.player
  Box(contentAlignment = Alignment.BottomCenter) {
    Surface(
      onClick = onClick,
      modifier = modifier.size(size).speaks(label, state),
      shape = ClickableShape(if (big) 27 else 22),
      colors = when {
        accent -> TvFocus.colors(container = TvColors.Accent, content = TvColors.OnAccent)
        else -> TvFocus.colors(container = TvColors.Surface0, content = if (on) TvColors.Mauve else TvColors.Text)
      },
      border = if (accent) TvFocus.ring(CircleShape) else TvFocus.border(CircleShape),
      scale = TvFocus.scale(),
    ) {
      Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val tint = LocalContentColor.current.let { if (on && it == TvColors.Base) TvColors.MauveDeep else it }
        TvIcon(icon, tint = tint, size = if (big) 24.dp else 20.dp, filled = filled)
      }
    }
    // Not colour alone: a switched-on toggle also carries a dot below.
    if (on) Box(Modifier.padding(top = size + 4.dp).size(5.dp).clip(CircleShape).background(TvColors.Mauve))
  }
}

/** Draft A: the queue beside the controls. Right enters it on the playing song, left leaves it. */
@Composable
private fun TvQueuePanel(player: TvPlayer.State, onLeave: FocusRequester) {
  val list = rememberLazyListState(initialFirstVisibleItemIndex = (player.index - 2).coerceAtLeast(0))
  val entry = remember { FocusRequester() }
  Column(
    Modifier.fillMaxSize().clip(RoundedCornerShape(14.dp)).background(TvColors.Mantle).padding(vertical = 14.dp),
    verticalArrangement = Arrangement.spacedBy(6.dp),
  ) {
    TvLabel(
      TvText.upNext.uppercase(),
      fontSize = 12.sp,
      fontWeight = FontWeight.SemiBold,
      letterSpacing = 1.2.sp,
      color = TvColors.Subtext,
      modifier = Modifier.padding(start = 20.dp),
    )
    LazyColumn(
      Modifier.fillMaxSize().focusRestorer(entry),
      state = list,
      contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
      verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
      itemsIndexed(player.queue, key = { i, s -> "$i:${s.id}" }) { i, song ->
        TvTrackRow(
          number = "${i + 1}",
          title = song.title,
          duration = song.duration,
          playing = i == player.index,
          modifier = (if (i == player.index) Modifier.focusRequester(entry) else Modifier)
            .focusProperties { left = onLeave },
          onClick = { TvPlayer.jumpTo(i) },
        )
      }
    }
  }
}

/** Draft B: the lyrics across the full width, the song small at the top, the controls below. */
@Composable
private fun TvLyricsStage(server: TvServer, player: TvPlayer.State, lyrics: TvLyrics?, controls: @Composable (Modifier) -> Unit) {
  Column(Modifier.fillMaxSize().padding(horizontal = 48.dp, vertical = 27.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
    Row(horizontalArrangement = Arrangement.spacedBy(18.dp), verticalAlignment = Alignment.CenterVertically) {
      TvCover(server, player.current?.coverArt, coverPx(96.dp), RoundedCornerShape(10.dp), player.current?.album ?: "", Modifier.size(96.dp))
      TvSongTitle(player.current, big = false)
    }
    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
      when {
        lyrics == null -> TvLyricsNote(TvText.lyricsLoading)
        lyrics.off -> TvLyricsNote(TvText.lyricsOff)
        lyrics.synced -> TvSyncedLyrics(lyrics, player.position)
        !lyrics.plain.isNullOrBlank() -> TvPlainLyrics(lyrics.plain)
        else -> TvLyricsNote(TvText.noLyrics)
      }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(28.dp), verticalAlignment = Alignment.Top) {
      // On the stage the bar only shows; left and right belong to the buttons beside it.
      TvSeekBar(player, Modifier.weight(1f).padding(top = 22.dp), seekable = false)
      controls(Modifier)
    }
  }
}

@Composable
private fun TvLyricsNote(text: String) {
  TvLabel(text, fontSize = 18.sp, color = TvColors.Subtext, textAlign = TextAlign.Center)
}

/** Timed lines; the sung one stays in the middle. Words already sung turn Mauve where the source times them. */
@Composable
private fun TvSyncedLyrics(lyrics: TvLyrics, position: Double) {
  val context = LocalContext.current
  val reduced = remember { Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }
  val at = lyrics.lineAt(position)
  val list = rememberLazyListState()
  BoxWithConstraints(Modifier.fillMaxSize()) {
    // The list is padded by half its height, so a line scrolled to the top of the content
    // stands in the middle; half a line more centres it.
    val lift = with(LocalDensity.current) { 20.dp.roundToPx() }
    LaunchedEffect(at) {
      val target = at.coerceAtLeast(0)
      if (reduced) list.scrollToItem(target, lift) else list.animateScrollToItem(target, lift)
    }
    LazyColumn(
      Modifier.fillMaxSize().semantics { spokenLabel(TvText.lyrics) },
      state = list,
      userScrollEnabled = false,
      contentPadding = PaddingValues(vertical = maxHeight / 2),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
      itemsIndexed(lyrics.lines) { i, line ->
        val sung = i == at
        val text = if (sung && line.words.isNotEmpty()) {
          buildAnnotatedString {
            for (w in line.words) {
              withStyle(SpanStyle(color = if (w.time <= position) TvColors.Mauve else TvColors.Text)) { append(w.text) }
            }
          }
        } else {
          buildAnnotatedString { append(line.text.ifBlank { "♪" }) }
        }
        // Lyrics are in the song's language, not the app's: no language mark on them.
        Text(
          text,
          fontSize = if (sung) 32.sp else 24.sp,
          lineHeight = if (sung) 40.sp else 31.sp,
          fontWeight = FontWeight.SemiBold,
          color = when {
            sung -> TvColors.Text
            i < at -> TvColors.Overlay2
            else -> Color(0xFF7F849C)
          },
          textAlign = TextAlign.Center,
          modifier = Modifier.fillMaxWidth(0.86f),
        )
      }
    }
  }
}

/** Untimed lyrics: a list the remote can walk through, one line per stop. */
@Composable
private fun TvPlainLyrics(plain: String) {
  val lines = remember(plain) { plain.lines() }
  LazyColumn(
    Modifier.fillMaxSize(),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(10.dp),
    contentPadding = PaddingValues(vertical = 24.dp),
  ) {
    itemsIndexed(lines) { _, line ->
      var focused by remember { mutableStateOf(false) }
      TvLabel(
        line.ifBlank { " " },
        fontSize = 24.sp,
        lineHeight = 31.sp,
        fontWeight = FontWeight.Medium,
        color = if (focused) TvColors.Text else TvColors.Subtext,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth(0.86f).onFocusChanged { focused = it.isFocused }.focusable(),
      )
    }
  }
}

/**
 * The playing song's waveform for the seek bar, or null until the engine has analysed it (a few
 * seconds after a song starts for the first time). Asks again every few seconds meanwhile.
 */
@Composable
private fun rememberTvWaveform(web: TvWeb, server: TvServer, song: TvSong?): List<Float>? {
  var wave by remember(song?.id) { mutableStateOf<List<Float>?>(null) }
  LaunchedEffect(song?.id) {
    val id = song?.id ?: return@LaunchedEffect
    val key = server.indexKey.ifEmpty { return@LaunchedEffect }
    repeat(20) {
      val args = org.json.JSONObject().put("trackId", id).put("serverKey", key)
      val list = runCatching { web.call("waveform", args) as? org.json.JSONArray }.getOrNull()
      if (list != null && list.length() > 0) {
        wave = List(list.length()) { i -> list.optDouble(i, 0.0).toFloat().coerceIn(0f, 1f) }
        return@LaunchedEffect
      }
      kotlinx.coroutines.delay(3_000)
    }
  }
  return wave
}

/** Draft B: bars mirrored around a middle line, played part in Mauve, the rest grey. */
@Composable
private fun TvWaveformBar(wave: List<Float>, share: Float, focused: Boolean) {
  // Desktop's fine waveform: peak curve as a light outer layer, mean curve
  // solid inside it, on a raster of 2 + 1 (bar, gap). `wave`: 500 peaks, then 500 means.
  val played = TvColors.Mauve
  val rest = TvColors.Text
  androidx.compose.foundation.Canvas(Modifier.fillMaxWidth().height(if (focused) 30.dp else 26.dp)) {
    val bins = wave.size / 2
    if (bins == 0) return@Canvas
    val n = (size.width / 3.dp.toPx()).toInt().coerceAtLeast(1)
    val step = size.width / n
    val bw = minOf(2.dp.toPx(), step)
    val mid = size.height / 2
    for (i in 0 until n) {
      val from = i * bins / n
      val to = maxOf(from + 1, (i + 1) * bins / n)
      var outer = 0f
      var innerSum = 0f
      for (j in from until to) {
        outer = maxOf(outer, wave[j])
        innerSum += wave[bins + j]
      }
      outer = maxOf(0.06f, outer)
      val inner = innerSum / (to - from)
      val isPlayed = (i + 0.5f) / n < share
      val color = if (isPlayed) played else rest
      val alpha = if (isPlayed) 1f else if (focused) 0.4f else 0.28f
      val x = i * step + (step - bw) / 2
      val ho = maxOf(2f, outer * size.height)
      val hi = minOf(ho, maxOf(1f, inner * size.height))
      drawRect(color.copy(alpha = alpha * 0.45f), androidx.compose.ui.geometry.Offset(x, mid - ho / 2), androidx.compose.ui.geometry.Size(bw, ho))
      drawRect(color.copy(alpha = if (isPlayed) 1f else minOf(1f, alpha + 0.2f)), androidx.compose.ui.geometry.Offset(x, mid - hi / 2), androidx.compose.ui.geometry.Size(bw, hi))
    }
  }
}
