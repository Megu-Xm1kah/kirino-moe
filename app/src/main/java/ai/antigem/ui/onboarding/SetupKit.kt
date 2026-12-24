package ai.antigem.ui.onboarding

import ai.antigem.theme.LocalWindowColors
import ai.antigem.i18n.L
import ai.antigem.ui.components.mergedIntoRow
import ai.antigem.ui.components.toggleRowSemantics
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Material's emphasized curves: a page arriving slows into place, a page leaving speeds away. */
internal val EnterEasing = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)
internal val ExitEasing = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f)

/** The widest the setup's pages get (tablets, foldables, landscape). */
internal val SetupMaxWidth = 560.dp

/**
 * One page of the setup: the round icon, title and text, the page's own content (scrolls), and its buttons fixed at
 * the bottom. [bottom] is left out when null (the page has nothing to press, e.g. while installing).
 */
@Composable
internal fun SetupPage(
    icon: ImageVector?,
    title: String,
    subtitle: String?,
    modifier: Modifier = Modifier,
    tint: Color = MaterialTheme.colorScheme.primary,
    hero: (@Composable () -> Unit)? = null,
    bottom: (@Composable ColumnScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        Column(
            Modifier
                .weight(1f)
                .widthIn(max = SetupMaxWidth)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 22.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(Modifier.height(14.dp))
            when {
                hero != null -> hero()
                icon != null -> HeroIcon(icon, tint)
            }
            Spacer(Modifier.height(16.dp))
            Text(
                title,
                fontSize = 24.sp,
                lineHeight = 30.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.semantics { heading() }.staggerIn(0)
            )
            if (subtitle != null) {
                Spacer(Modifier.height(8.dp))
                Text(
                    subtitle,
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.66f),
                    modifier = Modifier.padding(horizontal = 4.dp).staggerIn(1)
                )
            }
            Spacer(Modifier.height(22.dp))
            content()
            Spacer(Modifier.height(20.dp))
        }
        if (bottom != null) {
            HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f))
            Column(
                Modifier.widthIn(max = SetupMaxWidth).fillMaxWidth().padding(start = 22.dp, end = 22.dp, top = 12.dp, bottom = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                content = bottom
            )
        }
    }
}

/** A soft round badge that pops in (a little overshoot) a moment after the page arrives; [content] in its middle. */
@Composable
internal fun HeroCircle(tint: Color, size: Int = 76, content: @Composable BoxScope.() -> Unit) {
    val pop = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        delay(90)
        pop.animateTo(1f, spring(dampingRatio = 0.55f, stiffness = Spring.StiffnessMediumLow))
    }
    Box(
        Modifier
            .size(size.dp)
            .graphicsLayer {
                val s = 0.6f + 0.4f * pop.value
                scaleX = s; scaleY = s
                alpha = pop.value.coerceIn(0f, 1f)
            }
            .clip(CircleShape)
            .background(Brush.radialGradient(listOf(tint.copy(alpha = 0.30f), tint.copy(alpha = 0.07f)))),
        contentAlignment = Alignment.Center,
        content = content
    )
}

/** The page's round icon (see [HeroCircle]); a new icon on the same page springs in. */
@Composable
internal fun HeroIcon(icon: ImageVector, tint: Color, size: Int = 76) {
    HeroCircle(tint, size) {
        AnimatedContent(
            targetState = icon,
            transitionSpec = {
                (scaleIn(initialScale = 0.5f, animationSpec = spring(dampingRatio = 0.5f)) + fadeIn(tween(180))) togetherWith fadeOut(tween(120))
            },
            label = "heroIcon"
        ) { shown ->
            Icon(shown, contentDescription = null, tint = tint, modifier = Modifier.size((size * 0.47f).dp))
        }
    }
}

/**
 * Fades the element up into place, [index] steps after the page arrives (45 ms apart), the first time it is shown.
 * Later changes on the same page (a tick, a switch) don't play it again.
 */
@Composable
internal fun Modifier.staggerIn(index: Int): Modifier {
    val p = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        delay(110L + index * 45L)
        p.animateTo(1f, tween(320, easing = EnterEasing))
    }
    val shift = with(LocalDensity.current) { 10.dp.toPx() }
    return this.graphicsLayer {
        alpha = p.value
        translationY = (1f - p.value) * shift
    }
}

