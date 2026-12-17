package com.TopMob.bookmt.presentation.reader.components

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextLayoutResult
import com.TopMob.bookmt.domain.model.ReadingMode
import com.TopMob.bookmt.presentation.reader.ReaderPage
import com.TopMob.bookmt.presentation.reader.lineDurations
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

internal data class GuidedLine(val pageStart: Int, val index: Int, val weight: Int)
private data class VisibleText(val lines: List<GuidedLine>, val last: Boolean, val first: Int)

private fun MutableList<GuidedLine>.addLines(start: Int, layout: TextLayoutResult, y: Int, bottom: Int) {
    val text = layout.layoutInput.text.text
    for (line in 0 until layout.lineCount) {
        if (y + layout.getLineBottom(line) > bottom + 0.5f) break
        if (y + layout.getLineBottom(line) <= 0f) continue
        val weight = text.substring(layout.getLineStart(line), layout.getLineEnd(line, visibleEnd = true))
            .trim().length
        if (weight > 0) add(GuidedLine(start, line, weight))
    }
}

@Composable
internal fun rememberGuidedLine(
    seconds: Int?, highlight: Boolean, mode: ReadingMode, pages: List<ReaderPage>, complete: Boolean,
    pager: PagerState, list: LazyListState, layouts: Map<Int, TextLayoutResult>,
    turn: (Int) -> Unit, finish: () -> Unit,
): State<GuidedLine?> {
    val line = remember(seconds, pages, highlight) { mutableStateOf<GuidedLine?>(null) }
    val latestTurn by rememberUpdatedState(turn)
    val latestFinish by rememberUpdatedState(finish)
    LaunchedEffect(line, complete, mode) {
        if (seconds == null) return@LaunchedEffect
        val interval = seconds * 1000L
        snapshotFlow {
            val lines = mutableListOf<GuidedLine>()
            if (mode == ReadingMode.PAGED) {
                if (pager.isScrollInProgress) return@snapshotFlow null
                val index = pager.settledPage
                val page = pages.getOrNull(index) ?: return@snapshotFlow null
                val layout = layouts[page.startOffset] ?: return@snapshotFlow null
                lines.addLines(page.startOffset, layout, 0, Int.MAX_VALUE)
                VisibleText(lines, index == pages.lastIndex, page.startOffset)
            } else {
                if (list.isScrollInProgress) return@snapshotFlow null
                val info = list.layoutInfo
                val items = info.visibleItemsInfo
                if (items.isEmpty()) return@snapshotFlow null
                val bottom = info.viewportEndOffset - info.afterContentPadding
                for (item in items) {
                    val page = pages.getOrNull(item.index) ?: return@snapshotFlow null
                    val layout = layouts[page.startOffset] ?: return@snapshotFlow null
                    lines.addLines(page.startOffset, layout, item.offset, bottom)
                }
                VisibleText(lines, !list.canScrollForward, items.first().index)
            }
        }.collectLatest { viewport ->
            if (viewport == null || (viewport.last && !complete)) return@collectLatest
            try {
                if (highlight && viewport.lines.isNotEmpty()) {
                    val durations = lineDurations(viewport.lines.map { it.weight }, interval)
                    viewport.lines.forEachIndexed { index, next ->
                        line.value = next
                        delay(durations[index])
                    }
                } else delay(interval)
                if (viewport.last) latestFinish() else latestTurn(1)
            } finally {
                line.value = null
            }
        }
    }
    return line
}

internal fun Modifier.guideLine(
    state: State<GuidedLine?>, start: Int, layouts: Map<Int, TextLayoutResult>, color: Color,
) = drawBehind {
    val line = state.value?.takeIf { it.pageStart == start } ?: return@drawBehind
    val layout = layouts[start] ?: return@drawBehind
    val i = line.index
    if (i >= layout.lineCount) return@drawBehind
    val top = layout.getLineTop(i)
    val left = layout.getLineLeft(i)
    drawRect(color, Offset(left, top), Size(layout.getLineRight(i) - left, layout.getLineBottom(i) - top))
}
