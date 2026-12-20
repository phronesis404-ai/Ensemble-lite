/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.di

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class SpotifyQueueReplaceTest {
    @Test
    fun replaceExistingWithNextUsesAddToQueueInOrderAfterClear() = runBlocking {
        val ops = mutableListOf<String>()
        val added = SpotifyQueueReplace.apply(
            batches = listOf(listOf("t1", "t2"), listOf("t3")),
            next = true,
            replaceExisting = true,
            clearQueue = { ops += "clear" },
            addToQueue = { ops += "add:${it.joinToString(",")}" },
            playNext = { ops += "next:${it.joinToString(",")}" },
            awaitQueueChange = { ops += "await" },
        )
        assertEquals(3, added)
        assertEquals(listOf("clear", "add:t1,t2", "add:t3"), ops)
    }

    @Test
    fun replaceExistingFallsBackToPlayNextWhenClearFails() = runBlocking {
        val ops = mutableListOf<String>()
        var clearFailed = false
        val added = SpotifyQueueReplace.apply(
            batches = listOf(listOf("t1", "t2"), listOf("t3")),
            next = true,
            replaceExisting = true,
            clearQueue = { error("clear refused") },
            addToQueue = { ops += "add:${it.joinToString(",")}" },
            playNext = { ops += "next:${it.joinToString(",")}" },
            awaitQueueChange = { ops += "await" },
            onClearFailed = { clearFailed = true },
        )
        assertEquals(true, clearFailed)
        assertEquals(3, added)
        assertEquals(listOf("next:t3", "await", "next:t1,t2"), ops)
    }

    @Test
    fun returnsOnlyBatchesAcceptedWhenQueueEditThrows() = runBlocking {
        var editFailed = false
        val added = SpotifyQueueReplace.apply(
            batches = listOf(listOf("t1", "t2"), listOf("t3", "t4")),
            next = true,
            replaceExisting = true,
            clearQueue = {},
            addToQueue = { batch ->
                if ("t3" in batch) error("no such device")
            },
            playNext = {},
            awaitQueueChange = {},
            onEditFailed = { editFailed = true },
        )
        assertEquals(true, editFailed)
        assertEquals(2, added)
    }

    @Test
    fun nonReplaceNextKeepsReversePlayNextOrderWithAwaitBetweenBatches() = runBlocking {
        val ops = mutableListOf<String>()
        val added = SpotifyQueueReplace.apply(
            batches = listOf(listOf("t1", "t2"), listOf("t3")),
            next = true,
            replaceExisting = false,
            clearQueue = { ops += "clear" },
            addToQueue = { ops += "add:${it.joinToString(",")}" },
            playNext = { ops += "next:${it.joinToString(",")}" },
            awaitQueueChange = { ops += "await" },
        )
        assertEquals(3, added)
        assertEquals(listOf("next:t3", "await", "next:t1,t2"), ops)
    }

    @Test
    fun returnsZeroWithoutCallingClearOrInsertWhenEmpty() = runBlocking {
        val ops = mutableListOf<String>()
        val added = SpotifyQueueReplace.apply(
            batches = emptyList(),
            next = true,
            replaceExisting = true,
            clearQueue = { ops += "clear" },
            addToQueue = { ops += "add" },
            playNext = { ops += "next" },
            awaitQueueChange = { ops += "await" },
        )
        assertEquals(0, added)
        assertEquals(emptyList<String>(), ops)
    }
}
