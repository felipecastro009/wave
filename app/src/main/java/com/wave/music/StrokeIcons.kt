package com.wave.music

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Original 24x24 line icons (stroke 2, round caps and joins) for the action dock.
 * Geometry drawn for this project; not derived from any third-party icon pack.
 */
internal object StrokeIcons {
    private fun icon(name: String, fill: Boolean = false, block: PathBuilder.() -> Unit): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).path(
            fill = if (fill) SolidColor(Color.Black) else null,
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
            pathBuilder = block
        ).build()

    private fun PathBuilder.tray() {
        moveTo(4.5f, 14.5f); verticalLineTo(17f)
        quadTo(4.5f, 19.5f, 7f, 19.5f); horizontalLineTo(17f)
        quadTo(19.5f, 19.5f, 19.5f, 17f); verticalLineTo(14.5f)
    }

    private fun PathBuilder.heart() {
        moveTo(12f, 20f)
        curveTo(5f, 15f, 3f, 11.5f, 3f, 8.5f)
        curveTo(3f, 5.8f, 5f, 4f, 7.3f, 4f)
        curveTo(9.3f, 4f, 11f, 5.1f, 12f, 6.8f)
        curveTo(13f, 5.1f, 14.7f, 4f, 16.7f, 4f)
        curveTo(19f, 4f, 21f, 5.8f, 21f, 8.5f)
        curveTo(21f, 11.5f, 19f, 15f, 12f, 20f)
        close()
    }

    /** Triangle nudged 0.5 right so its centroid reads as centered. */
    val Play = icon("StrokePlay") {
        moveTo(8.5f, 5.5f); lineTo(19f, 12f); lineTo(8.5f, 18.5f); close()
    }

    val Pause = icon("StrokePause") {
        moveTo(8.5f, 6f); verticalLineTo(18f)
        moveTo(15.5f, 6f); verticalLineTo(18f)
    }

    val Shuffle = icon("StrokeShuffle") {
        moveTo(3f, 7f); horizontalLineTo(6.5f)
        curveTo(8.7f, 7f, 10.1f, 8.2f, 11.2f, 10f)
        lineTo(12.8f, 12.8f)
        curveTo(13.9f, 14.6f, 15.3f, 16f, 17.5f, 16f); horizontalLineTo(21f)
        moveTo(18.5f, 13.5f); lineTo(21f, 16f); lineTo(18.5f, 18.5f)
        moveTo(3f, 17f); horizontalLineTo(6.5f)
        curveTo(7.8f, 17f, 8.8f, 16.6f, 9.6f, 15.9f)
        moveTo(14.5f, 8.3f)
        curveTo(15.3f, 7.5f, 16.3f, 7f, 17.7f, 7f); horizontalLineTo(21f)
        moveTo(18.5f, 4.5f); lineTo(21f, 7f); lineTo(18.5f, 9.5f)
    }

    val Download = icon("StrokeDownload") {
        moveTo(12f, 4f); verticalLineTo(14f)
        moveTo(8f, 10.5f); lineTo(12f, 14.5f); lineTo(16f, 10.5f)
        tray()
    }

    val DownloadDone = icon("StrokeDownloadDone") {
        moveTo(8.5f, 9f); lineTo(11.2f, 11.8f); lineTo(16f, 5.5f)
        tray()
    }

    val Heart = icon("StrokeHeart") { heart() }

    val HeartFilled = icon("StrokeHeartFilled", fill = true) { heart() }

    val MoreVertical = icon("StrokeMoreVertical", fill = true) {
        listOf(5.5f, 12f, 18.5f).forEach { cy ->
            moveTo(10.25f, cy)
            arcToRelative(1.75f, 1.75f, 0f, true, true, 3.5f, 0f)
            arcToRelative(1.75f, 1.75f, 0f, true, true, -3.5f, 0f)
            close()
        }
    }

    val Check = icon("StrokeCheck") {
        moveTo(5f, 12.5f); lineTo(10f, 17.5f); lineTo(19f, 7f)
    }

    val PersonAdd = icon("StrokePersonAdd") {
        moveTo(6.5f, 8f)
        arcToRelative(3.5f, 3.5f, 0f, true, true, 7f, 0f)
        arcToRelative(3.5f, 3.5f, 0f, true, true, -7f, 0f)
        moveTo(3.5f, 20f); quadTo(3.5f, 14.5f, 10f, 14.5f); quadTo(16.5f, 14.5f, 16.5f, 20f)
        moveTo(19f, 8f); verticalLineTo(14f)
        moveTo(16f, 11f); horizontalLineTo(22f)
    }

    /** Broadcast motif: a mast with a signal arc on each side. */
    val Radio = icon("StrokeRadio") {
        moveTo(12f, 11f); verticalLineTo(20f)
        moveTo(9f, 20f); horizontalLineTo(15f)
        moveTo(8.8f, 8.2f); curveTo(7.7f, 9.6f, 7.7f, 11.6f, 8.8f, 13f)
        moveTo(15.2f, 8.2f); curveTo(16.3f, 9.6f, 16.3f, 11.6f, 15.2f, 13f)
        moveTo(6f, 5.8f); curveTo(3.5f, 8.8f, 3.5f, 12.4f, 6f, 15.4f)
        moveTo(18f, 5.8f); curveTo(20.5f, 8.8f, 20.5f, 12.4f, 18f, 15.4f)
        moveTo(12.9f, 9.8f); curveTo(12.9f, 9.3f, 12.5f, 8.9f, 12f, 8.9f)
        curveTo(11.5f, 8.9f, 11.1f, 9.3f, 11.1f, 9.8f)
        curveTo(11.1f, 10.3f, 11.5f, 10.7f, 12f, 10.7f)
        curveTo(12.5f, 10.7f, 12.9f, 10.3f, 12.9f, 9.8f)
    }

    /** Four-point sparkle with a small companion plus, used for AI summaries. */
    val Sparkle = icon("StrokeSparkle") {
        moveTo(10f, 4f); quadTo(10.7f, 10.3f, 17f, 11f)
        quadTo(10.7f, 11.7f, 10f, 18f)
        quadTo(9.3f, 11.7f, 3f, 11f)
        quadTo(9.3f, 10.3f, 10f, 4f); close()
        moveTo(18.5f, 3f); verticalLineTo(7f)
        moveTo(16.5f, 5f); horizontalLineTo(20.5f)
        moveTo(18.5f, 17f); verticalLineTo(21f)
        moveTo(16.5f, 19f); horizontalLineTo(20.5f)
    }
}
