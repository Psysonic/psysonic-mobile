package dev.psysonic.player

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.Surface
import kotlinx.coroutines.launch
import org.json.JSONObject

/** A player of the hub as the web side lists it (`tvHubPlayOn`). */
data class TvPlayOnDevice(
  val id: String,
  val name: String,
  val kind: String,
  val active: Boolean,
  val self: Boolean,
  val castFrom: String?,
  val blocked: Boolean,
  /** Plays for another music server: listed with its state, never picked (music stays on its server). */
  val elsewhere: Boolean = false,
  /** With several music servers: this device opens the group of its server. */
  val groupStart: Boolean = false,
  /** The name the user gave that server; null leaves the heading to the TV text. */
  val groupName: String? = null,
  /** Set when several servers carry the same name. */
  val groupN: Int? = null,
)

/** A server group's heading: the server's name, else the word for music server, numbered when names repeat. */
fun tvPlayOnHeading(name: String?, n: Int?, unnamed: String, numbered: (String, Int) -> String): String {
  val label = name?.takeIf { it.isNotBlank() } ?: unnamed
  return if (n != null) numbered(label, n) else label
}

/** Where focus starts: the first player that can take the music, else the top of the list. */
fun tvPlayOnStartAt(devices: List<TvPlayOnDevice>): Int =
  devices.indexOfFirst { !it.active && !it.blocked && !it.elsewhere }.takeIf { it >= 0 } ?: 0

/** Whether a pick does nothing: the playing one, another server's player, or a handoff still running. */
fun tvPlayOnPickIgnored(d: TvPlayOnDevice, state: TvPlayOn): Boolean =
  d.blocked || d.elsewhere || d.active || state.transferTo != null && state.failed == null

/** "Wiedergeben auf": the hub's players, the playing one elsewhere, a handoff under way or failed. */
data class TvPlayOn(
  val connected: Boolean = false,
  val devices: List<TvPlayOnDevice> = emptyList(),
  val activeName: String? = null,
  val transferTo: String? = null,
  val failed: String? = null,
  /** What the device playing elsewhere reported (title, play/pause), for the album page's bar. */
  val remote: TvPlayOnRemote? = null,
)

data class TvPlayOnRemote(val title: String, val artist: String, val playing: Boolean)

fun tvPlayOnOf(o: JSONObject?): TvPlayOn {
  if (o == null) return TvPlayOn()
  val list = o.optJSONArray("devices")
  val devices = (0 until (list?.length() ?: 0)).mapNotNull { i ->
    val d = list!!.optJSONObject(i) ?: return@mapNotNull null
    TvPlayOnDevice(
      id = d.optString("id"),
      name = d.optString("name"),
      kind = d.optString("kind"),
      active = d.optBoolean("active"),
      self = d.optBoolean("self"),
      castFrom = d.optString("castFrom").takeIf { !d.isNull("castFrom") && it.isNotEmpty() },
      blocked = d.optBoolean("blocked"),
      elsewhere = d.optBoolean("elsewhere"),
      groupStart = d.optBoolean("groupStart"),
      groupName = d.optString("groupName").takeIf { !d.isNull("groupName") && it.isNotEmpty() },
      groupN = d.optInt("groupN", 0).takeIf { !d.isNull("groupN") && it > 0 },
    )
  }
  val transfer = o.optJSONObject("transfer")
  return TvPlayOn(
    connected = o.optBoolean("connected"),
    devices = devices,
    activeName = o.optString("activeName").takeIf { !o.isNull("activeName") && it.isNotEmpty() },
    transferTo = transfer?.optString("to")?.takeIf { it.isNotEmpty() },
    failed = transfer?.optString("failed")?.takeIf { !transfer.isNull("failed") && it.isNotEmpty() },
    remote = o.optJSONObject("remote")?.let { TvPlayOnRemote(it.optString("title"), it.optString("artist"), it.optBoolean("playing")) },
  )
}

private fun iconOf(d: TvPlayOnDevice) = when {
  d.castFrom != null -> TvIconPaths.DeviceCast
  d.kind == "tv" -> TvIconPaths.DeviceTv
  d.kind == "phone" -> TvIconPaths.DevicePhone
  else -> TvIconPaths.DeviceDesktop
}

/** The line under a device's name. */
private fun noteOf(d: TvPlayOnDevice, state: TvPlayOn): String = when {
  state.transferTo == d.id && state.failed != null -> TvText.playOnFailed(state.failed)
  state.transferTo == d.id -> TvText.playOnSwitching
  d.active -> if (d.self) TvText.playOnHere else TvText.playOnPlaying
  // Another server's player: its state; the group heading already names the server.
  d.elsewhere -> d.castFrom?.let(TvText::playOnCast) ?: TvText.playOnReady
  d.blocked -> listOfNotNull(d.castFrom?.let(TvText::playOnCast), TvText.playOnOtherServer).joinToString(" · ")
  d.castFrom != null -> TvText.playOnCast(d.castFrom)
  else -> TvText.playOnReady
}

/**
 * The sheet of the player's "Wiedergeben auf" button: the TV first, then the hub's other players.
 * A pick hands playback over; once the hub names the device as the playing one, the sheet closes.
 */
