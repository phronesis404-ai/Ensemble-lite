package com.music.spotui.ui.immersive

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.ColorUtils
import com.music.spotui.ui.look.ImmersiveDisplay
import com.music.spotui.ui.look.ImmersiveSans

/*
 * The Immersive look's tokens, shared by every Immersive screen so they read as one app:
 * a black page, Inter, large bold titles, rounded covers, translucent "glass" bars and an
 * accent taken from the playing cover where there is one.
 */
object Immersive {
    // Colours.
    /** Black, or an extension's look background (unless the AMOLED setting is on). */
    val Page: Color get() = if (app.myspoti.power.EnergySettings.oledBlack) Color.Black
        else com.music.spotui.extensions.ExtensionLook.color(app.myspoti.extensions.UiStyle.BACKGROUND) ?: Color.Black
    val Raised: Color get() = com.music.spotui.extensions.ExtensionLook.color(app.myspoti.extensions.UiStyle.SURFACE) ?: Color(0xFF1C1C1E)
    val Separator = Color.White.copy(alpha = 0.10f)
    val Text = Color.White
    val TextSecondary = Color.White.copy(alpha = 0.60f)
    val TextTertiary = Color.White.copy(alpha = 0.38f)
    var trackAccent by mutableStateOf<Color?>(null)
    /** Unanimated target accent for the playing cover (used for hex readouts and dialog pre-fills). */
    var targetTrackAccent by mutableStateOf<Color?>(null)
    /** Real swatches extracted straight from the playing cover art (empty until a cover decodes). */
    var detectedCoverColors by mutableStateOf<List<Color>>(emptyList())
    /** Uppercase `#RRGGBB` representation of the live cover accent, when one is detected. */
    val trackAccentHex: String? get() = (targetTrackAccent ?: trackAccent)?.let(com.music.spotui.data.api.SupportReminder::formatHex)

    /**
     * Picks the live accent colour from the playing cover's extracted swatches while preserving
     * the cover's actual hue and saturation (only clamping extreme lightness so controls stay
     * legible against OLED black).
     */
    fun accentFromPalette(colors: List<Color>): Color? {
        if (colors.isEmpty()) return null
        val best = colors
            .filter { maxOf(it.red, it.green, it.blue) - minOf(it.red, it.green, it.blue) >= 0.08f }
            .maxByOrNull { maxOf(it.red, it.green, it.blue) - minOf(it.red, it.green, it.blue) }
            ?: colors.first()
        val hsl = FloatArray(3)
        ColorUtils.colorToHSL(best.toArgb(), hsl)
        hsl[2] = hsl[2].coerceIn(0.42f, 0.80f)
        return Color(ColorUtils.HSLToColor(hsl))
    }

    val Accent: Color get() = com.music.spotui.extensions.ExtensionLook.color(app.myspoti.extensions.UiStyle.ACCENT)
        ?: com.music.spotui.data.api.SupportReminder.run {
            resolveAccentColor(
                selected = if (immersiveAccentChosen) immersiveAccent else com.music.spotui.data.api.SupportReminder.Accent.ADAPTIVE,
                trackAccent = trackAccent,
                fallback = Color(0xFFFF4F7B),
                customColor = immersiveCustomHex?.let(::parseHexColor),
            )
        }
    val GlassFill = Color(0xFF222228).copy(alpha = 0.72f)
    val GlassEdge = Color.White.copy(alpha = 0.18f)
    /** The red of a destructive swipe, menu entry or confirmation (Leave, Remove, an error). */
    val Destructive = Color(0xFFFF453A)

    // Shapes (Apple Music / iOS 26 rounded hierarchy).
    val CoverSmall: Shape = RoundedCornerShape(8.dp)
    val CoverMedium: Shape = RoundedCornerShape(12.dp)
    val CoverLarge: Shape = RoundedCornerShape(16.dp)
    val Card: Shape = RoundedCornerShape(18.dp)
    val Button: Shape = RoundedCornerShape(16.dp)

    // Type (Inter, or the phone's system font when chosen in the settings: AppFontPref).
    // Tight negative tracking on display sizes mirrors SF Pro Display optical sizing.
    private class Type(val sans: androidx.compose.ui.text.font.FontFamily, display: androidx.compose.ui.text.font.FontFamily) {
        private val base = TextStyle(fontFamily = sans, color = Text)
        private val shown = TextStyle(fontFamily = display, color = Text)
        val largeTitle = shown.copy(fontSize = 34.sp, lineHeight = 40.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.6).sp)
        val title = shown.copy(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.4).sp)
        val headline = shown.copy(fontSize = 20.sp, lineHeight = 25.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.25).sp)
        val body = base.copy(fontSize = 16.sp, lineHeight = 21.sp, letterSpacing = (-0.15).sp)
        val bodyStrong = body.copy(fontWeight = FontWeight.SemiBold)
        val subhead = base.copy(fontSize = 14.sp, lineHeight = 19.sp, color = TextSecondary, letterSpacing = (-0.1).sp)
        val caption = base.copy(fontSize = 12.sp, lineHeight = 16.sp, color = TextSecondary)
        val lyric = shown.copy(fontSize = 31.sp, lineHeight = 37.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.45).sp)
    }
    // The styles of the font in use, made again only when the font changes. Reading the font reads
    // its setting: a screen drawn with these styles redraws when it changes.
    @Volatile private var type: Type? = null
    private fun type(): Type {
        val sans = ImmersiveSans
        return type?.takeIf { it.sans === sans } ?: Type(sans, ImmersiveDisplay).also { type = it }
    }
    val LargeTitle: TextStyle get() = type().largeTitle
    val Title: TextStyle get() = type().title
    val Headline: TextStyle get() = type().headline
    val Body: TextStyle get() = type().body
    val BodyStrong: TextStyle get() = type().bodyStrong
    val Subhead: TextStyle get() = type().subhead
    val Caption: TextStyle get() = type().caption
    val Lyric: TextStyle get() = type().lyric

    // Spacing.
    val Gutter = 20.dp
    val RowHeight = 60.dp
    /** Room the floating tab bar and mini player take at the bottom of every page. */
    val BottomChrome = 170.dp
}

/** A translucent bar or capsule (tab bar, mini player, menus). */
fun Modifier.glass(shape: Shape = CircleShape): Modifier =
    this.background(Immersive.GlassFill, shape).border(1.dp, Immersive.GlassEdge, shape)
