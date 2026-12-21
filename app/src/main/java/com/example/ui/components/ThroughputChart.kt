package com.example.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.example.model.TrafficSample

@Composable
fun ThroughputChart(
    samples: List<TrafficSample>,
    modifier: Modifier = Modifier,
) {
    val downloadColor = MaterialTheme.colorScheme.primary
    val uploadColor = MaterialTheme.colorScheme.secondary
    val gridColor = MaterialTheme.colorScheme.outlineVariant

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(92.dp),
    ) {
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f || samples.size < 2) return@Canvas

        // Subtle horizontal reference grid
        for (i in 1..3) {
            val y = h * (i / 4f)
            drawLine(
                color = gridColor.copy(alpha = 0.5f),
                start = Offset(0f, y),
                end = Offset(w, y),
                strokeWidth = 1.dp.toPx(),
            )
        }

        val maxVal = samples.maxOfOrNull { maxOf(it.downloadBps, it.uploadBps) }
            ?.coerceAtLeast(1024L)
            ?: 1024L

        val stepX = w / (samples.size - 1).toFloat()

        fun buildLinePath(selector: (TrafficSample) -> Long): Path {
            val path = Path()
            samples.forEachIndexed { index, sample ->
                val x = index * stepX
                val ratio = (selector(sample).toFloat() / maxVal.toFloat()).coerceIn(0f, 1f)
                val y = h - 6.dp.toPx() - ratio * (h - 14.dp.toPx())
                if (index == 0) {
                    path.moveTo(x, y)
                } else {
                    val prevRatio = (selector(samples[index - 1]).toFloat() / maxVal.toFloat()).coerceIn(0f, 1f)
                    val prevX = (index - 1) * stepX
                    val prevY = h - 6.dp.toPx() - prevRatio * (h - 14.dp.toPx())
                    val midX = (prevX + x) / 2f
                    path.cubicTo(midX, prevY, midX, y, x, y)
                }
            }
            return path
        }

        fun drawArea(linePath: Path, color: Color) {
            val areaPath = Path().apply {
                addPath(linePath)
                lineTo(w, h)
                lineTo(0f, h)
                close()
            }
            drawPath(
                path = areaPath,
                brush = Brush.verticalGradient(
                    colors = listOf(color.copy(alpha = 0.28f), Color.Transparent),
                    startY = 0f,
                    endY = h,
                ),
            )
            drawPath(
                path = linePath,
                color = color,
                style = Stroke(
                    width = 2.dp.toPx(),
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round,
                ),
            )
        }

        val uploadPath = buildLinePath { it.uploadBps }
        val downloadPath = buildLinePath { it.downloadBps }

        drawArea(uploadPath, uploadColor.copy(alpha = 0.8f))
        drawArea(downloadPath, downloadColor)
    }
}