@Composable
internal fun SetupPrimaryButton(
    text: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    color: Color = MaterialTheme.colorScheme.primary,
    contentColor: Color = MaterialTheme.colorScheme.onPrimary
) {
    val windowColors = LocalWindowColors.current
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(16.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = color,
            contentColor = contentColor,
            disabledContainerColor = windowColors.fill,
            disabledContentColor = windowColors.textSecondary
        ),
        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
        }
        // a new label (e.g. after ticking an agent) fades in instead of jumping
        AnimatedContent(targetState = text, transitionSpec = { fadeIn(tween(200)) togetherWith fadeOut(tween(120)) }, label = "primaryLabel") {
            Text(it, fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
        }
    }
}

@Composable
internal fun SetupTextButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    TextButton(onClick = onClick, modifier = modifier) {
        Text(text, fontSize = 13.5.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f), textAlign = TextAlign.Center)
    }
}

/** A plain card of the setup (the app's card color, a thin border). [tint] colors it softly (success, warning). */
@Composable
internal fun SetupCard(modifier: Modifier = Modifier, tint: Color? = null, content: @Composable ColumnScope.() -> Unit) {
    val windowColors = LocalWindowColors.current
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = tint?.copy(alpha = 0.08f) ?: windowColors.card,
        border = BorderStroke(1.dp, tint?.copy(alpha = 0.35f) ?: windowColors.border.copy(alpha = 0.6f)),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(16.dp), content = content)
    }
}

/** A small section title inside a page ("THEME", "BUDDY"). */
@Composable
internal fun SetupSectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text.uppercase(),
        fontSize = 11.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 0.8.sp,
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f),
        modifier = modifier.fillMaxWidth().padding(start = 2.dp, top = 8.dp, bottom = 8.dp).semantics { heading() }
    )
}

/** A switch row: [leading], title and a line of text, the switch. TalkBack reads it as one switch. */
@Composable
internal fun SetupSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    leading: (@Composable () -> Unit)? = null
) {
    Row(
        Modifier.fillMaxWidth().toggleRowSemantics(checked, onChange),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (leading != null) {
            leading()
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
            Spacer(Modifier.height(2.dp))
            Text(subtitle, fontSize = 12.sp, lineHeight = 16.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.62f))
        }
        Spacer(Modifier.width(10.dp))
        Switch(checked = checked, onCheckedChange = onChange, modifier = Modifier.mergedIntoRow())
    }
}

/** A small round icon on a soft tint, at the start of a row. */
@Composable
internal fun RowIcon(icon: ImageVector, tint: Color = MaterialTheme.colorScheme.primary, size: Int = 38) {
    Box(
        Modifier.size(size.dp).clip(CircleShape).background(tint.copy(alpha = 0.13f)).clearAndSetSemantics { },
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size((size * 0.52f).dp))
    }
}

/**
 * The setup's progress at the top: one bar per numbered step (they fill as the steps are done), then "‹  STEP 3 OF 5 ·
 * YOUR AGENTS". [onBack] null hides the back arrow (nothing to go back to, or not now: installing).
 */
@Composable
internal fun SetupStepBar(step: Int, total: Int, label: String, onBack: (() -> Unit)?) {
    Column(Modifier.widthIn(max = SetupMaxWidth).fillMaxWidth().padding(start = 12.dp, end = 22.dp, top = 10.dp)) {
        Row(Modifier.fillMaxWidth().padding(start = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (i in 1..total) {
                val fill by animateFloatAsState(if (i <= step) 1f else 0f, tween(420, easing = EnterEasing), label = "stepFill$i")
                Box(
                    Modifier.weight(1f).height(4.dp).clip(RoundedCornerShape(2.dp))
                        .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f))
                ) {
                    Box(Modifier.fillMaxWidth(fill).height(4.dp).background(MaterialTheme.colorScheme.primary))
                }
            }
        }
        Row(Modifier.fillMaxWidth().heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                androidx.compose.animation.AnimatedVisibility(visible = onBack != null, enter = fadeIn(), exit = fadeOut()) {
                    IconButton(onClick = { onBack?.invoke() }) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = L.common.back,
                            tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
            AnimatedContent(
                targetState = label,
                transitionSpec = { fadeIn(tween(240, delayMillis = 60)) togetherWith fadeOut(tween(120)) },
                label = "stepLabel",
                modifier = Modifier.weight(1f)
            ) { text ->
                Text(
                    text.uppercase(),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp,
                    maxLines = 1,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
                )
            }
        }
    }
}

/** Runs [block] once when [key] turns true (e.g. a light vibration when something finished). */
@Composable
internal fun OnBecameTrue(key: Boolean, block: () -> Unit) {
    // what it was when last seen (not state: changing it must not recompose)
    val was = remember { booleanArrayOf(key) }
    LaunchedEffect(key) {
        if (key && !was[0]) block()
        was[0] = key
    }
}

