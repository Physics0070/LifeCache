package dev.lifecache.app

import android.provider.Settings
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.lifecache.engine.Status
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Every colour, size and duration the app uses is named here once. */
data class Palette(
    val ground: Color, val raised: Color, val panel: Color, val ink: Color, val soft: Color, val line: Color,
    val accent: Color, val second: Color, val good: Color, val unsure: Color, val bad: Color, val onAccent: Color,
)
/**
 * Receipt. LifeCache gives memories receipts, so the app looks like one: cool thermal-paper ground, slips of printed paper,
 * near-black ink, one carbon-copy blue for actions, and rubber-stamp colours for status. One committed theme, light by design.
 * ground desk-grey thermal paper | raised/panel printed slip | ink thermal print | soft faded print (AA on both) | line perforation
 * accent carbon copy | second plum stamp | good filed green | unsure ochre | bad stamp red
 */
private val Receipt = Palette(
    ground = Color(0xFFE4E5E0), raised = Color(0xFFF4F4F1), panel = Color(0xFFFBFBF8), ink = Color(0xFF141413), soft = Color(0xFF5A5C57), line = Color(0xFFC9CBC4),
    accent = Color(0xFF2338D6), second = Color(0xFF7A2E5C), good = Color(0xFF0E7144), unsure = Color(0xFF9A5A00), bad = Color(0xFFC0261C), onAccent = Color(0xFFFFFFFF),
)
val LocalPalette = staticCompositionLocalOf { Receipt }
/** Figures and times are set like a till roll. */
val Till = androidx.compose.ui.text.font.FontFamily.Monospace
val LocalCalm = staticCompositionLocalOf { false } // true when the user has turned animations off

object Gap { val s = 8.dp; val m = 16.dp; val l = 24.dp; val edge = 20.dp }
object Motion { const val quick = 160; const val normal = 280; const val slow = 520 }
val Corner = RoundedCornerShape(6.dp)
val Pillshape = RoundedCornerShape(50)

private val Type = Typography().let { t ->
    val tight = TextStyle(letterSpacing = (-.4).sp)
    t.copy(
        displaySmall = t.displaySmall.merge(tight).copy(fontWeight = FontWeight.SemiBold, fontSize = 34.sp, lineHeight = 40.sp),
        headlineMedium = t.headlineMedium.merge(tight).copy(fontWeight = FontWeight.SemiBold, fontSize = 27.sp, lineHeight = 33.sp),
        headlineSmall = t.headlineSmall.merge(tight).copy(fontWeight = FontWeight.Medium, fontSize = 22.sp, lineHeight = 28.sp),
        titleLarge = t.titleLarge.copy(fontWeight = FontWeight.SemiBold, fontSize = 20.sp),
        titleMedium = t.titleMedium.copy(fontWeight = FontWeight.Medium, fontSize = 17.sp),
        bodyLarge = t.bodyLarge.copy(letterSpacing = 0.sp, lineHeight = 24.sp), bodyMedium = t.bodyMedium.copy(letterSpacing = 0.sp),
        bodySmall = t.bodySmall.copy(letterSpacing = 0.sp, fontSize = 13.sp),
    )
}

@Composable
fun LifeTheme(content: @Composable () -> Unit) {
    val p = Receipt
    val scheme = lightColorScheme().copy(
        primary = p.accent, onPrimary = p.onAccent, secondary = p.second, background = p.ground, surface = p.ground, onSurface = p.ink, onBackground = p.ink,
        onSurfaceVariant = p.soft, surfaceContainer = p.raised, surfaceContainerLow = p.raised, surfaceContainerHigh = p.panel, surfaceContainerHighest = p.panel,
        surfaceVariant = p.panel, outline = p.soft, outlineVariant = p.line, secondaryContainer = p.panel, onSecondaryContainer = p.ink, error = p.bad,
        primaryContainer = p.panel, onPrimaryContainer = p.ink, tertiaryContainer = p.panel, onTertiaryContainer = p.ink, errorContainer = p.panel, onErrorContainer = p.ink,
    )
    val calm = Settings.Global.getFloat(LocalContext.current.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    CompositionLocalProvider(LocalPalette provides p, LocalCalm provides calm) {
        MaterialTheme(scheme, typography = Type, shapes = Shapes(medium = Corner, large = Corner)) { Surface(Modifier.fillMaxSize(), color = p.ground, content = content) }
    }
}

@Composable
fun tone(s: Status): Color = LocalPalette.current.let { when (s) { Status.OBSERVED -> it.good; Status.INFERRED -> it.unsure; Status.CONFLICTING -> it.bad; Status.UNKNOWN -> it.soft } }

@Composable
fun Panel(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, tint: Color? = null, content: @Composable ColumnScope.() -> Unit) {
    val p = LocalPalette.current
    Column(modifier.clip(Corner).background(p.panel).border(if (tint == null) 1.dp else 1.5.dp, tint ?: p.line, Corner)
        .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).padding(18.dp), content = content)
}

