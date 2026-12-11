package dev.ossavemu.backlog.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.draw.drawWithCache
import dev.ossavemu.backlog.core.SourceKind

/*
 * One look only, whatever the phone's light or dark setting: grayscale, black and white, no hue
 * anywhere. Meaning comes from weight and shade, not color. Every text color reaches 4.5:1 on both
 * [Palette.grouped] and [Palette.cell].
 */
@Immutable
data class Palette(
    val grouped: Color,
    val cell: Color,
    val elevated: Color,
    val label: Color,
    val label2: Color,
    val separator: Color,
    val fill: Color,
    val accent: Color,
    val accentText: Color,
    val destructive: Color,
    val success: Color,
    val warning: Color,
    val inverse: Color,
    val onInverse: Color,
    /** Link color on [inverse] (the toast). */
    val inverseAccent: Color,
    /** The one warm note: sepia, only for progress (rails, stages, "in progress" counts). Text-safe on [cell]. */
    val sepia: Color,
    val sepiaDeep: Color,
    val sepiaSoft: Color,
    /** Unselected text on [inverse] (the tab bar). */
    val onInverse2: Color,
)

val Silver = Palette(
    grouped = Color(0xFFE6E6E3),
    cell = Color(0xFFF5F5F7),
    elevated = Color(0xFFFFFFFF),
    label = Color(0xFF1D1D1F),
    label2 = Color(0xFF5E5E63),
    separator = Color(0xFFD2D2D7),
    fill = Color(0xFFDCDCE1),
    accent = Color(0xFF1D1D1F),
    accentText = Color(0xFF1D1D1F),
    destructive = Color(0xFF2C2C2E),
    success = Color(0xFF3A3A3C),
    warning = Color(0xFF48484A),
    inverse = Color(0xFF1D1D1F),
    onInverse = Color(0xFFF5F5F7),
    inverseAccent = Color(0xFFD1D1D6),
    sepia = Color(0xFF7D5E3C),
    sepiaDeep = Color(0xFF55402C),
    sepiaSoft = Color(0xFFD9CAB6),
    onInverse2 = Color(0xFFA7A7AB),
)

/** iOS Dynamic Type, Large (default) size. */
object Type {
    val largeTitle = TextStyle(fontSize = 34.sp, lineHeight = 41.sp, fontWeight = FontWeight.Bold)
    val title2 = TextStyle(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold)
    val title3 = TextStyle(fontSize = 20.sp, lineHeight = 25.sp, fontWeight = FontWeight.SemiBold)
    val headline = TextStyle(fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold)
    val body = TextStyle(fontSize = 17.sp, lineHeight = 22.sp)
    val subhead = TextStyle(fontSize = 15.sp, lineHeight = 20.sp)
    val footnote = TextStyle(fontSize = 13.sp, lineHeight = 18.sp)
    val caption = TextStyle(fontSize = 12.sp, lineHeight = 16.sp)
    val sectionHeader = TextStyle(fontSize = 13.sp, lineHeight = 18.sp, letterSpacing = 0.4.sp)
    val mono = TextStyle(fontSize = 13.sp, lineHeight = 19.sp, fontFamily = FontFamily.Monospace)
    val count = TextStyle(fontSize = 28.sp, lineHeight = 34.sp, fontWeight = FontWeight.Bold)
}

/** Each source has its own sober hue: slate blue Jira, sepia Mac, plum phone (white monogram on each reaches 4.5:1 or more). */
fun SourceKind.tint(): Color = when (this) {
    SourceKind.JIRA -> Color(0xFF34588F)
    SourceKind.MAC -> Color(0xFF8A5A2B)
    SourceKind.PHONE -> Color(0xFF8C3A62)
}

fun SourceKind.monogram(): String = when (this) {
    SourceKind.JIRA -> "J"
    SourceKind.MAC -> "M"
    SourceKind.PHONE -> "C"
}

val LocalPalette = staticCompositionLocalOf { Silver }

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    val p = Silver
    val scheme = lightColorScheme(
        primary = p.accent,
        onPrimary = Color.White,
        background = p.grouped,
        surface = p.elevated,
        surfaceContainerLow = p.elevated,
        surfaceContainer = p.elevated,
        surfaceContainerHigh = p.elevated,
        surfaceContainerHighest = p.elevated,
        onSurface = p.label,
        onSurfaceVariant = p.label2,
        outlineVariant = p.separator,
        error = p.destructive,
    )
    CompositionLocalProvider(LocalPalette provides p) {
        MaterialTheme(colorScheme = scheme, content = content)
    }
}

/** Claude's mark, in the same grayscale as everything else. */
val ClaudeOrange = Color(0xFF3A3A3C)

