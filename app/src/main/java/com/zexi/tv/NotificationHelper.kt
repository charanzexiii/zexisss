package com.zexi.tv

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build

object NotificationHelper {

    const val CHANNEL_ID = "new_movies"

    /** Android 8+ needs a channel before any notification can show. Safe to call many times. */
    fun createChannel(context: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            "New movies & shows",
            NotificationManager.IMPORTANCE_HIGH
        ).apply { description = "Alerts when new movies or shows are added" }
        nm.createNotificationChannel(channel)
    }
}