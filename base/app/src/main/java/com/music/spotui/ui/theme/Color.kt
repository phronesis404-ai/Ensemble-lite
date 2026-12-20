package com.music.spotui.ui.theme

import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp

/** The page: black with the AMOLED setting (an extension's look never undoes it), else a look's background or rich obsidian #0E0E10. */
val AppBackground: Color get() =
    if (app.myspoti.power.EnergySettings.oledBlack) Color.Black
    else com.music.spotui.extensions.ExtensionLook.color(app.myspoti.extensions.UiStyle.BACKGROUND) ?: Color(0xFF0E0E10)
val GridBackground: Color get() = com.music.spotui.extensions.ExtensionLook.color(app.myspoti.extensions.UiStyle.SURFACE) ?: tone(0xFF1D1D22)
/** The accent (Spotify green, the colour chosen in the settings, the wallpaper's: see DynamicColorPref, the playing cover when Adaptive, or an extension's look). */
val AppPalette: Color get() = AppAccent
val AppAccent: Color get() =
    com.music.spotui.extensions.ExtensionLook.color(app.myspoti.extensions.UiStyle.ACCENT)
        ?: run {
            val look = com.music.spotui.data.preferences.LookPref.look
            val bypassDynamic = com.music.spotui.data.api.SupportReminder.accentOf(look).isAdaptive ||
                (look == com.music.spotui.data.preferences.Look.IMMERSIVE &&
                    com.music.spotui.data.api.SupportReminder.immersiveCustomHex != null)
            if (bypassDynamic) com.music.spotui.data.api.SupportReminder.accentColor
            else com.music.spotui.data.preferences.DynamicColorPref.accent()
                ?: com.music.spotui.data.api.SupportReminder.accentColor
        }

/** Multi-colour ring for the Adaptive accent swatch, subtly anchored on the live cover colour when available. */
fun adaptiveAccentBrush(): Brush {
    val live = com.music.spotui.ui.immersive.Immersive.trackAccent
    return Brush.sweepGradient(
        listOf(
            live ?: Color(0xFFFF4F7B),
            Color(0xFFAF7AF6),
            Color(0xFF509BF5),
            Color(0xFF1ED760),
            Color(0xFFFF9E3D),
            live ?: Color(0xFFFF4F7B),
        ),
    )
}

/** Primary text and icons. */
val AppText: Color = Color(0xFFF5F5F7)
/** Secondary text and icons. */
val AppMuted: Color = Color(0xFFA1A1AA)
/** Destructive actions (delete, leave, block) and failures shown as text. */
val AppDestructive = Color(0xFFF15E6C)
/** What a tint is mixed with to make a header. */
val AppShade: Color = Color.Black

/** One of the palette's raised greys (#181818 ... #3E3E3E): "a bit raised from the page". */
fun tone(argb: Long): Color = Color(argb)

/** The cover's colour as a page header: darkened toward black, so the title stays readable. */
fun headerTint(tint: Color, amount: Float): Color = lerp(tint, Color.Black, amount)
