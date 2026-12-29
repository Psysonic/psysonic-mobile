package dev.psysonic.player

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.Surface
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * The groups of the TV settings. A setting gets a group of its own rather than a catch-all:
 * a few more entries are easier to find than a setting filed where it does not belong.
 */
private enum class TvSettingsGroup {
  Server, Hub, Lastfm, Scrobbling, Playback, Lyrics, Personal, About;

  val label: String
    get() = when (this) {
      Server -> TvText.groupServer
      Hub -> TvText.groupHub
      Lastfm -> TvLastfmInfo.NAME
      Scrobbling -> TvText.groupScrobbling
      Playback -> TvText.groupPlayback
      Lyrics -> TvText.groupLyrics
      Personal -> TvText.groupPersonal
      About -> TvText.groupAbout
    }
}

/** A size in MB as the settings show it ("512 MB", "2 GB"). */
private fun sizeLabel(mb: Long): String =
  if (mb >= 1024) "${"%.1f".format(mb / 1024.0).removeSuffix(".0").removeSuffix(",0")} GB" else "$mb MB"

/** One pick in a choice sheet. */
/** [labelLanguage]: the language the label is written in when it is not the app's (a language's own name). */
private data class TvChoice(val id: String, val label: String, val note: String, val danger: Boolean = false, val labelLanguage: String? = null)

/** A sheet open over the page: a choice for a row, or a question before an action. */
private sealed class TvSheet {
  /** [current]: the choice in force; null for a list of actions, none of which is one. */
  class Choice(val title: String, val choices: List<TvChoice>, val current: String?, val onPick: (String) -> Unit) : TvSheet()
  /** On/off switches that stay open while switching (the lyrics sources). */
  class Toggles(val title: String, val note: String) : TvSheet()
  /** Transitions: the choice stays open, crossfade adds its length below. */
  object Transition : TvSheet()
  /** Levelling: the choice stays open, loudness adds its target below. */
  object Levelling : TvSheet()
  /** The player's "Mehr": the sound settings with their values, each opening its choice. */
  /** The player's "Mehr": [goTo] (to the artist, to the album) above the sound [rows]. */
  class More(val rows: List<TvChoice>, val goTo: List<TvGoTo> = emptyList(), val onOpen: (String) -> Unit) : TvSheet()
  class Confirm(val title: String, val text: String, val action: String, val danger: Boolean = false, val onConfirm: () -> Unit) : TvSheet()
  /** Whether the hub gets the [count] listens from before too: both answers are fine. */
  class TakeOver(val count: Int, val onAnswer: (Boolean) -> Unit) : TvSheet()
  /** What the hub is and where to get it (draft C). */
  object HubInfo : TvSheet()
  /** The Last.fm sign-in as a QR code for the phone. */
  class Lastfm(val info: TvLastfmInfo?, val onStart: () -> Unit) : TvSheet()
  /** The rail's entries: on and off, and in which order. */
  object Rail : TvSheet()
}

/** The index state of one server, as `librarySyncStatus` answers it. */
private data class TvSyncState(val serverId: String, val name: String, val running: Boolean, val count: Int, val lastSyncAt: Long?, val error: String?)

private fun syncStatesOf(a: org.json.JSONArray?): List<TvSyncState>? {
  if (a == null) return null
  return List(a.length()) { i ->
    a.getJSONObject(i).let {
      TvSyncState(
        serverId = it.optString("serverId"),
        name = it.optString("name"),
        running = it.optBoolean("running"),
        count = it.optInt("count"),
        lastSyncAt = if (it.isNull("lastSyncAt")) null else it.optLong("lastSyncAt"),
        error = if (it.isNull("error")) null else it.optString("error").ifBlank { null },
      )
    }
  }
}

private fun syncValue(s: TvSyncState?, now: Long): String {
  if (s == null) return TvText.loading
  if (s.running) return if (s.count > 0) "${TvText.syncRunning} ${s.count} ${TvText.syncTracks}" else TvText.syncRunning
  if (s.error != null) return TvText.syncError
  val at = s.lastSyncAt ?: return TvText.syncNever
  // In the app's language (it was German in every language).
  val (unit, n) = TvRules.syncAgo(now - at)
  return when (unit) {
    TvRules.AgoUnit.JustNow -> TvText.syncJustNow
    TvRules.AgoUnit.Minutes -> TvText.syncAgoMinutes(n)
    TvRules.AgoUnit.Hours -> TvText.syncAgoHours(n)
    TvRules.AgoUnit.Days -> TvText.syncAgoDays(n)
  }
}

/** One lyrics source as the shared list holds it; the list's order is the order they are asked in. */
data class TvLyricsSource(val id: String, val enabled: Boolean)

private fun lyricsSourceName(id: String) = when (id) {
  "server" -> TvText.lyricsSourceServer
  "lrclib" -> "LRCLIB"
  "netease" -> "Netease"
  else -> id
}

private fun lyricsSourceNote(id: String) = when (id) {
  "server" -> ""
  else -> TvText.lyricsSourceWebNote
}

/** The playback settings as the settings page shows them (web side `tvAudioSettings`). */
data class TvPlaybackSettings(
  val transition: String,
  val crossfadeSecs: Int,
  val levelling: String,
  val loudnessTargetLufs: Int,
  val loudnessTargets: List<Int>,
  val eqEnabled: Boolean,
  val eqPreset: String?,
  val eqPresets: List<String>,
)

private fun playbackSettingsOf(o: JSONObject?): TvPlaybackSettings? {
  if (o == null || !o.has("transition")) return null
  val presets = o.optJSONArray("eqPresets")
  return TvPlaybackSettings(
    transition = o.optString("transition", "off"),
    crossfadeSecs = o.optDouble("crossfadeSecs", 3.0).toInt(),
    levelling = o.optString("levelling", "off"),
    loudnessTargetLufs = o.optDouble("loudnessTargetLufs", -12.0).toInt(),
    loudnessTargets = o.optJSONArray("loudnessTargets")?.let { a -> List(a.length()) { a.getInt(it) } }
      ?: listOf(-10, -12, -14, -16),
    eqEnabled = o.optBoolean("eqEnabled"),
    eqPreset = if (o.isNull("eqPreset")) null else o.optString("eqPreset").ifEmpty { null },
    eqPresets = if (presets == null) emptyList() else List(presets.length()) { presets.getString(it) },
  )
}

// Getters: the texts are read on every use. Built once, the lists kept the language they
// were first shown in.
private val transitionChoices get() = listOf(
  TvChoice("off", TvText.transitionOff, ""),
  TvChoice("gapless", TvText.transitionGapless, ""),
  TvChoice("crossfade", TvText.transitionCrossfade, ""),
  TvChoice("autodj", TvText.transitionAutodj, TvText.transitionAutodjNote),
)

/** The ReplayGain ways of levelling; "off" and the measured loudness stand apart in the sheet. */
private val replayGainChoices get() = listOf(
  TvChoice("track", TvText.levellingTrack, ""),
  TvChoice("album", TvText.levellingAlbum, TvText.levellingAlbumNote),
  TvChoice("auto", TvText.levellingAuto, TvText.levellingAutoNote),
)

/** "−12 LUFS", with a real minus sign as the phone shows it. */
private fun lufsLabel(target: Int) = "${if (target < 0) "\u2212" else ""}${kotlin.math.abs(target)} LUFS"

/** The enabled lyrics sources in order, "off" when none; null while not loaded. */
private fun lyricsValueOf(sources: List<TvLyricsSource>?): String? {
  val on = sources?.filter { it.enabled }?.map { lyricsSourceName(it.id) } ?: return null
  return if (on.isEmpty()) TvText.lyricsOffValue else on.joinToString(" → ")
}

/** The TV's language by name, "system" when it follows the device; null while not loaded. */
private fun languageLabelOf(languages: JSONObject?): String? {
  if (languages == null) return null
  val list = languages.optJSONArray("languages")
  val current = languages.optString("current")
  if (list != null) for (i in 0 until list.length()) {
    val o = list.optJSONObject(i) ?: continue
    if (o.optString("code") == current) return o.optString("name")
  }
  return TvText.languageSystem
}

private fun backdropLabelOf(b: TvLook.Backdrop) = when (b) {
  TvLook.Backdrop.Cover -> TvText.backdropCover
  TvLook.Backdrop.Artist -> TvText.backdropArtist
  TvLook.Backdrop.Off -> TvText.backdropOff
}

