package com.zinccast.app.core

import com.zinccast.core.EngineEvent
import com.zinccast.core.ZincEngine
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/**
 * Exposes engine events as a cold [Flow].
 *
 * Each collection creates its own Rust subscription. Cancelling the collector, for example
 * when the lifecycle scope stops, cancels the pending `next()` call. That drops the Rust
 * future, and the `finally` block unsubscribes and releases the native handle. The flow
 * completes normally when the engine shuts down.
 *
 * Delivery guarantees (from the Rust core): per-producer ordering, no blocking of producers,
 * and an `EventsDropped` event if this collector falls behind the bounded queue.
 */
fun ZincEngine.events(): Flow<EngineEvent> = flow {
    val stream = subscribe()
    try {
        while (true) {
            val event = stream.next() ?: break
            emit(event)
        }
    } finally {
        stream.unsubscribe()
        stream.close() // releases the native object
    }
}
