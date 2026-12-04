package org.feoearth.coda

import android.graphics.Rect
import android.view.View
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.rememberTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import androidx.core.graphics.Insets

private class MenuVisibility {
    var openMenus by mutableIntStateOf(0)
}

private val LocalMenuVisibility = staticCompositionLocalOf<MenuVisibility?> { null }
private val LocalMenuEnabled = compositionLocalOf { true }
private val MenuShadow = 8.dp

@Composable
internal fun CodaMenuHost(
    modifier: Modifier, captureContents: Boolean = true, content: @Composable BoxWithConstraintsScope.() -> Unit,
) {
    val menus = remember { MenuVisibility() }
    CompositionLocalProvider(LocalMenuVisibility provides menus) {
        GlassScene {
            BoxWithConstraints(modifier.glassSource(captureContents && menus.openMenus > 0), content = content)
        }
    }
}

@Composable
internal fun codaMenuIsOpen(): Boolean = (LocalMenuVisibility.current?.openMenus ?: 0) > 0

@Composable
internal fun CodaMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    label: String,
    anchorVisible: Boolean = true,
    alignment: Alignment.Horizontal = Alignment.End,
    preferAbove: Boolean = false,
    width: Dp = 236.dp,
    contentKey: Any? = Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (!anchorVisible) {
        LaunchedEffect(expanded) { if (expanded) onDismissRequest() }
        return
    }
    val visibility = remember { MutableTransitionState(false) }
    visibility.targetState = expanded
    if (!visibility.currentState && !visibility.targetState && visibility.isIdle) return

    val backdrop = LocalMenuVisibility.current
    DisposableEffect(backdrop) {
        if (backdrop != null) backdrop.openMenus += 1
        onDispose { if (backdrop != null) backdrop.openMenus -= 1 }
    }
    val transition = rememberTransition(visibility, label = "Menu visibility")
    val opacity by transition.animateFloat(transitionSpec = { tween(if (targetState) 155 else 115) }, label = "Menu opacity") {
        if (it) 1f else 0f
    }
    val scale by transition.animateFloat(transitionSpec = {
        tween(if (targetState) 210 else 130, easing = FastOutSlowInEasing)
    }, label = "Menu scale") { if (it) 1f else .94f }

    val view = LocalView.current
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val safeDrawing = WindowInsets.safeDrawing
    val insets = Insets.of(safeDrawing.getLeft(density, direction), safeDrawing.getTop(density),
        safeDrawing.getRight(density, direction), safeDrawing.getBottom(density))
    val shadow = with(density) { MenuShadow.roundToPx() }
    val margin = with(density) { 4.dp.roundToPx() }
    val minHeight = with(density) { 112.dp.roundToPx() }
    val placement = remember { mutableStateOf<MenuPlacement?>(null) }
    val positioner = remember(view, insets, shadow, margin, minHeight, alignment, preferAbove) {
        MenuPositionProvider(view, insets, shadow, margin, minHeight, alignment, preferAbove) { placement.value = it }
    }

    Popup(positioner, onDismissRequest = { if (expanded) onDismissRequest() },
        properties = PopupProperties(focusable = true, excludeFromSystemGesture = false)) {
        val colors = MaterialTheme.colorScheme
        val shape = ContinuousGlassShape(22.dp)
        val interaction = if (expanded) Modifier.semantics { paneTitle = label } else Modifier.clearAndSetSemantics {}
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                }
            }
        val limits = placement.value
        val menuWidth = limits?.let { with(density) { (it.widthLimit - shadow * 2).coerceAtLeast(0).toDp() } }
        val menuHeight = limits?.let { with(density) { (it.heightLimit - shadow * 2).coerceAtLeast(0).toDp() } }
        Box(Modifier.padding(MenuShadow)) {
            CompatibleGlassSurface(interaction.width(minOf(width, menuWidth ?: width)).heightIn(max = minOf(368.dp, menuHeight ?: 368.dp))
                .graphicsLayer {
                    alpha = if (placement.value == null) 0f else opacity
                    scaleX = scale
                    scaleY = scale
                    transformOrigin = placement.value?.origin ?: TransformOrigin.Center
                }, shape, GlassRole.Menu, live = true, blocksTouches = true) {
                key(contentKey) {
                    val scroll = rememberScrollState()
                    CompositionLocalProvider(LocalMenuEnabled provides expanded) {
                        Column(Modifier.fillMaxWidth().clip(shape).focusGroup().menuScrollIndicator(scroll, colors.onSurface)
                            .verticalScroll(scroll).padding(6.dp), content = content)
                    }
                }
            }
        }
    }
}

