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
 * Nice to have, not required: without notifications the foreground-service notification is hidden; without the mic
 * this phone just doesn't offer the "listen" ability to the interpreter.
 */
fun optionalPermissions(): List<String> = buildList {
    if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
    add(Manifest.permission.RECORD_AUDIO)
    add(Manifest.permission.CAMERA) // sensing mesh: remote camera
}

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
