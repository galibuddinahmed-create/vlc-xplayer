package com.vlcxplayer.app.ui.library

/** One FIFO for every entry point. Only the ViewModel's main dispatcher edits this queue. */
internal class VaultImportQueue<T> {
    private val batches = ArrayDeque<T>()
    val size: Int get() = batches.size
    val isEmpty: Boolean get() = batches.isEmpty()

    fun offer(batch: T, fileCount: Int, outstandingResults: Int): Boolean {
        if (fileCount !in 1..200 || batches.size >= 20 || batches.size + outstandingResults >= 59) return false
        batches.addLast(batch)
        return true
    }

    fun next(): T? = batches.removeFirstOrNull()
    fun clear() = batches.clear()
}
