/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.zeek

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.music.spotui.di.Haptics
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.immersive.lyrics.QueueDragMath
import sh.calvin.reorderable.ReorderableLazyListState
import sh.calvin.reorderable.rememberReorderableLazyListState

/** What a DJ queue list needs to draw and reorder its rows; shared by the Classic and Immersive screens. */
internal class DjQueueDrag(
    val displayRows: List<DjQueueRow>,
    val reorderState: ReorderableLazyListState,
    val draggingKey: String?,
    val onDragStarted: (String) -> Unit,
    val onDragStopped: (String) -> Unit,
)

/**
 * The upcoming-songs rows of the DJ queue and their drag-to-reorder behaviour, moved out of
 * `ZeekScreen` unchanged so the Immersive screen reorders exactly as the Classic one does.
 */
@Composable
internal fun rememberDjQueueDrag(listState: LazyListState, bottomPadding: Dp, djActive: Boolean): DjQueueDrag {
    val engineQueue by SongPlayer.engineQueue
    val baseRows = remember(engineQueue.queued, engineQueue.nextUp) {
        buildUpcomingDjRows(engineQueue.queued, engineQueue.nextUp, ZeekSetStore.MAX_SET_SIZE)
    }
    val overflowQueued = remember(engineQueue.queued, baseRows) {
        val shownCount = baseRows.count { it.queued }
        if (engineQueue.queued.size > shownCount) engineQueue.queued.drop(shownCount) else emptyList()
    }
    val overflowNext = remember(engineQueue.queued, engineQueue.nextUp, baseRows) {
        val shownNext = baseRows.count { !it.queued }
        if (engineQueue.nextUp.size > shownNext) engineQueue.nextUp.drop(shownNext) else emptyList()
    }

    var dragOrder by remember { mutableStateOf<List<String>?>(null) }
    var dragStartOrder by remember { mutableStateOf<List<String>>(emptyList()) }
    var dragStartRows by remember { mutableStateOf<Map<String, DjQueueRow>>(emptyMap()) }
    var dragRows by remember { mutableStateOf<Map<String, DjQueueRow>>(emptyMap()) }
    var draggingKey by remember { mutableStateOf<String?>(null) }

    val rowMap = remember(baseRows, dragOrder, dragRows) {
        if (dragOrder != null) dragRows else baseRows.associateBy { it.key }
    }
    val displayOrder = remember(baseRows, dragOrder) {
        dragOrder ?: baseRows.map { it.key }
    }
    val displayRows = remember(displayOrder, rowMap) {
        displayOrder.mapNotNull { rowMap[it] }
    }

    val reorderState = rememberReorderableLazyListState(
        listState,
        scrollThresholdPadding = PaddingValues(top = 8.dp, bottom = bottomPadding),
    ) { from, to ->
        val fromKey = from.key as? String ?: return@rememberReorderableLazyListState
        val toKey = to.key as? String ?: return@rememberReorderableLazyListState
        val currentOrder = dragOrder ?: baseRows.map { it.key }
        val known = if (dragOrder != null) dragRows else baseRows.associateBy { it.key }
        val fromRow = known[fromKey] ?: return@rememberReorderableLazyListState
        val toRow = known[toKey] ?: return@rememberReorderableLazyListState
        if (fromKey == toKey) return@rememberReorderableLazyListState
        // Keep Spotify section constraints when non-DJ nextUp items are present; standalone DJ rows stay in queued.
        val flatBefore = buildList {
            currentOrder.filter { known[it]?.queued == true }.forEach(::add)
            add(HEADING_SPLIT)
            currentOrder.filter { known[it]?.queued == false }.forEach(::add)
        }
        val canLeaveQueue = fromRow.item.provider == SongPlayer.LOCAL || known.values.all { it.queued }
        val canCross = canLeaveQueue || (!fromRow.queued && toRow.queued)
        val swapped = QueueDragMath.swap(
            order = flatBefore,
            from = fromKey,
            to = toKey,
            heading = HEADING_SPLIT,
            canLeaveQueue = canLeaveQueue,
        ) ?: return@rememberReorderableLazyListState
        val nextFlat = if (fromRow.queued != toRow.queued && canCross) {
            swapped.filter { it != HEADING_SPLIT }
        } else {
            val reordered = currentOrder.toMutableList()
            val fi = reordered.indexOf(fromKey)
            val ti = reordered.indexOf(toKey)
            if (fi < 0 || ti < 0) return@rememberReorderableLazyListState
            reordered.add(ti, reordered.removeAt(fi))
            reordered
        }
        // Update row membership when crossing the split so onDragStopped never snaps rows back.
        val updatedRows = if (fromRow.queued != toRow.queued && canCross) {
            val queuedKeys = QueueDragMath.queuedPart(swapped, HEADING_SPLIT).toSet()
            known.mapValues { (k, row) ->
                val isQueued = k in queuedKeys
                if (row.queued == isQueued) row else row.copy(queued = isQueued)
            }
        } else known
        dragRows = updatedRows
        dragOrder = nextFlat
        Haptics.tick()
    }

    val onDragStarted: (String) -> Unit = { key ->
        val start = baseRows.map { it.key }
        val snapshot = baseRows.associateBy { it.key }
        dragStartOrder = start
        dragStartRows = snapshot
        dragRows = snapshot
        dragOrder = start
        draggingKey = key
        Haptics.click()
    }

    val onDragStopped: (String) -> Unit = stop@{ key ->
        draggingKey = null
        val after = dragOrder ?: return@stop
        val start = dragStartOrder
        val known = dragRows
        val startRows = dragStartRows.ifEmpty { baseRows.associateBy { it.key } }
        dragOrder = null
        dragStartRows = emptyMap()
        if (start == after && start.all { startRows[it]?.queued == known[it]?.queued }) return@stop
        val row = known[key] ?: return@stop
        val startSplit = buildList {
            start.filter { startRows[it]?.queued == true }.forEach(::add)
            add(HEADING_SPLIT)
            start.filter { startRows[it]?.queued == false }.forEach(::add)
        }
        val afterSplit = buildList {
            after.filter { known[it]?.queued == true }.forEach(::add)
            add(HEADING_SPLIT)
            after.filter { known[it]?.queued == false }.forEach(::add)
        }
        val move = QueueDragMath.moveFor(startSplit, afterSplit, key, HEADING_SPLIT)
        val queuedNew = QueueDragMath.queuedPart(afterSplit, HEADING_SPLIT).mapNotNull { known[it]?.item }
        val nextNew = QueueDragMath.nextPart(afterSplit, HEADING_SPLIT).mapNotNull { known[it]?.item }
        SongPlayer.showQueueOrder(queuedNew + overflowQueued, nextNew + overflowNext)
        if (djActive) {
            ZeekSetStore.reorderTracks((queuedNew + nextNew).map { it.song })
        }
        when (move) {
            QueueDragMath.Move.None -> Unit
            is QueueDragMath.Move.IntoQueue -> {
                val target = move.target?.let { known[it]?.item }
                if (target == null) SongPlayer.moveToQueueFront(row.item)
                else SongPlayer.moveIntoQueue(row.item, target, move.after)
            }
            is QueueDragMath.Move.Beside -> {
                val target = known[move.target]?.item ?: return@stop
                SongPlayer.reorder(row.item, target, move.after)
            }
        }
    }
    return DjQueueDrag(displayRows, reorderState, draggingKey, onDragStarted, onDragStopped)
}
