package org.hisn.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.hisn.app.ui.theme.HisnBrandColors

enum class BadgeTone {
    ACTIVE_TURQUOISE,
    GOLD_ACCENT,
    ALERT_CORAL,
    MUTED,
}

@Composable
fun HisnSectionCard(
    title: String,
    badgeText: String? = null,
    badgeTone: BadgeTone = BadgeTone.MUTED,
    isHighlighted: Boolean = false,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val borderColor = when {
        badgeTone == BadgeTone.ALERT_CORAL -> HisnBrandColors.CalmCoralBorder
        isHighlighted -> HisnBrandColors.Turquoise.copy(alpha = 0.55f)
        else -> HisnBrandColors.CardBorder
    }

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = HisnBrandColors.DeepNavy),
        border = BorderStroke(1.dp, borderColor),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 18.dp, end = 18.dp, top = 16.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = HisnBrandColors.PureWhite,
                    modifier = Modifier.weight(1f),
                )
                if (badgeText != null) {
                    Spacer(modifier = Modifier.width(8.dp))
                    HisnStatusPill(text = badgeText, tone = badgeTone)
                }
            }
            content()
        }
    }
}

@Composable
fun HisnStatusPill(
    text: String,
    tone: BadgeTone,
    modifier: Modifier = Modifier,
) {
    val (bg, fg, dot) = when (tone) {
        BadgeTone.ACTIVE_TURQUOISE -> Triple(
            HisnBrandColors.TurquoiseDim,
            HisnBrandColors.Turquoise,
            HisnBrandColors.Turquoise,
        )
        BadgeTone.GOLD_ACCENT -> Triple(
            HisnBrandColors.PremiumGoldDim,
            HisnBrandColors.PremiumGold,
            HisnBrandColors.PremiumGold,
        )
        BadgeTone.ALERT_CORAL -> Triple(
            HisnBrandColors.CalmCoral.copy(alpha = 0.2f),
            HisnBrandColors.CalmCoral,
            HisnBrandColors.CalmCoral,
        )
        BadgeTone.MUTED -> Triple(
            HisnBrandColors.DeepNavyElevated,
            HisnBrandColors.MutedText,
            HisnBrandColors.MutedText,
        )
    }

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(50),
        color = bg,
        border = BorderStroke(1.dp, fg.copy(alpha = 0.35f)),
    ) {
        Row(
            modifier = Modifier.padding(start = 10.dp, end = 10.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(dot),
            )
            Text(
                text = text,
                style = MaterialTheme.typography.labelMedium,
                color = fg,
            )
        }
    }
}

@Composable
fun HisnMetricChip(
    label: String,
    value: String,
    accentColor: Color = HisnBrandColors.Turquoise,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = HisnBrandColors.DeepNavyElevated,
        border = BorderStroke(1.dp, HisnBrandColors.CardBorder),
    ) {
        Column(
            modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = value,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = accentColor,
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = HisnBrandColors.MutedText,
            )
        }
    }
}

@Composable
fun HisnChecklistRow(
    text: String,
    isActive: Boolean,
    isAlert: Boolean = false,
) {
    val dotColor = when {
        isAlert -> HisnBrandColors.CalmCoral
        isActive -> HisnBrandColors.Turquoise
        else -> HisnBrandColors.PremiumGold.copy(alpha = 0.7f)
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier
                .size(9.dp)
                .clip(CircleShape)
                .background(dotColor),
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = if (isActive && !isAlert) HisnBrandColors.PureWhite else HisnBrandColors.MutedText,
        )
    }
}

/**
 * Custom geometric shield emblem drawn in Turquoise + Premium Gold (zero external vector bloat).
 */
@Composable
fun HisnShieldEmblem(
    size: Dp = 44.dp,
    isFortress: Boolean = false,
) {
    val primaryAccent = if (isFortress) HisnBrandColors.PremiumGold else HisnBrandColors.Turquoise
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val shieldPath = Path().apply {
            moveTo(w * 0.50f, h * 0.06f)
            lineTo(w * 0.88f, h * 0.20f)
            lineTo(w * 0.84f, h * 0.56f)
            cubicTo(w * 0.80f, h * 0.78f, w * 0.65f, h * 0.90f, w * 0.50f, h * 0.96f)
            cubicTo(w * 0.35f, h * 0.90f, w * 0.20f, h * 0.78f, w * 0.16f, h * 0.56f)
            lineTo(w * 0.12f, h * 0.20f)
            close()
        }
        drawPath(
            path = shieldPath,
            brush = Brush.verticalGradient(
                colors = listOf(
                    primaryAccent.copy(alpha = 0.28f),
                    HisnBrandColors.Turquoise.copy(alpha = 0.10f),
                ),
            ),
        )
        drawPath(
            path = shieldPath,
            color = primaryAccent,
            style = Stroke(width = w * 0.065f),
        )
        // Inner checkmark / fortress line
        val checkPath = Path().apply {
            moveTo(w * 0.34f, h * 0.52f)
            lineTo(w * 0.46f, h * 0.64f)
            lineTo(w * 0.68f, h * 0.38f)
        }
        drawPath(
            path = checkPath,
            color = HisnBrandColors.Turquoise,
            style = Stroke(width = w * 0.07f, cap = StrokeCap.Round),
        )
    }
}

/**
 * Circular Premium Gold Purity Score ring (FR-08).
 */
@Composable
fun PurityScoreRing(
    percent: Int,
    label: String,
    size: Dp = 74.dp,
) {
    val sweep = (percent.coerceIn(0, 100) / 100f) * 360f
    Box(
        modifier = Modifier.size(size),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.size(size)) {
            val strokeWidth = 6.dp.toPx()
            val inset = strokeWidth / 2f
            val arcSize = Size(this.size.width - strokeWidth, this.size.height - strokeWidth)
            drawArc(
                color = HisnBrandColors.CardBorder,
                startAngle = -90f,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = arcSize,
                style = Stroke(width = strokeWidth, cap = StrokeCap.Round),
            )
            drawArc(
                color = HisnBrandColors.PremiumGold,
                startAngle = -90f,
                sweepAngle = sweep,
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = arcSize,
                style = Stroke(width = strokeWidth, cap = StrokeCap.Round),
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = HisnBrandColors.PremiumGold,
        )
    }
}