private fun transitionValue(p: TvPlaybackSettings) = when (p.transition) {
  "gapless" -> TvText.transitionGapless
  "autodj" -> TvText.transitionAutodj
  "crossfade" -> "${TvText.transitionCrossfade} · ${p.crossfadeSecs} ${TvText.seconds}"
  else -> TvText.transitionOff
}

private fun levellingValue(p: TvPlaybackSettings) = when (p.levelling) {
  "loudness" -> "${TvText.levellingLoudness} · ${lufsLabel(p.loudnessTargetLufs)}"
  else -> replayGainChoices.firstOrNull { it.id == p.levelling }?.label ?: TvText.levellingOff
}

private fun eqValue(p: TvPlaybackSettings) = if (p.eqEnabled) p.eqPreset ?: TvText.eqCustom else TvText.eqOff

private fun lyricsSourcesOf(o: JSONObject?): List<TvLyricsSource>? {
  val list = o?.optJSONArray("lyricsSources") ?: return null
  return List(list.length()) { i -> list.getJSONObject(i).let { TvLyricsSource(it.optString("id"), it.optBoolean("enabled")) } }
}

/**
 * Settings: groups on the left, the group's rows on the right with the value in the row.
 * OK on a row opens its choice as a sheet from the right; Back closes it, the focus stays on
 * the row it came from.
 */
