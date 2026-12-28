package com.orchbee.mobile.ui.theme

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.orchbee.mobile.protocol.Status

enum class Appearance(val label: String) {
    SYSTEM("跟随系统"), ORCHBEE_DARK("Orchbee 深色"), ONYX("Onyx 纯黑"), ORCHBEE_LIGHT("Orchbee 浅色");

    fun resolve(dark: Boolean) = when {
        this != SYSTEM -> this
        dark -> ORCHBEE_DARK
        else -> ORCHBEE_LIGHT
    }
}

class OrchbeeColors(private val mode: Appearance) {
    val dark = mode != Appearance.ORCHBEE_LIGHT
    private fun tone(darkRgb: Int, lightRgb: Int, onyxRgb: Int = darkRgb) =
        Color(0xff000000.toInt() or when (mode) {
            Appearance.ONYX -> onyxRgb
            Appearance.ORCHBEE_LIGHT -> lightRgb
            else -> darkRgb
        })

    val brandAccent = tone(0xFFD236, 0xFCBB00)
    val brandOnAccent = Color(0xFF0A0A0A)
    val actionPrimary = tone(0x218092, 0x0D6A7D, 0xEEEEF0)
    val actionPrimaryText = tone(0xFFFFFF, 0xFFFFFF, 0)
    val surfaceSubtle = tone(0x141416, 0xF3F1ED, 0)
    val surfaceCanvas = tone(0x1E1E1E, 0xFCFCFC, 0x0A0A0A)
    val surfaceRaised = tone(0x252527, 0xFFFFFF, 0x141416)
    val surfaceOverlay = tone(0x2A2A2D, 0xFFFFFF, 0x19191A)
    val surfaceSelected = tone(0x2E2E32, 0xE9E7E2, 0x222226)
    val borderSubtle = tone(0x262629, 0xE6E4DF, 0x1F1F22)
    val borderDefault = tone(0x333338, 0xD8D6D0, 0x2B2B30)
    val borderStrong = tone(0x45454C, 0xC2C0B9, 0x3B3B42)
    val textPrimary = tone(0xE4E4E6, 0x141414)
    val textSecondary = tone(0xB8B8B9, 0x484A4C)
    val textMuted = tone(0x888A8B, 0x68696C)
    val blocked = tone(0xFEBC2E, 0xAD6F00)
    val working = tone(0xE5E5E5, 0x383A42)
    val done = tone(0x28C840, 0x009100)
    val error = tone(0xFF5F57, 0xE1423E)
    val idle = tone(0x585858, 0x6A7282)
    val unknown = Color(0xFF888A8B)
    fun status(status: Status) = when (status) {
        Status.blocked -> blocked
        Status.error -> error
        Status.done -> done
        Status.working -> working
        Status.idle -> idle
        Status.unknown -> unknown
    }

    val scheme = (if (dark) darkColorScheme() else lightColorScheme()).copy(
        primary = actionPrimary, onPrimary = actionPrimaryText, secondary = textSecondary,
        primaryContainer = surfaceSelected, onPrimaryContainer = textPrimary,
        secondaryContainer = surfaceSelected, onSecondaryContainer = textPrimary,
        background = surfaceCanvas, onBackground = textPrimary, surface = surfaceCanvas,
        onSurface = textPrimary, surfaceVariant = surfaceRaised, onSurfaceVariant = textSecondary,
        surfaceContainer = surfaceOverlay, surfaceContainerHigh = surfaceOverlay,
        surfaceContainerHighest = surfaceRaised, surfaceTint = Color.Transparent,
        outline = borderStrong, outlineVariant = borderSubtle, error = error
    )
}

val LocalOrchbeeColors = staticCompositionLocalOf<OrchbeeColors> { error("Missing OrchbeeTheme") }
val colors: OrchbeeColors @Composable get() = LocalOrchbeeColors.current
val LocalAppearance = staticCompositionLocalOf<Appearance> { Appearance.SYSTEM }
val LocalSetAppearance = staticCompositionLocalOf<(Appearance) -> Unit> { error("Missing OrchbeeTheme") }
val cap = RoundedCornerShape(6.dp)
val inset = RoundedCornerShape(8.dp)
val card = RoundedCornerShape(10.dp)
val overlay = RoundedCornerShape(14.dp)

