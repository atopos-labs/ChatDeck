package com.relaychat.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp

internal const val CONTENT_MOTION_MS = 190

@Composable
internal fun motionEnabled(): Boolean =
    (rememberCoroutineScope().coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f) > 0f

/** Move only the incoming content. The previous screen can release its focus and effects immediately. */
@Composable
internal fun Modifier.enterOnChange(target: Any?): Modifier {
    if (!motionEnabled()) return this
    val previous = remember { mutableStateOf(target) }
    val progress = remember(target) { Animatable(if (previous.value == target) 1f else 0f) }
    LaunchedEffect(progress) {
        previous.value = target
        if (progress.value < 1f) {
            progress.animateTo(1f, tween(CONTENT_MOTION_MS, easing = FastOutSlowInEasing))
        }
    }
    val moving = remember(progress) { derivedStateOf { progress.value < 1f } }
    if (!moving.value) return this
    return graphicsLayer {
        alpha = 0.72f + 0.28f * progress.value
        translationY = (1f - progress.value) * 10.dp.toPx()
    }
}