@Composable
fun TvSettingsPage(web: TvWeb, server: TvServer) {
  val scope = rememberCoroutineScope()
  val context = LocalContext.current
  var group by remember { mutableStateOf(TvSettingsGroup.Server) }
  // The right column (draft B): the focused setting's choice, built on every read so it
  // follows the values; a question asked from it stands there until the focus is back on
  // the setting. Nothing slides in: the choice is on the page before the focus goes in.
  var detail by remember { mutableStateOf<(() -> TvSheet?)?>(null) }
  var inDetail by remember { mutableStateOf(false) }
  val detailEntry = remember { FocusRequester() }
  /** A sheet asked from the right column takes the focus once it is composed (see [ask]). */
  var enterAsked by remember { mutableStateOf(false) }
  var lyricsSources by remember { mutableStateOf<List<TvLyricsSource>?>(null) }
  var playback by remember { mutableStateOf<TvPlaybackSettings?>(null) }
  var credits by remember { mutableStateOf<TvCredits?>(null) }
  val rowsScroll = rememberScrollState()
  val rowsFocus = remember { FocusRequester() }
  val groupsEntry = remember { FocusRequester() }
  var returnTo by remember { mutableStateOf<FocusRequester?>(null) }
  var syncStates by remember { mutableStateOf<List<TvSyncState>?>(null) }
  var servers by remember { mutableStateOf<List<TvServerItem>?>(null) }
  var serversKick by remember { mutableStateOf(0) }
  var editing by remember { mutableStateOf<TvServerItem?>(null) }
  var adding by remember { mutableStateOf(false) }
  val serversEntry = remember { FocusRequester() }
  var now by remember { mutableStateOf(System.currentTimeMillis()) }
  var syncKick by remember { mutableStateOf(0) }
  var hub by remember { mutableStateOf<TvHubInfo?>(null) }
  // Loaded with the page: the language row shows it.
  var languages by remember { mutableStateOf<JSONObject?>(null) }
  LaunchedEffect(Unit) { languages = runCatching { web.call("languages") as? JSONObject }.getOrNull() }
  var hubConnectOpen by remember { mutableStateOf(false) }
  var hubKick by remember { mutableStateOf(0) }
  val hubEntry = remember { FocusRequester() }
  var lastfm by remember { mutableStateOf<TvLastfmInfo?>(null) }
  val lastfmEntry = remember { FocusRequester() }

  // The hub row follows sign-in and connection; a closed sign-in page looks again at once.
  LaunchedEffect(hubKick, group == TvSettingsGroup.Hub) {
    while (true) {
      runCatching { web.call("hubState") as? JSONObject }.getOrNull()?.let(::tvHubInfoOf)?.let { hub = it }
      // Just switched on, the hub's answer and the question about earlier listens show soon.
      delay(if (group == TvSettingsGroup.Hub) 2_000 else 5_000)
    }
  }

  // The sync rows follow the index: often while a sync runs, rarely otherwise. A started
  // sync restarts the loop, so it looks again at once at the faster pace.
  LaunchedEffect(syncKick) {
    while (true) {
      runCatching { web.call("librarySyncStatus") as? org.json.JSONArray }.getOrNull()
        ?.let(::syncStatesOf)?.let { syncStates = it }
      now = System.currentTimeMillis()
      delay(if (syncStates.orEmpty().any { it.running }) 2_000 else 20_000)
    }
  }

  // The server list: on opening, after a change, and when the active server changes.
  LaunchedEffect(serversKick, server.id) {
    runCatching { web.call("serverList") as? org.json.JSONArray }.getOrNull()
      ?.let(::tvServerItemsOf)?.let { servers = it }
  }

  /** Takes a `settings` answer: the page shows it, the queue plays by it. */
  fun take(answer: JSONObject?) {
    if (answer == null) return
    lyricsSourcesOf(answer)?.let { lyricsSources = it }
    playbackSettingsOf(answer)?.let { playback = it }
    tvCreditsOf(answer)?.let { credits = it }
    TvPlayer.applySettings(answer)
  }

  /** A playback setting changed: shown at once, then sent to the web side. */
  fun change(call: String, args: JSONObject, optimistic: (TvPlaybackSettings) -> TvPlaybackSettings) {
    playback = playback?.let(optimistic)
    scope.launch { take(runCatching { web.call(call, args) as? JSONObject }.getOrNull()) }
  }

  // Opened by the focus resting on its rail entry, the page keeps its first focus for later.
  val entry = LocalTvPageEntry.current
  LaunchedEffect(Unit) {
    val answer = runCatching { web.call("settings") as? JSONObject }.getOrNull()
    take(answer)
    if (lyricsSources == null) lyricsSources = emptyList()
    entry.focus(groupsEntry)
  }

  /** Back to the setting the choice belongs to; its focus shows its own choice again. */
  fun closeSheet() {
    returnTo?.let { r -> scope.launch { focusWhenReady(r) } }
  }
  BackHandler(enabled = inDetail) { closeSheet() }

  /** Into the right column, on the chosen option. */
  fun enter() {
    scope.launch { focusWhenReady(detailEntry) }
  }

  /** A new Last.fm state. What has the focus on the right may leave with it: then back to the setting first. */
  fun takeLastfm(next: TvLastfmInfo?) {
    next ?: return
    val changes = lastfm?.connected != next.connected || lastfm?.failed != next.failed
    if (changes && inDetail && returnTo == lastfmEntry) runCatching { lastfmEntry.requestFocus() }
    lastfm = next
  }

  // While its tab is open: the phone's confirmation shows within seconds.
  LaunchedEffect(group) {
    while (group == TvSettingsGroup.Lastfm) {
      takeLastfm(tvLastfmInfoOf(runCatching { web.call("lastfmState") as? JSONObject }.getOrNull()))
      delay(2_000)
    }
  }

  var excluded by remember { mutableStateOf<TvExcluded?>(null) }
  /** Changes or reads the excluded artists; the answer is the new state. */
  suspend fun askExcluded(call: String, args: JSONObject = JSONObject()) {
    tvExcludedOf(runCatching { web.call(call, args) as? JSONObject }.getOrNull())?.let { excluded = it }
  }
  LaunchedEffect(group) { if (group == TvSettingsGroup.Scrobbling) askExcluded("excludedArtists") }

  /** A question or a next choice, asked from the right column: it replaces what stands there. */
  fun ask(next: TvSheet) {
    // The option that asked leaves with its sheet. A focus left without its node falls to the
    // rail, which lets it go only to the right: the focus waits on the setting the sheet belongs
    // to (its focus shows that setting's own choice, so the next sheet is set after it).
    returnTo?.let { runCatching { it.requestFocus() } }
    detail = { next }
    // Not now: the entry is still the old sheet's option until the new sheet is composed, and a
    // focus put there leaves with it. The new sheet takes the focus itself.
    enterAsked = true
  }

  /** A setting with a choice: focused, the choice stands on the right (OK goes into it). */
  fun Modifier.showing(focus: FocusRequester, build: () -> TvSheet?): Modifier =
    // While the focus is in the choice, a quiet frame keeps the setting it belongs to in view.
    then(if (inDetail && returnTo == focus) Modifier.border(2.dp, TvColors.Mauve.copy(alpha = TvRules.DETAIL_OWNER_FRAME_ALPHA), RoundedCornerShape(12.dp)) else Modifier)
    .focusRequester(focus).onFocusChanged {
      if (it.isFocused) {
        returnTo = focus
        detail = build
      }
    }

  /** A setting without a choice: the right column stays empty while it has the focus. */
  fun Modifier.plain(): Modifier = onFocusChanged { if (it.isFocused) detail = null }

  // Another group: nothing of the last one stays on the right.
  LaunchedEffect(group) { detail = null }

  val version = remember {
    runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: ""
  }

  Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize().padding(start = 40.dp, end = 48.dp, top = 27.dp, bottom = 27.dp)) {
      TvLabel(
        TvText.settings,
        fontSize = 24.sp,
        fontWeight = FontWeight.SemiBold,
        fontFamily = TvFonts.Display,
        color = TvColors.Text,
        modifier = Modifier.padding(bottom = 14.dp).semantics { heading() },
      )
      // The groups as tabs, like the album sorts: the focus picks the group, Down goes into its
      // settings. Coming up from them lands on the chosen tab, not the nearest one.
      Row(
        Modifier
          .padding(bottom = 20.dp)
          // With large text the tabs are wider than the page: the focus scrolls them along. The
          // inset keeps the focused tab's edge, which reaches a little out of it, from being cut.
          .offset(x = (-6).dp)
          .horizontalScroll(rememberScrollState())
          .padding(horizontal = 6.dp)
          .focusRestorer(groupsEntry)
          .focusGroup(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        for (g in TvSettingsGroup.entries) {
          Box((if (g == group) Modifier.focusRequester(groupsEntry) else Modifier).focusProperties { down = rowsFocus }) {
            TvChip(g.label, selected = g == group, selectOnFocus = true, onSelect = { group = g }) {
              group = g
              scope.launch { focusWhenReady(rowsFocus) }
            }
          }
        }
      }
      if (group == TvSettingsGroup.About) {
        TvAboutGroup(version, credits, rowsFocus)
      } else Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(28.dp)) {
        Column(
          Modifier.width(textWidth(430.dp, 200.dp)).fillMaxHeight().verticalScroll(rowsScroll).focusRequester(rowsFocus).focusGroup(),
          verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          when (group) {
            TvSettingsGroup.Server -> {
              val list = servers.orEmpty()
              val others = list.filter { !it.active }
              // A sync started from a server's sheet: shown at once, then the status loop takes over.
              fun startSync(item: TvServerItem, kind: String) {
                syncStates = syncStates?.map { if (it.serverId == item.id) it.copy(running = true, count = 0) else it }
                closeSheet()
                scope.launch {
                  runCatching { web.call("librarySync", JSONObject().put("serverId", item.id).put("kind", kind)) }
                  syncKick++
                }
              }
              fun askRemove(item: TvServerItem) {
                val next = list.firstOrNull { it.id != item.id }
                val lines = buildList {
                  if (item.active) add(if (next != null) TvText.serverRemoveActive(next.label) else TvText.serverRemoveLast)
                  add(TvText.serverRemoveWhat)
                  item.tracks?.takeIf { it > 0 }?.let { add(TvText.serverRemoveIndex(it)) }
                  add(TvText.serverRemoveKeeps)
                }
                ask(TvSheet.Confirm(TvText.serverRemoveQuestion(item.label), lines.joinToString("\n"), TvText.serverRemoveAction, danger = true) {
                  detail = null
                  // The list drops it at once; the focus goes to the first server that stays.
                  servers = servers?.filter { it.id != item.id }
                  returnTo = serversEntry
                  scope.launch {
                    TvPlayer.stopIfFrom(item.id)
                    // Stations belong to the active server.
                    if (item.active) tvAttempt { TvRadio.stop(web) }
                    tvAttempt { web.call("serverRemove", JSONObject().put("serverId", item.id)) }
                    serversKick++
                    syncKick++
                    focusWhenReady(serversEntry)
                  }
                })
              }
              /** What can be done with a server: its choice on the right. */
              fun serverActions(item: TvServerItem): TvSheet {
                val choices = buildList {
                  if (!item.active) add(TvChoice("switch", TvText.serverSwitch, ""))
                  add(TvChoice("sync", TvText.syncRow, syncValue(syncStates?.firstOrNull { it.serverId == item.id }, now).takeIf { syncStates?.any { it.serverId == item.id } == true } ?: ""))
                  add(TvChoice("edit", TvText.serverEdit, TvText.serverEditNote))
                  add(TvChoice("remove", TvText.serverRemove, "", danger = true))
                }
                return TvSheet.Choice(item.label, choices, current = "") { pick ->
                  when (pick) {
                    "switch" -> {
                      closeSheet()
                      scope.launch {
                        runCatching { web.call("serverSwitch", JSONObject().put("serverId", item.id)) }
                        serversKick++
                        syncKick++
                      }
                    }
                    "sync" -> ask(TvSheet.Choice(
                      TvText.syncRow,
                      listOf(
                        TvChoice("delta", TvText.syncDelta, TvText.syncDeltaNote),
                        TvChoice("full", TvText.syncFull, TvText.syncFullNote),
                      ),
                      current = "",
                    ) { kind -> startSync(item, kind) })
                    "edit" -> {
                      detail = null
                      editing = item
                    }
                    "remove" -> askRemove(item)
                  }
                }
              }
              @Composable
              fun ServerRow(item: TvServerItem, focus: FocusRequester) {
                val note = listOfNotNull(
                  item.host.takeIf { it != item.label },
                  item.username.ifBlank { null },
                  item.tracks?.takeIf { it > 0 }?.let(TvText::tracks),
                ).joinToString(" · ")
                TvSettingRow(
                  item.label, note,
                  arrow = true, onLeft = FocusRequester.Default,
                  modifier = Modifier.showing(focus) { serverActions(item) },
                ) { enter() }
              }

              list.firstOrNull { it.active }?.let { active ->
                TvSectionLabel(TvText.serverActive)
                ServerRow(active, serversEntry)
              }
              if (others.isNotEmpty()) {
                TvSectionLabel(TvText.serverOthers)
                others.forEachIndexed { i, item ->
                  val focus = if (list.none { it.active } && i == 0) serversEntry else remember(item.id) { FocusRequester() }
                  ServerRow(item, focus)
                }
              }
              val addFocus = remember { FocusRequester() }
              TvSettingRow(TvText.addServer, "", arrow = true, onLeft = FocusRequester.Default, modifier = Modifier.focusRequester(addFocus).plain()) {
                returnTo = addFocus
                adding = true
              }
              val logoutFocus = remember { FocusRequester() }
              val logoutQuestion = TvSheet.Confirm(TvText.logoutRow, TvText.logoutQuestion, TvText.logoutRow) {
                  detail = null
                  scope.launch {
                    // Music off before the sign-in goes: nothing plays or syncs behind the login.
                    TvPlayer.stop()
                    tvAttempt { TvRadio.stop(web) }
                    tvAttempt { web.call("logout") }
                  }
              }
              TvSettingRow(
                TvText.logoutRow, "", arrow = true, onLeft = FocusRequester.Default,
                modifier = Modifier.showing(logoutFocus) { logoutQuestion },
              ) { enter() }
            }
            TvSettingsGroup.Hub -> {
              val h = hub
              // Not everyone knows what a hub is: first what it is and where to get it.
              val infoFocus = remember { FocusRequester() }
              TvSettingRow(
                TvText.hubInfoRow, "", arrow = true, onLeft = FocusRequester.Default,
                modifier = Modifier.showing(infoFocus) { TvSheet.HubInfo },
              ) { enter() }
              if (h == null || !h.signedIn) {
                TvSettingRow(
                  TvText.hubConnect, TvText.hubConnectNote, arrow = true, onLeft = FocusRequester.Default,
                  modifier = Modifier.focusRequester(hubEntry).plain(),
                ) {
                  returnTo = hubEntry
                  hubConnectOpen = true
                }
              } else {
                val status = when (h.status) {
                  "connected" -> "${TvText.hubOnline} · ${TvText.hubDevices(h.devices)}"
                  "off", "" -> TvText.hubSignedIn
                  else -> TvText.hubOffline
                }
                TvSettingRow(TvText.hubRow, status, value = h.host, onLeft = FocusRequester.Default, modifier = Modifier.plain())
              }
              // Before sign-in the name the TV will give itself, not the web side's default.
              if (h != null) TvSettingRow(TvText.hubDeviceName, "", value = if (h.signedIn) h.deviceName else tvHubDeviceName(context), onLeft = FocusRequester.Default, modifier = Modifier.plain())
              val scrobble = h?.scrobble
              if (h != null && h.signedIn && scrobble != null) {
                val scrobbleFocus = remember { FocusRequester() }
                /** Shown at once; the hub's answer follows with the next look. */
                fun send(call: String, args: JSONObject, next: TvHubScrobble) {
                  hub = h.copy(scrobble = next)
                  scope.launch {
                    runCatching { web.call(call, args) }
                    hubKick++
                  }
                }
                TvSettingRow(
                  TvText.scrobbleHere, scrobble.noteText, onLeft = FocusRequester.Default, switchOn = scrobble.on,
                  modifier = Modifier.focusRequester(scrobbleFocus).plain(),
                ) { send("hubScrobble", JSONObject().put("on", !scrobble.on), scrobble.copy(on = !scrobble.on, question = 0)) }
                scrobble.asked?.let { count ->
                  val askFocus = remember { FocusRequester() }
                  // It comes a moment after the switch, often below the edge.
                  val inView = remember { BringIntoViewRequester() }
                  LaunchedEffect(Unit) { inView.bringIntoView() }
                  TvSettingRow(
                    TvText.takeOverTitle, "", arrow = true, onLeft = FocusRequester.Default,
                    modifier = Modifier.bringIntoViewRequester(inView).semantics { liveRegion = LiveRegionMode.Polite }.showing(askFocus) {
                      TvSheet.TakeOver(count) { takeOver ->
                        // This row goes with its question: the focus moves up first.
                        runCatching { scrobbleFocus.requestFocus() }
                        send("hubScrobbleAnswer", JSONObject().put("takeOver", takeOver), scrobble.copy(question = 0))
                      }
                    },
                  ) { enter() }
                }
              }
              if (h != null && h.signedIn) {
                val outFocus = remember { FocusRequester() }
                val outQuestion = TvSheet.Confirm(TvText.hubSignOut, TvText.hubSignOutQuestion, TvText.hubSignOut) {
                  detail = null
                  scope.launch {
                    runCatching { web.call("hubSignOut") }
                    hubKick++
                    focusWhenReady(infoFocus)
                  }
                }
                TvSettingRow(TvText.hubSignOut, "", arrow = true, onLeft = FocusRequester.Default, modifier = Modifier.showing(outFocus) { outQuestion }) { enter() }
              }
            }
            TvSettingsGroup.Lastfm -> {
              val l = lastfm
              // One row for both states: confirmed on the phone, it changes under the focus.
              TvSettingRow(
                if (l == null || l.connected) TvLastfmInfo.NAME else TvText.lastfmConnect,
                when {
                  l == null -> ""
                  !l.connected -> TvText.lastfmConnectNote
                  l.reconnect -> TvText.lastfmReconnect
                  else -> TvText.lastfmConnected
                },
                value = if (l == null) TvText.loading else l.user.takeIf { l.connected && it.isNotEmpty() },
                arrow = l?.connected == false, onLeft = FocusRequester.Default,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }.showing(lastfmEntry) {
                  if (lastfm?.connected != false) null
                  else TvSheet.Lastfm(lastfm) {
                    scope.launch { takeLastfm(tvLastfmInfoOf(runCatching { web.call("lastfmStart") as? JSONObject }.getOrNull())) }
                  }
                },
              ) { if (lastfm?.connected == false) enter() }
              if (l?.connected == true) {
                val outFocus = remember { FocusRequester() }
                val outQuestion = TvSheet.Confirm(TvText.lastfmSignOut, TvText.lastfmSignOutQuestion, TvText.lastfmSignOut) {
                  scope.launch {
                    val next = tvLastfmInfoOf(runCatching { web.call("lastfmDisconnect") as? JSONObject }.getOrNull()) ?: return@launch
                    // This row goes with the connection: the focus moves up first.
                    runCatching { lastfmEntry.requestFocus() }
                    takeLastfm(next)
                  }
                }
                TvSettingRow(TvText.lastfmSignOut, "", arrow = true, onLeft = FocusRequester.Default, modifier = Modifier.showing(outFocus) { outQuestion }) { enter() }
              }
            }
            TvSettingsGroup.Scrobbling -> {
              val x = excluded
              val listFocus = remember { FocusRequester() }
              TvSettingRow(
                TvText.excludedTitle, if (x?.artists?.isEmpty() == true) TvText.excludedEmpty else "",
                value = if (x == null) TvText.loading else x.artists.size.takeIf { it > 0 }?.toString(),
                arrow = !x?.artists.isNullOrEmpty(), onLeft = FocusRequester.Default,
                modifier = Modifier.showing(listFocus) {
                  excluded?.artists?.takeIf { it.isNotEmpty() }?.let { names ->
                    TvSheet.Choice(TvText.excludedTitle, names.map { TvChoice(it, it, TvText.scrobbleAgain) }, current = null) { name ->
                      closeSheet()
                      scope.launch { askExcluded("setExcluded", JSONObject().put("name", name).put("excluded", false)) }
                    }
                  }
                },
              ) { if (!excluded?.artists.isNullOrEmpty()) enter() }
              if (x != null) TvSettingRow(
                TvText.excludedServer, TvText.excludedServerNote, onLeft = FocusRequester.Default, switchOn = x.alsoOnServer, moreNoteLines = 1,
                modifier = Modifier.plain(),
              ) {
                excluded = x.copy(alsoOnServer = !x.alsoOnServer)
                scope.launch { askExcluded("setExcludedOnServer", JSONObject().put("on", !x.alsoOnServer)) }
              }
            }
            TvSettingsGroup.Playback -> {
              val p = playback
              val transitionFocus = remember { FocusRequester() }
              val levellingFocus = remember { FocusRequester() }
              val eqFocus = remember { FocusRequester() }
              TvSettingRow(
                TvText.transitionRow, "",
                value = p?.let(::transitionValue) ?: TvText.loading, arrow = true, onLeft = FocusRequester.Default,
                modifier = Modifier.showing(transitionFocus) { if (playback == null) null else TvSheet.Transition },
              ) { enter() }
              TvSettingRow(
                TvText.levellingRow, TvText.levellingRowNote,
                value = p?.let(::levellingValue) ?: TvText.loading, arrow = true, onLeft = FocusRequester.Default,
                modifier = Modifier.showing(levellingFocus) { if (playback == null) null else TvSheet.Levelling },
              ) { enter() }
              TvSettingRow(
                TvText.eqRow, "",
                value = p?.let(::eqValue) ?: TvText.loading, arrow = true, onLeft = FocusRequester.Default,
                modifier = Modifier.showing(eqFocus) {
                  playback?.let { now ->
                    val choices = listOf(TvChoice("", TvText.eqOff, "")) + now.eqPresets.map { TvChoice(it, it, "") }
                    TvSheet.Choice(TvText.eqRow, choices, if (now.eqEnabled) now.eqPreset.orEmpty() else "") { id ->
                      if (id.isEmpty()) change("setEq", JSONObject().put("enabled", false)) { it.copy(eqEnabled = false) }
                      else change("setEq", JSONObject().put("preset", id).put("enabled", true)) { it.copy(eqEnabled = true, eqPreset = id) }
                      closeSheet()
                    }
                  }
                },
              ) { enter() }
              // Hot cache: OK switches it, the limit steps with Left and Right.
              val hotOn by TvHotCache.enabled.collectAsState()
              val hotLimit by TvHotCache.limitMb.collectAsState()
              val hotUsed by TvHotCache.usedBytes.collectAsState()
              TvSettingRow(
                TvText.hotCacheRow,
                if (hotOn) TvText.hotCacheNote(sizeLabel(hotUsed / (1024 * 1024))) else TvText.hotCacheNoteOff,
                value = if (hotOn) TvText.hotCacheOn else TvText.hotCacheOff,
                onLeft = FocusRequester.Default,
                modifier = Modifier.plain(),
              ) { TvHotCache.setEnabled(!hotOn) }
              if (hotOn) {
                val at = TvHotCache.LIMITS.indexOf(hotLimit).coerceAtLeast(0)
                TvSettingStepper(
                  TvText.hotCacheLimit, TvText.hotCacheLimitNote, sizeLabel(hotLimit.toLong()),
                  modifier = Modifier.plain(),
                  onLower = { TvHotCache.LIMITS.getOrNull(at - 1)?.let(TvHotCache::setLimit) },
                  onRaise = { TvHotCache.LIMITS.getOrNull(at + 1)?.let(TvHotCache::setLimit) },
                )
              }
            }
            TvSettingsGroup.Lyrics -> {
              val lyricsFocus = remember { FocusRequester() }
              val value = lyricsValueOf(lyricsSources) ?: TvText.loading
              TvSettingRow(
                TvText.lyricsRow, "", value = value, arrow = true, onLeft = FocusRequester.Default,
                modifier = Modifier.showing(lyricsFocus) { TvSheet.Toggles(TvText.lyricsSourcesTitle, TvText.lyricsSourcesNote) },
              ) { enter() }
            }
            TvSettingsGroup.Personal -> {
              val backdrop by TvLook.backdrop.collectAsState()
              val backdropFocus = remember { FocusRequester() }
              TvSettingRow(
                TvText.backdropRow, "", value = backdropLabelOf(backdrop), arrow = true, onLeft = FocusRequester.Default,
                modifier = Modifier.showing(backdropFocus) {
                  TvSheet.Choice(
                    TvText.backdropRow,
                    listOf(
                      TvChoice(TvLook.Backdrop.Cover.id, TvText.backdropCover, TvText.backdropCoverNote),
                      TvChoice(TvLook.Backdrop.Artist.id, TvText.backdropArtist, TvText.backdropArtistNote),
                      TvChoice(TvLook.Backdrop.Off.id, TvText.backdropOff, TvText.backdropOffNote),
                    ),
                    current = TvLook.backdrop.value.id,
                  ) { id ->
                    TvLook.Backdrop.entries.firstOrNull { it.id == id }?.let(TvLook::setBackdrop)
                    closeSheet()
                  }
                },
              ) { enter() }
              // The TV's own language: one of the app's languages, or the device's.
              val languageFocus = remember { FocusRequester() }
              TvSettingRow(
                TvText.languageRow, "", value = languageLabelOf(languages) ?: TvText.loading, arrow = true, onLeft = FocusRequester.Default,
                modifier = Modifier.showing(languageFocus) {
                  languages?.let { now ->
                    val list = now.optJSONArray("languages")
                    val names = buildList {
                      if (list != null) for (i in 0 until list.length()) list.optJSONObject(i)?.let { add(it.optString("code") to it.optString("name")) }
                    }
                    TvSheet.Choice(
                      TvText.languageRow,
                      listOf(TvChoice("", TvText.languageSystem, "")) + names.map { (code, name) -> TvChoice(code, name, "", labelLanguage = code) },
                      current = now.optString("current"),
                    ) { code ->
                      closeSheet()
                      scope.launch {
                        languages = runCatching { web.call("setLanguage", JSONObject().put("code", code)) as? JSONObject }.getOrNull() ?: languages
                      }
                    }
                  }
                },
              ) { enter() }
              // The rail's entries: hide and reorder them.
              val railLayout by TvLook.rail.collectAsState()
              val railRowFocus = remember { FocusRequester() }
              TvSettingRow(
                TvText.railRow, TvText.railRowNote,
                value = TvText.railShown(railLayout.order.count { it !in railLayout.hidden }, railLayout.order.size),
                arrow = true, onLeft = FocusRequester.Default,
                modifier = Modifier.showing(railRowFocus) { TvSheet.Rail },
              ) { enter() }
              // Back twice to quit, with a hint after the first; off: one Back quits.
              val doubleBack by TvLook.doubleBackExit.collectAsState()
              TvSettingRow(
                TvText.doubleBackRow, TvText.doubleBackRowNote, onLeft = FocusRequester.Default, switchOn = doubleBack,
                modifier = Modifier.plain(),
              ) { TvLook.setDoubleBackExit(!doubleBack) }
            }
            TvSettingsGroup.About -> {}
          }
        }
        // The focused setting's choice: on the page before the focus goes in, dimmed until it
        // does (a QR code never: the phone's camera needs its contrast). Right (or OK) goes in on
        // the chosen option, Left or Back returns to the setting.
        val shown = detail?.invoke()
        Column(
          Modifier
            .weight(1f)
            .fillMaxHeight()
            .graphicsLayer { alpha = if (inDetail || shown is TvSheet.Lastfm) 1f else TvRules.DETAIL_PREVIEW_ALPHA }
            .onFocusChanged { inDetail = it.hasFocus }
            .focusProperties {
              onEnter = { if (!runCatching { detailEntry.requestFocus() }.getOrDefault(false)) cancelFocusChange() }
              onExit = {
                when (TvRules.detailExit(requestedFocusDirection)) {
                  TvDetailExit.Back -> {
                    cancelFocusChange()
                    closeSheet()
                  }
                  TvDetailExit.Stay -> cancelFocusChange()
                  TvDetailExit.Let -> {}
                }
              }
            }
            .focusGroup(),
        ) {
          if (shown != null) key(shown::class, (shown as? TvSheet.Choice)?.title) {
            LaunchedEffect(shown) {
              if (enterAsked) {
                enterAsked = false
                focusWhenReady(detailEntry)
              }
            }
            TvSheetPanel(
              shown,
              lyricsSources = lyricsSources.orEmpty(),
              playback = playback,
              onTransition = { mode, secs ->
                change("setTransition", JSONObject().put("mode", mode).put("secs", secs)) {
                  it.copy(transition = mode, crossfadeSecs = secs)
                }
              },
              onLevelling = { mode, target ->
                change("setLevelling", JSONObject().put("mode", mode).put("targetLufs", target)) {
                  it.copy(levelling = mode, loudnessTargetLufs = target)
                }
              },
              onToggleLyrics = { id, enabled ->
                lyricsSources = lyricsSources?.map { if (it.id == id) it.copy(enabled = enabled) else it }
                scope.launch {
                  val answer = runCatching {
                    web.call("setLyricsSource", JSONObject().put("id", id).put("enabled", enabled)) as? JSONObject
                  }.getOrNull()
                  lyricsSourcesOf(answer)?.let { lyricsSources = it }
                }
              },
              onCancel = ::closeSheet,
              first = detailEntry,
              inline = true,
            )
          }
        }
      }
    }

    editing?.let { item ->
      TvServerEditPage(web, item) { saved ->
        editing = null
        if (saved) serversKick++
        returnTo?.let { r -> scope.launch { focusWhenReady(r) } }
      }
    }
    if (adding) {
      BackHandler { adding = false; returnTo?.let { r -> scope.launch { focusWhenReady(r) } } }
      TvLogin(web, onAdded = {
        adding = false
        serversKick++
        syncKick++
        returnTo?.let { r -> scope.launch { focusWhenReady(r) } }
      })
    }

    // Signing in to the hub: a page of its own over the settings, the code in large type.
    if (hubConnectOpen) {
      TvHubConnectPage(web, server, knownAddress = hub?.host.orEmpty()) { connected ->
        hubConnectOpen = false
        hubKick++
        // Signed in, the connect row is gone: the focus goes to the hub group instead.
        val back = if (connected) groupsEntry else returnTo
        back?.let { r -> scope.launch { focusWhenReady(r) } }
      }
    }
  }
}