@Composable
fun OrchbeeTheme(activity: ComponentActivity, content: @Composable () -> Unit) {
    val prefs = remember { activity.getSharedPreferences("appearance", Context.MODE_PRIVATE) }
    var mode by remember {
        mutableStateOf(Appearance.entries.find { it.name == prefs.getString("mode", null) } ?: Appearance.SYSTEM)
    }
    val resolved = mode.resolve(isSystemInDarkTheme())
    val c = remember(resolved) { OrchbeeColors(resolved) }
    LaunchedEffect(c) {
        val bg = c.surfaceSubtle.toArgb()
        val bars = if (c.dark) SystemBarStyle.dark(bg) else SystemBarStyle.light(bg, bg)
        activity.enableEdgeToEdge(bars, bars)
    }
    CompositionLocalProvider(LocalOrchbeeColors provides c, LocalAppearance provides mode,
        LocalSetAppearance provides { choice ->
            mode = choice
            prefs.edit().putString("mode", choice.name).apply()
        }) {
        MaterialTheme(colorScheme = c.scheme, shapes = Shapes(cap, inset, card, overlay, overlay),
            typography = Typography(bodyLarge = androidx.compose.ui.text.TextStyle(fontSize = 15.sp, lineHeight = 21.sp),
                bodyMedium = androidx.compose.ui.text.TextStyle(fontSize = 14.sp, lineHeight = 20.sp))) {
            Box(Modifier.fillMaxSize().background(c.surfaceSubtle)) { content() }
        }
    }
}

@Composable
fun OrchbeeMark(modifier: Modifier) {
    val c = colors
    Canvas(modifier) {
        val s = size.minDimension
        drawPath(Path().apply {
            moveTo(s * .5f, 0f)
            lineTo(s * .94f, s * .25f)
            lineTo(s * .94f, s * .75f)
            lineTo(s * .5f, s)
            lineTo(s * .06f, s * .75f)
            lineTo(s * .06f, s * .25f)
            close()
        }, c.brandAccent)
        for ((y, half) in listOf(.32f to .15f, .5f to .23f, .68f to .12f))
            drawLine(c.brandOnAccent, Offset(s * (.5f - half), s * y), Offset(s * (.5f + half), s * y),
                s * .095f, StrokeCap.Round)
    }
}

@Composable
fun Dot(color: Color, label: String? = null) {
    Canvas(Modifier.size(8.dp).semantics { if (label != null) contentDescription = label }) { drawCircle(color) }
}

@Composable
fun Badge(label: String, tint: Color = colors.textSecondary, solid: Boolean = false) {
    Text(label, Modifier.widthIn(max = 110.dp).background(if (solid) tint else tint.copy(alpha = .14f), cap)
        .border(1.dp, tint.copy(alpha = .24f), cap).padding(horizontal = 5.dp, vertical = 2.dp),
        color = if (solid) colors.brandOnAccent else tint, fontFamily = FontFamily.Monospace,
        style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
fun Segments(labels: List<String>, selected: Int, enabled: Boolean = true, choose: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().background(colors.surfaceSubtle, inset).padding(4.dp)) {
        labels.forEachIndexed { index, label ->
            val active = index == selected
            Box(Modifier.weight(1f).heightIn(min = 40.dp)
                .then(if (active) Modifier.background(colors.surfaceRaised, inset)
                    .border(1.dp, colors.borderDefault, inset) else Modifier)
                .selectable(active, enabled, Role.Tab) { choose(index) }, contentAlignment = Alignment.Center) {
                Text(label, style = MaterialTheme.typography.labelLarge,
                    color = if (active) colors.textPrimary else colors.textMuted)
            }
        }
    }
}
