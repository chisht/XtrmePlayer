package app.xtrmeplayer.ui

import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import app.xtrmeplayer.data.AppPrefs
import java.util.Locale

/** Subtitles and audio language for the stream that is playing: what the stream offers, and a choice that is remembered. */
object TrackMenu {
    private fun groups(tracks: Tracks, type: Int) = tracks.groups.filter { it.type == type && it.length > 0 }

    private fun label(group: Tracks.Group, index: Int): String {
        val format = group.getTrackFormat(0)
        val language = format.language?.takeIf { it.isNotBlank() && it != "und" }
            ?.let { Locale.forLanguageTag(it).getDisplayLanguage(Locale.getDefault()).replaceFirstChar { c -> c.uppercase() } }
        val name = format.label?.takeIf { it.isNotBlank() }
        return listOfNotNull(language, name?.takeIf { it != language }).joinToString("  \u00B7  ").ifBlank { "Track ${index + 1}" }
    }

    /** Applies the language chosen last time to a stream that is about to play. */
    fun applyPreferences(activity: AppCompatActivity, player: Player) {
        val prefs = AppPrefs(activity)
        val builder = player.trackSelectionParameters.buildUpon()
        if (prefs.subtitleLanguage.isNotBlank()) builder.setPreferredTextLanguage(prefs.subtitleLanguage).setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
        if (prefs.audioLanguage.isNotBlank()) builder.setPreferredAudioLanguage(prefs.audioLanguage)
        player.trackSelectionParameters = builder.build()
    }

    /** The menu on its own (not used by the player any more: its options menu includes these entries). */
    fun show(activity: AppCompatActivity, player: Player) = showOptions(activity, "Subtitles and audio", options(activity, player), withSettings = false)

    /** "Subtitles: English" and "Audio language: English" as menu entries, to sit in the player's options menu. */
    fun options(activity: AppCompatActivity, player: Player): List<Option> {
        val tracks = player.currentTracks
        val text = groups(tracks, C.TRACK_TYPE_TEXT)
        val audio = groups(tracks, C.TRACK_TYPE_AUDIO)
        val textOff = player.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT) || text.none { it.isSelected }
        val subtitleNow = if (textOff) "Off" else text.firstOrNull { it.isSelected }?.let { label(it, text.indexOf(it)) } ?: "Off"
        val audioNow = audio.firstOrNull { it.isSelected }?.let { label(it, audio.indexOf(it)) } ?: "Default"
        return listOf(
            Option("Subtitles: $subtitleNow  (${if (text.isEmpty()) "none available" else "${text.size} available"})") {
                if (text.isEmpty()) Toast.makeText(activity, "This stream has no subtitles", Toast.LENGTH_LONG).show()
                else pick(activity, "Subtitles", listOf("Off") + text.mapIndexed { i, g -> label(g, i) }, if (textOff) 0 else text.indexOfFirst { it.isSelected } + 1) { which ->
                    val prefs = AppPrefs(activity)
                    if (which == 0) {
                        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
                        prefs.subtitleLanguage = ""
                    } else {
                        val group = text[which - 1]
                        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, 0)).build()
                        prefs.subtitleLanguage = group.getTrackFormat(0).language.orEmpty()
                    }
                }
            },
            Option("Audio language: $audioNow  (${audio.size} available)") {
                if (audio.size < 2) Toast.makeText(activity, "This stream has only one audio track", Toast.LENGTH_LONG).show()
                else pick(activity, "Audio language", audio.mapIndexed { i, g -> label(g, i) }, audio.indexOfFirst { it.isSelected }) { which ->
                    val group = audio[which]
                    player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                        .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, 0)).build()
                    AppPrefs(activity).audioLanguage = group.getTrackFormat(0).language.orEmpty()
                }
            },
        )
    }

    private fun pick(activity: AppCompatActivity, title: String, labels: List<String>, current: Int, chosen: (Int) -> Unit) {
        AlertDialog.Builder(activity).setTitle(title)
            .setSingleChoiceItems(labels.toTypedArray(), current) { dialog, which -> chosen(which); dialog.dismiss() }
            .setNegativeButton("Cancel", null).show()
    }
}
