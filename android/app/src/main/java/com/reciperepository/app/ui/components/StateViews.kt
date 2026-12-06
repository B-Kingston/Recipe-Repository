package com.reciperepository.app.ui.components

import android.content.res.Configuration
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.reciperepository.app.ui.theme.PlateChip
import com.reciperepository.app.ui.theme.ticketShape

/** The library, a folder, or a search with nothing in it: a stamped plate mark and one next step. */
@Composable
fun EmptyState(
    title: String,
    message: String,
    modifier: Modifier = Modifier,
    action: (@Composable () -> Unit)? = null,
) {
    Column(
        modifier = modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Surface(
            modifier = Modifier.size(72.dp),
            shape = ticketShape(),
            color = MaterialTheme.colorScheme.primaryContainer,
        ) {
            Box(contentAlignment = Alignment.Center) {
                PlateMark(Modifier.size(40.dp))
            }
        }
        Text(text = title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Text(
            text = message,
            modifier = Modifier.widthIn(max = 440.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        action?.invoke()
    }
}

/** A failure the cook can retry, with the server's message and a "Try again" button. */
@Composable
fun ErrorState(
    message: String,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Icon(
            imageVector = Icons.Outlined.ErrorOutline,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.error,
            modifier = Modifier.size(40.dp),
        )
        Text(
            text = message,
            modifier = Modifier.widthIn(max = 440.dp),
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
        )
        Button(onClick = onRetry) {
            Text("Try again")
        }
    }
}

/** A screen or panel waiting on work, with the M3 Expressive shape-morphing indicator. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun LoadingState(
    modifier: Modifier = Modifier,
    label: String = "Loading…",
) {
    Column(
        modifier = modifier.fillMaxWidth().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        LoadingIndicator(Modifier.size(56.dp))
        if (label.isNotEmpty()) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun PlateMark(modifier: Modifier = Modifier) {
    val rimColor = MaterialTheme.colorScheme.primary
    val wellColor = MaterialTheme.colorScheme.surface
    Canvas(modifier) {
        val diameter = size.minDimension
        drawCircle(color = rimColor, radius = diameter / 2f)
        drawCircle(color = wellColor, radius = diameter * 0.36f)
        drawCircle(
            color = rimColor.copy(alpha = 0.45f),
            radius = diameter * 0.28f,
            style = Stroke(width = diameter * 0.03f),
        )
        val chipWidth = diameter * 0.13f
        val chipHeight = diameter * 0.09f
        val topLeft = Offset(diameter * 0.08f, diameter * 0.78f)
        rotate(degrees = -30f, pivot = topLeft + Offset(chipWidth / 2f, chipHeight / 2f)) {
            drawOval(color = PlateChip, topLeft = topLeft, size = Size(chipWidth, chipHeight))
        }
    }
}

@Preview(name = "EmptyState light", showBackground = true)
@Preview(
    name = "EmptyState dark",
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true,
)
@Composable
private fun EmptyStatePreview() {
    ComponentPreview {
        EmptyState(
            title = "No recipes yet.",
            message = "Describe a dish, mention a recipe you love, or paste a link to research.",
            action = { Button(onClick = {}) { Text("Add recipe") } },
        )
    }
}

@Preview(name = "ErrorState light", showBackground = true)
@Preview(
    name = "ErrorState dark",
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true,
)
@Composable
private fun ErrorStatePreview() {
    ComponentPreview {
        ErrorState(message = "The provider refused its sign-in. Reconnect it in Settings.", onRetry = {})
    }
}

@Preview(name = "LoadingState light", showBackground = true)
@Preview(
    name = "LoadingState dark",
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true,
)
@Composable
private fun LoadingStatePreview() {
    ComponentPreview {
        LoadingState(label = "Finding step moments in the video…")
    }
}
