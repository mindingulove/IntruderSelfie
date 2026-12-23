package com.tharunbirla.intruderselfie

internal enum class UnlockStatus(val label: String) {
    NOT_UNLOCKED("Not unlocked"), UNLOCKED("Unlocked"), FAILED("Failed attempt")
}

internal data class UnlockEvent(val time: Long, val status: UnlockStatus) {
    constructor(time: Long, unlocked: Boolean) :
        this(time, if (unlocked) UnlockStatus.UNLOCKED else UnlockStatus.FAILED)
    val unlocked get() = status == UnlockStatus.UNLOCKED
}

// Camera completion and lock-screen events can arrive in either order. One wake owns
// one frame and one outcome. No image is reused across screen-off boundaries.
internal class LockScreenCapture<T>(val wakeTime: Long) {
    val failures = mutableListOf<Long>()
    var outcome: UnlockEvent? = null
        private set
    var inFlight = false
    var triedAfterUnlock = false
    private var frame: T? = null
    private var delivered = false

    fun failed(at: Long) {
        if (outcome == null && at >= wakeTime) failures.add(at)
    }

    fun resolve(time: Long, unlocked: Boolean) {
        if (outcome != null) return
        outcome = when {
            unlocked -> UnlockEvent(time, UnlockStatus.UNLOCKED)
            failures.isNotEmpty() -> UnlockEvent(failures.last(), UnlockStatus.FAILED)
            else -> UnlockEvent(time, UnlockStatus.NOT_UNLOCKED)
        }
    }

    fun accept(value: T) {
        if (!delivered && frame == null) frame = value
    }

    fun needsFrame() = !delivered && frame == null && !inFlight &&
        (outcome == null || (outcome?.unlocked == true && !triedAfterUnlock))

    fun take(): Pair<UnlockEvent, T>? {
        val event = outcome ?: return null
        val image = frame ?: return null
        frame = null
        delivered = true
        return event to image
    }
}

internal class SelfieSelection<T : Any> {
    private val maxShots = 4
    var count = 0
        private set
    var original: T? = null
        private set
    var reason: String? = null
        private set

    // Only the original needs to stay in memory between retries.
    fun choose(frame: T, issue: String?, canRetry: Boolean): T? {
        count++
        if (issue == null) return frame
        if (!canRetry || count >= maxShots) return original ?: frame
        if (original == null) {
            original = frame
            reason = issue
        }
        return null
    }
}
