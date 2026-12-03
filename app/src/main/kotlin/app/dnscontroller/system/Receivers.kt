package app.dnscontroller.system

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.dnscontroller.DnsApp
import kotlinx.coroutines.*

private fun BroadcastReceiver.work(ctx: Context, evaluateNow: Boolean, register: Boolean) {
    val app = ctx.applicationContext as DnsApp
    val pr = goAsync()
    CoroutineScope(Dispatchers.Default).launch {
        try {
            withTimeout(8000) {
                if (register) app.coordinator.registerPersistent()
                if (evaluateNow) app.coordinator.evaluateNow() else app.coordinator.requestEvaluate().join()
            }
        } catch (e: Exception) { /* next trigger retries */ } finally { pr.finish() }
    }
}

/** Fired by the system on connectivity changes, also when our process is not running. */
class NetworkChangeReceiver : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) = work(c, false, false) }

/** Override expiry alarm: reevaluate now (the policy sees the expired timestamp and returns to automatic). */
class OverrideExpiryReceiver : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) = work(c, true, false) }

/** Reboot and app update: re-register the persistent callback, reschedule the expiry alarm, reevaluate. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action == Intent.ACTION_BOOT_COMPLETED || i.action == Intent.ACTION_MY_PACKAGE_REPLACED) work(c, true, true)
    }
}
