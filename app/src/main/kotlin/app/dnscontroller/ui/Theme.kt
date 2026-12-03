package app.dnscontroller.ui

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import app.dnscontroller.system.StatusKind

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val ctx = LocalContext.current
    val scheme = if (Build.VERSION.SDK_INT >= 31) (if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx))
    else if (dark) darkColorScheme() else lightColorScheme()
    MaterialTheme(colorScheme = scheme, content = content)
}

/** Fixed, distinct colours (plus an icon and a word) for each state; never colour alone. */
fun StatusKind.color(dark: Boolean): Color = when (this) {
    StatusKind.PROTECTED -> if (dark) Color(0xFF2E7D32) else Color(0xFF1B5E20)
    StatusKind.PROTECTED_UNVERIFIED -> if (dark) Color(0xFF6D6D2E) else Color(0xFF7A6A00)
    StatusKind.BYPASSED -> if (dark) Color(0xFFB26A00) else Color(0xFF9A5B00)
    StatusKind.TRUSTED_WIFI -> if (dark) Color(0xFF1565C0) else Color(0xFF0D47A1)
    StatusKind.VPN_DETECTED -> if (dark) Color(0xFF7B1FA2) else Color(0xFF4A148C)
    StatusKind.PERMISSION_MISSING -> if (dark) Color(0xFFC62828) else Color(0xFFB71C1C)
    StatusKind.DNS_FAILURE -> if (dark) Color(0xFF8E2424) else Color(0xFF5D0000)
    StatusKind.DISABLED, StatusKind.UNMANAGED -> if (dark) Color(0xFF546E7A) else Color(0xFF37474F)
}
