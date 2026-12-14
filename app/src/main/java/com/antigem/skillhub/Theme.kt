package com.antigem.skillhub

import android.content.Context
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeEffect
import org.json.JSONObject

/** Chế độ giao diện. */
const val MODE_GLASS = 0
const val MODE_DARK = 1
const val MODE_LIGHT = 2
const val MODE_AMOLED = 3
val MODE_NAMES = listOf("💧 Kính lỏng", "🌙 Tối", "☀️ Sáng", "⚫ AMOLED")

val ACCENTS = listOf(
    "Lục" to (0xFF4ADE80 to 0xFF15803D), "Lam" to (0xFF60A5FA to 0xFF1D4ED8), "Tím" to (0xFFA78BFA to 0xFF6D28D9),
    "Hồng" to (0xFFF472B6 to 0xFFBE185D), "Cam" to (0xFFFB923C to 0xFFC2410C), "Vàng" to (0xFFFACC15 to 0xFFA16207),
)

val WALLPAPERS: List<Pair<String, List<Color>>> = listOf(
    "Cực quang" to listOf(Color(0xFF3B1F7A), Color(0xFF1B6FA8), Color(0xFF12A58F)),
    "Đại dương" to listOf(Color(0xFF0F2027), Color(0xFF203A43), Color(0xFF2C5364)),
    "Hoàng hôn" to listOf(Color(0xFF7A2E5C), Color(0xFFC2546B), Color(0xFFE59A5B)),
    "Đêm tím" to listOf(Color(0xFF141E30), Color(0xFF243B55), Color(0xFF6A3093)),
    "Rừng xanh" to listOf(Color(0xFF0E3B3F), Color(0xFF2F6E4F), Color(0xFF5E9F6B)),
    "Than chì" to listOf(Color(0xFF0F1020), Color(0xFF1A1B2E), Color(0xFF2A2D45)),
)

private val BLOBS = listOf(
    listOf(Color(0xCCFF7EB3), Color(0xB300E0FF), Color(0x99FFD86B)),
    listOf(Color(0x9900C6FF), Color(0x8043E97B), Color(0x66A78BFA)),
    listOf(Color(0xB3FFB86B), Color(0x99FF5E7E), Color(0x80FFD86B)),
    listOf(Color(0xB3C471F5), Color(0x9900C6FF), Color(0x80FF7EB3)),
    listOf(Color(0x9943E97B), Color(0x80F9F871), Color(0x6600C6FF)),
    listOf(Color(0x8060A5FA), Color(0x66A78BFA), Color(0x4D4ADE80)),
)

data class UiPrefs(
    val mode: Int = MODE_GLASS, val accent: Int = 0, val wallpaper: Int = 0,
    val blur: Float = 24f, val alpha: Float = 0.12f, val edge: Float = 0.55f,
    val radius: Float = 18f, val fontScale: Float = 1f, val animate: Boolean = false,
) {
    val glass get() = mode == MODE_GLASS
    val light get() = mode == MODE_LIGHT

    fun toJson() = JSONObject().put("mode", mode).put("accent", accent).put("wallpaper", wallpaper).put("blur", blur.toDouble())
        .put("alpha", alpha.toDouble()).put("edge", edge.toDouble()).put("radius", radius.toDouble())
        .put("fontScale", fontScale.toDouble()).put("animate", animate).toString()

    companion object {
        fun load(ctx: Context): UiPrefs = runCatching {
            val o = JSONObject(ctx.getSharedPreferences("hub", Context.MODE_PRIVATE).getString("ui", "{}")!!)
            val d = UiPrefs()
            UiPrefs(o.optInt("mode", d.mode), o.optInt("accent", d.accent), o.optInt("wallpaper", d.wallpaper),
                o.optDouble("blur", d.blur.toDouble()).toFloat(), o.optDouble("alpha", d.alpha.toDouble()).toFloat(),
                o.optDouble("edge", d.edge.toDouble()).toFloat(), o.optDouble("radius", d.radius.toDouble()).toFloat(),
                o.optDouble("fontScale", d.fontScale.toDouble()).toFloat(), o.optBoolean("animate", d.animate))
        }.getOrDefault(UiPrefs())

        fun save(ctx: Context, p: UiPrefs) = ctx.getSharedPreferences("hub", Context.MODE_PRIVATE).edit().putString("ui", p.toJson()).apply()
    }
}