/**
 * The player's "Mehr" (draft B): the ways to the song's artist and album ([goTo]), then
 * transitions, equalizer and levelling, the same choices as on the settings page. Back goes
 * from a choice to the list, from the list to the player ([onClose]).
 */
@Composable
fun TvSoundSheet(web: TvWeb, goTo: List<TvGoTo> = emptyList(), onClose: () -> Unit) {
  val scope = rememberCoroutineScope()
  var playback by remember { mutableStateOf<TvPlaybackSettings?>(null) }

  fun take(answer: JSONObject?) {
    if (answer == null) return
    playbackSettingsOf(answer)?.let { playback = it }
    TvPlayer.applySettings(answer)
  }

  fun change(call: String, args: JSONObject, optimistic: (TvPlaybackSettings) -> TvPlaybackSettings) {
    playback = playback?.let(optimistic)
    scope.launch { take(runCatching { web.call(call, args) as? JSONObject }.getOrNull()) }
  }

  LaunchedEffect(Unit) { take(runCatching { web.call("settings") as? JSONObject }.getOrNull()) }

  var open by remember { mutableStateOf<String?>(null) }
  BackHandler { if (open != null) open = null else onClose() }

  val p = playback
  // Kept while nothing changes, so the focus does not jump back to the first row.
  val sheet: TvSheet? = remember(open, p, goTo.map { it.label + it.note }) { when {
    p == null -> null
    open == "transition" -> TvSheet.Transition
    open == "levelling" -> TvSheet.Levelling
    open == "eq" -> {
      val choices = listOf(TvChoice("", TvText.eqOff, "")) + p.eqPresets.map { TvChoice(it, it, "") }
      TvSheet.Choice(TvText.eqRow, choices, if (p.eqEnabled) p.eqPreset.orEmpty() else "") { id ->
        if (id.isEmpty()) change("setEq", JSONObject().put("enabled", false)) { it.copy(eqEnabled = false) }
        else change("setEq", JSONObject().put("preset", id).put("enabled", true)) { it.copy(eqEnabled = true, eqPreset = id) }
        open = null
      }
    }
    else -> TvSheet.More(
      listOf(
        TvChoice("transition", TvText.transitionRow, transitionValue(p)),
        TvChoice("eq", TvText.eqRow, eqValue(p)),
        TvChoice("levelling", TvText.levellingRow, levellingValue(p)),
      ),
      goTo,
    ) { open = it }
  } }

  Box(Modifier.fillMaxSize()) {
    Box(Modifier.fillMaxSize().background(TvColors.PanelScrim))
    if (sheet != null) {
      Box(Modifier.align(Alignment.CenterEnd)) {
        TvSheetPanel(
          sheet,
          lyricsSources = emptyList(),
          playback = p,
          onTransition = { mode, secs ->
            change("setTransition", JSONObject().put("mode", mode).put("secs", secs)) {
              it.copy(transition = mode, crossfadeSecs = secs)
            }
          },
          onLevelling = { mode, target ->
            change("setLevelling", JSONObject().put("mode", mode).put("targetLufs", target)) {
              it.copy(levelling = mode, loudnessTargetLufs = target)
            }
          },
          onToggleLyrics = { _, _ -> },
          onCancel = { open = null },
        )
      }
    }
  }
}

