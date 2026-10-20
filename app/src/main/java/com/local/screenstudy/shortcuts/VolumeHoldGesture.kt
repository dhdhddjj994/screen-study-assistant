package com.local.screenstudy.shortcuts

/** The original down/up always pass to Android; only repeats of a tracked press are filtered. */
class VolumeHoldGesture(val holdMillis: Long = 1_000L) {
    data class Press(val deviceId: Int, val downTime: Long)
    enum class Down(val consume: Boolean) { PASS(false), WATCH(false), FILTER_REPEAT(true) }
    enum class Release { PASS, NO_ACTION, SHORT_PRESS, LONG_PRESS }
    var press: Press? = null
        private set
    private var fired = false
    private var cancelled = false

    fun down(key: Press, repeat: Boolean, eligible: Boolean): Down {
        if(press == key) return Down.FILTER_REPEAT
        if(repeat || !eligible) return Down.PASS
        press = key
        fired = false
        cancelled = false
        return Down.WATCH
    }

    fun hold(key: Press, now: Long, eligible: Boolean): Boolean {
        if(press != key || cancelled || fired) return false
        if(!eligible) { cancel();return false }
        if(now - key.downTime < holdMillis) return false
        fired = true
        return true
    }

    fun up(key: Press, now: Long, eligible: Boolean, eventCancelled: Boolean): Release {
        if(press != key) return Release.PASS
        val result = when {
            cancelled || fired || !eligible || eventCancelled -> Release.NO_ACTION
            now - key.downTime >= holdMillis -> Release.LONG_PRESS
            else -> Release.SHORT_PRESS
        }
        reset()
        return result
    }

    fun cancel() { cancelled = true }
    fun reset() { press = null;fired = false;cancelled = false }
}