/**
 * The app's backdrop: a sober frosted gradient. Soft washes of cool blue (top left), warm peach and a
 * hint of rose (right) and periwinkle (bottom right) melt into a pale mist, with a faint grain on top
 * so it reads as frosted glass rather than a flat fill. Washes and grain are seven full-screen passes,
 * so they are painted once into a bitmap per size; each frame then costs a single image draw.
 */
fun androidx.compose.ui.Modifier.frosted(): androidx.compose.ui.Modifier = drawWithCache {
    val w = size.width
    val h = size.height
    val reach = maxOf(w, h)
    fun wash(color: Color, alpha: Float, x: Float, y: Float, radius: Float) = androidx.compose.ui.graphics.Brush.radialGradient(
        listOf(color.copy(alpha = alpha), color.copy(alpha = 0f)),
        center = androidx.compose.ui.geometry.Offset(x, y),
        radius = radius,
    )
    val washes = listOf(
        wash(Color(0xFFAFC3E3), 0.75f, 0f, 0f, reach * 0.75f),
        wash(Color(0xFFF7E9DF), 0.85f, w, 0f, reach * 0.55f),
        wash(Color(0xFFEBC6D1), 0.40f, w, h * 0.30f, reach * 0.35f),
        wash(Color(0xFF959FCF), 0.55f, w, h, reach * 0.70f),
        wash(Color(0xFFFFFFFF), 0.80f, 0f, h, reach * 0.45f),
    )
    val grain = androidx.compose.ui.graphics.ShaderBrush(
        androidx.compose.ui.graphics.ImageShader(grainTile(density), androidx.compose.ui.graphics.TileMode.Repeated, androidx.compose.ui.graphics.TileMode.Repeated),
    )
    val painted = androidx.compose.ui.graphics.ImageBitmap(w.toInt().coerceAtLeast(1), h.toInt().coerceAtLeast(1))
    androidx.compose.ui.graphics.drawscope.CanvasDrawScope().draw(
        this,
        layoutDirection,
        androidx.compose.ui.graphics.Canvas(painted),
        size,
    ) {
        drawRect(FROST_BASE)
        washes.forEach { drawRect(it) }
        drawRect(grain, alpha = 0.55f)
    }
    onDrawBehind { drawImage(painted) }
}

/** Frosted glass over the backdrop: milky white, a bright hairline edge and a soft, wide shadow. */
fun androidx.compose.ui.Modifier.glass(shape: androidx.compose.ui.graphics.Shape): androidx.compose.ui.Modifier = this
    .shadow(14.dp, shape, ambientColor = Color(0xFF2A3350).copy(alpha = 0.10f), spotColor = Color(0xFF2A3350).copy(alpha = 0.18f))
    .clip(shape)
    .background(Color.White.copy(alpha = 0.66f))
    .border(0.75.dp, Color.White.copy(alpha = 0.9f), shape)

private val FROST_BASE = Color(0xFFE8EBF3)

private var grainCache: Pair<Float, androidx.compose.ui.graphics.ImageBitmap>? = null

private fun grainTile(density: Float): androidx.compose.ui.graphics.ImageBitmap {
    grainCache?.let { (d, tile) -> if (d == density) return tile }
    val step = 2f * density
    val cells = 64
    val px = (step * cells).toInt().coerceAtLeast(1)
    val tile = androidx.compose.ui.graphics.ImageBitmap(px, px)
    val canvas = androidx.compose.ui.graphics.Canvas(tile)
    val rnd = kotlin.random.Random(GRAIN_SEED)
    val dark = ArrayList<androidx.compose.ui.geometry.Offset>()
    val light = ArrayList<androidx.compose.ui.geometry.Offset>()
    for (row in 0 until cells) for (col in 0 until cells) {
        val r = rnd.nextFloat()
        val o = androidx.compose.ui.geometry.Offset(col * step + rnd.nextFloat() * step, row * step + rnd.nextFloat() * step)
        if (r < 0.30f) dark += o else if (r > 0.74f) light += o
    }
    fun paint(c: Color) = androidx.compose.ui.graphics.Paint().apply {
        color = c
        strokeWidth = density
        strokeCap = androidx.compose.ui.graphics.StrokeCap.Square
    }
    canvas.drawPoints(androidx.compose.ui.graphics.PointMode.Points, dark, paint(Color.Black.copy(alpha = 0.085f)))
    canvas.drawPoints(androidx.compose.ui.graphics.PointMode.Points, light, paint(Color.White.copy(alpha = 0.7f)))
    grainCache = density to tile
    return tile
}

private const val GRAIN_SEED = 20261210
