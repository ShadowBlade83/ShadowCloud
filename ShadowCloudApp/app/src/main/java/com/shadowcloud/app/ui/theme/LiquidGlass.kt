package com.shadowcloud.app.ui.theme

import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import com.shadowcloud.app.ui.i18n.LocalAppStrings
import kotlinx.coroutines.launch
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shadowcloud.app.player.PlayerUiState
import com.shadowcloud.app.ui.components.ArtworkBox
import kotlin.math.roundToInt

/**
 * Multi-layered iOS 26 / SwiftUI Liquid Glass surface styling:
 * - Translucent frosted backdrop gradient
 * - Subtle chromatic dispersion sheen (violet -> clear -> soft cyan)
 * - Dual specular edge rim (bright top-left reflection fading toward bottom-right)
 * - Bright top caustic highlight
 */
fun Modifier.liquidGlass(
    shape: Shape = RoundedCornerShape(30.dp),
    tint: Color = Color(0xFF1A1625),
    alpha: Float = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) 0.56f else 0.78f,
    elevation: Dp = 18.dp,
    borderWidth: Dp = 1.dp
): Modifier = this
    .shadow(
        elevation = elevation,
        shape = shape,
        ambientColor = Color(0xFF8B5CF6).copy(alpha = 0.28f),
        spotColor = Color.Black.copy(alpha = 0.65f)
    )
    .clip(shape)
    .background(
        brush = Brush.verticalGradient(
            colors = listOf(
                Color.White.copy(alpha = 0.20f),
                tint.copy(alpha = alpha),
                tint.copy(alpha = (alpha + 0.14f).coerceAtMost(0.92f))
            )
        )
    )
    .drawBehind {
        // Chromatic dispersion lens sheen
        drawRect(
            brush = Brush.linearGradient(
                colors = listOf(
                    Color(0x2ECFBCFF),
                    Color.Transparent,
                    Color(0x227CE8FF)
                ),
                start = Offset(0f, 0f),
                end = Offset(size.width, size.height)
            )
        )
        // Top-edge specular caustic reflection
        drawRect(
            brush = Brush.verticalGradient(
                colors = listOf(
                    Color.White.copy(alpha = 0.25f),
                    Color.Transparent
                ),
                startY = 0f,
                endY = size.height * 0.30f
            )
        )
    }
    .border(
        width = borderWidth,
        brush = Brush.linearGradient(
            colors = listOf(
                Color.White.copy(alpha = 0.62f),
                Color(0x70CFBCFF),
                Color.White.copy(alpha = 0.10f),
                Color(0x607CE8FF)
            ),
            start = Offset(0f, 0f),
            end = Offset(380f, 220f)
        ),
        shape = shape
    )

/**
 * Ambient dark violet/indigo SwiftUI-style backdrop behind content in iOS mode
 * so floating Liquid Glass pills visibly contrast and refract light.
 */
@Composable
fun IosAmbientBackdrop(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFF0B0912))
            .drawBehind {
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(Color(0x605B3CA8), Color.Transparent),
                        center = Offset(size.width * 0.14f, size.height * 0.06f),
                        radius = size.width * 0.88f
                    )
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(Color(0x407B4CE2), Color.Transparent),
                        center = Offset(size.width * 0.90f, size.height * 0.86f),
                        radius = size.width * 0.82f
                    )
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(Color(0x224CC9F0), Color.Transparent),
                        center = Offset(size.width * 0.82f, size.height * 0.18f),
                        radius = size.width * 0.55f
                    )
                )
            }
    )
}

/**
 * Interactive iOS 26 / SwiftUI Liquid Glass Tab Bar:
 * - Tap any tab OR press-and-drag the glass lens smoothly across tabs under your finger!
 * - Subtle lens magnification (scaleX/scaleY) and brighter rim while dragging
 * - Haptic tick when crossing each tab boundary
 * - Spring snap to the nearest tab on release
 */
