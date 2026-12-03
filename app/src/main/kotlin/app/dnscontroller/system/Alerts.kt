package app.dnscontroller.system

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import app.dnscontroller.R
import app.dnscontroller.ui.MainActivity

/** One quiet notification when protection stays broken. Cleared when it recovers. Local only. */
class Alerts(private val ctx: Context) {
    private val nm = ctx.getSystemService(NotificationManager::class.java)
    private val channel = "dns_failure"

    fun canPost() = Build.VERSION.SDK_INT < 33 || ctx.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    fun show(kind: StatusKind) {
        if (!canPost()) return
        nm.createNotificationChannel(NotificationChannel(channel, "DNS problems", NotificationManager.IMPORTANCE_DEFAULT))
        val (title, text) = when (kind) {
            StatusKind.PERMISSION_MISSING -> "DNS Controller lost its permission" to "Tap to set it up again."
            else -> "DNS protection isn't working" to "Private DNS can't reach its server. Tap to check."
        }
        val pi = PendingIntent.getActivity(ctx, 3, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        nm.notify(ID, android.app.Notification.Builder(ctx, channel).setSmallIcon(R.drawable.ic_tile).setContentTitle(title).setContentText(text)
            .setContentIntent(pi).setAutoCancel(true).build())
    }

    fun clear() = nm.cancel(ID)
    private companion object { const val ID = 41 }
}
