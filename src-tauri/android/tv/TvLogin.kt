package dev.psysonic.player

import android.view.KeyEvent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import dev.psysonic.player.TvFieldSpeech.fieldLabel
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Surface
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Sign-in: address, user, password, nothing else (Login of the plan, Etappe 1). The web
 * side checks and stores it (`tvNativeBridge.ts` `login`), so phone and TV sign-in are one.
 * OK on a field opens the keyboard; the keyboard's Next / Done moves on and signs in.
 */
@Composable
fun TvLogin(web: TvWeb, onAdded: (() -> Unit)? = null) {
  // With onAdded: another server for the source panel (the signed-in one stays active).
  val adding = onAdded != null
  val scope = rememberCoroutineScope()
  var url by remember { mutableStateOf("") }
  var user by remember { mutableStateOf("") }
  var password by remember { mutableStateOf("") }
  var showPassword by remember { mutableStateOf(false) }
  var busy by remember { mutableStateOf(false) }
  var error by remember { mutableStateOf<String?>(null) }
  val urlFocus = remember { FocusRequester() }
  val userFocus = remember { FocusRequester() }
  val passwordFocus = remember { FocusRequester() }
  val submitFocus = remember { FocusRequester() }

  LaunchedEffect(Unit) { focusWhenReady(urlFocus) }

  fun submit() {
    if (busy || url.isBlank() || user.isBlank()) {
      if (url.isBlank()) runCatching { urlFocus.requestFocus() } else if (user.isBlank()) runCatching { userFocus.requestFocus() }
      return
    }
    busy = true
    error = null
    scope.launch {
      val ok = runCatching {
        val answer = web.call("login", JSONObject().put("url", url.trim()).put("username", user.trim()).put("password", password).put("add", adding))
        (answer as? JSONObject)?.optBoolean("ok") == true
      }.getOrDefault(false)
      busy = false
      // On success the web side's state change switches to the start page by itself.
      if (!ok) error = TvText.loginFailed else onAdded?.invoke()
    }
  }

  Row(
    Modifier.fillMaxSize().background(TvColors.Base).padding(horizontal = 48.dp, vertical = 27.dp),
    horizontalArrangement = Arrangement.spacedBy(60.dp, Alignment.CenterHorizontally),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Column(Modifier.width(310.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
      Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Image(TvWordmark, contentDescription = "Psysonic", modifier = Modifier.width(240.dp))
        TvMotto()
      }
      TvLabel(if (adding) TvText.addServerTitle else TvText.loginTitle, fontSize = 24.sp, lineHeight = 30.sp, fontWeight = FontWeight.SemiBold, fontFamily = TvFonts.Display, color = TvColors.Text)
    }

    Column(Modifier.width(380.dp), verticalArrangement = Arrangement.spacedBy(13.dp)) {
      TvField(
        label = TvText.address, icon = TvIconPaths.Globe, value = url, onChange = { url = it },
        placeholder = "https://", keyboard = KeyboardType.Uri, focus = urlFocus, next = userFocus,
      )
      TvField(
        label = TvText.user, icon = TvIconPaths.User, value = user, onChange = { user = it },
        placeholder = "", keyboard = KeyboardType.Text, focus = userFocus, next = passwordFocus,
      )
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Bottom) {
        TvField(
          label = TvText.password, icon = TvIconPaths.Lock, value = password, onChange = { password = it },
          placeholder = TvText.password, keyboard = KeyboardType.Password, focus = passwordFocus, next = submitFocus,
          hidden = !showPassword, done = { submit() }, modifier = Modifier.weight(1f),
        )
        Surface(
          onClick = { showPassword = !showPassword },
          modifier = Modifier.size(42.dp).speaks(if (showPassword) TvText.hidePassword else TvText.showPassword),
          shape = ClickableShape(9),
          colors = TvFocus.colors(container = TvColors.Surface0),
          border = TvFocus.border(RoundedCornerShape(9.dp)),
          scale = TvFocus.scale(),
        ) {
          Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            TvIcon(if (showPassword) TvIconPaths.EyeOff else TvIconPaths.Eye, tint = androidx.tv.material3.LocalContentColor.current, size = 18.dp)
          }
        }
      }
      Surface(
        onClick = { submit() },
        enabled = !busy,
        modifier = Modifier.fillMaxWidth().height(44.dp).padding(top = 0.dp).focusRequester(submitFocus)
          .speaks(if (busy) TvText.connecting else TvText.signIn),
        shape = ClickableShape(9),
        colors = TvFocus.colors(container = TvColors.Mauve, content = TvColors.Base),
        border = TvFocus.border(RoundedCornerShape(9.dp)),
        scale = TvFocus.scale(),
      ) {
        Row(Modifier.fillMaxSize().silent(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
          TvIcon(TvIconPaths.LogIn, tint = androidx.tv.material3.LocalContentColor.current, size = 18.dp)
          TvLabel(
            if (busy) TvText.connecting else TvText.signIn,
            fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 8.dp),
          )
        }
      }
      // Read out as soon as it appears; a long message wraps instead of being cut off.
      TvLabel(error ?: "", fontSize = 13.sp, color = TvColors.Text, modifier = Modifier.heightIn(min = 20.dp).semantics { liveRegion = LiveRegionMode.Polite })
    }
  }
}

