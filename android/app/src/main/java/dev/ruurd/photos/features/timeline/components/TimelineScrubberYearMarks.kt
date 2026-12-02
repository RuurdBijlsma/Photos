package dev.ruurd.photos.features.timeline.components

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

internal data class PlacedYearMark(
    val top: Float,
    val height: Float,
)

@Immutable
internal data class MeasuredYearMark(
    val year: Int,
    val fraction: Float,
    val textLayout: TextLayoutResult,
    val activeTextLayout: TextLayoutResult,
)

/**
 * Selects which year marks to show while reserving the oldest year (last in list) so intermediate
 * recent-ish years (e.g. 2005) never hide the oldest year in the library (e.g. 1997).
 */
internal fun selectVisibleYearMarkIndices(
    marks: List<PlacedYearMark>,
    gap: Float,
): List<Int> {
    if (marks.isEmpty()) return emptyList()
    if (marks.size == 1) return listOf(0)

    val first = marks.first()
    val lastIndex = marks.lastIndex
    val last = marks[lastIndex]

    val firstBottom = first.top + first.height
    if (last.top < firstBottom + gap) {
        return listOf(0)
    }

    val selected = ArrayList<Int>(marks.size)
    selected.add(0)
    var previousBottom = firstBottom

    for (i in 1 until lastIndex) {
        val mark = marks[i]
        if (mark.top >= previousBottom + gap && mark.top + mark.height + gap <= last.top) {
            selected.add(i)
            previousBottom = mark.top + mark.height
        }
    }

    selected.add(lastIndex)
    return selected
}

/** Small opaque pills left of the thumb, keeping both ends of the year range visible. */
internal fun DrawScope.drawYearPills(
    marks: List<MeasuredYearMark>,
    activeYear: Int?,
    rightEdge: Float,
    pillColor: Color,
    activePillColor: Color,
    paddingX: Float,
    paddingY: Float,
    gap: Float,
    leadingFractionOffset: Float = 0f,
) {
    if (marks.isEmpty()) return

    val clampedOffset = leadingFractionOffset.coerceIn(0f, 1f)
    val placed = marks.map { mark ->
        val isActive = mark.year == activeYear
        val text = if (isActive) mark.activeTextLayout else mark.textLayout
        val pillHeight = text.size.height + paddingY * 2
        val adjustedFraction =
            (clampedOffset + mark.fraction * (1f - clampedOffset)).coerceIn(0f, 1f)
        val pillTop = (size.height * adjustedFraction - pillHeight / 2f)
            .coerceIn(0f, (size.height - pillHeight).coerceAtLeast(0f))
        PlacedYearMark(top = pillTop, height = pillHeight)
    }

    val visibleIndices = selectVisibleYearMarkIndices(placed, gap)
    for (i in visibleIndices) {
        val mark = marks[i]
        val placement = placed[i]
        val isActive = mark.year == activeYear
        val text = if (isActive) mark.activeTextLayout else mark.textLayout
        val pillWidth = text.size.width + paddingX * 2
        val left = rightEdge - pillWidth

        drawRoundRect(
            color = if (isActive) activePillColor else pillColor,
            topLeft = Offset(left, placement.top),
            size = Size(pillWidth, placement.height),
            cornerRadius = CornerRadius(placement.height / 2f),
        )
        drawText(
            textLayoutResult = text,
            topLeft = Offset(left + paddingX, placement.top + paddingY),
        )
    }
}

internal fun yearLabelStyle(color: Color) = TextStyle(
    fontSize = 12.sp,
    fontWeight = FontWeight.SemiBold,
    color = color,
)
