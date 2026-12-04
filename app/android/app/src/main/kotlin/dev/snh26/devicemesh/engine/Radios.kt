package dev.snh26.devicemesh.engine

import android.Manifest
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.wifi.WifiManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat

/** Runtime permissions Nearby needs on this Android version (matches the manifest's min/maxSdkVersion ranges). */
fun nearbyRuntimePermissions(): List<String> = buildList {
    val sdk = Build.VERSION.SDK_INT
    if (sdk >= 31) {
        add(Manifest.permission.BLUETOOTH_SCAN)
        add(Manifest.permission.BLUETOOTH_ADVERTISE)
        add(Manifest.permission.BLUETOOTH_CONNECT)
    }
    if (sdk >= 33) add(Manifest.permission.NEARBY_WIFI_DEVICES)
    if (sdk <= 32) {
        add(Manifest.permission.ACCESS_COARSE_LOCATION)
        if (sdk >= 29) add(Manifest.permission.ACCESS_FINE_LOCATION)
    }
}

/**
 * Every runtime permission the app uses, grouped the way the user sees them. Only "nearby" is essential (no mesh
 * without it) and is asked at onboarding; notifications are recommended there; the rest are asked when a feature needs
 * them (mic: interpreter / sensing, camera: photos / sensing, sms + location: Relay) or from Settings > Permissions.
 * On Android 12 and older, location is part of "nearby" (Bluetooth scanning needs it there).
 */
fun permissionGroups(): Map<String, List<String>> = linkedMapOf(
    "nearby" to nearbyRuntimePermissions(),
    "notifications" to if (Build.VERSION.SDK_INT >= 33) listOf(Manifest.permission.POST_NOTIFICATIONS) else emptyList(),
    "microphone" to listOf(Manifest.permission.RECORD_AUDIO),
    "camera" to listOf(Manifest.permission.CAMERA),
    "sms" to listOf(Manifest.permission.SEND_SMS),
    "location" to listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
).filterValues { it.isNotEmpty() }

fun missing(ctx: Context, perms: List<String>) =
    perms.filter { ContextCompat.checkSelfPermission(ctx, it) != PackageManager.PERMISSION_GRANTED }

data class Radios(val bluetooth: Boolean, val wifi: Boolean, val location: Boolean)

/** We never switch radios on ourselves; the UI tells the user what to enable. */
fun radioState(ctx: Context): Radios {
    val bt = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter?.isEnabled == true
    @Suppress("DEPRECATION") // isWifiEnabled is still the simple way to read the toggle
    val wifi = (ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager).isWifiEnabled
    val loc = LocationManagerCompat.isLocationEnabled(ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager)
    return Radios(bt, wifi, loc)
}
