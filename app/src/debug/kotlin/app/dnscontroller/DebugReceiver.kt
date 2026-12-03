package app.dnscontroller

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.dnscontroller.core.OperatingMode
import kotlinx.coroutines.*

/** adb shell am broadcast -n app.dnscontroller/.DebugReceiver --es mode BYPASS --el seconds 60 */
class DebugReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val app = c.applicationContext as DnsApp
        val pr = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                val mode = OperatingMode.valueOf(i.getStringExtra("mode") ?: "AUTOMATIC")
                val sec = i.getLongExtra("seconds", 0)
                app.coordinator.setMode(mode, if (sec > 0) sec * 1000 else null)
            } finally { pr.finish() }
        }
    }
}
