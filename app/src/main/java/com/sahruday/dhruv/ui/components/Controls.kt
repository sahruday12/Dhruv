package com.sahruday.dhruv.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sahruday.dhruv.ui.theme.DhruvColors
import com.sahruday.dhruv.ui.theme.Inter

private fun label(size: Int, weight: FontWeight = FontWeight.SemiBold) = TextStyle(fontFamily = Inter, fontWeight = weight, fontSize = size.sp)

/** Full gold pill (primary action). */
@Composable
fun GoldPill(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 52.dp,
    textSize: Int = 16,
    bold: Boolean = false,
    icon: ImageVector? = null,
    enabled: Boolean = true,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.height(height),
        shape = CircleShape,
        colors = ButtonDefaults.buttonColors(
            containerColor = DhruvColors.Gold,
            contentColor = DhruvColors.OnGold,
            disabledContainerColor = DhruvColors.Gold.copy(alpha = 0.35f),
            disabledContentColor = DhruvColors.OnGold.copy(alpha = 0.6f),
        ),
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
            Text(" ")
        }
        Text(text, style = label(textSize, if (bold) FontWeight.Bold else FontWeight.SemiBold))
    }
}

/** Outlined pill (secondary action). */
@Composable
fun OutlinePill(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 52.dp,
    color: Color = DhruvColors.TextPrimary,
    borderColor: Color = DhruvColors.TextSoft.copy(alpha = 0.30f),
    textSize: Int = 15,
    horizontalPadding: Dp = 20.dp,
) {
    OutlinedButton(
        onClick = onClick,
        modifier = modifier.height(height),
        shape = CircleShape,
        border = BorderStroke(1.dp, borderColor),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = color),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = horizontalPadding),
    ) { Text(text, style = label(textSize)) }
}

/** Small rounded chip with an optional leading icon. */
@Composable
fun InfoChip(
    text: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    color: Color = DhruvColors.TextSoft,
    background: Color = Color.Transparent,
    border: Color? = DhruvColors.Border,
    textSize: Int = 13,
    radius: Dp = 50.dp,
) {
    val shape = RoundedCornerShape(radius)
    Row(
        modifier
            .defaultMinSize(minHeight = 30.dp)
            .background(background, shape)
            .let { if (border != null) it.border(1.dp, border, shape) else it }
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (icon != null) Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(15.dp))
        Text(text, style = label(textSize, FontWeight.Medium), color = color)
    }
}

/** Row helper for two side-by-side actions. */
@Composable
fun ActionRow(content: @Composable RowScope.() -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically, content = content)
}
