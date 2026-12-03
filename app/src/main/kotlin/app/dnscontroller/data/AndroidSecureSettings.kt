package app.dnscontroller.data

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import app.dnscontroller.core.SecureSettings

class AndroidSecureSettings(private val ctx: Context) : SecureSettings {
    override fun hasPermission() =
        ctx.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED
    override fun get(key: String): String? = Settings.Global.getString(ctx.contentResolver, key)
    override fun put(key: String, value: String?) {
        if (!Settings.Global.putString(ctx.contentResolver, key, value)) throw IllegalStateException("write refused")
    }
}
