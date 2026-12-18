package com.invictus.xmd.share.receive

import java.util.concurrent.ConcurrentHashMap

/** Cancel flags for uploads in flight, keyed by queue item id. The download queue's "cancel" lands here. */
object ReceiveRegistry {
    private val active = ConcurrentHashMap<String, Boolean>() // id -> cancelled

    fun register(id: String) { active[id] = false }
    fun unregister(id: String) { active.remove(id) }
    fun cancel(id: String) { active.computeIfPresent(id) { _, _ -> true } }
    fun cancelAll() { active.replaceAll { _, _ -> true } }
    fun isCancelled(id: String): Boolean = active[id] == true
}
