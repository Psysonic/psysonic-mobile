package dev.psysonic.player

import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONObject

/** Last.fm as the web side answers it: [url] is the sign-in page for the phone, empty until there is one. */
data class TvLastfmInfo(val connected: Boolean, val user: String, val reconnect: Boolean, val url: String, val failed: Boolean) {
  /** No sign-in page to show yet, and none refused: the next one has to be asked for. */
  val needsCode: Boolean get() = !connected && !failed && url.isEmpty()

  companion object {
    /** A name, the same in every language. */
    const val NAME = "Last.fm"
  }
}

fun tvLastfmInfoOf(o: JSONObject?): TvLastfmInfo? = o?.let {
  TvLastfmInfo(
    connected = it.optBoolean("connected"),
    user = it.optString("user"),
    reconnect = it.optBoolean("reconnect"),
    url = it.optString("url"),
    failed = it.optBoolean("failed"),
  )
}

/**
 * Signing in to Last.fm, beside its setting: the code is there as soon as the setting has the
 * focus, the phone does the rest. One focusable block, so TalkBack reads it as a whole; without
 * an answer from Last.fm a new try stands in its place. [onStart] asks for a sign-in page.
 */
@Composable
internal fun TvLastfmConnect(info: TvLastfmInfo?, first: FocusRequester, onStart: () -> Unit) {
  LaunchedEffect(info?.needsCode) { if (info?.needsCode == true) onStart() }
  if (info?.failed == true) {
    TvLabel(TvText.lastfmFailed, fontSize = 15.sp, color = TvColors.Subtext, modifier = Modifier.padding(bottom = 8.dp))
    TvSheetOption(TvText.lastfmRetry, null, checked = false, modifier = Modifier.focusRequester(first), onClick = onStart)
    return
  }
  var focused by remember { mutableStateOf(false) }
  Column(
    Modifier
      .fillMaxWidth()
      .border(2.dp, if (focused) TvColors.Text else Color.Transparent, RoundedCornerShape(10.dp))
      .padding(10.dp)
      .focusRequester(first)
      .onFocusChanged { focused = it.isFocused }
      .semantics(mergeDescendants = true) {}
      .focusable(),
    verticalArrangement = Arrangement.spacedBy(4.dp),
  ) {
    TvLabel(TvText.lastfmScan, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = TvColors.Text, modifier = Modifier.semantics { heading() })
    TvLabel(TvText.lastfmScanNote, fontSize = 15.sp, color = TvColors.Subtext)
    val url = info?.url.orEmpty()
    if (url.isEmpty()) {
      TvLabel(TvText.loading, fontSize = 15.sp, color = TvColors.Subtext, modifier = Modifier.padding(top = 10.dp))
    } else {
      TvQrCode(url, 240.dp, TvText.lastfmQr, Modifier.padding(vertical = 8.dp))
      TvLabel(TvText.hubWaiting, fontSize = 14.sp, color = TvColors.Subtext)
    }
  }
}
