package com.nova.server

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.IBinder
import io.ktor.server.application.*
import io.ktor.server.engine.*
import io.ktor.server.cio.*
import io.ktor.server.response.*
import io.ktor.server.routing.*

class ServerService : Service() {
    private var engine: ApplicationEngine? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIFICATION_ID, notification())
        if (engine == null) {
            engine = embeddedServer(CIO, host = "0.0.0.0", port = PORT) {
                routing {
                    get("/health") {
                        call.respond(mapOf("status" to "ok", "service" to "NOVA-SERVER", "version" to "0.1.0"))
                    }
                    get("/") {
                        call.respond(mapOf("name" to "NOVA Server", "api" to "v1", "health" to "/health"))
                    }
                }
            }.start(wait = false)
        }
        return START_STICKY
    }

    override fun onDestroy() {
        engine?.stop(500, 1000)
        engine = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "NOVA Server", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun notification(): Notification {
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Notification.Builder(this, CHANNEL_ID) else Notification.Builder(this)
        return builder.setContentTitle("NOVA Server")
            .setContentText("Server process is running on port $PORT")
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setOngoing(true)
            .build()
    }

    companion object {
        const val PORT = 8787
        const val CHANNEL_ID = "nova_server_channel"
        const val NOTIFICATION_ID = 8787
    }
}
