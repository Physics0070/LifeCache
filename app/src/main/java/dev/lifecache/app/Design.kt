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
private val Night = Palette(Color(0xFF080B12), Color(0xFF101622), Color(0xFF151D2B), Color(0xFFF1F5F9), Color(0xFFA3B1C6), Color(0xFF263145),
    Color(0xFF64D9FF), Color(0xFFA78BFA), Color(0xFF34D399), Color(0xFFFBBF24), Color(0xFFF87171), Color(0xFF05202B))
private val Day = Palette(Color(0xFFF6F8FB), Color(0xFFFFFFFF), Color(0xFFFFFFFF), Color(0xFF0D1522), Color(0xFF4A5870), Color(0xFFD9E0EA),
    Color(0xFF006A8A), Color(0xFF5B3FC4), Color(0xFF0A7350), Color(0xFF865600), Color(0xFFB3261E), Color(0xFFFFFFFF))
val LocalPalette = staticCompositionLocalOf { Night }
val LocalCalm = staticCompositionLocalOf { false } // true when the user has turned animations off

object Gap { val s = 8.dp; val m = 16.dp; val l = 24.dp; val edge = 20.dp }
object Motion { const val quick = 160; const val normal = 280; const val slow = 520 }
val Corner = RoundedCornerShape(22.dp)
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
    val p = if (isSystemInDarkTheme()) Night else Day
    val scheme = (if (p === Night) darkColorScheme() else lightColorScheme()).copy(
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
    val fill = if (tint == null) Brush.verticalGradient(listOf(p.panel, p.panel)) else Brush.linearGradient(listOf(tint.copy(alpha = .16f), p.panel, p.panel))
    Column(modifier.clip(Corner).background(fill).border(1.dp, (tint ?: p.line).copy(alpha = if (tint == null) .55f else .45f), Corner)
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
        Text(parts?.groupValues?.get(1) ?: value, fontSize = 28.sp, lineHeight = 32.sp, fontWeight = FontWeight.SemiBold, color = accent ?: LocalPalette.current.ink, maxLines = 1, softWrap = false)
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
        Text("$percent%", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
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
        drawCircle(Brush.radialGradient(listOf(main.copy(alpha = .30f + .10f * breath), Color.Transparent), c, r * .78f), r * .78f, c)
        val core = r * (.26f + .025f * breath)
        if (state == CoreState.CONFLICT) {
            drawArc(p.accent, 100f, 160f, true, c - Offset(core + 5f, core), Size(core * 2, core * 2))
            drawArc(p.bad, -80f, 160f, true, c - Offset(core - 5f, core), Size(core * 2, core * 2))
        } else drawCircle(Brush.radialGradient(listOf(Color.White.copy(alpha = .95f), main), c - Offset(core * .3f, core * .3f), core * 1.5f), core, c)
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
