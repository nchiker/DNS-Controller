package app.dnscontroller.system

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.widget.RemoteViews
import app.dnscontroller.DnsApp
import app.dnscontroller.R
import app.dnscontroller.core.OperatingMode
import kotlinx.coroutines.*

/** Home-screen widget: shows the state, three buttons. Updated when the state changes, never on a timer. */
object DnsWidget {
    fun update(ctx: Context, st: Status) {
        val mgr = AppWidgetManager.getInstance(ctx)
        val ids = mgr.getAppWidgetIds(ComponentName(ctx, DnsWidgetProvider::class.java))
        if (ids.isEmpty()) return
        val kind = StatusKind.of(st)
        val until = st.override?.expiresAt?.let { android.text.format.DateFormat.getTimeFormat(ctx).format(java.util.Date(it)) }
        val v = RemoteViews(ctx.packageName, R.layout.widget_dns)
        v.setTextViewText(R.id.w_status, "DNS: " + kind.short + (until?.let { " · until $it" } ?: ""))
        v.setInt(R.id.w_status, "setTextColor", Color.WHITE)
        v.setOnClickPendingIntent(R.id.w_auto, action(ctx, OperatingMode.AUTOMATIC, 11))
        v.setOnClickPendingIntent(R.id.w_prot, action(ctx, OperatingMode.PROTECTED, 12))
        v.setOnClickPendingIntent(R.id.w_byp, action(ctx, OperatingMode.BYPASS, 13))
        mgr.updateAppWidget(ids, v)
    }

    private fun action(ctx: Context, m: OperatingMode, code: Int) = PendingIntent.getBroadcast(ctx, code,
        Intent(ctx, WidgetActionReceiver::class.java).putExtra("mode", m.name), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
}

class DnsWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, mgr: AppWidgetManager, ids: IntArray) {
        val c = (context.applicationContext as DnsApp).coordinator
        DnsWidget.update(context, c.status.value); c.requestEvaluate()
    }
}

class WidgetActionReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val app = c.applicationContext as DnsApp
        val mode = runCatching { OperatingMode.valueOf(i.getStringExtra("mode") ?: "") }.getOrNull() ?: return
        val pr = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                val dur = if (mode == OperatingMode.BYPASS) app.store.settingsNow().tileBypassMinutes * 60_000L else null
                withTimeout(8000) { app.coordinator.setMode(mode, dur) }
            } catch (e: Exception) { } finally { pr.finish() }
        }
    }
}