@Composable
internal fun CodaMenuItem(
    title: String,
    icon: ImageVector? = null,
    selected: Boolean? = null,
    enabled: Boolean = true,
    destructive: Boolean = false,
    subtitle: String? = null,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val interactive = enabled && LocalMenuEnabled.current
    val foreground = (if (destructive) colors.error else colors.onSurface).let {
        if (enabled) it else it.copy(alpha = .43f)
    }
    val action = if (selected != null) Modifier.selectable(selected, enabled = interactive, role = Role.RadioButton, onClick = onClick)
        else Modifier.clickable(enabled = interactive, role = Role.Button, onClick = onClick)
    Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).clip(RoundedCornerShape(13.dp))
        .background(if (selected == true) colors.onSurface.copy(alpha = .11f) else Color.Transparent)
        .then(action).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            Text(title, color = foreground, fontSize = 15.sp, lineHeight = 20.sp,
                fontWeight = if (selected == true) FontWeight.SemiBold else FontWeight.Medium)
            if (!subtitle.isNullOrBlank()) Text(subtitle, color = colors.onSurfaceVariant, fontSize = 12.sp, lineHeight = 16.sp)
        }
        val trailing = if (selected == true) Icons.Default.Check else icon
        if (trailing != null) Icon(trailing, null, Modifier.size(19.dp), tint = foreground)
        else if (selected != null) Spacer(Modifier.size(19.dp))
    }
}

@Composable
internal fun CodaMenuDivider() {
    Spacer(Modifier.fillMaxWidth().padding(horizontal = 11.dp, vertical = 4.dp)
        .height(Dp.Hairline).background(MaterialTheme.colorScheme.onSurface.copy(alpha = .14f)))
}

@Composable
internal fun AudioQualityMenu(
    model: CodaModel, expanded: Boolean, onDismissRequest: () -> Unit,
) {
    CodaMenu(expanded, onDismissRequest, "播放音质偏好", alignment = Alignment.End, width = 194.dp) {
        Column(Modifier.selectableGroup()) {
            CodaMenuItem("总是最高", selected = model.alwaysHighestQuality) {
                onDismissRequest()
                model.changeAlwaysHighestQuality()
            }
            CodaMenuDivider()
            AudioQualityPolicy.settings.forEach { option ->
                CodaMenuItem(option.label, selected = !model.alwaysHighestQuality && option == model.audioQuality.preferenceGroup) {
                    onDismissRequest()
                    model.changeAudioQuality(option)
                }
            }
        }
    }
}

private fun Modifier.menuScrollIndicator(scroll: ScrollState, color: Color): Modifier = drawWithContent {
    drawContent()
    val extent = scroll.maxValue
    if (extent > 0 && extent < Int.MAX_VALUE && size.height > 0) {
        val inset = minOf(8.dp.toPx(), size.height / 4f)
        val trackHeight = size.height - inset * 2f
        val thumbHeight = (trackHeight * size.height / (size.height + extent))
            .coerceIn(minOf(16.dp.toPx(), trackHeight), trackHeight)
        val top = inset + (trackHeight - thumbHeight) * scroll.value / extent
        val width = 2.dp.toPx()
        val x = if (layoutDirection == LayoutDirection.Ltr) size.width - 4.dp.toPx() else 2.dp.toPx()
        drawRoundRect(color.copy(alpha = .32f), Offset(x, top), Size(width, thumbHeight), CornerRadius(width / 2f))
    }
}