/** One setting: name and a line of explanation, the value in a pill, an arrow where OK opens a choice. */
@Composable
internal fun TvSettingRow(
  title: String,
  note: String,
  value: String? = null,
  arrow: Boolean = false,
  onLeft: FocusRequester,
  modifier: Modifier = Modifier,
  // A switch at the end instead of a value: TalkBack says "on"/"off" and the change.
  switchOn: Boolean? = null,
  // For a note some languages need more room for.
  moreNoteLines: Int = 0,
  onClick: () -> Unit = {},
) {
  val shape = RoundedCornerShape(12.dp)
  Surface(
    onClick = onClick,
    modifier = modifier
      .fillMaxWidth()
      .heightIn(min = 68.dp)
      .focusProperties { left = onLeft }
      .speaks(TvRules.spoken(title, note), value) {
        if (switchOn != null) {
          role = Role.Switch
          toggleableState = ToggleableState(switchOn)
        }
      },
    shape = ClickableShape(12),
    colors = TvFocus.colors(container = TvColors.Mantle),
    border = TvFocus.border(shape),
    scale = androidx.tv.material3.ClickableSurfaceDefaults.scale(focusedScale = 1.02f),
  ) {
    val focusedLook = LocalContentColor.current == TvColors.Base
    Row(
      Modifier.fillMaxWidth().heightIn(min = 68.dp).silent().padding(horizontal = 20.dp, vertical = 12.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
      Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        TvLabel(title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
        if (note.isNotEmpty()) TvLabel(note, fontSize = 14.sp, color = if (focusedLook) TvColors.Surface1 else TvColors.Subtext, maxLines = TvRules.noteLines(LocalDensity.current.fontScale) + moreNoteLines, overflow = TextOverflow.Ellipsis)
      }
      if (value != null) {
        TvLabel(
          value,
          fontSize = 15.sp,
          color = if (focusedLook) TvColors.Text else TvColors.Text,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier
            // Capped, so the name keeps the row's width; it still grows with large text (4.9).
            .widthIn(max = textWidth(TvRules.SETTING_VALUE_MAX_DP.dp, TvRules.SETTING_VALUE_TEXT_DP.dp))
            .clip(RoundedCornerShape(8.dp))
            .background(if (focusedLook) TvColors.Base else TvColors.Surface0)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        )
      }
      if (switchOn != null) TvSwitch(switchOn, focusedLook)
      if (arrow) TvLabel("›", fontSize = 22.sp, color = if (focusedLook) TvColors.Base else TvColors.Subtext)
    }
  }
}

/**
 * A setting stepped with Left and Right (the hot cache's limit): value between arrows. Left
 * steps the value here; Up and Down leave the row as on the others.
 */
@Composable
private fun TvSettingStepper(title: String, note: String, value: String, modifier: Modifier = Modifier, onLower: () -> Unit, onRaise: () -> Unit) {
  val shape = RoundedCornerShape(12.dp)
  Surface(
    onClick = onRaise,
    modifier = modifier
      .fillMaxWidth()
      .heightIn(min = 68.dp)
      .onPreviewKeyEvent { e ->
        val step = when (e.key) {
          Key.DirectionLeft -> onLower
          Key.DirectionRight -> onRaise
          else -> return@onPreviewKeyEvent false
        }
        if (e.type == KeyEventType.KeyDown) step()
        true
      }
      // The value stays a state of its own: TalkBack reads it out as Left and Right change it.
      // It is a number with a unit ("2 GB"), the same in every language.
      .semantics {
        spokenLabel(TvRules.spoken(title, note))
        stateDescription = value
      },
    shape = ClickableShape(12),
    colors = TvFocus.colors(container = TvColors.Mantle),
    border = TvFocus.border(shape),
    scale = androidx.tv.material3.ClickableSurfaceDefaults.scale(focusedScale = 1.02f),
  ) {
    val focusedLook = LocalContentColor.current == TvColors.Base
    val arrows = if (focusedLook) TvColors.MauveDeep else TvColors.Subtext
    Row(
      Modifier.fillMaxWidth().silent().padding(horizontal = 20.dp, vertical = 12.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        TvLabel(title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
        TvLabel(note, fontSize = 14.sp, color = if (focusedLook) TvColors.Surface1 else TvColors.Subtext, maxLines = TvRules.noteLines(LocalDensity.current.fontScale), overflow = TextOverflow.Ellipsis)
      }
      TvLabel("‹", fontSize = 22.sp, color = arrows)
      TvLabel(
        value,
        fontSize = 15.sp,
        maxLines = 1,
        softWrap = false,
        textAlign = TextAlign.Center,
        color = TvColors.Text,
        modifier = Modifier
          .widthIn(min = 72.dp)
          .clip(RoundedCornerShape(8.dp))
          .background(if (focusedLook) TvColors.Base else TvColors.Surface0)
          .padding(horizontal = 12.dp, vertical = 6.dp),
      )
      TvLabel("›", fontSize = 22.sp, color = arrows)
    }
  }
}

/** The question before leaving with music playing: the safe choice first. */
@Composable
fun TvQuitSheet(onBackground: () -> Unit, onQuit: () -> Unit, onCancel: () -> Unit) {
  BackHandler { onCancel() }
  val first = remember { FocusRequester() }
  LaunchedEffect(Unit) { focusWhenReady(first) }
  Box(Modifier.fillMaxSize()) {
    Box(Modifier.fillMaxSize().background(TvColors.QuestionScrim))
    Column(
      Modifier
        .align(Alignment.CenterEnd)
        .width(360.dp)
        .fillMaxHeight()
        .background(TvColors.Mantle)
        .padding(horizontal = 24.dp, vertical = 32.dp)
        .tvModalPanel(),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      TvLabel(TvText.quitTitle, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, fontFamily = TvFonts.Display, color = TvColors.Text, modifier = Modifier.semantics { heading() })
      TvLabel(TvText.quitText, fontSize = 15.sp, color = TvColors.Subtext, modifier = Modifier.padding(bottom = 16.dp))
      TvSheetOption(TvText.quitBackground, TvText.quitBackgroundNote, checked = false, modifier = Modifier.focusRequester(first), onClick = onBackground)
      TvSheetOption(TvText.quitAction, TvText.quitActionNote, checked = false, danger = true, onClick = onQuit)
      TvSheetOption(TvText.cancel, null, checked = false, onClick = onCancel)
    }
  }
}

@Composable
private fun TvSheetPanel(
  sheet: TvSheet,
  lyricsSources: List<TvLyricsSource>,
  playback: TvPlaybackSettings?,
  onTransition: (String, Int) -> Unit,
  onLevelling: (String, Int) -> Unit,
  onToggleLyrics: (String, Boolean) -> Unit,
  onCancel: () -> Unit,
  first: FocusRequester = remember { FocusRequester() },
  // In the settings' right column (draft B): no frame, no focus of its own until the user
  // goes in, and no heading where the setting beside it already names the choice.
  inline: Boolean = false,
) {
  if (!inline) LaunchedEffect(sheet) { focusWhenReady(first) }
  Column(
    (if (inline) Modifier.fillMaxWidth() else Modifier
      .width(360.dp)
      .fillMaxHeight()
      .background(TvColors.Mantle))
      // The equalizer's presets are longer than the screen: the focus scrolls them along.
      .verticalScroll(rememberScrollState())
      .padding(horizontal = if (inline) 4.dp else 24.dp, vertical = if (inline) 4.dp else 32.dp)
      .then(if (inline) Modifier else Modifier.tvModalPanel()),
    verticalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    when (sheet) {
      is TvSheet.Choice -> {
        if (!inline) TvLabel(sheet.title, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, fontFamily = TvFonts.Display, color = TvColors.Text, modifier = Modifier.padding(bottom = 12.dp).semantics { heading() })
        val startAt = sheet.choices.indexOfFirst { it.id == sheet.current }.coerceAtLeast(0)
        sheet.choices.forEachIndexed { i, choice ->
          TvSheetOption(
            label = choice.label,
            note = choice.note.ifEmpty { null },
            checked = choice.id == sheet.current,
            danger = choice.danger,
            radio = sheet.current != null,
            labelLanguage = choice.labelLanguage,
            modifier = if (i == startAt) Modifier.focusRequester(first) else Modifier,
          ) { sheet.onPick(choice.id) }
        }
      }
      is TvSheet.More -> {
        TvLabel(TvText.more, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, fontFamily = TvFonts.Display, color = TvColors.Text, modifier = Modifier.padding(bottom = 12.dp).semantics { heading() })
        // Sections only when there is somewhere to go; the first entry takes the focus.
        if (sheet.goTo.isNotEmpty()) {
          TvSectionLabel(TvText.goTo)
          sheet.goTo.forEachIndexed { i, way ->
            TvSheetOption(
              label = way.label,
              note = way.note.ifEmpty { null },
              checked = false,
              modifier = if (i == 0) Modifier.focusRequester(first) else Modifier,
              onClick = way.open,
            )
          }
          TvSectionLabel(TvText.soundSection)
        }
        sheet.rows.forEachIndexed { i, row ->
          TvSheetOption(
            label = row.label,
            note = row.note,
            checked = false,
            modifier = if (i == 0 && sheet.goTo.isEmpty()) Modifier.focusRequester(first) else Modifier,
          ) { sheet.onOpen(row.id) }
        }
      }
      is TvSheet.Transition -> {
        if (!inline) TvLabel(TvText.transitionRow, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, fontFamily = TvFonts.Display, color = TvColors.Text, modifier = Modifier.padding(bottom = 12.dp).semantics { heading() })
        val p = playback
        if (p != null) {
          val startAt = transitionChoices.indexOfFirst { it.id == p.transition }.coerceAtLeast(0)
          transitionChoices.forEachIndexed { i, choice ->
            TvSheetOption(
              label = choice.label,
              note = choice.note,
              checked = choice.id == p.transition,
              radio = true,
              modifier = if (i == startAt) Modifier.focusRequester(first) else Modifier,
            ) { onTransition(choice.id, p.crossfadeSecs) }
          }
          if (p.transition == "crossfade") {
            TvSheetStepper(
              label = TvText.crossfadeLength,
              value = "${p.crossfadeSecs} ${TvText.seconds}",
              modifier = Modifier.padding(top = 8.dp),
              onLower = { if (p.crossfadeSecs > 1) onTransition("crossfade", p.crossfadeSecs - 1) },
              onRaise = { if (p.crossfadeSecs < 12) onTransition("crossfade", p.crossfadeSecs + 1) },
            )
          }
        }
      }
      is TvSheet.Levelling -> {
        if (!inline) TvLabel(TvText.levellingRow, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, fontFamily = TvFonts.Display, color = TvColors.Text, modifier = Modifier.padding(bottom = 12.dp).semantics { heading() })
        val p = playback
        if (p != null) {
          val pick = { mode: String -> onLevelling(mode, p.loudnessTargetLufs) }
          TvSheetOption(
            label = TvText.levellingOff,
            note = null,
            checked = p.levelling == "off",
            radio = true,
            modifier = if (p.levelling == "off") Modifier.focusRequester(first) else Modifier,
          ) { pick("off") }
          TvSectionLabel("ReplayGain")
          replayGainChoices.forEach { choice ->
            TvSheetOption(
              label = choice.label,
              note = choice.note.ifEmpty { null },
              checked = choice.id == p.levelling,
              radio = true,
              modifier = if (choice.id == p.levelling) Modifier.focusRequester(first) else Modifier,
            ) { pick(choice.id) }
          }
          TvSectionLabel(TvText.levellingMeasured)
          val loudness = p.levelling == "loudness"
          TvSheetOption(
            label = "${TvText.levellingLoudness} (LUFS)",
            note = TvText.levellingLoudnessNote,
            checked = loudness,
            radio = true,
            modifier = if (loudness) Modifier.focusRequester(first) else Modifier,
          ) { pick("loudness") }
          if (loudness) {
            // Loudest first: right raises the target, left lowers it.
            val targets = p.loudnessTargets.sortedDescending()
            val at = targets.indexOf(p.loudnessTargetLufs)
            TvSheetStepper(
              label = TvText.loudnessTarget,
              value = lufsLabel(p.loudnessTargetLufs),
              onLower = { targets.getOrNull(at + 1)?.let { onLevelling("loudness", it) } },
              onRaise = { if (at > 0) onLevelling("loudness", targets[at - 1]) },
            )
          }
        }
      }
      is TvSheet.Toggles -> {
        if (!inline) TvLabel(sheet.title, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, fontFamily = TvFonts.Display, color = TvColors.Text, modifier = Modifier.semantics { heading() })
        TvLabel(sheet.note, fontSize = 14.sp, color = TvColors.Subtext, modifier = Modifier.padding(bottom = 12.dp))
        var rank = 0
        lyricsSources.forEachIndexed { i, source ->
          if (source.enabled) rank++
          TvSheetToggle(
            label = lyricsSourceName(source.id),
            note = lyricsSourceNote(source.id),
            on = source.enabled,
            // Its place in the order the sources are asked in, counting only those that are on.
            rank = if (source.enabled) rank else null,
            modifier = if (i == 0) Modifier.focusRequester(first) else Modifier,
          ) { onToggleLyrics(source.id, !source.enabled) }
        }
      }
      is TvSheet.Confirm -> {
        TvLabel(sheet.title, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, fontFamily = TvFonts.Display, color = TvColors.Text, modifier = Modifier.semantics { heading() })
        TvLabel(sheet.text, fontSize = 15.sp, color = TvColors.Subtext, modifier = Modifier.padding(bottom = 16.dp))
        // The safe choice gets the first focus.
        TvSheetOption(TvText.cancel, null, checked = false, modifier = Modifier.focusRequester(first), onClick = onCancel)
        TvSheetOption(sheet.action, null, checked = false, danger = sheet.danger, onClick = sheet.onConfirm)
      }
      is TvSheet.TakeOver -> {
        if (!inline) TvLabel(TvText.takeOverTitle, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, fontFamily = TvFonts.Display, color = TvColors.Text, modifier = Modifier.semantics { heading() })
        TvLabel(TvText.takeOverText(sheet.count), fontSize = 15.sp, color = TvColors.Subtext, modifier = Modifier.padding(bottom = 12.dp))
        TvSheetOption(TvText.takeOver, null, checked = false, modifier = Modifier.focusRequester(first)) { sheet.onAnswer(true) }
        TvSheetOption(TvText.fromNowOn, null, checked = false) { sheet.onAnswer(false) }
      }
      TvSheet.HubInfo -> TvHubInfo(first, onCancel, inline)
      TvSheet.Rail -> TvRailCustomizer(first)
      is TvSheet.Lastfm -> TvLastfmConnect(sheet.info, first, sheet.onStart)
    }
  }
}

@Composable
internal fun TvSheetOption(
  label: String,
  note: String?,
  checked: Boolean,
  modifier: Modifier = Modifier,
  danger: Boolean = false,
  radio: Boolean = false,
  // A language listed by its own name ("Français") is read in that language's voice.
  labelLanguage: String? = null,
  onClick: () -> Unit,
) {
  val shape = RoundedCornerShape(10.dp)
  Surface(
    onClick = onClick,
    // The note is part of what TalkBack reads, not hidden behind the label.
    modifier = modifier.fillMaxWidth().heightIn(min = 52.dp).speaks(TvRules.spoken(label, note), if (checked && !radio) TvText.chosen else null, lang = labelLanguage ?: TvText.language) {
      if (radio) {
        // One of a set: TalkBack says "radio button" and whether it is the chosen one.
        role = Role.RadioButton
        selected = checked
      }
    },
    shape = ClickableShape(10),
    colors = TvFocus.colors(container = TvColors.Surface0),
    border = TvFocus.border(shape),
    scale = TvFocus.scale(),
  ) {
    val focusedLook = LocalContentColor.current == TvColors.Base
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).silent().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
      Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        TvLabel(
          label,
          fontSize = 16.sp,
          fontWeight = if (checked || danger) FontWeight.SemiBold else FontWeight.Medium,
          // Red on the dark sheet; focused (light surface) the darker red keeps its contrast.
          color = if (!danger) androidx.compose.ui.graphics.Color.Unspecified else if (focusedLook) TvColors.RedDeep else TvColors.Red,
        )
        if (!note.isNullOrEmpty()) TvLabel(note, fontSize = 13.sp, color = if (focusedLook) TvColors.Surface1 else TvColors.Subtext)
      }
      if (checked) TvIcon(TvIconPaths.Check, tint = if (focusedLook) TvColors.MauveDeep else TvColors.Mauve, size = 20.dp)
    }
  }
}

