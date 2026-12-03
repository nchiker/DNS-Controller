package app.dnscontroller.system

import android.content.Intent
import android.graphics.drawable.Icon
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import app.dnscontroller.DnsApp
import app.dnscontroller.R
import app.dnscontroller.core.OperatingMode
import app.dnscontroller.ui.MainActivity
import kotlinx.coroutines.*

/** Tap cycles Automatic -> Protected -> Bypass -> Automatic. Shows the real system state, not just the chosen mode. */
class DnsTileService : TileService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val coordinator get() = (application as DnsApp).coordinator

    override fun onStartListening() { scope.launch { coordinator.evaluateNow(); render() } }
    override fun onStopListening() { scope.coroutineContext.cancelChildren() }

    override fun onClick() { if (isSecure) unlockAndRun { handleClick() } else handleClick() }

    private fun handleClick() {
        scope.launch {
            val st = coordinator.status.value
            if (!st.permission) { openApp(); return@launch }
            val cur = st.override?.mode ?: OperatingMode.AUTOMATIC
            val next = when (cur) { OperatingMode.AUTOMATIC -> OperatingMode.PROTECTED; OperatingMode.PROTECTED -> OperatingMode.BYPASS; else -> OperatingMode.AUTOMATIC }
            val dur = if (next == OperatingMode.BYPASS) st.settings.tileBypassMinutes * 60_000L else null
            coordinator.setMode(next, dur); render()
        }
    }

    @Suppress("DEPRECATION")
    private fun openApp() {
        val i = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (android.os.Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(android.app.PendingIntent.getActivity(this, 0, i, android.app.PendingIntent.FLAG_IMMUTABLE))
        else startActivityAndCollapse(i)
    }

    private fun render() {
        val t = qsTile ?: return
        val st = coordinator.status.value
        val label = StatusKind.of(st)
        t.icon = Icon.createWithResource(this, R.drawable.ic_tile)
        t.label = "DNS: " + label.short
        val until = st.override?.expiresAt?.let { android.text.format.DateFormat.getTimeFormat(this).format(java.util.Date(it)) }
        t.subtitle = if (until != null) "Until $until" else label.tileDetail
        // Active only when the system really matches what we want (or is intentionally unmanaged).
        t.state = if (!st.permission) Tile.STATE_UNAVAILABLE else if (label.healthy) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        t.updateTile()
    }
}
