package com.example.universalnovelreader.ui.components

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * LazyColumn の右端に表示されるドラッグ可能なファストスクロールバー。
 * - スクロール時のみフェードインし、停止後しばらくすると自動で消える
 * - つまみを掴んで上下にドラッグすると、大量のリストでも一気に先頭〜最下部へ移動できる
 * - 非表示時はタッチ領域を持たないため、右端のアイコン等のタップを妨害しない
 */
@Composable
fun BoxScope.LazyColumnFastScrollbar(
    listState: LazyListState,
    modifier: Modifier = Modifier,
    bubbleLabelProvider: ((itemIndex: Int) -> String?)? = null
) {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()

    var trackHeightPx by remember { mutableIntStateOf(0) }
    var isDragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }
    var isVisible by remember { mutableStateOf(false) }

    val totalItems by remember(listState) {
        derivedStateOf { listState.layoutInfo.totalItemsCount }
    }
    val visibleItemsCount by remember(listState) {
        derivedStateOf { listState.layoutInfo.visibleItemsInfo.size }
    }
    val canScroll by remember(listState) {
        derivedStateOf {
            totalItems > 0 && (listState.canScrollForward || listState.canScrollBackward)
        }
    }

    // リスト現在位置から 0f..1f の進捗を滑らかに計算
    val listFraction by remember(listState) {
        derivedStateOf {
            val info = listState.layoutInfo
            val total = info.totalItemsCount
            val visible = info.visibleItemsInfo
            if (total <= 0 || visible.isEmpty()) return@derivedStateOf 0f
            val maxIndex = (total - visible.size).coerceAtLeast(1)
            val first = visible.first()
            val itemFraction = if (first.size > 0) {
                (listState.firstVisibleItemScrollOffset.toFloat() / first.size.toFloat()).coerceIn(0f, 1f)
            } else {
                0f
            }
            val effectiveIndex = listState.firstVisibleItemIndex + itemFraction
            (effectiveIndex / maxIndex.toFloat()).coerceIn(0f, 1f)
        }
    }

    // スクロール中またはドラッグ中に表示し、停止 1.4 秒後に自動非表示
    LaunchedEffect(listState.isScrollInProgress, isDragging, canScroll) {
        if (!canScroll) {
            isVisible = false
            return@LaunchedEffect
        }
        if (listState.isScrollInProgress || isDragging) {
            isVisible = true
        } else if (isVisible) {
            delay(1400L)
            isVisible = false
        }
    }

    val barAlpha by animateFloatAsState(
        targetValue = if (isVisible && canScroll) 1f else 0f,
        animationSpec = tween(durationMillis = if (isVisible) 120 else 280),
        label = "fastScrollAlpha"
    )
    val thumbWidth by animateDpAsState(
        targetValue = if (isDragging) 12.dp else 6.dp,
        animationSpec = tween(durationMillis = 120),
        label = "fastScrollThumbWidth"
    )

    val minThumbPx = with(density) { 48.dp.toPx() }
    val maxThumbPx = with(density) { 96.dp.toPx() }
    val thumbHeightPx = if (trackHeightPx > 0 && totalItems > 0) {
        val ratio = visibleItemsCount.toFloat() / totalItems.toFloat()
        val effectiveMinPx = minThumbPx.coerceAtMost(trackHeightPx.toFloat())
        val effectiveMaxPx = maxThumbPx.coerceAtMost((trackHeightPx * 0.4f).coerceAtLeast(effectiveMinPx))
        (trackHeightPx * ratio).coerceIn(effectiveMinPx, effectiveMaxPx)
    } else {
        minThumbPx
    }
    val maxTravelPx = (trackHeightPx - thumbHeightPx).coerceAtLeast(1f)
    val activeFraction = if (isDragging) dragFraction else listFraction
    val thumbOffsetYPx = (activeFraction * maxTravelPx).roundToInt()

    val currentTargetIndex = remember(activeFraction, totalItems, visibleItemsCount) {
        if (totalItems <= 0) 0
        else if (activeFraction >= 0.995f) totalItems - 1
        else {
            val maxIndex = (totalItems - visibleItemsCount).coerceAtLeast(1)
            (activeFraction * maxIndex).roundToInt().coerceIn(0, totalItems - 1)
        }
    }
    val bubbleText = if (isDragging) bubbleLabelProvider?.invoke(currentTargetIndex) else null

    fun applyDragAtY(touchY: Float) {
        val frac = ((touchY - thumbHeightPx / 2f) / maxTravelPx).coerceIn(0f, 1f)
        dragFraction = frac
        val total = listState.layoutInfo.totalItemsCount
        if (total <= 0) return
        val visible = listState.layoutInfo.visibleItemsInfo.size
        val target = if (frac >= 0.995f) {
            total - 1
        } else {
            val maxIndex = (total - visible).coerceAtLeast(1)
            (frac * maxIndex).roundToInt().coerceIn(0, total - 1)
        }
        scope.launch {
            listState.scrollToItem(target)
        }
    }

    Box(
        modifier = modifier
            .align(Alignment.CenterEnd)
            .fillMaxHeight()
            .padding(vertical = 8.dp)
            .onSizeChanged { trackHeightPx = it.height }
    ) {
        if (barAlpha > 0.01f) {
            // ドラッグ中のみ、つまみの左側に現在位置ラベルを表示
            if (!bubbleText.isNullOrBlank()) {
                Surface(
                    color = MaterialTheme.colorScheme.inverseSurface.copy(alpha = 0.92f),
                    shape = RoundedCornerShape(16.dp),
                    shadowElevation = 4.dp,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(end = 34.dp)
                        .offset {
                            val bubbleHalfPx = with(density) { 16.dp.roundToPx() }
                            val centeredY = (thumbOffsetYPx + (thumbHeightPx / 2f).roundToInt() - bubbleHalfPx)
                                .coerceIn(0, (trackHeightPx - bubbleHalfPx * 2).coerceAtLeast(0))
                            IntOffset(0, centeredY)
                        }
                ) {
                    Text(
                        text = bubbleText,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.inverseOnSurface,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }
            }

            // 右端のタッチ領域（表示中のみ有効、縦ドラッグで一気にジャンプ）
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .fillMaxHeight()
                    .width(32.dp)
                    .alpha(barAlpha)
                    .pointerInput(canScroll, trackHeightPx, thumbHeightPx) {
                        if (!canScroll) return@pointerInput
                        detectVerticalDragGestures(
                            onDragStart = { offset ->
                                isDragging = true
                                isVisible = true
                                applyDragAtY(offset.y)
                            },
                            onVerticalDrag = { change, _ ->
                                change.consume()
                                applyDragAtY(change.position.y)
                            },
                            onDragEnd = { isDragging = false },
                            onDragCancel = { isDragging = false }
                        )
                    }
            ) {
                // 薄いトラックガイド（ドラッグ中のみうっすら表示）
                if (isDragging) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .padding(end = 7.dp)
                            .width(4.dp)
                            .fillMaxHeight()
                            .background(
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f),
                                shape = RoundedCornerShape(2.dp)
                            )
                    )
                }

                // つまみ（サム）
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(end = 4.dp)
                        .offset { IntOffset(0, thumbOffsetYPx) }
                        .width(thumbWidth)
                        .height(with(density) { thumbHeightPx.toDp() })
                        .background(
                            color = if (isDragging) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
                            },
                            shape = RoundedCornerShape(percent = 50)
                        )
                )
            }
        }
    }
}
