/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.di

import kotlinx.coroutines.CancellationException

/**
 * Executes a batched Spotify queue write and returns how many tracks were actually accepted.
 *
 * When [replaceExisting] is true and [clearQueue] succeeds, the queued section is empty, so
 * [addToQueue] in forward order places batches right after the current track without calling
 * [playNext] (which reads `queue.value?.queued?.firstOrNull()` and fails on a stale deleted row
 * before the page pushes the cleared queue back).
 */
internal object SpotifyQueueReplace {
    suspend fun apply(
        batches: List<List<String>>,
        next: Boolean,
        replaceExisting: Boolean,
        clearQueue: suspend () -> Unit,
        addToQueue: suspend (List<String>) -> Unit,
        playNext: suspend (List<String>) -> Unit,
        awaitQueueChange: suspend () -> Unit,
        onClearFailed: (Throwable) -> Unit = {},
        onEditFailed: (Throwable) -> Unit = {},
    ): Int {
        if (batches.isEmpty()) return 0
        val cleared = if (replaceExisting) {
            try {
                clearQueue()
                true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                onClearFailed(error)
                false
            }
        } else {
            false
        }
        var added = 0
        try {
            if (cleared || !next) {
                for (batch in batches) {
                    addToQueue(batch)
                    added += batch.size
                }
            } else {
                batches.asReversed().forEachIndexed { i, batch ->
                    playNext(batch)
                    added += batch.size
                    if (i < batches.lastIndex) awaitQueueChange()
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            onEditFailed(error)
        }
        return added
    }
}
