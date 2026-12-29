package dev.psysonic.player

import android.content.Context
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

/** The hub as the web side reports it (`hubState`). The token never leaves the web side. */
data class TvHubInfo(val signedIn: Boolean, val host: String, val deviceName: String, val status: String, val devices: Int, val scrobble: TvHubScrobble? = null)

fun tvHubInfoOf(o: JSONObject?): TvHubInfo? = o?.let {
  TvHubInfo(
    signedIn = it.optBoolean("signedIn"),
    host = it.optString("host"),
    deviceName = it.optString("deviceName"),
    status = it.optString("status"),
    devices = it.optInt("devices"),
    scrobble = tvHubScrobbleOf(it.optJSONObject("scrobble")),
  )
}

/** The name the TV gives itself on the hub: "Psysonic TV" plus the name the TV has in its system settings. */
fun tvHubDeviceName(context: Context): String {
  val own = runCatching { Settings.Global.getString(context.contentResolver, "device_name") }.getOrNull()
    ?.trim()?.takeIf { it.isNotEmpty() } ?: Build.MODEL?.trim()?.takeIf { it.isNotEmpty() }
  return if (own != null) "Psysonic TV · $own" else "Psysonic TV"
}

/** Finds a hub without asking for a code: `GET /health` answers `{ ok, protocol }` on a hub. */
object TvHubFinder {
  const val PORT = 5533

  /** Where to look first: the address the TV knew, then the music server's host with the hub port. */
  fun candidates(server: TvServer, known: String): List<String> {
    val out = mutableListOf<String>()
    if (known.isNotBlank()) out += known
    runCatching { URI(server.url.trim()).host }.getOrNull()?.takeIf { it.isNotBlank() }?.let { out += "http://$it:$PORT" }
    return out.distinct()
  }

  /**
   * The address with the scheme a hub answered on, or null. Without a scheme both are tried,
   * https first: a hub behind a reverse proxy has no port of its own and only answers on https.
   */
  suspend fun find(address: String): String? {
    val raw = address.trim().trimEnd('/')
    if (raw.isEmpty()) return null
    val tries = if (Regex("^[a-z]+://", RegexOption.IGNORE_CASE).containsMatchIn(raw)) listOf(raw) else listOf("https://$raw", "http://$raw")
    return tries.firstOrNull { isHub(it) }
  }

  private suspend fun isHub(base: String): Boolean = withContext(Dispatchers.IO) {
    runCatching {
      val c = URL("$base/health").openConnection() as HttpURLConnection
      c.connectTimeout = 1500
      c.readTimeout = 1500
      try {
        c.responseCode == 200 && JSONObject(c.inputStream.bufferedReader().use { it.readText() }).let { it.optBoolean("ok") && it.has("protocol") }
      } finally {
        c.disconnect()
      }
    }.getOrDefault(false)
  }
}

private sealed class TvHubStep {
  object Finding : TvHubStep()
  class Address(val error: String?) : TvHubStep()
  class Code(val code: String, val name: String, val host: String, val expiresAt: Long, val intervalMs: Long) : TvHubStep()
  object Done : TvHubStep()
}

private fun startError(word: String) = when (word) {
  "bad_address" -> TvText.hubBadAddress
  "too_many" -> TvText.hubTooMany
  else -> TvText.hubUnreachable
}

/**
 * Signing in to the hub with a code (Quick Connect): the TV finds the hub, shows a six-digit
 * code in large type and waits until someone confirms it on another device. Back cancels.
 */