data class GlassPreset(val name: String, val blur: Float, val alpha: Float, val edge: Float, val radius: Float)

val GLASS_PRESETS = listOf(
    GlassPreset("💧 Trong suốt", 10f, 0.06f, 0.75f, 22f),
    GlassPreset("❄️ Kính mờ", 32f, 0.16f, 0.5f, 18f),
    GlassPreset("🌫️ Sương dày", 40f, 0.26f, 0.35f, 14f),
    GlassPreset("🌈 Rực rỡ", 18f, 0.10f, 0.9f, 26f),
)

data class Palette(
    val bg: Color, val surface: Color, val surface2: Color, val line: Color, val text: Color, val muted: Color,
    val primary: Color, val onPrimary: Color, val accent: Color, val warn: Color, val code: Color, val solid: Color,
)

object UiTheme {
    var prefs by mutableStateOf(UiPrefs())
    val palette by derivedStateOf { paletteFor(prefs) }
}

fun paletteFor(p: UiPrefs): Palette {
    val (dark, deep) = ACCENTS.getOrElse(p.accent) { ACCENTS[0] }.second
    val primary = Color(if (p.light) deep else dark)
    val onPrimary = if (primary.luminance() > 0.45f) Color(0xFF0B1220) else Color.White
    return when (p.mode) {
        MODE_LIGHT -> Palette(Color(0xFFF3F5F9), Color.White, Color(0xFFEDF1F6), Color(0xFFDCE2EA), Color(0xFF0F172A),
            Color(0xFF5B6B80), primary, onPrimary, Color(0xFF1D4ED8), Color(0xFFB45309), Color(0xFFEEF2F7), Color.White)
        MODE_AMOLED -> Palette(Color.Black, Color(0xFF0B0B0D), Color(0xFF141417), Color(0xFF222226), Color(0xFFEDEDF0),
            Color(0xFF8E8E96), primary, onPrimary, Color(0xFF60A5FA), Color(0xFFFBBF24), Color(0xFF050506), Color(0xFF121214))
        MODE_DARK -> Palette(Color(0xFF0B0F14), Color(0xFF121821), Color(0xFF18202B), Color(0xFF243042), Color(0xFFE6EDF5),
            Color(0xFF8A99AD), primary, onPrimary, Color(0xFF60A5FA), Color(0xFFFBBF24), Color(0xFF070A0E), Color(0xFF161C26))
        else -> Palette(Color.Transparent, Color.White.copy(alpha = p.alpha), Color.White.copy(alpha = p.alpha + 0.06f),
            Color.White.copy(alpha = 0.22f), Color.White, Color.White.copy(alpha = 0.78f), primary, onPrimary,
            Color(0xFF9CC8FF), Color(0xFFFFD166), Color.Black.copy(alpha = 0.32f), Color(0xFF1C1F33))
    }
}

internal val Bg get() = UiTheme.palette.bg
internal val Surface get() = UiTheme.palette.surface
internal val Surface2 get() = UiTheme.palette.surface2
internal val Line get() = UiTheme.palette.line
internal val TextC get() = UiTheme.palette.text
internal val Muted get() = UiTheme.palette.muted
internal val Primary get() = UiTheme.palette.primary
internal val OnPrimary get() = UiTheme.palette.onPrimary
internal val Accent get() = UiTheme.palette.accent
internal val Warn get() = UiTheme.palette.warn
internal val Code get() = UiTheme.palette.code
internal val Solid get() = UiTheme.palette.solid

fun schemeFor(p: UiPrefs) = UiTheme.palette.let { c ->
    if (p.light) lightColorScheme(primary = c.primary, onPrimary = c.onPrimary, background = c.bg, surface = c.solid,
        onSurface = c.text, onBackground = c.text, outline = c.line, surfaceVariant = c.surface2, onSurfaceVariant = c.muted,
        surfaceContainer = c.solid, surfaceContainerHigh = c.solid)
    else darkColorScheme(primary = c.primary, onPrimary = c.onPrimary, background = c.bg, surface = c.solid,
        onSurface = c.text, onBackground = c.text, outline = c.line, surfaceVariant = c.surface2, onSurfaceVariant = c.muted,
        surfaceContainer = c.solid, surfaceContainerHigh = c.solid)
}

