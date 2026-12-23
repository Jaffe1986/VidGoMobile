package com.videotbd.core

/**
 * Snapshot undo, as the desktop Project (edit a copy, keep the before and after). Steps with the same
 * non-null merge key in a row become one step: dragging a slider or typing in a caption is one undo.
 */
class History<T>(initial: T, private val limit: Int = 200) {
    var present: T = initial
        private set
    private val past = ArrayDeque<Pair<T, String?>>()
    private val future = ArrayDeque<T>()
    private var lastMergeKey: String? = null

    val canUndo: Boolean get() = past.isNotEmpty()
    val canRedo: Boolean get() = future.isNotEmpty()

    fun push(next: T, mergeKey: String? = null) {
        if (next == present) return
        if (mergeKey == null || mergeKey != lastMergeKey || past.isEmpty()) {
            past.addLast(present to mergeKey)
            if (past.size > limit) past.removeFirst()
        }
        present = next
        future.clear()
        lastMergeKey = mergeKey
    }

    /** Replaces the present without an undo step (selection, playhead and other view state). */
    fun replace(next: T) {
        present = next
    }

    /** Ends merging, so the next push makes a new step even with the same key. */
    fun seal() {
        lastMergeKey = null
    }

    fun undo(): T? {
        val (prev, _) = past.removeLastOrNull() ?: return null
        future.addLast(present)
        present = prev
        lastMergeKey = null
        return present
    }

    fun redo(): T? {
        val next = future.removeLastOrNull() ?: return null
        past.addLast(present to null)
        present = next
        lastMergeKey = null
        return present
    }

    fun reset(value: T) {
        past.clear()
        future.clear()
        present = value
        lastMergeKey = null
    }
}
