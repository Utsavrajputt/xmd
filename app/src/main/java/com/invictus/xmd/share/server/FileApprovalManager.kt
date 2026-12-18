package com.invictus.xmd.share.server

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

/**
 * "May this file be saved?" prompts, used when Direct save is off. Separate from [ApprovalManager],
 * which decides who may connect at all. Each file asks once; no answer within the timeout ends the request.
 */
class FileApprovalManager(
    private val timeoutMs: Long = 60_000,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) {
    enum class Verdict { ACCEPTED, REJECTED, TIMEOUT }
    data class Request(val id: String, val ip: String, val name: String, val size: Long)

    private class Entry(val request: Request) { val result = CompletableDeferred<Verdict>() }

    private val lock = Any()
    private val entries = LinkedHashMap<String, Entry>()
    private val _pending = MutableStateFlow<List<Request>>(emptyList())
    /** Files waiting for the owner's answer, oldest first. */
    val pending: StateFlow<List<Request>> = _pending.asStateFlow()

    /** [size] is 0 when the sender did not announce one. Suspends until answered or timed out. */
    suspend fun await(ip: String, name: String, size: Long): Verdict {
        val e = Entry(Request(newId(), ip, name, size))
        synchronized(lock) { entries[e.request.id] = e; publish() }
        try {
            val verdict = withTimeoutOrNull(timeoutMs) { e.result.await() }
            if (verdict != null) return verdict
            synchronized(lock) {
                entries.remove(e.request.id)
                e.result.complete(Verdict.TIMEOUT)
                publish()
            }
            return e.result.await()
        } finally {
            // Cancelled (client went away) or finished: never leave a stale prompt behind.
            synchronized(lock) { if (entries.remove(e.request.id) != null) publish() }
        }
    }

    fun accept(id: String) = answer(id, Verdict.ACCEPTED)
    fun reject(id: String) = answer(id, Verdict.REJECTED)

    private fun answer(id: String, verdict: Verdict) {
        synchronized(lock) {
            entries.remove(id)?.result?.complete(verdict)
            publish()
        }
    }

    /** Server stopped: reject whatever is still waiting. */
    fun clear() {
        synchronized(lock) {
            entries.values.forEach { it.result.complete(Verdict.REJECTED) }
            entries.clear()
            publish()
        }
    }

    private fun publish() {
        _pending.value = entries.values.map { it.request }
    }
}