@Composable
fun IosLiquidGlassTabBar(
    selectedTab: Int,
    onSelectTab: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val strings = LocalAppStrings.current
    val items = remember(strings) {
        listOf(
            Triple(0, Icons.Rounded.Home, strings.tabHome),
            Triple(1, Icons.Rounded.Search, strings.tabSearch),
            Triple(2, Icons.Rounded.LibraryMusic, strings.tabLibrary),
            Triple(3, Icons.Rounded.Settings, strings.tabSettings)
        )
    }
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val currentOnSelect by rememberUpdatedState(onSelectTab)
    val currentSelected by rememberUpdatedState(selectedTab)

    var isDragging by remember { mutableStateOf(false) }
    var lastHapticTab by remember { mutableIntStateOf(selectedTab) }
    var initialized by remember { mutableStateOf(false) }
    val lensOffsetPx = remember { Animatable(0f) }

    val lensScale by animateFloatAsState(
        targetValue = if (isDragging) 1.07f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium
        ),
        label = "glass_lens_scale"
    )

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp)
            .height(66.dp)
            .liquidGlass(shape = RoundedCornerShape(33.dp), elevation = 22.dp)
            .padding(5.dp)
    ) {
        val tabCount = items.size
        val tabWidthDp = maxWidth / tabCount
        val tabWidthPx = with(density) { tabWidthDp.toPx() }
        val maxOffsetPx = tabWidthPx * (tabCount - 1)

        // Single source of truth for lens position: never jumps back to old tab on drag release
        LaunchedEffect(selectedTab, tabWidthPx) {
            if (tabWidthPx <= 0f) return@LaunchedEffect
            val targetPx = selectedTab * tabWidthPx
            if (!initialized) {
                lensOffsetPx.snapTo(targetPx)
                initialized = true
            } else if (!isDragging) {
                lensOffsetPx.animateTo(
                    targetValue = targetPx,
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = Spring.StiffnessMedium
                    )
                )
            }
        }

        val activeVisualIndex = if (isDragging && tabWidthPx > 0f) {
            (lensOffsetPx.value / tabWidthPx).roundToInt().coerceIn(0, tabCount - 1)
        } else {
            selectedTab
        }

        // Interactive gesture layer spanning the entire capsule
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(tabWidthPx) {
                    detectTapGestures { offset ->
                        val target = (offset.x / tabWidthPx).toInt().coerceIn(0, tabCount - 1)
                        if (target != currentSelected) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            currentOnSelect(target)
                        }
                    }
                }
                .pointerInput(tabWidthPx) {
                    detectHorizontalDragGestures(
                        onDragStart = { start ->
                            isDragging = true
                            val clamped = (start.x - tabWidthPx / 2f).coerceIn(0f, maxOffsetPx)
                            scope.launch { lensOffsetPx.snapTo(clamped) }
                            lastHapticTab = (clamped / tabWidthPx).roundToInt().coerceIn(0, tabCount - 1)
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        },
                        onHorizontalDrag = { change, dragAmount ->
                            change.consume()
                            val next = (lensOffsetPx.value + dragAmount).coerceIn(0f, maxOffsetPx)
                            scope.launch { lensOffsetPx.snapTo(next) }
                            val hovered = (next / tabWidthPx).roundToInt().coerceIn(0, tabCount - 1)
                            if (hovered != lastHapticTab) {
                                lastHapticTab = hovered
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                        },
                        onDragEnd = {
                            val target = (lensOffsetPx.value / tabWidthPx).roundToInt().coerceIn(0, tabCount - 1)
                            val targetPx = target * tabWidthPx
                            isDragging = false
                            currentOnSelect(target)
                            scope.launch {
                                lensOffsetPx.animateTo(
                                    targetValue = targetPx,
                                    animationSpec = spring(
                                        dampingRatio = Spring.DampingRatioNoBouncy,
                                        stiffness = Spring.StiffnessMedium
                                    )
                                )
                            }
                        },
                        onDragCancel = {
                            isDragging = false
                            val targetPx = currentSelected * tabWidthPx
                            scope.launch {
                                lensOffsetPx.animateTo(
                                    targetValue = targetPx,
                                    animationSpec = spring(
                                        dampingRatio = Spring.DampingRatioNoBouncy,
                                        stiffness = Spring.StiffnessMedium
                                    )
                                )
                            }
                        }
                    )
                }
        ) {
            // Sliding + draggable refracting glass lens capsule
            Box(
                modifier = Modifier
                    .offset {
                        IntOffset(lensOffsetPx.value.roundToInt(), 0)
                    }
                    .width(tabWidthDp)
                    .fillMaxHeight()
                    .graphicsLayer {
                        scaleX = lensScale
                        scaleY = lensScale
                    }
                    .clip(RoundedCornerShape(28.dp))
                    .background(
                        Brush.verticalGradient(
                            colors = if (isDragging) {
                                listOf(
                                    Color.White.copy(alpha = 0.40f),
                                    Color(0xFFCFBCFF).copy(alpha = 0.24f),
                                    Color(0x287CE8FF)
                                )
                            } else {
                                listOf(
                                    Color.White.copy(alpha = 0.28f),
                                    Color(0xFFCFBCFF).copy(alpha = 0.16f)
                                )
                            }
                        )
                    )
                    .border(
                        width = if (isDragging) 1.2.dp else 0.8.dp,
                        brush = Brush.linearGradient(
                            colors = listOf(
                                Color.White.copy(alpha = if (isDragging) 0.90f else 0.65f),
                                Color(0x88CFBCFF),
                                Color.White.copy(alpha = 0.16f)
                            )
                        ),
                        shape = RoundedCornerShape(28.dp)
                    )
            )

            Row(
                modifier = Modifier.fillMaxSize(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                items.forEach { (idx, icon, label) ->
                    val active = activeVisualIndex == idx
                    val iconScale by animateFloatAsState(
                        targetValue = if (active) 1.12f else 1f,
                        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy),
                        label = "tab_icon_scale"
                    )
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                    ) {
                        Icon(
                            imageVector = icon,
                            contentDescription = label,
                            tint = if (active) Color(0xFFF3EDFF) else Color.White.copy(alpha = 0.66f),
                            modifier = Modifier
                                .size(21.dp)
                                .graphicsLayer {
                                    scaleX = iconScale
                                    scaleY = iconScale
                                }
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = label,
                            fontSize = 10.sp,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (active) Color(0xFFF3EDFF) else Color.White.copy(alpha = 0.66f),
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}

/**
 * Floating iOS 26 / SwiftUI Liquid Glass Mini Player capsule positioned right above the tab bar.
 */
@Composable
fun IosLiquidGlassMiniPlayer(
    state: PlayerUiState,
    onExpand: () -> Unit,
    onTogglePlay: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier
) {
    val track = state.currentTrack ?: return
    val progress = if (state.durationMs > 0) {
        (state.positionMs.toFloat() / state.durationMs.toFloat()).coerceIn(0f, 1f)
    } else 0f

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .liquidGlass(shape = RoundedCornerShape(26.dp), elevation = 18.dp)
            .clickable(onClick = onExpand)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 10.dp, end = 6.dp, top = 8.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ArtworkBox(
                url = track.highResArtwork(),
                modifier = Modifier.size(44.dp),
                shape = RoundedCornerShape(12.dp)
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = track.title,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = track.artist,
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.72f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(onClick = onTogglePlay) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.18f))
                        .border(0.7.dp, Color.White.copy(alpha = 0.35f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
            IconButton(onClick = onNext) {
                Icon(
                    imageVector = Icons.Rounded.SkipNext,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.90f),
                    modifier = Modifier.size(22.dp)
                )
            }
        }
        // Subtle hairline progress inside the glass pill
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp)
                .padding(bottom = 5.dp)
                .height(2.dp)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.18f))
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(progress)
                    .fillMaxHeight()
                    .background(Color(0xFFCFBCFF))
            )
        }
    }
}
