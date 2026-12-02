package com.nova.server

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.Build
import android.os.IBinder
import io.ktor.server.application.*
import io.ktor.server.engine.*
import io.ktor.server.cio.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import io.ktor.http.*
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import java.security.spec.PBEKeySpec
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.SecretKeyFactory

private class NovaDatabase(service: Service) : SQLiteOpenHelper(service, "nova.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE users (username TEXT PRIMARY KEY, salt TEXT NOT NULL, password_hash TEXT NOT NULL)")
        db.execSQL("CREATE TABLE messages (id INTEGER PRIMARY KEY AUTOINCREMENT, sender TEXT NOT NULL, recipient TEXT NOT NULL, body TEXT NOT NULL, created_at INTEGER NOT NULL)")
        db.execSQL("CREATE INDEX messages_pair ON messages(sender, recipient, id)")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
}

class ServerService : Service() {
    private var engine: ApplicationEngine? = null
    private lateinit var database: NovaDatabase
    private val sessions = ConcurrentHashMap<String, String>()

    override fun onCreate() {
        super.onCreate()
        createChannel()
        database = NovaDatabase(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIFICATION_ID, notification())
        if (engine == null) {
            engine = embeddedServer(CIO, host = "127.0.0.1", port = PORT) {
                routing {
                    get("/") { call.respondText("""{"name":"NOVA Server","api":"v1"}""", ContentType.Application.Json) }
                    get("/health") { call.respondText("""{"status":"ok","service":"NOVA-SERVER","version":"0.2.0"}""", ContentType.Application.Json) }

                    post("/api/register") {
                        val input = JSONObject(call.receiveText())
                        val username = input.optString("username").trim().lowercase()
                        val password = input.optString("password")
                        if (!username.matches(Regex("[a-z0-9_]{3,20}")) || password.length < 8) {
                            call.respondText("""{"error":"Username must be 3-20 letters/numbers/underscore and password at least 8 characters"}""", ContentType.Application.Json, HttpStatusCode.BadRequest)
                            return@post
                        }
                        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
                        val hash = passwordHash(password, salt)
                        try {
                            val values = android.content.ContentValues().apply {
                                put("username", username); put("salt", salt.toHex()); put("password_hash", hash)
                            }
                            database.writableDatabase.insertOrThrow("users", null, values)
                            val token = UUID.randomUUID().toString()
                            sessions[token] = username
                            call.respondText(JSONObject().put("token", token).put("username", username).toString(), ContentType.Application.Json)
                        } catch (_: Exception) {
                            call.respondText("""{"error":"Username already exists"}""", ContentType.Application.Json, HttpStatusCode.Conflict)
                        }
                    }

                    post("/api/login") {
                        val input = JSONObject(call.receiveText())
                        val username = input.optString("username").trim().lowercase()
                        val password = input.optString("password")
                        val cursor = database.readableDatabase.rawQuery("SELECT salt,password_hash FROM users WHERE username=?", arrayOf(username))
                        var valid = false
                        cursor.use {
                            if (it.moveToFirst()) {
                                val salt = it.getString(0).hexToBytes()
                                valid = passwordHash(password, salt) == it.getString(1)
                            }
                        }
                        if (!valid) {
                            call.respondText("""{"error":"Invalid username or password"}""", ContentType.Application.Json, HttpStatusCode.Unauthorized)
                            return@post
                        }
                        val token = UUID.randomUUID().toString()
                        sessions[token] = username
                        call.respondText(JSONObject().put("token", token).put("username", username).toString(), ContentType.Application.Json)
                    }

                    post("/api/messages") {
                        val user = authenticated(call)
                        if (user == null) {
                            call.respondText("""{"error":"Authentication required"}""", ContentType.Application.Json, HttpStatusCode.Unauthorized)
                            return@post
                        }
                        val input = JSONObject(call.receiveText())
                        val recipient = input.optString("to").trim().lowercase()
                        val body = input.optString("text").trim()
                        if (recipient.isBlank() || body.isBlank() || body.length > 4000) {
                            call.respondText("""{"error":"Recipient and message are required; max 4000 characters"}""", ContentType.Application.Json, HttpStatusCode.BadRequest)
                            return@post
                        }
                        val exists = database.readableDatabase.rawQuery("SELECT 1 FROM users WHERE username=?", arrayOf(recipient)).use { it.moveToFirst() }
                        if (!exists) {
                            call.respondText("""{"error":"Recipient not found"}""", ContentType.Application.Json, HttpStatusCode.NotFound)
                            return@post
                        }
                        val values = android.content.ContentValues().apply {
                            put("sender", user); put("recipient", recipient); put("body", body); put("created_at", System.currentTimeMillis())
                        }
                        database.writableDatabase.insert("messages", null, values)
                        call.respondText("""{"sent":true}""", ContentType.Application.Json)
                    }

                    get("/api/messages") {
                        val user = authenticated(call)
                        if (user == null) {
                            call.respondText("""{"error":"Authentication required"}""", ContentType.Application.Json, HttpStatusCode.Unauthorized)
                            return@get
                        }
                        val other = call.request.queryParameters["with"]?.trim()?.lowercase().orEmpty()
                        val cursor = database.readableDatabase.rawQuery(
                            "SELECT id,sender,recipient,body,created_at FROM messages WHERE (sender=? AND recipient=?) OR (sender=? AND recipient=?) ORDER BY id DESC LIMIT 100",
                            arrayOf(user, other, other, user)
                        )
                        val result = JSONArray()
                        cursor.use {
                            while (it.moveToNext()) {
                                result.put(JSONObject().put("id", it.getLong(0)).put("from", it.getString(1))
                                    .put("to", it.getString(2)).put("text", it.getString(3)).put("time", it.getLong(4)))
                            }
                        }
                        call.respondText(result.toString(), ContentType.Application.Json)
                    }
                }
            }.start(wait = false)
        }
        return START_STICKY
    }

    private fun authenticated(call: ApplicationCall): String? {
        val token = call.request.headers["Authorization"]?.removePrefix("Bearer ") ?: return null
        return sessions[token]
    }

    private fun passwordHash(password: String, salt: ByteArray): String {
        val spec = PBEKeySpec(password.toCharArray(), salt, 120000, 256)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded.toHex()
        } finally { spec.clearPassword() }
    }

    private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }
    private fun String.hexToBytes() = chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    override fun onDestroy() {
        engine?.stop(500, 1000)
        engine = null
        sessions.clear()
        if (::database.isInitialized) database.close()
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
            .setContentText("Local API is running on port $PORT")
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