/** A source with a switch; [rank] is its place among the sources that are on. */
@Composable
private fun TvSheetToggle(label: String, note: String, on: Boolean, rank: Int?, modifier: Modifier = Modifier, onClick: () -> Unit) {
  val shape = RoundedCornerShape(10.dp)
  Surface(
    onClick = onClick,
    // A real switch: TalkBack says "on"/"off" itself and announces the change.
    modifier = modifier.fillMaxWidth().heightIn(min = 60.dp).speaks(TvRules.spoken(label, note)) {
      role = Role.Switch
      toggleableState = ToggleableState(on)
    },
    shape = ClickableShape(10),
    colors = TvFocus.colors(container = TvColors.Surface0),
    border = TvFocus.border(shape),
    scale = TvFocus.scale(),
  ) {
    val focusedLook = LocalContentColor.current == TvColors.Base
    Row(
      Modifier.fillMaxWidth().heightIn(min = 60.dp).silent().padding(horizontal = 16.dp, vertical = 10.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      TvLabel(
        rank?.let { "$it." } ?: "–",
        fontSize = 15.sp,
        fontWeight = FontWeight.SemiBold,
        color = if (focusedLook) TvColors.Surface1 else TvColors.Subtext,
        modifier = Modifier.width(22.dp),
      )
      Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        TvLabel(label, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        if (note.isNotEmpty()) TvLabel(note, fontSize = 13.sp, color = if (focusedLook) TvColors.Surface1 else TvColors.Subtext)
      }
      TvSwitch(on, focusedLook)
    }
  }
}

/** The switch: a track with a knob; on is Mauve with the knob on the right. */
@Composable
internal fun TvSwitch(on: Boolean, focusedLook: Boolean) {
  Box(
    Modifier
      .width(44.dp)
      .height(24.dp)
      .clip(RoundedCornerShape(12.dp))
      .background(if (on) (if (focusedLook) TvColors.MauveDeep else TvColors.Mauve) else TvColors.Surface1)
      .padding(3.dp),
    contentAlignment = if (on) Alignment.CenterEnd else Alignment.CenterStart,
  ) {
    Box(Modifier.width(18.dp).height(18.dp).clip(RoundedCornerShape(9.dp)).background(if (on) TvColors.Base else TvColors.Text))
  }
}

/** A number set with Left and Right while focused (the crossfade length); OK does nothing. */
@Composable
private fun TvSheetStepper(label: String, value: String, modifier: Modifier = Modifier, onLower: () -> Unit, onRaise: () -> Unit) {
  val shape = RoundedCornerShape(10.dp)
  Surface(
    onClick = {},
    modifier = modifier
      .fillMaxWidth()
      .heightIn(min = 56.dp)
      .onPreviewKeyEvent { e ->
        val step = when (e.key) {
          Key.DirectionLeft -> onLower
          Key.DirectionRight -> onRaise
          else -> return@onPreviewKeyEvent false
        }
        if (e.type == KeyEventType.KeyDown) step()
        true
      }
      .semantics {
        spokenLabel(label)
        stateDescription = value
      },
    shape = ClickableShape(10),
    colors = TvFocus.colors(container = TvColors.Surface0),
    border = TvFocus.border(shape),
    scale = TvFocus.scale(),
  ) {
    val focusedLook = LocalContentColor.current == TvColors.Base
    val arrows = if (focusedLook) TvColors.MauveDeep else TvColors.Subtext
    Row(
      Modifier.fillMaxWidth().silent().padding(horizontal = 16.dp, vertical = 10.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      TvLabel(label, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
      TvLabel("‹", fontSize = 22.sp, color = arrows)
      TvLabel(value, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false, modifier = Modifier.widthIn(min = 52.dp), textAlign = TextAlign.Center)
      TvLabel("›", fontSize = 22.sp, color = arrows)
    }
  }
}

/** A small heading over a run of rows ("Aktiv", "Weitere Server"). */
@Composable
private fun TvSectionLabel(text: String) {
  TvLabel(
    text.uppercase(),
    fontSize = 12.sp,
    fontWeight = FontWeight.SemiBold,
    letterSpacing = 1.2.sp,
    color = TvColors.Overlay2,
    modifier = Modifier.padding(start = 6.dp, top = 6.dp).semantics { heading() },
  )
}

/**
 * The hub explained (draft C): one focusable block that TalkBack reads as a whole and the
 * remote lands on first, the guide as a QR code and an address, then Close. Back closes too.
 */
@Composable
private fun TvHubInfo(first: FocusRequester, onClose: () -> Unit, inline: Boolean = false) {
  var textFocused by remember { mutableStateOf(false) }
  Column(
    Modifier
      .fillMaxWidth()
      .border(2.dp, if (textFocused) TvColors.Text else androidx.compose.ui.graphics.Color.Transparent, RoundedCornerShape(10.dp))
      .padding(10.dp)
      .focusRequester(first)
      .onFocusChanged { textFocused = it.isFocused }
      .semantics(mergeDescendants = true) {}
      .focusable(),
    verticalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    if (!inline) TvLabel(TvText.hubInfoRow, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, fontFamily = TvFonts.Display, color = TvColors.Text, modifier = Modifier.semantics { heading() })
    TvLabel(TvText.hubInfoWhat, fontSize = 15.sp, color = TvColors.Subtext)
    TvLabel(TvText.hubInfoNotServer, fontSize = 15.sp, color = TvColors.Subtext)
    Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
      TvQrCode(TvRules.HUB_GUIDE_URL, 112.dp, TvText.hubInfoQr)
      Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        TvLabel(TvText.hubInfoScan, fontSize = 13.sp, color = TvColors.Subtext)
        TvLabel(TvRules.HUB_GUIDE_SHOWN, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = TvColors.Mauve)
      }
    }
  }
  // On the page Left or Back leaves it; only the sheet needs a way out.
  if (!inline) {
    Spacer(Modifier.height(8.dp))
    TvSheetOption(TvText.hubInfoClose, null, checked = false, onClick = onClose)
  }
}
