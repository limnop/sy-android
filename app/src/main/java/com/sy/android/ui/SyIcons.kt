package com.sy.android.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Lightweight inline Material vector icons replacing the multi-megabyte
 * `material-icons-extended` dependency.
 */
internal object SyIcons {
    private fun icon(name: String, block: PathBuilder.() -> Unit): ImageVector =
        ImageVector.Builder(
            name = name,
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(fill = SolidColor(Color.Black), pathBuilder = block)
        }.build()

    val Sync: ImageVector by lazy {
        icon("Sync") {
            moveTo(12f, 4f); verticalLineTo(1f); lineTo(8f, 5f); lineTo(12f, 9f); verticalLineTo(6f)
            curveTo(15.31f, 6f, 18f, 8.69f, 18f, 12f)
            curveTo(18f, 13.01f, 17.75f, 13.97f, 17.3f, 14.8f)
            lineTo(18.76f, 16.26f)
            curveTo(19.54f, 15.03f, 20f, 13.57f, 20f, 12f)
            curveTo(20f, 7.58f, 16.42f, 4f, 12f, 4f); close()
            moveTo(12f, 18f)
            curveTo(8.69f, 18f, 6f, 15.31f, 6f, 12f)
            curveTo(6f, 10.99f, 6.25f, 10.03f, 6.7f, 9.2f)
            lineTo(5.24f, 7.74f)
            curveTo(4.46f, 8.97f, 4f, 10.43f, 4f, 12f)
            curveTo(4f, 16.42f, 7.58f, 20f, 12f, 20f)
            verticalLineTo(23f); lineTo(16f, 19f); lineTo(12f, 15f); verticalLineTo(18f); close()
        }
    }

    val History: ImageVector by lazy {
        icon("History") {
            moveTo(13f, 3f)
            curveTo(8.03f, 3f, 4f, 7.03f, 4f, 12f); horizontalLineTo(1f)
            lineTo(4.89f, 15.89f); lineTo(4.96f, 16.03f); lineTo(9f, 12f); horizontalLineTo(6f)
            curveTo(6f, 8.13f, 9.13f, 5f, 13f, 5f)
            curveTo(16.87f, 5f, 20f, 8.13f, 20f, 12f)
            curveTo(20f, 15.87f, 16.87f, 19f, 13f, 19f)
            curveTo(11.07f, 19f, 9.32f, 18.21f, 8.06f, 16.94f)
            lineTo(6.64f, 18.36f)
            curveTo(8.27f, 19.99f, 10.51f, 21f, 13f, 21f)
            curveTo(17.97f, 21f, 22f, 16.97f, 22f, 12f)
            curveTo(22f, 7.03f, 17.97f, 3f, 13f, 3f); close()
            moveTo(12f, 8f); verticalLineTo(13f); lineTo(16.28f, 15.54f)
            lineTo(17f, 14.33f); lineTo(13.5f, 12.25f); verticalLineTo(8f); horizontalLineTo(12f); close()
        }
    }

    val Devices: ImageVector by lazy {
        icon("Devices") {
            moveTo(4f, 6f); horizontalLineTo(22f); verticalLineTo(4f); horizontalLineTo(4f)
            curveTo(2.9f, 4f, 2f, 4.9f, 2f, 6f); verticalLineTo(17f); horizontalLineTo(0f)
            verticalLineTo(20f); horizontalLineTo(14f); verticalLineTo(17f); horizontalLineTo(4f)
            verticalLineTo(6f); close()
            moveTo(23f, 8f); horizontalLineTo(17f)
            curveTo(16.45f, 8f, 16f, 8.45f, 16f, 9f); verticalLineTo(19f)
            curveTo(16f, 19.55f, 16.45f, 20f, 17f, 20f); horizontalLineTo(23f)
            curveTo(23.55f, 20f, 24f, 19.55f, 24f, 19f); verticalLineTo(9f)
            curveTo(24f, 8.45f, 23.55f, 8f, 23f, 8f); close()
            moveTo(22f, 17f); horizontalLineTo(18f); verticalLineTo(10f); horizontalLineTo(22f)
            verticalLineTo(17f); close()
        }
    }

