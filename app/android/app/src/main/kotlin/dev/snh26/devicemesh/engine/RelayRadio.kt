package dev.snh26.devicemesh.engine

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import android.telephony.PhoneStateListener
import android.telephony.ServiceState
import android.telephony.SmsManager
import android.telephony.SubscriptionManager
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume

/**
 * Feature #10 (Relay), the Android side: "does this phone have mobile signal?", "send this SMS", "where am I?".
 * The decisions (who sends what, retries, handover) are in mesh-core (Outbox); this only talks to the phone's radios.
 */
class RelayRadio(private val ctx: Context, private val log: (String) -> Unit) {
    private val telephony = ctx.getSystemService(TelephonyManager::class.java)?.let { tm ->
        // Why: on a dual-SIM phone the plain TelephonyManager may watch an empty slot, so signal looked absent even
        // with bars on the other SIM. Watch the SIM that texts go out on (the default SMS SIM, else the default SIM).
        val sms = SmsManager.getDefaultSmsSubscriptionId()
        val sub = if (sms != SubscriptionManager.INVALID_SUBSCRIPTION_ID) sms else SubscriptionManager.getDefaultSubscriptionId()
        if (sub != SubscriptionManager.INVALID_SUBSCRIPTION_ID) tm.createForSubscriptionId(sub) else tm
    }

    /** Mobile network registered (voice/SMS). Updated by the system; airplane mode or a disabled SIM make it false. */
    @Volatile var inService = false
        private set

    private var callback: Any? = null

    fun hasTelephony() = ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY_MESSAGING)
    fun smsPermitted() = granted(Manifest.permission.SEND_SMS)
    fun locationPermitted() = granted(Manifest.permission.ACCESS_FINE_LOCATION) || granted(Manifest.permission.ACCESS_COARSE_LOCATION)
    private fun granted(p: String) = ContextCompat.checkSelfPermission(ctx, p) == PackageManager.PERMISSION_GRANTED

    /**
     * Watches the phone's service state. Listening for service state needs no permission (location details in it are
     * stripped without location permission, and we don't use them).
     */
    @Suppress("DEPRECATION")
    fun start() {
        if (callback != null || telephony == null || !hasTelephony()) return
        val onState = { s: ServiceState ->
            val now = s.state == ServiceState.STATE_IN_SERVICE
            if (now != inService) log("MESH relay_signal in_service=$now")
            inService = now
        }
        callback = if (Build.VERSION.SDK_INT >= 31) {
            object : TelephonyCallback(), TelephonyCallback.ServiceStateListener {
                override fun onServiceStateChanged(serviceState: ServiceState) = onState(serviceState)
            }.also { telephony.registerTelephonyCallback(ContextCompat.getMainExecutor(ctx), it) }
        } else {
            object : PhoneStateListener() {
                override fun onServiceStateChanged(serviceState: ServiceState?) { serviceState?.let(onState) }
            }.also { telephony.listen(it, PhoneStateListener.LISTEN_SERVICE_STATE) }
        }
    }

    @Suppress("DEPRECATION")
    fun stop() {
        val c = callback ?: return
        if (Build.VERSION.SDK_INT >= 31 && c is TelephonyCallback) telephony?.unregisterTelephonyCallback(c)
        else if (c is PhoneStateListener) telephony?.listen(c, PhoneStateListener.LISTEN_NONE)
        callback = null
        inService = false
    }

    /**
     * Sends [text] to [to] as one or more SMS parts and waits until the radio has handed every part to the network
     * (the "sent" broadcast). Returns null when sent, otherwise the reason in plain words. Delivery to the recipient's
     * handset is not awaited: a delivery report may take minutes, and "sent" is what the outbox needs to know.
     */
    @SuppressLint("MissingPermission")
    suspend fun sendSms(to: String, text: String): String? {
        if (!smsPermitted()) return "SMS permission not granted"
        if (!inService) return "no signal"
        val sms = if (Build.VERSION.SDK_INT >= 31) ctx.getSystemService(SmsManager::class.java) else @Suppress("DEPRECATION") SmsManager.getDefault()
            ?: return "this phone can't send SMS"
        val parts = sms.divideMessage(text)
        val action = "dev.snh26.devicemesh.SMS_SENT.${seq.incrementAndGet()}"
        val remaining = AtomicInteger(parts.size)
        val result = CompletableDeferred<String?>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                if (resultCode != Activity.RESULT_OK) result.complete(describe(resultCode))
                else if (remaining.decrementAndGet() == 0) result.complete(null)
            }
        }
        ContextCompat.registerReceiver(ctx, receiver, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
        try {
            val sent = ArrayList(parts.indices.map { i ->
                PendingIntent.getBroadcast(ctx, seq.get() * 16 + i, Intent(action).setPackage(ctx.packageName), PendingIntent.FLAG_IMMUTABLE)
            })
            if (parts.size == 1) sms.sendTextMessage(to, null, text, sent[0], null)
            else sms.sendMultipartTextMessage(to, null, parts, sent, null)
            return withTimeoutOrNull(SEND_TIMEOUT_MS) { result.await() } ?: "no answer from the radio"
        } catch (e: Exception) {
            return e.message ?: e.javaClass.simpleName
        } finally {
            ctx.unregisterReceiver(receiver)
        }
    }

    private fun describe(code: Int) = when (code) {
        SmsManager.RESULT_ERROR_NO_SERVICE -> "no signal"
        SmsManager.RESULT_ERROR_RADIO_OFF -> "mobile radio off"
        SmsManager.RESULT_ERROR_NULL_PDU -> "message rejected"
        SmsManager.RESULT_ERROR_GENERIC_FAILURE -> "send failed (SIM credit or network)"
        else -> "send failed (code $code)"
    }

    /**
     * The phone's position for a check-in, or null (no permission, location off, no fix in time). Prefers a fresh fix;
     * falls back to the newest last-known position (its age is in [Location.getTime]).
     */
    @SuppressLint("MissingPermission")
    suspend fun locate(): Location? {
        if (!locationPermitted()) return null
        val lm = ctx.getSystemService(LocationManager::class.java) ?: return null
        val providers = lm.getProviders(true)
        val last = providers.mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }.maxByOrNull { it.time }
        if (last != null && System.currentTimeMillis() - last.time < FRESH_MS) return last
        val provider = listOf(
            if (Build.VERSION.SDK_INT >= 31) LocationManager.FUSED_PROVIDER else null,
            LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER,
        ).firstOrNull { it != null && it in providers } ?: return last
        if (Build.VERSION.SDK_INT < 30) return last
        val fix = withTimeoutOrNull(FIX_TIMEOUT_MS) {
            suspendCancellableCoroutine<Location?> { cont ->
                val cancel = CancellationSignal()
                cont.invokeOnCancellation { cancel.cancel() }
                lm.getCurrentLocation(provider, cancel, ContextCompat.getMainExecutor(ctx)) { cont.resume(it) }
            }
        }
        return fix ?: last
    }

    private companion object {
        val seq = AtomicInteger()
        const val SEND_TIMEOUT_MS = 45_000L
        const val FRESH_MS = 2 * 60_000L
        const val FIX_TIMEOUT_MS = 10_000L
    }
}
