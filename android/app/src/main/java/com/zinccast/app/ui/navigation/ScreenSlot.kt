package com.zinccast.app.ui.navigation

/**
 * A destination built on first use (performance batch P1).
 *
 * Startup builds only what the first frame shows; the other destinations are built afterwards,
 * one per idle turn of the main thread ([buildNextPending]), or at once when something needs them
 * first. [get] always returns a ready value, so a caller that needs the screen stays correct.
 * Code on the startup path reads [value] / [ifBuilt] instead, so it never forces a build just to
 * push state that the screen picks up when it is built ([onBuilt] runs right after construction,
 * with [value] already set, and is where the owner wires the screen and catches it up).
 *
 * Main thread only.
 */
class ScreenSlot<T : Any>(
    private val create: () -> T,
    private val onBuilt: (T) -> Unit = {},
) {
    /** The built value, or null while the slot is still pending. */
    var value: T? = null
        private set

    private var building = false

    val isBuilt: Boolean get() = value != null

    /** The value, building it now if needed. */
    fun get(): T {
        value?.let { return it }
        check(!building) { "ScreenSlot: re-entrant build" }
        building = true
        try {
            val v = create()
            value = v
            try {
                onBuilt(v)
            } catch (t: Throwable) {
                // A half-wired screen must not count as built (it would show detached and blank).
                value = null
                throw t
            }
            return v
        } finally {
            building = false
        }
    }

    /** Runs [block] only when the value has been built; never builds it. */
    inline fun ifBuilt(block: (T) -> Unit) {
        value?.let(block)
    }

    companion object {
        /**
         * Where a newly built screen of stacking [order] goes among [childOrders] (the orders of
         * the screens already in the container, in child order): after every lower order, so the
         * stacking matches the declared order whatever order the screens are built in.
         */
        fun stackIndex(childOrders: List<Int>, order: Int): Int = childOrders.count { it < order }

        /**
         * Builds the first pending slot of [order] (if any). Returns true while slots remain
         * pending, so it can serve directly as a repeating idle step.
         */
        fun buildNextPending(order: List<ScreenSlot<*>>): Boolean {
            order.firstOrNull { !it.isBuilt }?.get()
            return order.any { !it.isBuilt }
        }
    }
}
