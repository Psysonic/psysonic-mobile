package dev.psysonic.player

import org.json.JSONObject

/** Settings › Hub › "Scrobble here" as the web side answers it (`tvScrobble.ts`). */
data class TvHubScrobble(
  val on: Boolean,
  /** `outdated` or `noDataDir` when the hub answers but takes no listens, else empty. */
  val problem: String,
  /** Listens kept because the hub could not be reached. */
  val waiting: Int,
  /** Sent listens the hub could not use. */
  val rejected: Int,
  /** Listens from before the switch, waiting for the user's answer; 0 without a question. */
  val question: Int,
) {
  enum class Note { What, Outdated, NoDataDir, Waiting, Rejected }

  val note: Note
    get() = when {
      !on -> Note.What
      problem == "outdated" -> Note.Outdated
      problem == "noDataDir" -> Note.NoDataDir
      waiting > 0 -> Note.Waiting
      rejected > 0 -> Note.Rejected
      else -> Note.What
    }

  /** How many earlier listens the user is asked about, null without a question. */
  val asked: Int? get() = question.takeIf { on && it > 0 }

  val noteText: String
    get() = when (note) {
      Note.What -> TvText.scrobbleHereNote
      Note.Outdated -> TvText.hubOutdated
      Note.NoDataDir -> TvText.hubNoDataDir
      Note.Waiting -> TvText.owedPlays(waiting)
      Note.Rejected -> TvText.hubRejected(rejected)
    }
}

fun tvHubScrobbleOf(o: JSONObject?): TvHubScrobble? = o?.let {
  TvHubScrobble(
    on = it.optBoolean("on"),
    problem = it.optString("problem"),
    waiting = it.optInt("waiting"),
    rejected = it.optInt("rejected"),
    question = it.optInt("question"),
  )
}

/** The artists kept from every scrobble service and the hub, and whether the music server skips them too. */
data class TvExcluded(val artists: List<String>, val alsoOnServer: Boolean)

fun tvExcludedOf(o: JSONObject?): TvExcluded? = o?.let {
  val names = it.optJSONArray("artists")
  TvExcluded(List(names?.length() ?: 0) { i -> names!!.optString(i) }, it.optBoolean("alsoOnServer"))
}