/** Small spaced capitals above a title: says what kind of thing follows. */
@Composable
fun Eyebrow(t: String, modifier: Modifier = Modifier, color: Color = LocalPalette.current.soft) =
    Text(t.uppercase(), modifier, color = color, fontSize = 11.sp, letterSpacing = 1.4.sp, fontWeight = FontWeight.SemiBold)

/** Status as a tinted capsule: shape, word and colour together. */
@Composable
fun Pill(s: Status, word: String, modifier: Modifier = Modifier) =
    Box(modifier.clip(Pillshape).background(tone(s).copy(alpha = .13f)).border(1.dp, tone(s).copy(alpha = .35f), Pillshape).padding(horizontal = 10.dp, vertical = 5.dp)) { StatusTag(s, word) }

/** A neutral capsule for facts such as "Offline". */
@Composable
fun Chip(t: String, color: Color = LocalPalette.current.accent, modifier: Modifier = Modifier) = Row(
    modifier.clip(Pillshape).background(color.copy(alpha = .12f)).padding(horizontal = 10.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically,
) {
    Box(Modifier.size(6.dp).clip(CircleShape).background(color))
    Spacer(Modifier.width(6.dp))
    Text(t, color = color, fontSize = 12.sp, fontWeight = FontWeight.Medium)
}

/** "6 h 23 min" reads better as 6h 23m in a tile. */
fun compact(t: String) = t.replace(" h ", "h ").replace(" h", "h").replace(" min", "m")

/** A figure with its unit set smaller, e.g. 12.1 km. */
@Composable
fun Stat(value: String, label: String, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, accent: Color? = null) = Panel(modifier.heightIn(min = 96.dp), onClick) {
    val parts = Regex("^([\\d.,–]+)\\s*(.*)$").find(value)
    Row(verticalAlignment = Alignment.Bottom) {
        Text(parts?.groupValues?.get(1) ?: value, fontSize = 30.sp, lineHeight = 32.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp, style = androidx.compose.ui.text.TextStyle(fontFeatureSettings = "tnum"), color = accent ?: LocalPalette.current.ink, maxLines = 1, softWrap = false)
        parts?.groupValues?.get(2)?.takeIf { it.isNotBlank() }?.let { Text(" $it", fontSize = 14.sp, lineHeight = 22.sp, color = LocalPalette.current.soft, maxLines = 1, softWrap = false) }
    }
    Spacer(Modifier.height(6.dp))
    Text(label, color = LocalPalette.current.soft, fontSize = 13.sp, maxLines = 1)
}

@Composable
fun Heading(t: String, modifier: Modifier = Modifier) = Text(t, modifier.padding(top = 14.dp, bottom = 2.dp).semantics { heading() }, style = MaterialTheme.typography.titleLarge)

@Composable
fun Soft(t: String, modifier: Modifier = Modifier) = Text(t, modifier, color = LocalPalette.current.soft, style = MaterialTheme.typography.bodyMedium)

@Composable
fun Metric(value: String, label: String, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null) = Panel(modifier.heightIn(min = 92.dp), onClick) {
    Text(value, fontSize = 26.sp, lineHeight = 30.sp, fontWeight = FontWeight.Light)
    Spacer(Modifier.height(4.dp))
    Soft(label)
}

/** Shape plus word plus colour, so status never depends on colour alone. */
@Composable
fun StatusTag(s: Status, word: String, modifier: Modifier = Modifier) = Row(modifier, verticalAlignment = Alignment.CenterVertically) {
    val c = tone(s)
    Canvas(Modifier.size(12.dp)) {
        when (s) {
            Status.OBSERVED -> drawCircle(c)
            Status.INFERRED -> drawCircle(c, style = Stroke(2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 5f))))
            Status.CONFLICTING -> { drawLine(c, Offset(0f, 0f), Offset(size.width, size.height), 2.5.dp.toPx()); drawLine(c, Offset(size.width, 0f), Offset(0f, size.height), 2.5.dp.toPx()) }
            Status.UNKNOWN -> drawRect(c, style = Stroke(1.5.dp.toPx()))
        }
    }
    Spacer(Modifier.width(7.dp))
    Text(word, color = c, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
}

/** Support bar. A null score is drawn as an empty dashed track and reads "not enough evidence". */
@Composable
fun SupportBar(score: Int?, colour: Color, modifier: Modifier = Modifier, ghost: Int? = null) {
    val calm = LocalCalm.current
    val w by animateFloatAsState((score ?: 0) / 100f, if (calm) snap() else tween(Motion.slow, easing = FastOutSlowInEasing), label = "support")
    val line = LocalPalette.current.line
    Canvas(modifier.fillMaxWidth().height(8.dp).semantics { contentDescription = score?.let { "Support $it of 100" } ?: "Not enough evidence" }) {
        val r = size.height
        if (score == null) drawLine(line, Offset(0f, r / 2), Offset(size.width, r / 2), 2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 8f)))
        else {
            drawLine(line, Offset(r / 2, r / 2), Offset(size.width - r / 2, r / 2), r, StrokeCap.Round)
            if (w > .01f) drawLine(colour, Offset(r / 2, r / 2), Offset(r / 2 + (size.width - r) * w, r / 2), r, StrokeCap.Round)
        }
        ghost?.let { g -> val x = r / 2 + (size.width - r) * g / 100f; drawLine(colour.copy(alpha = .55f), Offset(x, -4f), Offset(x, r + 4f), 2.dp.toPx()) }
    }
}

