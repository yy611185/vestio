package com.example.myapplication.ui

internal class DockScrollController {
    var collapsed = false
        private set
    private var distance = 0f

    fun reset() {
        distance = 0f
        collapsed = false
    }

    // Positive when moving deeper into the list. Small reversals cancel prior travel.
    fun scroll(dp: Float, atTop: Boolean = false, refreshing: Boolean = false): Boolean {
        if (atTop || refreshing) reset()
        else if (collapsed) {
            distance = (distance - dp).coerceAtLeast(0f)
            if (distance >= 16f) reset()
        } else {
            distance = (distance + dp).coerceAtLeast(0f)
            if (distance >= 32f) {
                distance = 0f
                collapsed = true
            }
        }
        return collapsed
    }
}

internal fun <T : Any> dockSlots(pages: List<T>, canRecord: Boolean): List<T?> =
    if (canRecord) pages.take(2) + listOf<T?>(null) + pages.drop(2) else pages