val LocalHaze = staticCompositionLocalOf<HazeState?> { null }
val LocalNavPad = compositionLocalOf { 0.dp }

/** Hình nền kính lỏng: gradient + các đốm màu (tuỳ chọn chuyển động). Ở chế độ khác chỉ là màu nền. */
@Composable
fun Wallpaper(modifier: Modifier = Modifier) {
    val p = UiTheme.prefs
    if (!p.glass) { Box(modifier.fillMaxSize().background(Bg)); return }
    val cols = WALLPAPERS.getOrElse(p.wallpaper) { WALLPAPERS[0] }.second
    val blobs = BLOBS.getOrElse(p.wallpaper) { BLOBS[0] }
    val t = if (p.animate) {
        val inf = rememberInfiniteTransition(label = "wp")
        inf.animateFloat(0f, 1f, infiniteRepeatable(tween(14000, easing = LinearEasing), RepeatMode.Reverse), label = "t").value
    } else 0.35f
    Box(modifier.fillMaxSize().drawBehind {
        val w = size.width; val h = size.height; val d = density
        drawRect(Brush.linearGradient(cols, start = Offset.Zero, end = Offset(w, h)))
        val specs = listOf(
            Triple(Offset(w * (0.15f + 0.25f * t), h * (0.22f + 0.08f * t)), 170 * d, blobs[0]),
            Triple(Offset(w * (0.9f - 0.3f * t), h * (0.72f - 0.1f * t)), 200 * d, blobs[1]),
            Triple(Offset(w * (0.6f + 0.2f * t), h * (0.05f + 0.35f * t)), 140 * d, blobs[2]),
        )
        specs.forEach { (c, r, col) -> drawCircle(Brush.radialGradient(0f to col, 1f to Color.Transparent, center = c, radius = r), r, c) }
        drawRect(Color.Black.copy(alpha = 0.18f))
    })
}

/** Thẻ: kính lỏng (nền trong + vệt sáng + viền gradient) hoặc thẻ phẳng ở chế độ khác. */
fun Modifier.glass(edge: Color? = null, radius: Dp? = null): Modifier {
    val p = UiTheme.prefs
    val shape = RoundedCornerShape(radius ?: p.radius.dp)
    if (!p.glass) return clip(shape).background(Surface).border(1.dp, edge ?: Line, shape)
    val e = p.edge
    return clip(shape).background(Color.White.copy(alpha = p.alpha))
        .drawWithContent {
            drawContent()
            drawRect(Brush.linearGradient(listOf(Color.White.copy(alpha = e * .22f), Color.Transparent),
                start = Offset.Zero, end = Offset(size.width * .6f, size.height * .7f)))
        }
        .border(1.dp, if (edge != null) Brush.linearGradient(listOf(edge, edge)) else Brush.linearGradient(
            listOf(Color.White.copy(alpha = e * .9f), Color.White.copy(alpha = e * .12f), Color.White.copy(alpha = e * .5f))), shape)
}

/** Thanh (nav, top bar): làm mờ thật nội dung phía sau (Android 12+) khi bật kính lỏng. */
fun Modifier.glassBar(haze: HazeState?): Modifier {
    val p = UiTheme.prefs
    if (!p.glass) return background(Solid)
    val base = if (haze != null && p.blur > 0.5f)
        hazeEffect(haze, HazeStyle(backgroundColor = WALLPAPERS.getOrElse(p.wallpaper) { WALLPAPERS[0] }.second[1],
            tint = HazeTint(Color.White.copy(alpha = p.alpha * 0.9f)), blurRadius = p.blur.dp, noiseFactor = 0f))
    else background(Color(0xFF1C1F33).copy(alpha = 0.6f))
    return base.drawWithContent {
        drawContent()
        drawLine(Color.White.copy(alpha = p.edge * .6f), Offset.Zero, Offset(size.width, 0f), 1.dp.toPx())
    }
}
