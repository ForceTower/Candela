package dev.forcetower.candela.data

import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat

/**
 * Android's local network permission (added with Android 16's local network protection): without
 * it, an app can't connect to addresses on the Wi-Fi network or send discovery broadcasts, so a
 * Plex server at home is only reachable through its internet address (slow for remuxes, or not at
 * all). Loopback is exempt, which is why adb-forwarded tests never needed it.
 */
object LocalNetworkAccess {
    const val PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"

    /** Whether this Android version has the permission (older ones allow local network access). */
    fun isRequired(context: Context): Boolean =
        runCatching { context.packageManager.getPermissionInfo(PERMISSION, 0) }.isSuccess

    fun isGranted(context: Context): Boolean =
        !isRequired(context) || ContextCompat.checkSelfPermission(context, PERMISSION) == PackageManager.PERMISSION_GRANTED
}
