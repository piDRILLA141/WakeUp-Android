package ru.podyom.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.unit.dp

@Composable
fun DawnLandscape(
    modifier: Modifier = Modifier,
    sky: Color = MaterialTheme.colorScheme.background,
) {
    val night = sky.luminance() < .3f
    val accent = MaterialTheme.colorScheme.primary
    Canvas(modifier.fillMaxWidth().height(64.dp)) {
        val w = size.width
        val h = size.height
        drawRect(Brush.verticalGradient(listOf(sky, lerp(sky, accent, .18f))))
        drawCircle(if (night) Color(0xFFE4CC9E) else Color(0xFFFFE6A7), h * .28f, Offset(w * .72f, h * .46f))
        fun ridge(color: Color, vararg heights: Float) {
            val path = Path().apply {
                moveTo(0f, h)
                heights.forEachIndexed { i, y -> lineTo(w * i / heights.lastIndex, h * y) }
                lineTo(w, h)
                close()
            }
            drawPath(path, color)
        }
        ridge(if (night) Color(0xFF426079) else Color(0xFF96C8D4), .73f,.57f,.69f,.28f,.47f,.67f,.46f,.58f,.33f)
        ridge(if (night) Color(0xFF264D60) else Color(0xFF508F9C), .69f,.81f,.64f,.77f,.58f,.68f,.53f,.36f)
        ridge(if (night) Color(0xFF173F49) else Color(0xFF236F73), .80f,.76f,.89f,.98f,.85f,.81f,.65f,.59f)
        val trees = Path()
        for (i in 0..28) {
            val x = w * (.62f + i * .014f)
            val foot = h * (.98f - i * .011f)
            val tip = foot - h * (.11f + (i * 13 % 7) * .016f)
            trees.moveTo(x, tip)
            trees.lineTo(x + h * .045f, foot)
            trees.lineTo(x - h * .045f, foot)
            trees.close()
        }
        drawPath(trees, if (night) Color(0xFF143842) else Color(0xFF20666B))
    }
}
