package dev.psysonic.player

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * What the TV app is for: listening, while the collection and playlists are managed in
 * Psysonic on the computer or the phone. Shown once after the first sign-in, then from
 * Settings › Info.
 */
object TvIntro {
  private val _asked = MutableStateFlow(false)
  /** Opened from Settings › Info (after the first time). */
  val asked: StateFlow<Boolean> = _asked
  private var returnTo: FocusRequester? = null

  /** Signed in and either never closed or asked for again. */
  fun visible(loggedIn: Boolean, seen: Boolean, asked: Boolean): Boolean = loggedIn && (!seen || asked)

  fun show(from: FocusRequester) {
    returnTo = from
    _asked.value = true
  }

  /** Closed: never again by itself; the focus goes back to where it was opened from. */
  fun close(): FocusRequester? {
    TvLook.setIntroSeen()
    _asked.value = false
    return returnTo.also { returnTo = null }
  }
}

/** The sheet from the right (like "Was ist der Hub?"): one text block TalkBack reads whole, then OK. */
@Composable
fun TvIntroSheet(onClose: () -> Unit) {
  BackHandler { onClose() }
  val first = remember { FocusRequester() }
  LaunchedEffect(Unit) { focusWhenReady(first) }
  var textFocused by remember { mutableStateOf(false) }
  Box(Modifier.fillMaxSize()) {
    Box(Modifier.fillMaxSize().background(TvColors.QuestionScrim))
    Column(
      Modifier
        .align(Alignment.CenterEnd)
        .width(400.dp)
        .fillMaxHeight()
        .background(TvColors.Mantle)
        .padding(horizontal = 24.dp, vertical = 32.dp)
        .tvModalPanel(),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Column(
        Modifier
          .fillMaxWidth()
          .border(2.dp, if (textFocused) TvColors.Text else Color.Transparent, RoundedCornerShape(10.dp))
          .padding(10.dp)
          .focusRequester(first)
          .onFocusChanged { textFocused = it.isFocused }
          .semantics(mergeDescendants = true) {}
          .focusable(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        TvLabel(TvText.introTitle, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, fontFamily = TvFonts.Display, color = TvColors.Text, modifier = Modifier.semantics { heading() })
        TvLabel(TvText.introListen, fontSize = 16.sp, color = TvColors.Text)
      }
      Spacer(Modifier.height(8.dp))
      TvSheetOption(TvText.introOk, null, checked = false, onClick = onClose)
    }
  }
}
