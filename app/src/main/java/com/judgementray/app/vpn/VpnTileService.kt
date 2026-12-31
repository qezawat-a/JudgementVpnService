package com.judgementray.app.vpn

import android.app.PendingIntent
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import com.judgementray.app.MainActivity
import com.judgementray.app.R
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest
import javax.inject.Inject

/** Quick Settings tile: one tap connects (smart connect) or disconnects. */
@AndroidEntryPoint
class VpnTileService : TileService() {

    @Inject lateinit var connection: ConnectionManager

    private var scope: CoroutineScope? = null

    override fun onStartListening() {
        super.onStartListening()
        val s = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        scope = s
        s.launch {
            VpnState.phase.collectLatest { render(it) }
        }
    }

    override fun onStopListening() {
        scope?.cancel(); scope = null
        super.onStopListening()
    }

    private fun render(phase: ConnectionPhase) {
        val tile = qsTile ?: return
        tile.icon = Icon.createWithResource(this, R.drawable.ic_stat_vpn)
        tile.label = getString(R.string.tile_label)
        tile.state = when (phase) {
            ConnectionPhase.CONNECTED -> Tile.STATE_ACTIVE
            ConnectionPhase.CONNECTING -> Tile.STATE_ACTIVE
            ConnectionPhase.DISCONNECTED -> Tile.STATE_INACTIVE
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = when (phase) {
                ConnectionPhase.CONNECTED -> VpnState.currentNode.value ?: getString(R.string.status_connected)
                ConnectionPhase.CONNECTING -> getString(R.string.status_connecting)
                ConnectionPhase.DISCONNECTED -> getString(R.string.connect)
            }
        }
        tile.updateTile()
    }

    override fun onClick() {
        super.onClick()
        if (VpnState.phase.value != ConnectionPhase.DISCONNECTED) {
            connection.disconnect()
            return
        }
        if (connection.needsPermission()) {
            openApp()
            return
        }
        CoroutineScope(SupervisorJob() + Dispatchers.Main).launch {
            runCatching { connection.connect() }.onFailure {
                Toast.makeText(this@VpnTileService, it.message ?: "Connect failed", Toast.LENGTH_LONG).show()
            }
        }
    }

    /** VPN permission must be granted from an Activity the first time. */
    @Suppress("DEPRECATION")
    private fun openApp() {
        val intent = Intent(this, MainActivity::class.java)
            .setAction(MainActivity.ACTION_CONNECT)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(
                PendingIntent.getActivity(this, 7, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            )
        } else {
            startActivityAndCollapse(intent)
        }
    }
}
