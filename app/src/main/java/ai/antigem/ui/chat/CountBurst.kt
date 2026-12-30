package ai.antigem.ui.chat

internal data class CountBurst(val count: Int, val delta: Int = 0, val until: Long = 0) {
    fun observe(next: Int, now: Long): CountBurst {
        if (next < count) return CountBurst(next)
        val pending = now < until
        if (next == count) return if (pending) this else CountBurst(count)
        return CountBurst(next, next - count + if (pending) delta else 0, now + WINDOW_MS)
    }

    companion object {
        const val WINDOW_MS = 600L
    }
}
