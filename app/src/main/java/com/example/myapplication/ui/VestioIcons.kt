package com.example.myapplication.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

internal enum class IconTier(val size: Dp, val strokeWidth: Float) {
    Xs(14.dp, 1.9f),
    Sm(16.dp, 1.8f),
    Md(18.dp, 1.75f),
    Lg(20.dp, 1.75f),
}

// Lucide and Feather paths. See assets/lucide-license.txt.
internal enum class VestioIcon(val paths: List<String>) {
    Overview(listOf(
        "M21 12c.552 0 1.005-.449.95-.998a10 10 0 0 0-8.953-8.951c-.55-.055-.998.398-.998.95v8a1 1 0 0 0 1 1z",
        "M21.21 15.89A10 10 0 1 1 8 2.83"
    )),
    Analysis(listOf(
        "M3 3v16a2 2 0 0 0 2 2h16",
        "m19 9-5 5-4-4-3 3"
    )),
    Verify(listOf(
        "M10.5 22H6a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2h8a2.4 2.4 0 0 1 1.706.706l3.588 3.588A2.4 2.4 0 0 1 20 8v6",
        "M14 2v5a1 1 0 0 0 1 1h5",
        "m14 20 2 2 4-4"
    )),
    History(listOf(
        "M3 12a9 9 0 1 0 9-9 9.75 9.75 0 0 0-6.74 2.74L3 8",
        "M3 3v5h5",
        "M12 7v5l4 2"
    )),
    Funds(listOf(
        "M8 3 4 7l4 4",
        "M4 7h16",
        "m16 21 4-4-4-4",
        "M20 17H4"
    )),
    Settings(listOf(
        "M10 5H3", "M12 19H3", "M14 3v4", "M16 17v4",
        "M21 12h-9", "M21 19h-5", "M21 5h-7", "M8 10v4", "M8 12H3"
    )),
    Eye(listOf(
        "M2.062 12.348a1 1 0 0 1 0-.696 10.75 10.75 0 0 1 19.876 0 1 1 0 0 1 0 .696 10.75 10.75 0 0 1-19.876 0",
        "M9 12a3 3 0 1 0 6 0a3 3 0 1 0 -6 0"
    )),
    EyeOff(listOf(
        "M10.733 5.076a10.744 10.744 0 0 1 11.205 6.575 1 1 0 0 1 0 .696 10.8 10.8 0 0 1-1.444 2.49",
        "M14.084 14.158a3 3 0 0 1-4.242-4.242",
        "M17.479 17.499a10.75 10.75 0 0 1-15.417-5.151 1 1 0 0 1 0-.696 10.75 10.75 0 0 1 4.446-5.143",
        "m2 2 20 20"
    )),
    Shield(listOf(
        "M20 13c0 5-3.5 7.5-7.66 8.95a1 1 0 0 1-.67-.01C7.5 20.5 4 18 4 13V6a1 1 0 0 1 1-1c2 0 4.5-1.2 6.24-2.72a1.17 1.17 0 0 1 1.52 0C14.51 3.81 17 5 19 5a1 1 0 0 1 1 1z",
        "m9 12 2 2 4-4"
    )),
    Landmark(listOf(
        "M10 18v-7",
        "M11.119 2.205a2 2 0 0 1 1.762 0l7.84 3.846A.5.5 0 0 1 20.5 7h-17a.5.5 0 0 1-.22-.949z",
        "M14 18v-7", "M18 18v-7", "M3 22h18", "M6 18v-7"
    )),
    Users(listOf(
        "M16 21v-2a4 4 0 0 0-4-4H6a4 4 0 0 0-4 4v2",
        "M16 3.128a4 4 0 0 1 0 7.744",
        "M22 21v-2a4 4 0 0 0-3-3.87",
        "M5 7a4 4 0 1 0 8 0a4 4 0 1 0 -8 0"
    )),
    Spreadsheet(listOf(
        "M6 22a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2h8a2.4 2.4 0 0 1 1.704.706l3.588 3.588A2.4 2.4 0 0 1 20 8v12a2 2 0 0 1-2 2z",
        "M14 2v5a1 1 0 0 0 1 1h5",
        "M8 13h2", "M14 13h2", "M8 17h2", "M14 17h2"
    )),
    Activity(listOf(
        "M22 12h-2.48a2 2 0 0 0-1.93 1.46l-2.35 8.36a.25.25 0 0 1-.48 0L9.24 2.18a.25.25 0 0 0-.48 0l-2.35 8.36A2 2 0 0 1 4.49 12H2"
    )),
    Bell(listOf(
        "M10.268 21a2 2 0 0 0 3.464 0",
        "M3.262 15.326A1 1 0 0 0 4 17h16a1 1 0 0 0 .74-1.673C19.41 13.956 18 12.499 18 8A6 6 0 0 0 6 8c0 4.499-1.411 5.956-2.738 7.326"
    )),
    Plus(listOf(
        "M5 12h14",
        "M12 5v14"
    )),
    Refresh(listOf(
        "M3 12a9 9 0 0 1 9-9 9.75 9.75 0 0 1 6.74 2.74L21 8",
        "M21 3v5h-5",
        "M21 12a9 9 0 0 1-9 9 9.75 9.75 0 0 1-6.74-2.74L3 16",
        "M8 16H3v5"
    )),
    Layers(listOf(
        "M12.83 2.18a2 2 0 0 0-1.66 0L2.6 6.08a1 1 0 0 0 0 1.83l8.58 3.91a2 2 0 0 0 1.66 0l8.58-3.9a1 1 0 0 0 0-1.83z",
        "M2 12a1 1 0 0 0 .58.91l8.6 3.91a2 2 0 0 0 1.65 0l8.58-3.9A1 1 0 0 0 22 12",
        "M2 17a1 1 0 0 0 .58.91l8.6 3.91a2 2 0 0 0 1.65 0l8.58-3.9A1 1 0 0 0 22 17"
    )),
    Back(listOf("M20 12H4", "m11 5-7 7 7 7")),
    ChevronDown(listOf("m6 9 6 6 6-6")),
    Pin(listOf("M8 3h8l-1 8 4 4v1H5v-1l4-4z", "M12 16v6")),
    Sort(listOf("M3 5h10M3 11h7M3 17h4", "M17 4v16m-4-4 4 4 4-4")),
    Alphabet(listOf("M2 19 8 5l6 14M4 14h8", "M16 11q6-3 6 2v6m0-5q-7-1-6 3t6 0")),
    Banknote(listOf("M2 5H22V19H2Z", "M15 12a3 3 0 1 1-6 0 3 3 0 1 1 6 0")),
    Percent(listOf("M4 20 20 4", "M9 6a3 3 0 1 1-6 0 3 3 0 1 1 6 0", "M21 18a3 3 0 1 1-6 0 3 3 0 1 1 6 0")),
    ChevronRight(listOf("m9 18 6-6-6-6")),
    Upload(listOf(
        "M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4",
        "m17 8-5-5-5 5",
        "M12 3v12"
    )),
    Download(listOf(
        "M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4",
        "m7 10 5 5 5-5",
        "M12 15V3"
    )),
    Cloud(listOf("M17.5 19H9a7 7 0 1 1 6.71-9h1.79a4.5 4.5 0 1 1 0 9")),
    CloudOff(listOf(
        "M10.94 5.274A7 7 0 0 1 15.71 10h1.79a4.5 4.5 0 0 1 4.222 6.057",
        "M18.796 18.81A4.5 4.5 0 0 1 17.5 19H9A7 7 0 0 1 5.79 5.78",
        "m2 2 20 20"
    )),
    PenLine(listOf(
        "M13 21h8",
        "M21.174 6.812a1 1 0 0 0-3.986-3.987L3.842 16.174a2 2 0 0 0-.5.83l-1.321 4.352a.5.5 0 0 0 .623.622l4.353-1.32a2 2 0 0 0 .83-.497z"
    )),
    Candlestick(listOf(
        "M9 5v4",
        "M8 9h2a1 1 0 0 1 1 1v4a1 1 0 0 1 -1 1h-2a1 1 0 0 1 -1 -1v-4a1 1 0 0 1 1 -1z",
        "M9 15v2",
        "M17 3v2",
        "M16 5h2a1 1 0 0 1 1 1v6a1 1 0 0 1 -1 1h-2a1 1 0 0 1 -1 -1v-6a1 1 0 0 1 1 -1z",
        "M17 13v3",
        "M3 3v16a2 2 0 0 0 2 2h16"
    )),
    Building(listOf(
        "M10 12h4", "M10 8h4",
        "M14 21v-3a2 2 0 0 0-4 0v3",
        "M6 10H4a2 2 0 0 0-2 2v7a2 2 0 0 0 2 2h16a2 2 0 0 0 2-2V9a2 2 0 0 0-2-2h-2",
        "M6 21V5a2 2 0 0 1 2-2h8a2 2 0 0 1 2 2v16"
    )),
    FolderPlus(listOf(
        "M12 10v6", "M9 13h6",
        "M20 20a2 2 0 0 0 2-2V8a2 2 0 0 0-2-2h-7.9a2 2 0 0 1-1.69-.9L9.6 3.9A2 2 0 0 0 7.93 3H4a2 2 0 0 0-2 2v13a2 2 0 0 0 2 2Z"
    )),
    Close(listOf("M18 6 6 18", "m6 6 12 12")),
    Info(listOf(
        "M2 12a10 10 0 1 0 20 0a10 10 0 1 0 -20 0",
        "M12 16v-4",
        "M12 8h.01"
    )),
    Warn(listOf(
        "m21.73 18-8-14a2 2 0 0 0-3.48 0l-8 14A2 2 0 0 0 4 21h16a2 2 0 0 0 1.73-3",
        "M12 9v4",
        "M12 17h.01"
    )),
    Error(listOf(
        "M2 12a10 10 0 1 0 20 0a10 10 0 1 0 -20 0",
        "M12 8L12 12",
        "M12 16L12.01 16"
    ));