/** A short "done" vibration (Android's confirm effect where there is one). */
internal fun confirmHaptic(view: android.view.View) {
    val effect = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
        android.view.HapticFeedbackConstants.CONFIRM
    } else {
        android.view.HapticFeedbackConstants.VIRTUAL_KEY
    }
    view.performHapticFeedback(effect)
}

/**
 * A check drawn in: the circle sweeps round, the tick follows, and a soft ring bursts out once. Plays when shown.
 */
@Composable
internal fun AnimatedCheckMark(size: Dp, color: Color, modifier: Modifier = Modifier) {
    val circle = remember { Animatable(0f) }
    val tick = remember { Animatable(0f) }
    val ring = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        delay(120)
        coroutineScope {
            launch { circle.animateTo(1f, tween(520, easing = FastOutSlowInEasing)) }
            delay(380)
            launch { ring.animateTo(1f, tween(760, easing = LinearOutSlowInEasing)) }
            tick.animateTo(1f, tween(340, easing = FastOutSlowInEasing))
        }
    }
    Canvas(modifier.size(size).clearAndSetSemantics { }) {
        val r = this.size.minDimension / 2f
        val c = center
        val inner = r * 0.8f
        if (ring.value > 0f && ring.value < 1f) {
            drawCircle(color.copy(alpha = 0.35f * (1f - ring.value)), radius = inner + r * 0.45f * ring.value, style = Stroke(width = r * 0.05f))
        }
        drawCircle(color.copy(alpha = 0.14f * circle.value), radius = inner)
        drawArc(
            color,
            startAngle = -90f,
            sweepAngle = 360f * circle.value,
            useCenter = false,
            topLeft = Offset(c.x - inner, c.y - inner),
            size = Size(inner * 2, inner * 2),
            style = Stroke(width = r * 0.08f, cap = StrokeCap.Round)
        )
        if (tick.value > 0f) {
            val path = Path().apply {
                moveTo(c.x - r * 0.36f, c.y + r * 0.02f)
                lineTo(c.x - r * 0.1f, c.y + r * 0.28f)
                lineTo(c.x + r * 0.38f, c.y - r * 0.24f)
            }
            val measure = PathMeasure().apply { setPath(path, false) }
            val part = Path()
            measure.getSegment(0f, measure.length * tick.value, part, true)
            drawPath(part, color, style = Stroke(width = r * 0.11f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

private class ConfettiPiece(val vx: Float, val vy: Float, val rot: Float, val spin: Float, val w: Float, val h: Float, val color: Int)

/** One burst of confetti from near the top of [modifier]'s area, falling away in about 1.7 s. Draws nothing after. */
@Composable
internal fun ConfettiBurst(modifier: Modifier = Modifier, originY: Float = 0.2f) {
    val windowColors = LocalWindowColors.current
    val palette = listOf(MaterialTheme.colorScheme.primary, windowColors.success, windowColors.warning, windowColors.info, windowColors.accentPink)
    val density = LocalDensity.current.density
    val pieces = remember {
        val rnd = kotlin.random.Random(System.nanoTime())
        List(90) {
            ConfettiPiece(
                vx = rnd.nextFloat() * 0.9f - 0.45f,
                vy = -(0.3f + rnd.nextFloat() * 0.6f),
                rot = rnd.nextFloat() * 360f,
                spin = rnd.nextFloat() * 720f - 360f,
                w = (6f + rnd.nextFloat() * 5f) * density,
                h = (3f + rnd.nextFloat() * 3f) * density,
                color = rnd.nextInt(5)
            )
        }
    }
    val t = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        delay(350)
        t.animateTo(1f, tween(1700, easing = LinearEasing))
    }
    Canvas(modifier.fillMaxSize().clearAndSetSemantics { }) {
        val p = t.value
        if (p <= 0f || p >= 1f) return@Canvas
        val ox = size.width / 2f
        val oy = size.height * originY
        val time = p * 1.6f
        val alpha = (1f - p * p).coerceIn(0f, 1f)
        pieces.forEach { q ->
            val x = ox + q.vx * size.width * time
            val y = oy + q.vy * size.height * time + 0.55f * size.height * time * time
            rotate(q.rot + q.spin * p, Offset(x, y)) {
                drawRect(palette[q.color].copy(alpha = alpha), topLeft = Offset(x - q.w / 2f, y - q.h / 2f), size = Size(q.w, q.h))
            }
        }
    }
}
