package ru.podyom.ringing

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp

@Composable
internal fun AlarmPanel(
    scrollKey: Any?,
    balanceVertically: Boolean = false,
    video: @Composable (Modifier) -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxSize(), color = colors.background) {
        Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout))) {
            video(Modifier.matchParentSize())
            val scroll = key(scrollKey) { rememberScrollState() }
            BoxWithConstraints(Modifier.fillMaxSize().imePadding()) {
                val viewportHeight = maxHeight
                // Bias short ringing cards slightly above center. Long content starts at the top and scrolls.
                val alignment = if (balanceVertically) BiasAlignment(0f, -.25f) else Alignment.TopCenter
                Box(
                    Modifier.fillMaxSize().verticalScroll(scroll).heightIn(min = viewportHeight).padding(16.dp),
                    contentAlignment = alignment,
                ) {
                    Surface(
                        modifier = Modifier.fillMaxWidth().testTag("alarm-panel"),
                        color = colors.surface,
                        shape = MaterialTheme.shapes.large,
                        border = BorderStroke(1.dp, colors.outlineVariant),
                    ) {
                        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp), content = content)
                    }
                }
            }
        }
    }
}