    val Settings: ImageVector by lazy {
        icon("Settings") {
            moveTo(19.14f, 12.94f)
            curveTo(19.18f, 12.64f, 19.2f, 12.33f, 19.2f, 12f)
            curveTo(19.2f, 11.68f, 19.18f, 11.36f, 19.13f, 11.06f)
            lineTo(21.16f, 9.48f)
            curveTo(21.34f, 9.34f, 21.39f, 9.07f, 21.28f, 8.87f)
            lineTo(19.36f, 5.55f)
            curveTo(19.24f, 5.33f, 18.99f, 5.26f, 18.77f, 5.33f)
            lineTo(16.38f, 6.29f)
            curveTo(15.88f, 5.91f, 15.35f, 5.59f, 14.76f, 5.35f)
            lineTo(14.4f, 2.81f)
            curveTo(14.36f, 2.57f, 14.16f, 2.4f, 13.92f, 2.4f); horizontalLineTo(10.08f)
            curveTo(9.84f, 2.4f, 9.65f, 2.57f, 9.61f, 2.81f)
            lineTo(9.25f, 5.35f)
            curveTo(8.66f, 5.59f, 8.12f, 5.92f, 7.63f, 6.29f)
            lineTo(5.24f, 5.33f)
            curveTo(5.02f, 5.25f, 4.77f, 5.33f, 4.65f, 5.55f)
            lineTo(2.74f, 8.87f)
            curveTo(2.62f, 9.08f, 2.66f, 9.34f, 2.86f, 9.48f)
            lineTo(4.89f, 11.06f)
            curveTo(4.84f, 11.36f, 4.8f, 11.69f, 4.8f, 12f)
            curveTo(4.8f, 12.31f, 4.82f, 12.64f, 4.87f, 12.94f)
            lineTo(2.84f, 14.52f)
            curveTo(2.66f, 14.66f, 2.61f, 14.93f, 2.72f, 15.13f)
            lineTo(4.64f, 18.45f)
            curveTo(4.76f, 18.67f, 5.01f, 18.74f, 5.23f, 18.67f)
            lineTo(7.62f, 17.71f)
            curveTo(8.12f, 18.09f, 8.65f, 18.41f, 9.24f, 18.65f)
            lineTo(9.6f, 21.19f)
            curveTo(9.65f, 21.43f, 9.84f, 21.6f, 10.08f, 21.6f); horizontalLineTo(13.92f)
            curveTo(14.16f, 21.6f, 14.36f, 21.43f, 14.39f, 21.19f)
            lineTo(14.75f, 18.65f)
            curveTo(15.34f, 18.41f, 15.88f, 18.09f, 16.37f, 17.71f)
            lineTo(18.76f, 18.67f)
            curveTo(18.98f, 18.75f, 19.23f, 18.67f, 19.35f, 18.45f)
            lineTo(21.27f, 15.13f)
            curveTo(21.39f, 14.91f, 21.34f, 14.66f, 21.15f, 14.52f)
            lineTo(19.14f, 12.94f); close()
            moveTo(12f, 15.6f)
            curveTo(10.02f, 15.6f, 8.4f, 13.98f, 8.4f, 12f)
            curveTo(8.4f, 10.02f, 10.02f, 8.4f, 12f, 8.4f)
            curveTo(13.98f, 8.4f, 15.6f, 10.02f, 15.6f, 12f)
            curveTo(15.6f, 13.98f, 13.98f, 15.6f, 12f, 15.6f); close()
        }
    }

    val ContentCopy: ImageVector by lazy {
        icon("ContentCopy") {
            moveTo(16f, 1f); horizontalLineTo(4f)
            curveTo(2.9f, 1f, 2f, 1.9f, 2f, 3f); verticalLineTo(17f); horizontalLineTo(4f)
            verticalLineTo(3f); horizontalLineTo(16f); verticalLineTo(1f); close()
            moveTo(19f, 5f); horizontalLineTo(8f)
            curveTo(6.9f, 5f, 6f, 5.9f, 6f, 7f); verticalLineTo(21f)
            curveTo(6f, 22.1f, 6.9f, 23f, 8f, 23f); horizontalLineTo(19f)
            curveTo(20.1f, 23f, 21f, 22.1f, 21f, 21f); verticalLineTo(7f)
            curveTo(21f, 5.9f, 20.1f, 5f, 19f, 5f); close()
            moveTo(19f, 21f); horizontalLineTo(8f); verticalLineTo(7f); horizontalLineTo(19f)
            verticalLineTo(21f); close()
        }
    }

    val Delete: ImageVector by lazy {
        icon("Delete") {
            moveTo(6f, 19f)
            curveTo(6f, 20.1f, 6.9f, 21f, 8f, 21f); horizontalLineTo(16f)
            curveTo(17.1f, 21f, 18f, 20.1f, 18f, 19f); verticalLineTo(7f); horizontalLineTo(6f)
            verticalLineTo(19f); close()
            moveTo(19f, 4f); horizontalLineTo(15.5f); lineTo(14.5f, 3f); horizontalLineTo(9.5f)
            lineTo(8.5f, 4f); horizontalLineTo(5f); verticalLineTo(6f); horizontalLineTo(19f)
            verticalLineTo(4f); close()
        }
    }

