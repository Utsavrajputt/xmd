package com.invictus.xmd.share

import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import com.invictus.xmd.R
import com.invictus.xmd.share.server.ServerState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Quick Settings tile that starts/stops Wi-Fi Transfer (Phase 1 entry point until the Transfer screen exists). */
class TransferTileService : TileService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        job = scope.launch { FileServerService.state.collect { render(it) } }
    }

    override fun onStopListening() {
        job?.cancel(); job = null
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        try {
            when (FileServerService.state.value) {
                is ServerState.UserStopped, is ServerState.Error -> FileServerService.start(this)
                else -> FileServerService.stop(this)
            }
        } catch (e: Exception) {
            Toast.makeText(this, R.string.share_err_generic, Toast.LENGTH_LONG).show()
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun render(st: ServerState) {
        val tile = qsTile ?: return
        tile.state = if (st is ServerState.UserStopped || st is ServerState.Error) Tile.STATE_INACTIVE else Tile.STATE_ACTIVE
        if (Build.VERSION.SDK_INT >= 29) {
            tile.subtitle = when (st) {
                is ServerState.Running -> st.urls.firstOrNull()?.removePrefix("http://")
                is ServerState.AwaitNetwork -> getString(R.string.share_notif_waiting)
                is ServerState.Starting -> getString(R.string.share_notif_starting)
                else -> null
            }
        }
        tile.updateTile()
    }
}
