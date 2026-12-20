package ru.igranative.client

import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.floor

internal val LocalNavigationClearance = compositionLocalOf { 0.dp }

/** Live GPU backdrop, sampled from the underlying Compose layer, not a screenshot. */
@Composable
private fun Backdrop(source: GraphicsLayer, sourceOrigin: Offset, modifier: Modifier, lens: Boolean = false) {
    var origin by remember { mutableStateOf(Offset.Zero) }
    var extent by remember { mutableStateOf(IntSize.Zero) }
    val density = LocalDensity.current
    val style = LocalAppearance.current
    val blur = with(density) { (if (lens) (style.blur * .24f).coerceAtLeast(1f).dp else style.blur.dp).toPx() }
    val effect = remember(extent, blur, lens) {
        if (Build.VERSION.SDK_INT >= 33 && lens && extent.width > 0 && extent.height > 0)
            runCatching { refract(extent, blur) }.getOrElse { BlurEffect(blur, blur, TileMode.Clamp) }
        else if (Build.VERSION.SDK_INT >= 31) BlurEffect(blur, blur, TileMode.Clamp)
        else null
    }
    Canvas(modifier
        .onGloballyPositioned { origin = it.positionInRoot() }
        .onSizeChanged { extent = it }
        .graphicsLayer { renderEffect = effect; clip = true }) {
        translate(sourceOrigin.x - origin.x, sourceOrigin.y - origin.y) {
            drawLayer(source)
        }
    }
}

/** Refraction and slight magnification of the real pixels behind the moving capsule. */
@RequiresApi(33)
private fun refract(extent: IntSize, blur: Float): RenderEffect {
    val shader = android.graphics.RuntimeShader("""
        uniform shader content;
        uniform float2 bounds;
        half4 main(float2 p) {
            float2 center = bounds * 0.5;
            float2 q = (p - center) / max(center, float2(1.0));
            float edge = smoothstep(0.35, 1.0, length(q));
            float2 sampled = center + (p - center) * (0.90 - 0.12 * edge);
            return content.eval(clamp(sampled, float2(0.5), bounds - float2(0.5)));
        }
    """.trimIndent())
    shader.setFloatUniform("bounds", extent.width.toFloat(), extent.height.toFloat())
    val refraction = android.graphics.RenderEffect.createRuntimeShaderEffect(shader, "content")
    return android.graphics.RenderEffect.createBlurEffect(blur, blur, refraction,
        android.graphics.Shader.TileMode.CLAMP).asComposeRenderEffect()
}

@Composable
internal fun GlassNavigation(selected: Tab, source: GraphicsLayer?, sourceOrigin: Offset, onSelect: (Tab) -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val style = LocalAppearance.current
    val tintOpacity = style.opacity / 100f
    val shape = RoundedCornerShape(35.dp)
    val live = Build.VERSION.SDK_INT >= 31 && source != null
    val haptic = LocalHapticFeedback.current
    val latestSelect by rememberUpdatedState(onSelect)
    val latestSelected by rememberUpdatedState(selected)
    var dragX by remember { mutableStateOf<Float?>(null) }
    var dragIndex by remember { mutableStateOf(selected.ordinal) }
    Box(modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 12.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center) {
        BoxWithConstraints(Modifier.widthIn(max = 620.dp).fillMaxWidth().height(70.dp)
            .shadow(10.dp, shape, clip = false).clip(shape)) {
            if (live && source != null) Backdrop(source, sourceOrigin, Modifier.matchParentSize())
            Box(Modifier.matchParentSize().background(Brush.verticalGradient(listOf(
                colors.surfaceContainerHigh.copy(alpha = if (live) tintOpacity else .96f),
                colors.surface.copy(alpha = if (live) (tintOpacity + .11f).coerceAtMost(.96f) else .98f))))
                .border(1.dp, Brush.verticalGradient(listOf(Color.White.copy(alpha = .31f),
                    colors.outline.copy(alpha = .19f))), shape))
            BoxWithConstraints(Modifier.fillMaxSize().padding(5.dp)) {
                val slot = maxWidth / Tab.entries.size
                val density = LocalDensity.current
                val slotPx = with(density) { slot.toPx() }.coerceAtLeast(1f)
                val target = dragX?.let { with(density) { (it - slotPx / 2f)
                    .coerceIn(0f, slotPx * (Tab.entries.size - 1)).toDp() } } ?: slot * selected.ordinal
                val settle by animateDpAsState(target, spring(dampingRatio = .76f), label = "glass settle")
                val x = if (dragX != null) target else settle
                val lensShape = RoundedCornerShape(29.dp)
                val width by animateDpAsState(if (dragX != null) slot * 1.06f else slot,
                    spring(dampingRatio = .72f), label = "glass stretch")
                Box(Modifier.offset(x = x).width(width).fillMaxHeight().padding(1.dp)
                    .clip(lensShape)) {
                    if (live && source != null) Backdrop(source, sourceOrigin, Modifier.matchParentSize(), lens = true)
                    Box(Modifier.matchParentSize().background(Brush.verticalGradient(listOf(
                        colors.primary.copy(alpha = if (live) (tintOpacity * .81f).coerceAtMost(.85f) else .42f),
                        colors.primaryContainer.copy(alpha = if (live) (tintOpacity * .81f).coerceAtMost(.85f) else .83f))))
                        .border(1.dp, Brush.verticalGradient(listOf(Color.White.copy(alpha = .61f),
                            colors.primary.copy(alpha = .24f))), lensShape))
                }
                Row(Modifier.fillMaxSize().selectableGroup().pointerInput(slotPx) {
                    fun update(position: Float) {
                        val value = position.coerceIn(0f, slotPx * Tab.entries.size - .01f)
                        dragX = value
                        val index = floor(value / slotPx).toInt().coerceIn(Tab.entries.indices)
                        if (index != dragIndex) {
                            dragIndex = index
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            latestSelect(Tab.entries[index])
                        }
                    }
                    detectHorizontalDragGestures(
                        onDragStart = { dragIndex = latestSelected.ordinal; update(it.x) },
                        onDragEnd = { dragX = null },
                        onDragCancel = { dragX = null },
                        onHorizontalDrag = { change, _ -> update(change.position.x); change.consume() }
                    )
                }) {
                    Tab.entries.forEach { item ->
                        val active = item == selected
                        val tint = if (active) colors.primary else colors.onSurface
                        Column(Modifier.weight(1f).fillMaxHeight().clip(lensShape)
                            .selectable(selected = active, onClick = { latestSelect(item) }, role = Role.Tab),
                            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                            Icon(item.icon, contentDescription = null, tint = tint, modifier = Modifier.size(24.dp))
                            Spacer(Modifier.height(3.dp))
                            Text(item.title, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.labelSmall, color = tint)
                        }
                    }
                }
            }
        }
    }
}