    fun toImageVector(strokeWidth: Float): ImageVector {
        val builder = ImageVector.Builder(
            name = "Vestio_${name}_$strokeWidth",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f
        )
        paths.forEach { d ->
            builder.addPath(
                pathData = addPathNodes(d),
                stroke = SolidColor(Color.White),
                strokeLineWidth = strokeWidth,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            )
        }
        return builder.build()
    }
}

@Composable
internal fun AppIcon(
    icon: VestioIcon,
    modifier: Modifier = Modifier,
    tier: IconTier = IconTier.Sm,
    size: Dp = tier.size,
    strokeWidth: Float = tier.strokeWidth,
    tint: Color = LocalContentColor.current,
    contentDescription: String? = null
) {
    val vector = remember(icon, strokeWidth) { icon.toImageVector(strokeWidth) }
    Icon(
        imageVector = vector,
        contentDescription = contentDescription,
        tint = tint,
        modifier = modifier.size(size)
    )
}

@Composable
internal fun BrandMark(compact: Boolean = false, modifier: Modifier = Modifier) {
    val boxSize = if (compact) 28.dp else 36.dp
    val corner = if (compact) 8.dp else 11.dp
    val glyphSize = if (compact) 17.dp else 21.dp
    val bg = MaterialTheme.colorScheme.primary
    val fg = MaterialTheme.colorScheme.onPrimary
    Box(
        modifier = modifier
            .size(boxSize)
            .clip(RoundedCornerShape(corner))
            .background(bg),
        contentAlignment = Alignment.Center
    ) {
        Canvas(Modifier.size(glyphSize)) {
            val u = size.width / 24f
            val mainPath = Path().apply {
                moveTo(4.8f * u, 8.2f * u)
                lineTo(10.6f * u, 18.4f * u)
                lineTo(19.2f * u, 5.8f * u)
            }
            val capPath = Path().apply {
                moveTo(15.0f * u, 5.8f * u)
                lineTo(19.2f * u, 5.8f * u)
                lineTo(19.2f * u, 10.0f * u)
            }
            val mainStroke = Stroke(width = 2.25f * u, cap = StrokeCap.Round, join = StrokeJoin.Round)
            drawPath(mainPath, fg, style = mainStroke)
            drawPath(capPath, fg, style = mainStroke)
            drawLine(
                color = fg.copy(alpha = 0.74f),
                start = Offset(8.0f * u, 8.2f * u),
                end = Offset(11.8f * u, 8.2f * u),
                strokeWidth = 1.95f * u,
                cap = StrokeCap.Round
            )
            drawLine(
                color = fg.copy(alpha = 0.74f),
                start = Offset(9.3f * u, 11.6f * u),
                end = Offset(12.1f * u, 11.6f * u),
                strokeWidth = 1.95f * u,
                cap = StrokeCap.Round
            )
        }
    }
}
