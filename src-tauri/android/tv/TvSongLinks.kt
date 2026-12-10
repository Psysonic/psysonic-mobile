package dev.psysonic.player

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.Surface

/** A way out of the player in the "Mehr" sheet: "Zum Künstler" with the artist's name below. */
class TvGoTo(val label: String, val note: String, val open: () -> Unit)

/**
 * Where the player's names lead: the song's artist and album page, each only when the song
 * knows its id (a radio station knows neither, a song from a search may lack the artist).
 */
class TvSongLinks(
  val artistName: String,
  val albumName: String,
  val artist: (() -> Unit)?,
  val album: (() -> Unit)?,
) {
  val any: Boolean get() = artist != null || album != null

  /** The same two ways for the "Mehr" sheet, artist first. */
  fun goTo(): List<TvGoTo> = listOfNotNull(
    artist?.let { TvGoTo(TvText.toArtist, artistName, it) },
    album?.let { TvGoTo(TvText.toAlbum, albumName, it) },
  )

  companion object {
    val None = TvSongLinks("", "", null, null)

    /** The artist and album ids to open, blank ones left out. */
    fun targets(song: TvSong?): Pair<String?, String?> =
      song?.artistId?.takeIf { it.isNotBlank() } to song?.albumId?.takeIf { it.isNotBlank() }

    fun of(song: TvSong?, serverId: String, onArtist: (String, String) -> Unit, onAlbum: (String, String) -> Unit): TvSongLinks {
      song ?: return None
      val (artistId, albumId) = targets(song)
      return TvSongLinks(
        song.artist,
        song.album,
        artistId?.let { id -> { onArtist(id, serverId) } },
        albumId?.let { id -> { onAlbum(id, serverId) } },
      )
    }
  }
}

/**
 * Band and album under the title, one per line so each has the full width and a long name
 * glides like the title. Each name is a button where it leads somewhere: Up from the seek
 * bar reaches them, OK opens the page, Back returns to the player. Without the focus the
 * lines look like plain text.
 */
@Composable
internal fun TvSongLinkRow(song: TvSong, links: TvSongLinks) {
  Column {
    TvSongLink(song.artist, TvText.toArtist, links.artist)
    TvSongLink(song.album, TvText.toAlbum, links.album)
  }
}

@Composable
private fun TvSongLink(name: String, action: String, onClick: (() -> Unit)?) {
  if (onClick == null) {
    TvGlidingLabel(name, fontSize = 15.sp, color = TvColors.Subtext, modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp))
    return
  }
  val shape = RoundedCornerShape(50)
  Surface(
    onClick = onClick,
    modifier = Modifier.speaks(TvRules.spoken(action, name)),
    shape = ClickableShape(50),
    colors = TvFocus.colors(container = androidx.compose.ui.graphics.Color.Transparent),
    border = TvFocus.border(shape),
    scale = TvFocus.scale(),
  ) {
    val focusedLook = LocalContentColor.current == TvColors.Base
    Row(Modifier.silent().padding(horizontal = 8.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
      // Bounded by the line's width, so a long name glides instead of being cut.
      TvGlidingLabel(
        name,
        fontSize = 15.sp,
        color = if (focusedLook) TvColors.Base else TvColors.Subtext,
        modifier = Modifier.weight(1f, fill = false),
        fit = true,
      )
      if (focusedLook) TvLabel(" ›", fontSize = 15.sp, color = TvColors.Base)
    }
  }
}