@Composable
fun TvHubConnectPage(web: TvWeb, server: TvServer, knownAddress: String, onClose: (connected: Boolean) -> Unit) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val name = remember { tvHubDeviceName(context) }
  var step by remember { mutableStateOf<TvHubStep>(TvHubStep.Finding) }
  var address by remember { mutableStateOf(knownAddress) }
  val mainFocus = remember { FocusRequester() }
  val nextFocus = remember { FocusRequester() }

  suspend fun ask(at: String) {
    val o = runCatching { web.call("hubStart", JSONObject().put("address", at).put("name", name)) as? JSONObject }.getOrNull()
    val code = o?.optString("code").orEmpty()
    step = if (o == null || code.isEmpty()) {
      TvHubStep.Address(startError(o?.optString("error").orEmpty()))
    } else {
      TvHubStep.Code(
        code = code,
        name = o.optString("name", name),
        host = o.optString("host", at),
        expiresAt = System.currentTimeMillis() + o.optLong("expiresIn", 300) * 1000,
        intervalMs = o.optLong("interval", 2).coerceIn(1, 10) * 1000,
      )
    }
  }

  // OK in the address field and then on "Weiter" would ask the hub for two codes.
  val starting = remember { TvOnce() }
  fun start(at: String) {
    scope.launch { starting.run { ask(at) } }
  }

  fun cancel() {
    scope.launch { runCatching { web.call("hubCancel") } }
    onClose(false)
  }
  BackHandler { cancel() }

  LaunchedEffect(Unit) {
    var found: String? = null
    for (c in TvHubFinder.candidates(server, knownAddress)) {
      found = TvHubFinder.find(c)
      if (found != null) break
    }
    if (found != null) {
      address = found
      start(found)
    } else {
      step = TvHubStep.Address(null)
    }
  }

  // While a code waits: poll at the hub's pace; a code that ran out is replaced by a new one.
  val current = step
  LaunchedEffect(current) {
    if (current !is TvHubStep.Code) return@LaunchedEffect
    while (true) {
      delay(current.intervalMs)
      val status = tvAttempt { (web.call("hubPoll") as? JSONObject)?.optString("status") }.getOrNull()
      when (TvRules.hubPoll(status, System.currentTimeMillis(), current.expiresAt)) {
        TvRules.HubPoll.Done -> {
          // Closing happens below: changing the step ends this loop.
          step = TvHubStep.Done
          return@LaunchedEffect
        }
        TvRules.HubPoll.NewCode -> {
          start(address)
          return@LaunchedEffect
        }
        TvRules.HubPoll.Wait -> {}
      }
    }
  }
  LaunchedEffect(current is TvHubStep.Done) {
    if (current is TvHubStep.Done) {
      val a11y = context.getSystemService(android.content.Context.ACCESSIBILITY_SERVICE) as? android.view.accessibility.AccessibilityManager
      // A TV has no touch screen: a spoken-feedback service is the screen reader, not touch exploration.
      val reader = a11y?.isEnabled == true &&
        a11y.getEnabledAccessibilityServiceList(android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_SPOKEN).isNotEmpty()
      delay(TvRules.hubDoneMs(screenReader = reader))
      onClose(true)
    }
  }
  LaunchedEffect(current is TvHubStep.Code, current is TvHubStep.Address) { focusWhenReady(mainFocus) }

  Box(Modifier.fillMaxSize().background(TvColors.Base)) {
    when (val s = current) {
      is TvHubStep.Finding -> Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
        TvLabel(TvText.hubSearching, fontSize = 18.sp, color = TvColors.Subtext, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
      }
      is TvHubStep.Address -> Column(
        Modifier.align(Alignment.CenterStart).padding(start = 64.dp).width(520.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
      ) {
        TvLabel(TvText.hubAddressTitle, fontSize = 24.sp, fontWeight = FontWeight.SemiBold, fontFamily = TvFonts.Display, color = TvColors.Text, modifier = Modifier.semantics { heading() })
        if (s.error != null) {
          TvLabel(s.error, fontSize = 15.sp, color = TvColors.Red, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
        TvField(
          label = TvText.hubAddress, icon = TvIconPaths.Globe, value = address, onChange = { address = it },
          placeholder = "192.168.1.5:5533", keyboard = KeyboardType.Uri, focus = mainFocus, next = nextFocus,
          done = { if (address.isNotBlank()) start(address.trim()) },
        )
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
          TvPill(TvText.hubNext, TvIconPaths.LogIn, Modifier.focusRequester(nextFocus)) { if (address.isNotBlank()) start(address.trim()) }
          TvPill(TvText.cancel, TvIconPaths.Stop, Modifier) { cancel() }
        }
      }
      is TvHubStep.Code -> {
        var now by remember { mutableStateOf(System.currentTimeMillis()) }
        LaunchedEffect(s) { while (true) { now = System.currentTimeMillis(); delay(1000) } }
        val left = ((s.expiresAt - now) / 1000).coerceAtLeast(0)
        Row(
          Modifier.fillMaxSize().padding(horizontal = 64.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(40.dp),
        ) {
          Column(Modifier.weight(1f)) {
            TvLabel(TvText.hubCodeLabel, fontSize = 15.sp, color = TvColors.Subtext)
            TvLabel(
              s.code,
              fontSize = 72.sp,
              lineHeight = 84.sp,
              fontWeight = FontWeight.SemiBold,
              fontFamily = FontFamily.Monospace,
              letterSpacing = 4.sp,
              color = TvColors.Text,
              maxLines = 1,
              softWrap = false,
              // Read digit by digit: "4 8 2 9 1 3".
              // A code that ran out is replaced: TalkBack reads the new one.
              // In place of the shown text (the digits run together there).
              modifier = Modifier.clearAndSetSemantics {
                spokenLabel("${TvText.hubCodeLabel}: ${s.code.filter { it.isDigit() }.toList().joinToString(" ")}")
                liveRegion = LiveRegionMode.Polite
              },
            )
            TvLabel(s.name, fontSize = 18.sp, color = TvColors.Text, modifier = Modifier.padding(top = 14.dp, bottom = 4.dp))
            TvLabel(
              "${TvText.hubWaiting} · ${TvText.hubRemaining(left)}",
              fontSize = 15.sp,
              color = TvColors.Subtext,
              modifier = Modifier.padding(bottom = 26.dp),
            )
            TvPill(TvText.cancel, TvIconPaths.Stop, Modifier.focusRequester(mainFocus)) { cancel() }
          }
          Column(Modifier.width(300.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            TvHubWhere(TvText.hubWhereApps, TvText.hubWhereAppsPath)
            TvHubWhere(TvText.hubWhereWeb, TvText.hubWhereWebPath)
            TvHubWhere(TvText.hubAddress, s.host)
          }
        }
      }
      is TvHubStep.Done -> Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
        TvLabel(TvText.hubConnectedTitle, fontSize = 28.sp, fontWeight = FontWeight.SemiBold, fontFamily = TvFonts.Display, color = TvColors.Green, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
      }
    }
  }
}

@Composable
private fun TvHubWhere(title: String, text: String) {
  Column(
    Modifier.fillMaxWidth().background(TvColors.Mantle, RoundedCornerShape(12.dp)).padding(horizontal = 18.dp, vertical = 14.dp),
    verticalArrangement = Arrangement.spacedBy(2.dp),
  ) {
    TvLabel(title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = TvColors.Text)
    TvLabel(text, fontSize = 14.sp, color = TvColors.Subtext)
  }
}
