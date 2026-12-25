package com.music.spotui.el

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

/**
 * Mood presets for shaping an EL radio session.
 * These guide YouRadio candidate selection and Zeek-style room-reading coherence
 * without enforcing rigid BPM, key, or genre locks.
 */
enum class ElMoodPreset(val label: String) {
    CHILL("Chill"),
    WORKOUT("Workout"),
    ASCEND("Ascend"),
    DESCEND("Descend"),
    CUSTOM("Custom Vibe"),
}

/**
 * User-controlled state for the unified EL radio experience.
 *
 * @param moodPreset Active mood preset guiding session direction.
 * @param customVibe Free-text direction used when [moodPreset] is [ElMoodPreset.CUSTOM].
 * @param discoveryLevel 0f = Familiar (favor known artists/tracks), 1f = Adventurous (new directions).
 */
@Immutable
data class ElSessionState(
    val moodPreset: ElMoodPreset = ElMoodPreset.CHILL,
    val customVibe: String = "",
    val discoveryLevel: Float = 0.45f,
)

/**
 * Atmospheric dark palette derived dynamically from the currently playing artwork.
 * Avoids imposing a permanent purple accent.
 */
@Immutable
data class ElPalette(
    val backgroundTop: Color = Color(0xFF141C26),
    val backgroundBottom: Color = Color(0xFF0A0E14),
    val surface: Color = Color(0xFF18202A),
    val accent: Color = Color(0xFF6B8BAE),
    val onSurface: Color = Color(0xFFF2F5F8),
    val muted: Color = Color(0xFF9AA6B2),
)

/**
 * Lightweight preview model for upcoming EL tracks.
 */
@Immutable
data class ElUpNextItem(
    val id: String,
    val title: String,
    val artist: String,
    val coverUrl: String,
    val sourceLabel: String = "",
    val reason: String = "",
    val bpm: Int? = null,
)
