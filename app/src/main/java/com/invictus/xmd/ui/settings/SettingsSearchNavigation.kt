package com.invictus.xmd.ui.settings

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Settings-search deep link: tapping a result stores the setting's title here; the row with
 * that title (see [settingsSearchTarget]) scrolls into view and pulses once its screen is shown.
 */
internal object SettingsSearchNavigation {
    data class Target(val title: String, val id: Long = System.nanoTime(), val createdAt: Long = System.currentTimeMillis())

    private val _target = MutableStateFlow<Target?>(null)
    val target = _target.asStateFlow()

    fun open(title: String) {
        _target.value = Target(title.trim())
    }

    fun clear(target: Target) {
        _target.compareAndSet(target, null)
    }

    /** A target that never found its row must not fire on some later, unrelated screen. */
    fun isFresh(target: Target): Boolean = System.currentTimeMillis() - target.createdAt < 8_000
}

/**
 * Marks a settings row as a search destination: when it is the requested target it is
 * brought into view (with its neighbours, so surrounding related options are visible too)
 * and highlighted with a short pulse.
 */
internal fun Modifier.settingsSearchTarget(title: String): Modifier = composed {
    val requested by SettingsSearchNavigation.target.collectAsState()
    val isTarget = requested?.let { it.title == title.trim() && SettingsSearchNavigation.isFresh(it) } == true
    val requester = remember { BringIntoViewRequester() }
    val glow = remember { Animatable(0f) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    val margin = with(LocalDensity.current) { 120.dp.toPx() }
    val color = MaterialTheme.colorScheme.primary

    LaunchedEffect(requested?.id, isTarget) {
        val t = requested
        if (!isTarget || t == null) return@LaunchedEffect
        delay(380) // let the screen transition settle before scrolling
        requester.bringIntoView(Rect(Offset(0f, -margin), Size(size.width.toFloat(), size.height + 2 * margin)))
        delay(120)
        repeat(3) {
            glow.animateTo(0.24f, tween(240))
            glow.animateTo(0.07f, tween(240))
        }
        glow.animateTo(0.12f, tween(200))
        delay(1400)
        glow.animateTo(0f, tween(500))
        SettingsSearchNavigation.clear(t)
    }

    this
        .onSizeChanged { size = it }
        .bringIntoViewRequester(requester)
        .drawBehind {
            val a = glow.value
            if (a > 0f) drawRect(color.copy(alpha = a))
        }
}
