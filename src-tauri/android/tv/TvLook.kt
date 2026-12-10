package dev.psysonic.player

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Android TV only: the look the TV keeps for itself (settings group "Personalisierung"). */
object TvLook {
  /** The player's backdrop: the blurred cover, the band photo from the server, or plain grey. */
  enum class Backdrop(val id: String) { Cover("cover"), Artist("artist"), Off("off") }

  private const val PREFS = "psysonic_tv_look"
  private var context: Context? = null
  private val _backdrop = MutableStateFlow(Backdrop.Cover)
  val backdrop: StateFlow<Backdrop> = _backdrop
  /** The rail's entries, hidden and ordered by the user (Settings › Personalisierung). */
  private val _rail = MutableStateFlow(TvRailLayout.default)
  val rail: StateFlow<TvRailLayout> = _rail
  /** Quit with Back twice (a hint after the first); off: one Back quits. On by default. */
  private val _doubleBackExit = MutableStateFlow(true)
  val doubleBackExit: StateFlow<Boolean> = _doubleBackExit
  /** The welcome sheet (what the TV app is for) was closed once; it then opens only from Info. */
  private val _introSeen = MutableStateFlow(true)
  val introSeen: StateFlow<Boolean> = _introSeen

  fun init(context: Context) {
    if (this.context != null) return
    val app = context.applicationContext
    this.context = app
    val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    val saved = prefs.getString("backdrop", null)
    _backdrop.value = Backdrop.entries.firstOrNull { it.id == saved } ?: Backdrop.Cover
    _rail.value = TvRailLayout.decode(prefs.getString("rail", null))
    _doubleBackExit.value = prefs.getBoolean("doubleBackExit", true)
    _introSeen.value = prefs.getBoolean("introSeen", false)
  }

  fun setBackdrop(next: Backdrop) {
    _backdrop.value = next
    context?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.edit()?.putString("backdrop", next.id)?.apply()
  }

  fun setDoubleBackExit(on: Boolean) {
    _doubleBackExit.value = on
    context?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.edit()?.putBoolean("doubleBackExit", on)?.apply()
  }

  fun setIntroSeen() {
    _introSeen.value = true
    context?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.edit()?.putBoolean("introSeen", true)?.apply()
  }

  fun setRail(next: TvRailLayout) {
    _rail.value = next
    context?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.edit()?.putString("rail", next.encode())?.apply()
  }
}
