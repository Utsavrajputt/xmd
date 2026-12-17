package com.invictus.xmd.share.server

enum class ServerError { PORT_BUSY, STORAGE, OTHER }

sealed interface ServerState {
    data object Starting : ServerState
    /** Listening; [urls] are every reachable address (Wi-Fi and hotspot can both be present). */
    data class Running(val urls: List<String>) : ServerState
    /** Server is up but no Wi-Fi / hotspot address exists right now. */
    data object AwaitNetwork : ServerState
    data object UserStopped : ServerState
    data class Error(val kind: ServerError, val port: Int = 0) : ServerState
}