@Composable
fun ClickableShape(radius: Int) =
  androidx.tv.material3.ClickableSurfaceDefaults.shape(RoundedCornerShape(radius.dp))

@Composable
fun TvField(
  label: String,
  icon: String,
  value: String,
  onChange: (String) -> Unit,
  placeholder: String,
  keyboard: KeyboardType,
  focus: FocusRequester,
  next: FocusRequester,
  modifier: Modifier = Modifier,
  hidden: Boolean = false,
  done: (() -> Unit)? = null,
) {
  val keyboardController = LocalSoftwareKeyboardController.current
  val focusManager = LocalFocusManager.current
  var focused by remember { mutableStateOf(false) }
  val shape = RoundedCornerShape(9.dp)
  Column(modifier, verticalArrangement = Arrangement.spacedBy(5.dp)) {
    TvLabel(label, fontSize = 12.sp, fontWeight = FontWeight.Medium, color = TvColors.Text)
    BasicTextField(
      value = value,
      onValueChange = onChange,
      singleLine = true,
      textStyle = TextStyle(fontSize = 15.sp, color = if (focused) TvColors.Base else TvColors.Text),
      cursorBrush = SolidColor(TvColors.MauveDeep),
      visualTransformation = if (hidden) PasswordVisualTransformation() else VisualTransformation.None,
      keyboardOptions = KeyboardOptions(
        keyboardType = keyboard,
        imeAction = if (done != null) ImeAction.Done else ImeAction.Next,
        autoCorrectEnabled = false,
      ),
      keyboardActions = KeyboardActions(
        onNext = { runCatching { next.requestFocus() } },
        onDone = { keyboardController?.hide(); done?.invoke() },
      ),
      modifier = Modifier
        .fillMaxWidth()
        .height(42.dp)
        .focusRequester(focus)
        .onFocusChanged { focused = it.isFocused }
        // OK on the remote: open the keyboard (a TV text field does not on its own). Up and
        // Down go to the next control (TvRules.formFieldMove).
        .onPreviewKeyEvent { event ->
          val code = event.nativeKeyEvent.keyCode
          val move = TvRules.formFieldMove(code)
          when {
            event.nativeKeyEvent.action == KeyEvent.ACTION_UP &&
              (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) -> {
              keyboardController?.show()
              true
            }
            move != null && event.nativeKeyEvent.action == KeyEvent.ACTION_DOWN -> focusManager.moveFocus(move)
            else -> false
          }
        }
        .fieldLabel(label),
      decorationBox = { inner ->
        Row(
          Modifier
            .fillMaxSize()
            .background(if (focused) TvColors.Text else TvColors.Surface0, shape)
            .then(if (focused) Modifier.border(BorderStroke(TvFocus.edge, TvColors.Mauve), shape) else Modifier)
            .padding(horizontal = 12.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(9.dp),
        ) {
          TvIcon(icon, tint = if (focused) TvColors.Base else TvColors.Subtext, size = 17.dp)
          Box(Modifier.weight(1f)) {
            if (value.isEmpty()) TvLabel(placeholder, fontSize = 15.sp, color = if (focused) TvColors.Surface1 else TvColors.Subtext)
            inner()
          }
        }
      },
    )
  }
}
