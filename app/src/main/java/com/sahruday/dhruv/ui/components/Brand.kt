package com.sahruday.dhruv.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.sahruday.dhruv.ui.theme.DhruvColors
import com.sahruday.dhruv.ui.theme.wordmark

private val OUTER = floatArrayOf(50f, 2f, 58f, 42f, 98f, 50f, 58f, 58f, 50f, 98f, 42f, 58f, 2f, 50f, 42f, 42f)
private val INNER = floatArrayOf(50f, 22f, 54f, 46f, 78f, 50f, 54f, 54f, 50f, 78f, 46f, 54f, 22f, 50f, 46f, 46f)

private fun starPath(points: FloatArray, scale: Float) = Path().apply {
    moveTo(points[0] * scale, points[1] * scale)
    var i = 2
    while (i < points.size) {
        lineTo(points[i] * scale, points[i + 1] * scale)
        i += 2
    }
    close()
}

/** The pole-star logo (viewport 100×100). [withCore] = false is the small header version (outer path only). */
@Composable
fun StarLogo(size: Dp, modifier: Modifier = Modifier, withCore: Boolean = true, color: Color = DhruvColors.Gold) {
    Canvas(modifier.size(size)) {
        val s = this.size.minDimension / 100f
        drawPath(starPath(OUTER, s), color)
        if (withCore) drawPath(starPath(INNER, s), DhruvColors.GoldPale)
    }
}

/** Star + "DHRUV" header. */
@Composable
fun BrandHeader(starSize: Dp = 20.dp, textSize: Int = 16, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        StarLogo(starSize, withCore = false)
        Text("DHRUV", style = wordmark(textSize, 3), color = DhruvColors.TextPrimary)
    }
}