@Composable
fun TvPlayOnSheet(web: TvWeb, state: TvPlayOn, onClose: () -> Unit) {
  val scope = rememberCoroutineScope()
  val first = remember { FocusRequester() }
  var picked by remember { mutableStateOf<String?>(null) }
  BackHandler { onClose() }
  LaunchedEffect(Unit) { focusWhenReady(first) }
  // Done: the picked device plays now.
  LaunchedEffect(state, picked) {
    val id = picked ?: return@LaunchedEffect
    if (state.transferTo == null && state.devices.any { it.id == id && it.active }) onClose()
  }

  Box(Modifier.fillMaxSize()) {
    Box(Modifier.fillMaxSize().background(TvColors.PanelScrim))
    Column(
      Modifier
        .align(Alignment.CenterEnd)
        .width(380.dp)
        .fillMaxHeight()
        .background(TvColors.Mantle)
        .verticalScroll(rememberScrollState())
        .padding(horizontal = 22.dp, vertical = 30.dp)
        .tvModalPanel(),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      TvLabel(TvText.playOn, fontSize = 21.sp, fontWeight = FontWeight.SemiBold, fontFamily = TvFonts.Display, color = TvColors.Text, modifier = Modifier.semantics { heading() })
      TvLabel(TvText.playOnDevices, fontSize = 14.sp, color = TvColors.Subtext, modifier = Modifier.padding(bottom = 8.dp))
      val startAt = tvPlayOnStartAt(state.devices)
      state.devices.forEachIndexed { i, d ->
        if (d.groupStart) {
          TvLabel(
            tvPlayOnHeading(d.groupName, d.groupN, TvText.playOnRoomUnnamed, TvText::playOnRoomNumbered),
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = TvColors.Subtext,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = if (i == 0) 4.dp else 12.dp).semantics { heading() },
          )
        }
        TvPlayOnRow(
          device = d,
          note = noteOf(d, state),
          busy = state.transferTo == d.id && state.failed == null,
          modifier = if (i == startAt) Modifier.focusRequester(first) else Modifier,
        ) {
          if (tvPlayOnPickIgnored(d, state)) return@TvPlayOnRow
          picked = d.id
          scope.launch { runCatching { web.call("hubTransfer", JSONObject().put("to", d.id)) } }
        }
      }
      if (state.devices.none { !it.self }) {
        TvLabel(TvText.playOnNone, fontSize = 14.sp, color = TvColors.Subtext, modifier = Modifier.padding(top = 4.dp))
      }
    }
  }
}

/** A small turning arc while a handoff runs (stands still when the system turns animations off). */
@Composable
private fun TvSpinner(color: androidx.compose.ui.graphics.Color) {
  val turn by rememberInfiniteTransition(label = "spin").animateFloat(
    initialValue = 0f,
    targetValue = 360f,
    animationSpec = infiniteRepeatable(tween(900, easing = LinearEasing)),
    label = "turn",
  )
  androidx.compose.foundation.Canvas(Modifier.size(18.dp)) {
    drawArc(
      color = color,
      startAngle = turn,
      sweepAngle = 270f,
      useCenter = false,
      style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round),
    )
  }
}

@Composable
private fun TvPlayOnRow(device: TvPlayOnDevice, note: String, busy: Boolean, modifier: Modifier, onClick: () -> Unit) {
  val shape = RoundedCornerShape(12.dp)
  val name = if (device.self) TvText.playOnThisTv else device.name
  Surface(
    onClick = onClick,
    // A device on another music server stays reachable for TalkBack, which reads why it cannot be picked.
    modifier = modifier.fillMaxWidth().heightIn(min = 64.dp).alpha(if (device.blocked || device.elsewhere) 0.45f else 1f)
      .speaks(
        name,
        when {
          device.elsewhere -> TvRules.spoken(note, TvText.playOnElsewhere)
          device.active -> TvRules.spoken(TvText.chosen, note)
          else -> note
        },
      ),
    shape = ClickableShape(12),
    colors = TvFocus.colors(container = TvColors.Base),
    border = TvFocus.border(shape),
    scale = TvFocus.scale(),
  ) {
    val focusedLook = LocalContentColor.current == TvColors.Base
    Row(
      Modifier.fillMaxWidth().silent().padding(horizontal = 16.dp, vertical = 10.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
      TvIcon(iconOf(device), tint = if (focusedLook) TvColors.Base else TvColors.Subtext, size = 22.dp)
      Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        TvLabel(name, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        TvLabel(note, fontSize = 13.sp, color = if (focusedLook) TvColors.Surface1 else TvColors.Subtext, maxLines = 2, overflow = TextOverflow.Ellipsis)
      }
      when {
        busy -> TvSpinner(if (focusedLook) TvColors.Base else TvColors.Mauve)
        // The check marks this server's player; another server's playing one only says "Spielt".
        device.active && !device.elsewhere -> Box(
          Modifier.size(22.dp).background(if (focusedLook) TvColors.MauveDeep else TvColors.Mauve, CircleShape),
          contentAlignment = Alignment.Center,
        ) { TvIcon(TvIconPaths.Check, tint = TvColors.Base, size = 14.dp) }
      }
    }
  }
}
