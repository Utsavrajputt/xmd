package com.invictus.xmd.share.server

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull

/**
 * "Who may connect" gate. One pending approval per IP: every request from the same unknown
 * IP waits on the same decision (fix 2). A decision never arriving ends in [Verdict.TIMEOUT]
 * for all of them and the IP is treated as denied for a short while.
 */
class ApprovalManager(
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val timeoutMs: Long = 60_000,
    private val approvalTtlMs: Long = 60L * 60_000,
    private val denyMs: Long = 30_000,
) {
    enum class Verdict { ALLOWED, DENIED, TIMEOUT }
    data class Approved(val ip: String, val expiresAt: Long)

    private class Pending { val result = CompletableDeferred<Verdict>(); var waiters = 0 }

    private val lock = Any()
    private val pendingMap = LinkedHashMap<String, Pending>()
    private val approvedMap = LinkedHashMap<String, Long>()
    private val deniedMap = HashMap<String, Long>()
    private val blockedSet = LinkedHashSet<String>()

    private val _pending = MutableStateFlow<List<String>>(emptyList())
    private val _approved = MutableStateFlow<List<Approved>>(emptyList())
    private val _blocked = MutableStateFlow<List<String>>(emptyList())
    /** IPs currently waiting for the owner's decision, oldest first. */
    val pending: StateFlow<List<String>> = _pending.asStateFlow()
    /** IPs allowed right now (each with its expiry). */
    val approved: StateFlow<List<Approved>> = _approved.asStateFlow()
    /** IPs the owner blocked: refused at once, never prompted. Lasts until [unblock] or the server stops. */
    val blocked: StateFlow<List<String>> = _blocked.asStateFlow()

    suspend fun await(ip: String): Verdict {
        val p: Pending
        synchronized(lock) {
            if (ip in blockedSet) return Verdict.DENIED
            val now = clock()
            val until = approvedMap[ip]
            if (until != null) {
                if (until > now) return Verdict.ALLOWED
                approvedMap.remove(ip); publish()
            }
            val denied = deniedMap[ip]
            if (denied != null) {
                if (denied > now) return Verdict.DENIED
                deniedMap.remove(ip)
            }
            p = pendingMap.getOrPut(ip) { Pending() }
            p.waiters++
            publish()
        }
        try {
            val verdict = withTimeoutOrNull(timeoutMs) { p.result.await() }
            if (verdict != null) return verdict
            synchronized(lock) {
                if (pendingMap[ip] === p) {
                    pendingMap.remove(ip)
                    deniedMap[ip] = clock() + denyMs
                    p.result.complete(Verdict.TIMEOUT)
                    publish()
                }
            }
            return p.result.await()
        } finally {
            synchronized(lock) {
                p.waiters--
                // Everyone gave up (clients disconnected): drop the prompt instead of leaving it stale.
                if (p.waiters <= 0 && pendingMap[ip] === p && !p.result.isCompleted) {
                    pendingMap.remove(ip)
                    publish()
                }
            }
        }
    }

    fun allow(ip: String) {
        synchronized(lock) {
            approvedMap[ip] = clock() + approvalTtlMs
            deniedMap.remove(ip)
            pendingMap.remove(ip)?.result?.complete(Verdict.ALLOWED)
            publish()
        }
    }

    fun deny(ip: String) {
        synchronized(lock) {
            deniedMap[ip] = clock() + denyMs
            approvedMap.remove(ip)
            pendingMap.remove(ip)?.result?.complete(Verdict.DENIED)
            publish()
        }
    }

    /** Refuses [ip] from now on without asking again (also drops any approval or waiting prompt). */
    fun block(ip: String) {
        synchronized(lock) {
            blockedSet.add(ip)
            approvedMap.remove(ip); deniedMap.remove(ip)
            pendingMap.remove(ip)?.result?.complete(Verdict.DENIED)
            publish()
        }
    }

    fun unblock(ip: String) {
        synchronized(lock) { blockedSet.remove(ip); publish() }
    }

    /** Removes an approved device; its next request prompts again. */
    fun revoke(ip: String) {
        synchronized(lock) { approvedMap.remove(ip); publish() }
    }

    /** Drops expired approvals/denials; cheap, safe to call periodically. */
    fun prune() {
        synchronized(lock) { publish() }
    }

    /** Server stopped: forget everything and release anyone still waiting. */
    fun clear() {
        synchronized(lock) {
            pendingMap.values.forEach { it.result.complete(Verdict.DENIED) }
            pendingMap.clear(); approvedMap.clear(); deniedMap.clear(); blockedSet.clear()
            publish()
        }
    }

    private fun publish() {
        val now = clock()
        approvedMap.entries.removeIf { it.value <= now }
        deniedMap.entries.removeIf { it.value <= now }
        _pending.value = pendingMap.keys.toList()
        _approved.value = approvedMap.map { Approved(it.key, it.value) }
        _blocked.value = blockedSet.toList()
    }

}