private class MenuPositionProvider(
    private val view: View,
    private val insets: Insets,
    private val shadow: Int,
    private val margin: Int,
    private val minHeight: Int,
    private val alignment: Alignment.Horizontal,
    private val preferAbove: Boolean,
    private val onPlacement: (MenuPlacement) -> Unit,
) : PopupPositionProvider {
    private val display = Rect()
    private val screen = IntArray(2)
    private val window = IntArray(2)
    private var opensAbove: Boolean? = null

    override fun calculatePosition(
        anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize,
    ): IntOffset {
        view.getWindowVisibleDisplayFrame(display)
        view.getLocationOnScreen(screen)
        view.getLocationInWindow(window)
        val originX = screen[0] - window[0]
        val originY = screen[1] - window[1]
        val left = maxOf(display.left - originX, insets.left)
        val top = maxOf(display.top - originY, insets.top)
        val right = minOf(display.right - originX, view.rootView.width - insets.right)
        val bottom = minOf(display.bottom - originY, view.rootView.height - insets.bottom)
        val viewport = if (right > left + margin * 2 && bottom > top + margin * 2) {
            IntRect(left + margin, top + margin, right - margin, bottom - margin)
        } else {
            IntRect(IntOffset.Zero, windowSize)
        }
        val placement = placeCodaMenu(anchorBounds, viewport, popupContentSize, alignment, layoutDirection,
            shadow, minHeight, preferAbove, opensAbove)
        opensAbove = placement.opensAbove
        onPlacement(placement)
        return placement.offset
    }
}

internal data class MenuPlacement(
    val offset: IntOffset, val widthLimit: Int, val heightLimit: Int, val origin: TransformOrigin, val opensAbove: Boolean,
)

internal fun placeCodaMenu(
    anchor: IntRect, viewport: IntRect, measured: IntSize, alignment: Alignment.Horizontal,
    direction: LayoutDirection, shadow: Int, minHeight: Int, preferAbove: Boolean, previousSide: Boolean? = null,
): MenuPlacement {
    val above = (anchor.top - viewport.top).coerceAtLeast(0)
    val below = (viewport.bottom - anchor.bottom).coerceAtLeast(0)
    // Keep a submenu on the same side while there is room for a usable scroll viewport.
    val side = previousSide?.takeIf { (if (it) above else below) >= minHeight }
    val heightLimit = when (side) {
        true -> above
        false -> below
        null -> maxOf(above, below, minHeight)
    }.coerceAtMost(viewport.height)
    val width = minOf(measured.width, viewport.width)
    val height = minOf(measured.height, heightLimit)
    val x = (anchor.left + alignment.align(width, anchor.width, direction)).coerceIn(viewport.left, viewport.right - width)
    val fitsAbove = height <= above
    val fitsBelow = height <= below
    val openAbove = side ?: when {
        fitsAbove && fitsBelow -> preferAbove
        fitsAbove -> true
        fitsBelow -> false
        else -> above >= below
    }
    val y = (if (openAbove) anchor.top - height else anchor.bottom).coerceIn(viewport.top, viewport.bottom - height)
    val pivotX = (anchor.center.x - x - shadow).toFloat() / (width - shadow * 2).coerceAtLeast(1)
    val pivotY = (anchor.center.y - y - shadow).toFloat() / (height - shadow * 2).coerceAtLeast(1)
    return MenuPlacement(IntOffset(x, y), viewport.width, heightLimit,
        TransformOrigin(pivotX.coerceIn(0f, 1f), pivotY.coerceIn(0f, 1f)), openAbove)
}
