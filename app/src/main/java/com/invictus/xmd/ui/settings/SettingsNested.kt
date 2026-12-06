package com.invictus.xmd.ui.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.dp

/**
 * Child options of a parent setting. Slides in under the parent when [visible],
 * indented with a thin accent rail so it reads as "part of" the row above.
 */
@Composable
internal fun SettingsNested(
    visible: Boolean,
    content: @Composable ColumnScope.() -> Unit,
) {
    val rail = MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
    AnimatedVisibility(
        visible = visible,
        enter = expandVertically() + fadeIn(),
        exit = shrinkVertically() + fadeOut(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp)
                .drawBehind {
                    val x = 1.dp.toPx()
                    drawLine(
                        color = rail,
                        start = Offset(x, 4.dp.toPx()),
                        end = Offset(x, size.height - 4.dp.toPx()),
                        strokeWidth = 2.dp.toPx(),
                    )
                },
            content = content,
        )
    }
}
