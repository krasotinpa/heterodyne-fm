package fm.heterodyne.bench

import java.util.concurrent.atomic.AtomicReference

internal class BenchTicket(val key: String) {
    private enum class State { READY, IN_FLIGHT, CANCELLED }
    private val state = AtomicReference(State.READY)
    val active: Boolean get() = state.get() != State.CANCELLED

    // Invalidation can arrive while Android answers presence/permission queries.
    // Only the successful transition after those queries admits one operation.
    fun admit(current: () -> Boolean): Boolean =
        state.get() == State.READY && current() && state.compareAndSet(State.READY, State.IN_FLIGHT)

    fun returned() { state.compareAndSet(State.IN_FLIGHT, State.READY) }
    fun cancel() { state.set(State.CANCELLED) }
}

// Mutated on the UI thread. A detached generation cannot authorize a returned device.
internal class BenchBinding {
    var armed = false
        private set
    var selected: String? = null
        private set
    private var running: BenchTicket? = null

    fun arm(family: List<String>): Boolean {
        clear()
        armed = family.isEmpty()
        return armed
    }

    fun select(family: List<String>, matching: Boolean): Boolean {
        if (!armed) return false
        armed = false
        selected = family.singleOrNull()?.takeIf { matching }
        return selected != null
    }

    fun take(family: List<String>, authorized: Boolean): BenchTicket? {
        val key = selected
        selected = null
        armed = false
        if (key == null || !authorized || family.singleOrNull() != key) return null
        return BenchTicket(key).also { running = it }
    }

    fun detached(key: String) {
        if (key == selected || key == running?.key) clear()
    }

    fun clear() {
        running?.cancel()
        running = null
        selected = null
        armed = false
    }
}
