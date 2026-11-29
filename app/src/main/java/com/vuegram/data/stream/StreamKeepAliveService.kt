package com.vuegram.data.stream

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import com.vuegram.R

/**
 * Keeps VueGram's process (and so TdStreamServer) alive while the external player has the screen: on a TV low on
 * memory, Android would otherwise kill the backgrounded app in the middle of an episode.
 *
 * Android 12 kills the whole app if a service started with startForegroundService() does not call startForeground()
 * within seconds — so [goForeground] runs first in onCreate, before any other work, and a failure while building
 * the notification must never stop it: it falls back to a bare notification and still calls startForeground().
 */
class StreamKeepAliveService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    // Becoming a foreground service in onCreate, not only in onStartCommand: if the service is stopped right after
    // it was started (the player failed to open), Android would otherwise end the app for not calling startForeground.
    override fun onCreate() {
        super.onCreate()
        goForeground()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        goForeground()
        return START_NOT_STICKY
    }

    private fun goForeground() {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            try {
                manager?.createNotificationChannel(
                    NotificationChannel(CHANNEL, getString(R.string.stream_channel), NotificationManager.IMPORTANCE_LOW)
                )
            } catch (e: Exception) {
                // A missing channel only hides the notification; the service still has to go foreground.
                Log.w("TdStream", "could not create the stream channel", e)
            }
        }
        val notification = try {
            (if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL) else Notification.Builder(this))
                .setContentTitle(getString(R.string.app_name))
                .setContentText(getString(R.string.stream_notification))
                .setSmallIcon(android.R.drawable.ic_media_play)
                .build()
        } catch (e: Exception) {
            Log.w("TdStream", "could not build the stream notification", e)
            Notification()
        }
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            } else {
                startForeground(ID, notification)
            }
        } catch (e: Exception) {
            // Nothing else can be done here, but never let it take the app down with it.
            Log.e("TdStream", "could not start the keep-alive service in the foreground", e)
        }
    }

    companion object {
        private const val CHANNEL = "stream"
        private const val ID = 1

        fun start(context: Context) {
            try {
                val intent = Intent(context, StreamKeepAliveService::class.java)
                if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent) else context.startService(intent)
            } catch (e: Exception) {
                // Streaming still works without it; only the protection against being killed is lost.
                Log.w("TdStream", "keep-alive service not started", e)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, StreamKeepAliveService::class.java))
        }
    }
}