    val Dns: ImageVector by lazy {
        icon("Dns") {
            moveTo(20f, 13f); horizontalLineTo(4f)
            curveTo(3.45f, 13f, 3f, 13.45f, 3f, 14f); verticalLineTo(20f)
            curveTo(3f, 20.55f, 3.45f, 21f, 4f, 21f); horizontalLineTo(20f)
            curveTo(20.55f, 21f, 21f, 20.55f, 21f, 20f); verticalLineTo(14f)
            curveTo(21f, 13.45f, 20.55f, 13f, 20f, 13f); close()
            moveTo(7f, 19f)
            curveTo(5.9f, 19f, 5f, 18.1f, 5f, 17f)
            curveTo(5f, 15.9f, 5.9f, 15f, 7f, 15f)
            curveTo(8.1f, 15f, 9f, 15.9f, 9f, 17f)
            curveTo(9f, 18.1f, 8.1f, 19f, 7f, 19f); close()
            moveTo(20f, 3f); horizontalLineTo(4f)
            curveTo(3.45f, 3f, 3f, 3.45f, 3f, 4f); verticalLineTo(10f)
            curveTo(3f, 10.55f, 3.45f, 11f, 4f, 11f); horizontalLineTo(20f)
            curveTo(20.55f, 11f, 21f, 10.55f, 21f, 10f); verticalLineTo(4f)
            curveTo(21f, 3.45f, 20.55f, 3f, 20f, 3f); close()
            moveTo(7f, 9f)
            curveTo(5.9f, 9f, 5f, 8.1f, 5f, 7f)
            curveTo(5f, 5.9f, 5.9f, 5f, 7f, 5f)
            curveTo(8.1f, 5f, 9f, 5.9f, 9f, 7f)
            curveTo(9f, 8.1f, 8.1f, 9f, 7f, 9f); close()
        }
    }

    val Smartphone: ImageVector by lazy {
        icon("Smartphone") {
            moveTo(17f, 1.01f); lineTo(7f, 1f)
            curveTo(5.9f, 1f, 5f, 1.9f, 5f, 3f); verticalLineTo(21f)
            curveTo(5f, 22.1f, 5.9f, 23f, 7f, 23f); horizontalLineTo(17f)
            curveTo(18.1f, 23f, 19f, 22.1f, 19f, 21f); verticalLineTo(3f)
            curveTo(19f, 1.9f, 18.1f, 1.01f, 17f, 1.01f); close()
            moveTo(17f, 19f); horizontalLineTo(7f); verticalLineTo(5f); horizontalLineTo(17f)
            verticalLineTo(19f); close()
        }
    }

    val Computer: ImageVector by lazy {
        icon("Computer") {
            moveTo(20f, 18f)
            curveTo(21.1f, 18f, 21.99f, 17.1f, 21.99f, 16f); lineTo(22f, 6f)
            curveTo(22f, 4.9f, 21.1f, 4f, 20f, 4f); horizontalLineTo(4f)
            curveTo(2.9f, 4f, 2f, 4.9f, 2f, 6f); verticalLineTo(16f)
            curveTo(2f, 17.1f, 2.9f, 18f, 4f, 18f); horizontalLineTo(0f); verticalLineTo(20f)
            horizontalLineTo(24f); verticalLineTo(18f); horizontalLineTo(20f); close()
            moveTo(4f, 6f); horizontalLineTo(20f); verticalLineTo(16f); horizontalLineTo(4f)
            verticalLineTo(6f); close()
        }
    }

    val Close: ImageVector by lazy {
        icon("Close") {
            moveTo(19f, 6.41f); lineTo(17.59f, 5f); lineTo(12f, 10.59f)
            lineTo(6.41f, 5f); lineTo(5f, 6.41f); lineTo(10.59f, 12f)
            lineTo(5f, 17.59f); lineTo(6.41f, 19f); lineTo(12f, 13.41f)
            lineTo(17.59f, 19f); lineTo(19f, 17.59f); lineTo(13.41f, 12f); close()
        }
    }

    val FolderOpen: ImageVector by lazy {
        icon("FolderOpen") {
            moveTo(20f, 6f); horizontalLineTo(12f); lineTo(10f, 4f); horizontalLineTo(4f)
            curveTo(2.9f, 4f, 2.01f, 4.9f, 2.01f, 6f); lineTo(2f, 18f)
            curveTo(2f, 19.1f, 2.9f, 20f, 4f, 20f); horizontalLineTo(20f)
            curveTo(21.1f, 20f, 22f, 19.1f, 22f, 18f); verticalLineTo(8f)
            curveTo(22f, 6.9f, 21.1f, 6f, 20f, 6f); close()
            moveTo(20f, 18f); horizontalLineTo(4f); verticalLineTo(8f); horizontalLineTo(20f)
            verticalLineTo(18f); close()
        }
    }
}
