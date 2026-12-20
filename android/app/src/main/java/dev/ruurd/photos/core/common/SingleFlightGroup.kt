package dev.ruurd.photos.core.common

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Runs at most one [producer] per key at a time: callers that arrive while a load is running await
 * the same [Deferred] instead of starting a second one. The load is cancelled once its last waiter
 * leaves or [clear] is called.
 *
 * `isCurrent` returns `false` if [clear] ran since the load was started, allowing the producer to
 * discard stale results before writing them to a cache.
 */
class SingleFlightGroup<K : Any, V>(
    private val scope: CoroutineScope,
    private val dispatcher: CoroutineDispatcher,
) {
    private val generationCounter = AtomicLong(0L)
    private val inFlight = ConcurrentHashMap<K, Entry<V>>()

    /** Result of the shared load, or `null` when it failed or was cancelled. */
    suspend fun load(
        key: K,
        producer: suspend (key: K, isCurrent: () -> Boolean) -> V,
    ): V? {
        val expectedGeneration = generationCounter.get()
        val isCurrent = { generationCounter.get() == expectedGeneration }
        var createdEntry: Entry<V>? = null
        val entry = inFlight.compute(key) { id, existing ->
            val active = existing?.takeIf {
                it.generation == expectedGeneration && !it.job.isCancelled && !it.job.isCompleted
            } ?: Entry(
                generation = expectedGeneration,
                job = scope.async(dispatcher, start = CoroutineStart.LAZY) {
                    producer(id, isCurrent)
                },
            ).also { created ->
                createdEntry = created
            }
            active.waiters.incrementAndGet()
            active
        }!!

        // Attach outside compute(): if `scope` is already cancelled, invokeOnCompletion runs
        // synchronously and removing from the same ConcurrentHashMap bin inside compute() throws.
        createdEntry?.let { created ->
            created.job.invokeOnCompletion { inFlight.remove(key, created) }
        }

        return try {
            entry.job.await()
        } catch (_: CancellationException) {
            // Only rethrow if this caller's own coroutine was cancelled; a cancelled shared load
            // returns null without cancelling unrelated callers.
            currentCoroutineContext().ensureActive()
            null
        } finally {
            var shouldCancel = false
            var decremented = false
            // Decrement and remove atomically under the bin lock so a concurrent caller cannot join
            // `entry` right before a departing waiter cancels its job.
            inFlight.computeIfPresent(key) { _, current ->
                if (current === entry) {
                    decremented = true
                    if (current.waiters.decrementAndGet() <= 0) {
                        shouldCancel = true
                        null
                    } else {
                        current
                    }
                } else {
                    current
                }
            }
            if (!decremented && entry.waiters.decrementAndGet() <= 0) {
                shouldCancel = true
            }
            if (shouldCancel) {
                entry.job.cancel()
            }
        }
    }

    /** Cancels the load for [key], if one is running. */
    fun cancel(key: K) {
        inFlight.remove(key)?.job?.cancel()
    }

    /** Cancels every running load whose key matches [predicate]. */
    fun cancelIf(predicate: (K) -> Boolean) {
        for (key in inFlight.keys.toList()) {
            if (predicate(key)) {
                inFlight.remove(key)?.job?.cancel()
            }
        }
    }

    /** Cancels every running load and invalidates results produced from now on. */
    fun clear() {
        generationCounter.incrementAndGet()
        val pending = inFlight.values.toList()
        inFlight.clear()
        pending.forEach { it.job.cancel() }
    }

    private class Entry<V>(
        val generation: Long,
        val job: Deferred<V>,
    ) {
        val waiters = AtomicInteger(0)
    }
}
