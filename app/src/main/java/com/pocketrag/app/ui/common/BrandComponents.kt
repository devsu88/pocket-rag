package com.pocketrag.app.ui.common

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.pocketrag.app.ui.theme.AuroraCyan
import com.pocketrag.app.ui.theme.AuroraEmerald
import com.pocketrag.app.ui.theme.AuroraTeal
import com.pocketrag.app.ui.theme.AuroraViolet

/**
 * Crisp geometric Pocket + AI Lens brand emblem matching the app's launcher icon.
 */
@Composable
fun PocketRagBrandMark(
    modifier: Modifier = Modifier,
    size: Dp = 36.dp,
) {
    Box(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(size * 0.28f))
            .background(
                Brush.linearGradient(
                    colors = listOf(Color(0xFF0B1524), Color(0xFF0E2C3A), Color(0xFF1A1B3A)),
                ),
            ),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.size(size * 0.72f)) {
            val w = this.size.width
            val h = this.size.height

            // Geometric pocket body with subtle aurora teal stroke
            val pocketStroke = Stroke(width = w * 0.08f, cap = StrokeCap.Round)
            drawRoundRect(
                brush = Brush.linearGradient(listOf(AuroraTeal, AuroraCyan)),
                topLeft = Offset(w * 0.10f, h * 0.16f),
                size = Size(w * 0.80f, h * 0.72f),
                cornerRadius = CornerRadius(w * 0.22f, w * 0.22f),
                style = pocketStroke,
            )

            // Pocket top flap crease line
            drawLine(
                color = AuroraTeal.copy(alpha = 0.55f),
                start = Offset(w * 0.22f, h * 0.30f),
                end = Offset(w * 0.56f, h * 0.30f),
                strokeWidth = w * 0.06f,
                cap = StrokeCap.Round,
            )

            // Magnifying lens ring
            val lensCenter = Offset(w * 0.46f, h * 0.54f)
            val lensRadius = w * 0.19f
            drawCircle(
                color = Color.White,
                radius = lensRadius,
                center = lensCenter,
                style = Stroke(width = w * 0.075f),
            )

            // Magnifying handle
            drawLine(
                brush = Brush.linearGradient(listOf(AuroraTeal, AuroraCyan)),
                start = Offset(lensCenter.x + lensRadius * 0.72f, lensCenter.y + lensRadius * 0.72f),
                end = Offset(w * 0.77f, h * 0.80f),
                strokeWidth = w * 0.085f,
                cap = StrokeCap.Round,
            )

            // Subtle glass highlight dot inside lens
            drawCircle(
                color = AuroraTeal.copy(alpha = 0.25f),
                radius = lensRadius * 0.78f,
                center = lensCenter,
            )
            // Accent micro-sparkle top-right of pocket
            val sx = w * 0.74f
            val sy = h * 0.34f
            val sr = w * 0.07f
            val inner = sr * 0.32f
            val sparkle = Path().apply {
                moveTo(sx, sy - sr)
                lineTo(sx + inner, sy - inner)
                lineTo(sx + sr, sy)
                lineTo(sx + inner, sy + inner)
                lineTo(sx, sy + sr)
                lineTo(sx - inner, sy + inner)
                lineTo(sx - sr, sy)
                lineTo(sx - inner, sy - inner)
                close()
            }
            drawPath(
                path = sparkle,
                color = AuroraViolet,
            )
        }
    }
}

/**
 * Signature tactile Material 3 card with subtle hairline border and smooth 20.dp corners.
 */
@Composable
fun AuroraCard(
    modifier: Modifier = Modifier,
    highlighted: Boolean = false,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerLow,
    content: @Composable ColumnScope.() -> Unit,
) {
    val borderColor = if (highlighted) {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.42f)
    } else {
        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = containerColor,
        border = BorderStroke(1.dp, borderColor),
        tonalElevation = if (highlighted) 2.dp else 0.dp,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            content = content,
        )
    }
}

/**
 * Compact rounded-square tinted icon container for visual hierarchy on cards & settings rows.
 */
@Composable
fun IconBadge(
    icon: ImageVector,
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
    contentColor: Color = MaterialTheme.colorScheme.primary,
    size: Dp = 38.dp,
    iconSize: Dp = 20.dp,
) {
    Box(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(12.dp))
            .background(containerColor),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = contentColor,
            modifier = Modifier.size(iconSize),
        )
    }
}

/**
 * Privacy & offline-status pill badge with a subtle luminous status indicator dot.
 */
@Composable
fun OfflineStatusPill(
    label: String,
    modifier: Modifier = Modifier,
    dotColor: Color = AuroraEmerald,
) {
    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(dotColor),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
