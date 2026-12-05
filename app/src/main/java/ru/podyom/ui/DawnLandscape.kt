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
fun DawnLandscape() {
    val sky = MaterialTheme.colorScheme.background
    val accent = MaterialTheme.colorScheme.primary
    Canvas(Modifier.fillMaxWidth().height(64.dp)) {
        val w = size.width
        val h = size.height
        drawRect(Brush.verticalGradient(listOf(sky, accent.copy(alpha = .18f))))
        drawCircle(Color(0xFFFFDB93), h * .28f, Offset(w * .72f, h * .46f))
        fun ridge(color: Color, vararg heights: Float) {
            val path = Path().apply {
                moveTo(0f, h)
                heights.forEachIndexed { i, y -> lineTo(w * i / heights.lastIndex, h * y) }
                lineTo(w, h)
                close()
            }
            drawPath(path, color)
        }
        ridge(Color(0xFF96C8D4), .73f,.57f,.69f,.28f,.47f,.67f,.46f,.58f,.33f)
        ridge(Color(0xFF508F9C), .69f,.81f,.64f,.77f,.58f,.68f,.53f,.36f)
        ridge(Color(0xFF236F73), .80f,.76f,.89f,.98f,.85f,.81f,.65f,.59f)
    }
}
