package io.github.sarefo.blepageturner

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.core.content.ContextCompat

class TurnerTileService : TileService() {

    private val stateListener: (TurnerState.Snapshot) -> Unit = { snap ->
        applySnapshot(snap)
    }

    override fun onStartListening() {
        super.onStartListening()
        TurnerState.addListener(stateListener)
    }

    override fun onStopListening() {
        TurnerState.removeListener(stateListener)
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        if (TurnerState.snapshot.running) {
            setTileUi(active = false, subtitle = "Off")
            PageTurnerService.stop(this)
        } else {
            val hasBt = ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_ADVERTISE) ==
                PackageManager.PERMISSION_GRANTED &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) ==
                PackageManager.PERMISSION_GRANTED
            if (hasBt) {
                setTileUi(active = true, subtitle = "Starting…")
                PageTurnerService.start(this)
            } else {
                setTileUi(active = false, subtitle = "Open app")
            }
        }
    }

    private fun applySnapshot(snap: TurnerState.Snapshot) {
        val sub = when (snap.phase) {
            TurnerState.BlePhase.READY -> "Connected"
            TurnerState.BlePhase.CONNECTED -> "Subscribing…"
            TurnerState.BlePhase.ADVERTISING -> "Waiting…"
            TurnerState.BlePhase.ERROR -> "Error"
            TurnerState.BlePhase.STOPPED -> "Off"
        }
        setTileUi(active = snap.running, subtitle = sub)
    }

    private fun setTileUi(active: Boolean, subtitle: String) {
        val tile = qsTile ?: return
        tile.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = getString(R.string.tile_label)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = subtitle
        }
        tile.updateTile()
    }
}
