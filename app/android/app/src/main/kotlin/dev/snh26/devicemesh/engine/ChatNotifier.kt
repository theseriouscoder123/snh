package dev.snh26.devicemesh.engine

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner

/**
 * A notification for group chat messages that arrive while the app is in the background (in the app, the Flutter side
 * shows a banner instead). One notification, updated with the count, cleared when the app is opened. On the lock
 * screen only "new message" shows (VISIBILITY_PRIVATE); the text itself is never logged.
 */
class ChatNotifier(private val app: Context) {
    private val main = Handler(Looper.getMainLooper())
    private var unseen = 0

    fun onMessage(from: String, preview: String) = main.post {
        if (ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            unseen = 0
            return@post
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return@post
        val nm = app.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Group chat", NotificationManager.IMPORTANCE_DEFAULT))
        }
        unseen++
        val open = app.packageManager.getLaunchIntentForPackage(app.packageName)
            ?.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            ?.let { PendingIntent.getActivity(app, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT) }
        val count = if (unseen == 1) "New group chat message" else "$unseen new group chat messages"
        val public = NotificationCompat.Builder(app, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle("PhoneNix")
            .setContentText(count)
            .build()
        val n = NotificationCompat.Builder(app, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle(if (unseen == 1) "$from · group chat" else count)
            .setContentText(if (unseen == 1) preview else "$from: $preview")
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(public)
            .setAutoCancel(true)
            .apply { open?.let { setContentIntent(it) } }
            .build()
        runCatching { nm.notify(NOTIFICATION_ID, n) }
    }

    /** The app is open (or the session ended): the messages are seen there. */
    fun clear() = main.post {
        unseen = 0
        app.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
    }

    companion object {
        private const val CHANNEL = "chat"
        private const val NOTIFICATION_ID = 2
    }
}
