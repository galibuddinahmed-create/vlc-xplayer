package com.vlcxplayer.app.player

// All calls run on the main thread. A retained Compose layout can outlive its native surface.
internal class VideoOutputBinding<T : Any>(
    private val connected: () -> Boolean,
    private val connect: (T) -> Unit,
    private val disconnect: () -> Unit
) {
    var layout: T? = null
    var visible = false
    private var bound: T? = null

    fun ensureAttached(): Boolean {
        val target = layout ?: return false
        if (!visible) return false
        if (bound === target && connected()) return true
        detach()
        // Clean up a partially initialized VLC helper even if attachViews throws.
        bound = target
        if (runCatching { connect(target); connected() }.getOrDefault(false)) return true
        detach()
        return false
    }

    fun detach() {
        if (bound == null) return
        bound = null
        runCatching { disconnect() }
    }
}