@Composable
fun Ring(percent: Int, modifier: Modifier = Modifier, label: String) {
    val p = LocalPalette.current
    val calm = LocalCalm.current
    val v by animateFloatAsState(percent / 100f, if (calm) snap() else tween(Motion.slow), label = "ring")
    Box(modifier.semantics { contentDescription = "$percent percent $label" }, contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize().padding(6.dp)) {
            drawArc(p.line, 0f, 360f, false, style = Stroke(7.dp.toPx()))
            drawArc(p.accent, -90f, 360 * v, false, style = Stroke(7.dp.toPx(), cap = StrokeCap.Round))
        }
        Text("$percent%", fontSize = 15.sp, fontWeight = FontWeight.Bold, fontFamily = Till)
    }
}

enum class CoreState { IDLE, WORKING, READY, UNCERTAIN, CONFLICT }

/**
 * LifeCore: a picture of the reconstruction engine, not a model. Outer dots stand for evidence items. It moves faster only
 * while the engine is really running, splits when sources disagree and breaks its ring when the result is uncertain.
 */
@Composable
fun LifeCore(state: CoreState, evidence: Int, size: Dp, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    val calm = LocalCalm.current
    val t = rememberInfiniteTransition(label = "core")
    val turn by if (calm) remember { mutableFloatStateOf(0f) } else t.animateFloat(0f, 360f, infiniteRepeatable(tween(if (state == CoreState.WORKING) 2400 else 26000, easing = LinearEasing)), label = "turn")
    val breath by if (calm) remember { mutableFloatStateOf(.5f) } else t.animateFloat(0f, 1f, infiniteRepeatable(tween(2600, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "breath")
    val main by animateColorAsState(when (state) { CoreState.CONFLICT -> p.bad; CoreState.UNCERTAIN -> p.unsure; else -> p.accent }, tween(Motion.slow), label = "tone")
    val pull by animateFloatAsState(if (state == CoreState.WORKING) .72f else 1f, tween(Motion.slow), label = "pull")
    val words = when (state) { CoreState.IDLE -> "ready"; CoreState.WORKING -> "reconstructing"; CoreState.READY -> "result ready"; CoreState.UNCERTAIN -> "uncertain result"; CoreState.CONFLICT -> "sources disagree" }
    Canvas(modifier.size(size).semantics { contentDescription = "LifeCore: $words, $evidence evidence items" }) {
        val c = center
        val r = this.size.minDimension / 2
        drawCircle(main.copy(alpha = .06f + .04f * breath), r * .62f, c)
        val core = r * (.26f + .025f * breath)
        if (state == CoreState.CONFLICT) {
            drawArc(p.accent, 100f, 160f, true, c - Offset(core + 5f, core), Size(core * 2, core * 2))
            drawArc(p.bad, -80f, 160f, true, c - Offset(core - 5f, core), Size(core * 2, core * 2))
        } else drawCircle(main, core, c)
        drawCircle(main.copy(alpha = .55f), r * .52f, c, style = Stroke(1.5.dp.toPx(), pathEffect = if (state == CoreState.UNCERTAIN) PathEffect.dashPathEffect(floatArrayOf(14f, 14f)) else null))
        val n = evidence.coerceIn(0, 14)
        for (i in 0 until n) {
            val a = (turn + i * 360f / n) * PI / 180
            val d = r * (.86f - .05f * (i % 3)) * pull
            val o = c + Offset((cos(a) * d).toFloat(), (sin(a) * d).toFloat())
            drawLine(main.copy(alpha = if (state == CoreState.WORKING || state == CoreState.READY) .35f else .16f), o, c + (o - c) * (.52f * r / d), 1.dp.toPx())
            drawCircle(if (i % 4 == 3) p.second else main, r * .035f, o)
        }
    }
}

/** A printed slip whose bottom edge is torn in a zig-zag, like a till receipt. */
val Torn = androidx.compose.foundation.shape.GenericShape { size: androidx.compose.ui.geometry.Size, dir: androidx.compose.ui.unit.LayoutDirection ->
    val t = 18f
    val n = (size.width / (t * 2)).toInt().coerceAtLeast(1)
    val w = size.width / n
    moveTo(0f, 0f); lineTo(size.width, 0f); lineTo(size.width, size.height - t)
    for (i in n downTo 1) { lineTo(w * i - w / 2, size.height); lineTo(w * (i - 1), size.height - t) }
    close()
}

/** The slip itself: paper, a stamp-coloured top rule, the torn edge, and room for it at the bottom. */
@Composable
fun Slip(modifier: Modifier = Modifier, stamp: Color? = null, onClick: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    val p = LocalPalette.current
    Column(modifier.clip(Torn).background(p.panel).then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)) {
        Box(Modifier.fillMaxWidth().height(5.dp).background(stamp ?: p.ink))
        Column(Modifier.padding(18.dp, 16.dp, 18.dp, 26.dp), content = content)
    }
}
