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
import io.ktor.http.content.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import io.ktor.server.websocket.*
import io.ktor.websocket.*
import java.util.concurrent.CopyOnWriteArraySet
import io.ktor.http.*
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import java.security.MessageDigest
import javax.crypto.spec.PBEKeySpec
import java.util.UUID
import java.io.File
import android.util.Base64
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.SecretKeyFactory

private class NovaDatabase(private val service: Service) : SQLiteOpenHelper(service, "nova.db", null, 28) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE users (username TEXT PRIMARY KEY, salt TEXT NOT NULL, password_hash TEXT NOT NULL, is_owner INTEGER NOT NULL DEFAULT 0, banned INTEGER NOT NULL DEFAULT 0, tags TEXT NOT NULL DEFAULT '', tag_colors TEXT NOT NULL DEFAULT '{}', owner_color TEXT NOT NULL DEFAULT '#5546A8', display_name TEXT NOT NULL DEFAULT '', phone_number TEXT NOT NULL DEFAULT '', verified INTEGER NOT NULL DEFAULT 0, bio TEXT NOT NULL DEFAULT '', muted INTEGER NOT NULL DEFAULT 0)")
        db.execSQL("CREATE TABLE messages (id INTEGER PRIMARY KEY AUTOINCREMENT, sender TEXT NOT NULL, recipient TEXT NOT NULL, body TEXT NOT NULL, created_at INTEGER NOT NULL, reply_to_id INTEGER)")
        db.execSQL("CREATE INDEX messages_pair ON messages(sender, recipient, id)")
        db.execSQL("CREATE TABLE reports (id INTEGER PRIMARY KEY AUTOINCREMENT, reporter TEXT NOT NULL, reported TEXT NOT NULL, reason TEXT NOT NULL, details TEXT NOT NULL, created_at INTEGER NOT NULL, status TEXT NOT NULL DEFAULT 'open')")
        db.execSQL("CREATE TABLE chat_groups (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL, owner TEXT NOT NULL, created_at INTEGER NOT NULL, avatar_media_id INTEGER NOT NULL DEFAULT 0)")
        db.execSQL("CREATE TABLE group_members (group_id INTEGER NOT NULL, username TEXT NOT NULL, role TEXT NOT NULL DEFAULT 'member', joined_at INTEGER NOT NULL, PRIMARY KEY(group_id,username))")
        db.execSQL("CREATE TABLE group_messages (id INTEGER PRIMARY KEY AUTOINCREMENT, group_id INTEGER NOT NULL, sender TEXT NOT NULL, body TEXT NOT NULL, created_at INTEGER NOT NULL, reply_to_id INTEGER)")
        db.execSQL("CREATE INDEX group_messages_group ON group_messages(group_id,id)")
        db.execSQL("CREATE TABLE channels (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL, description TEXT NOT NULL DEFAULT '', owner TEXT NOT NULL, created_at INTEGER NOT NULL, avatar_media_id INTEGER NOT NULL DEFAULT 0)")
        db.execSQL("CREATE TABLE channel_members (channel_id INTEGER NOT NULL, username TEXT NOT NULL, joined_at INTEGER NOT NULL, PRIMARY KEY(channel_id,username))")
        db.execSQL("CREATE TABLE channel_posts (id INTEGER PRIMARY KEY AUTOINCREMENT, channel_id INTEGER NOT NULL, sender TEXT NOT NULL, body TEXT NOT NULL, created_at INTEGER NOT NULL, reply_to_id INTEGER)")
        db.execSQL("CREATE INDEX channel_posts_channel ON channel_posts(channel_id,id)")
        db.execSQL("CREATE TABLE channel_discussion_messages (id INTEGER PRIMARY KEY AUTOINCREMENT, channel_id INTEGER NOT NULL, sender TEXT NOT NULL, body TEXT NOT NULL, created_at INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE media_files (id INTEGER PRIMARY KEY AUTOINCREMENT, sender TEXT NOT NULL, target_type TEXT NOT NULL, target_id TEXT NOT NULL, recipient TEXT NOT NULL DEFAULT '', name TEXT NOT NULL, mime TEXT NOT NULL, path TEXT NOT NULL, size INTEGER NOT NULL, created_at INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE app_releases (id INTEGER PRIMARY KEY AUTOINCREMENT, version_code INTEGER NOT NULL, version_name TEXT NOT NULL, notes TEXT NOT NULL, apk_path TEXT NOT NULL, created_at INTEGER NOT NULL)")
        db.execSQL("CREATE INDEX media_target ON media_files(target_type,target_id)")
        db.execSQL("CREATE TABLE notifications (id INTEGER PRIMARY KEY AUTOINCREMENT, recipient TEXT NOT NULL, type TEXT NOT NULL, created_at INTEGER NOT NULL, is_read INTEGER NOT NULL DEFAULT 0)")
        db.execSQL("CREATE INDEX notifications_recipient ON notifications(recipient,is_read,id)")
        db.execSQL("CREATE TABLE auth_sessions (token TEXT PRIMARY KEY, username TEXT NOT NULL, created_at INTEGER NOT NULL, expires_at INTEGER NOT NULL)")
        db.execSQL("CREATE INDEX auth_sessions_expiry ON auth_sessions(expires_at)")
        db.execSQL("CREATE TABLE message_hides (username TEXT NOT NULL, message_type TEXT NOT NULL, message_id INTEGER NOT NULL, PRIMARY KEY(username,message_type,message_id))")
        db.execSQL("CREATE TABLE conversation_hides (username TEXT NOT NULL, peer TEXT NOT NULL, hidden_at INTEGER NOT NULL, PRIMARY KEY(username,peer))")
        db.execSQL("CREATE TABLE saved_messages (id INTEGER PRIMARY KEY AUTOINCREMENT, username TEXT NOT NULL, sender TEXT NOT NULL, body TEXT NOT NULL, original_time INTEGER NOT NULL, source_type TEXT NOT NULL, source_id TEXT NOT NULL, saved_at INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE support_messages (id INTEGER PRIMARY KEY AUTOINCREMENT, recipient TEXT NOT NULL, body TEXT NOT NULL, created_at INTEGER NOT NULL)")
        db.execSQL("CREATE INDEX support_messages_recipient ON support_messages(recipient,id)")
        db.execSQL("CREATE TABLE app_settings (setting_key TEXT PRIMARY KEY, setting_value TEXT NOT NULL)")
        db.execSQL("CREATE TABLE voice_rooms (room_id INTEGER PRIMARY KEY, owner TEXT NOT NULL, password_salt TEXT NOT NULL DEFAULT '', password_hash TEXT NOT NULL DEFAULT '', created_at INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE user_privacy (username TEXT PRIMARY KEY, last_seen TEXT NOT NULL DEFAULT 'everyone', phone_visibility TEXT NOT NULL DEFAULT 'nobody', photo_visibility TEXT NOT NULL DEFAULT 'everyone', read_receipts INTEGER NOT NULL DEFAULT 1, forward_protection INTEGER NOT NULL DEFAULT 0)")
        db.execSQL("CREATE TABLE user_presence (username TEXT PRIMARY KEY, last_seen_at INTEGER NOT NULL DEFAULT 0)")
        db.execSQL("CREATE TABLE message_reads (message_id INTEGER NOT NULL, reader TEXT NOT NULL, read_at INTEGER NOT NULL, PRIMARY KEY(message_id,reader))")
        db.execSQL("CREATE TABLE invite_links (token TEXT PRIMARY KEY, entity_type TEXT NOT NULL, entity_id INTEGER NOT NULL, created_by TEXT NOT NULL, created_at INTEGER NOT NULL, expires_at INTEGER NOT NULL DEFAULT 0, max_uses INTEGER NOT NULL DEFAULT 0, uses INTEGER NOT NULL DEFAULT 0, revoked INTEGER NOT NULL DEFAULT 0)")
        db.execSQL("CREATE TABLE channel_settings (channel_id INTEGER PRIMARY KEY, visibility TEXT NOT NULL DEFAULT 'public', public_username TEXT NOT NULL DEFAULT '', pinned_post_id INTEGER NOT NULL DEFAULT 0)")
        db.execSQL("CREATE TABLE message_reactions (message_type TEXT NOT NULL, chat_id TEXT NOT NULL, message_id INTEGER NOT NULL, username TEXT NOT NULL, emoji TEXT NOT NULL, created_at INTEGER NOT NULL, PRIMARY KEY(message_type,chat_id,message_id,username))")
        db.execSQL("CREATE TABLE pinned_messages (message_type TEXT NOT NULL, chat_id TEXT NOT NULL, message_id INTEGER NOT NULL, pinned_by TEXT NOT NULL, pinned_at INTEGER NOT NULL, PRIMARY KEY(message_type,chat_id))")
        db.execSQL("CREATE TABLE channel_post_views (post_id INTEGER NOT NULL, username TEXT NOT NULL, viewed_at INTEGER NOT NULL, PRIMARY KEY(post_id,username))")
        db.execSQL("CREATE TABLE media_views (media_id INTEGER NOT NULL, username TEXT NOT NULL, viewed_at INTEGER NOT NULL, PRIMARY KEY(media_id,username))")
        db.execSQL("CREATE TABLE media_downloads (id INTEGER PRIMARY KEY AUTOINCREMENT, media_id INTEGER NOT NULL, username TEXT NOT NULL, downloaded_at INTEGER NOT NULL)")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 21) {
            db.execSQL("PRAGMA foreign_keys=OFF")
            val tables = listOf("users","messages","reports","chat_groups","group_members","group_messages","channels","channel_members","channel_posts","channel_discussion_messages","media_files","app_releases","notifications","auth_sessions","message_hides","conversation_hides","saved_messages","support_messages","app_settings","voice_rooms")
            db.beginTransaction()
            try {
                tables.forEach { table -> db.execSQL("DROP TABLE IF EXISTS " + table) }
                onCreate(db)
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
                db.execSQL("PRAGMA foreign_keys=ON")
            }
            File(service.filesDir, "media").deleteRecursively()
            return
        }
        if (oldVersion < 22) {
            db.execSQL("CREATE TABLE IF NOT EXISTS user_privacy (username TEXT PRIMARY KEY, last_seen TEXT NOT NULL DEFAULT 'everyone', phone_visibility TEXT NOT NULL DEFAULT 'nobody', photo_visibility TEXT NOT NULL DEFAULT 'everyone', read_receipts INTEGER NOT NULL DEFAULT 1, forward_protection INTEGER NOT NULL DEFAULT 0)")
        }
        if (oldVersion < 23) {
            db.execSQL("CREATE TABLE IF NOT EXISTS user_presence (username TEXT PRIMARY KEY, last_seen_at INTEGER NOT NULL DEFAULT 0)")
            db.execSQL("CREATE TABLE IF NOT EXISTS message_reads (message_id INTEGER NOT NULL, reader TEXT NOT NULL, read_at INTEGER NOT NULL, PRIMARY KEY(message_id,reader))")
        }
        if (oldVersion < 24) {
            db.execSQL("CREATE TABLE IF NOT EXISTS invite_links (token TEXT PRIMARY KEY, entity_type TEXT NOT NULL, entity_id INTEGER NOT NULL, created_by TEXT NOT NULL, created_at INTEGER NOT NULL, expires_at INTEGER NOT NULL DEFAULT 0, max_uses INTEGER NOT NULL DEFAULT 0, uses INTEGER NOT NULL DEFAULT 0, revoked INTEGER NOT NULL DEFAULT 0)")
        }
        if (oldVersion < 25) {
            db.execSQL("CREATE TABLE IF NOT EXISTS channel_settings (channel_id INTEGER PRIMARY KEY, visibility TEXT NOT NULL DEFAULT 'public', public_username TEXT NOT NULL DEFAULT '', pinned_post_id INTEGER NOT NULL DEFAULT 0)")
        }
        if (oldVersion < 26) {
            db.execSQL("CREATE TABLE IF NOT EXISTS message_reactions (message_type TEXT NOT NULL, chat_id TEXT NOT NULL, message_id INTEGER NOT NULL, username TEXT NOT NULL, emoji TEXT NOT NULL, created_at INTEGER NOT NULL, PRIMARY KEY(message_type,chat_id,message_id,username))")
            db.execSQL("CREATE TABLE IF NOT EXISTS pinned_messages (message_type TEXT NOT NULL, chat_id TEXT NOT NULL, message_id INTEGER NOT NULL, pinned_by TEXT NOT NULL, pinned_at INTEGER NOT NULL, PRIMARY KEY(message_type,chat_id))")
        }
        if (oldVersion < 27) {
            db.execSQL("CREATE TABLE IF NOT EXISTS channel_post_views (post_id INTEGER NOT NULL, username TEXT NOT NULL, viewed_at INTEGER NOT NULL, PRIMARY KEY(post_id,username))")
        }
        if (oldVersion < 28) {
            db.execSQL("CREATE TABLE IF NOT EXISTS media_views (media_id INTEGER NOT NULL, username TEXT NOT NULL, viewed_at INTEGER NOT NULL, PRIMARY KEY(media_id,username))")
            db.execSQL("CREATE TABLE IF NOT EXISTS media_downloads (id INTEGER PRIMARY KEY AUTOINCREMENT, media_id INTEGER NOT NULL, username TEXT NOT NULL, downloaded_at INTEGER NOT NULL)")
        }
        if (oldVersion < 20) {
            db.execSQL("ALTER TABLE messages ADD COLUMN reply_to_id INTEGER")
            db.execSQL("ALTER TABLE group_messages ADD COLUMN reply_to_id INTEGER")
            db.execSQL("ALTER TABLE channel_posts ADD COLUMN reply_to_id INTEGER")
        }
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE users ADD COLUMN is_owner INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE users ADD COLUMN banned INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE users ADD COLUMN tags TEXT NOT NULL DEFAULT ''")
            db.execSQL("CREATE TABLE IF NOT EXISTS reports (id INTEGER PRIMARY KEY AUTOINCREMENT, reporter TEXT NOT NULL, reported TEXT NOT NULL, reason TEXT NOT NULL, details TEXT NOT NULL, created_at INTEGER NOT NULL, status TEXT NOT NULL DEFAULT 'open')")
        }
        if (oldVersion < 3) {
            db.execSQL("ALTER TABLE users ADD COLUMN tag_colors TEXT NOT NULL DEFAULT '{}'")
            db.execSQL("ALTER TABLE users ADD COLUMN owner_color TEXT NOT NULL DEFAULT '#5546A8'")
        }
        if (oldVersion < 4) {
            db.execSQL("CREATE TABLE IF NOT EXISTS chat_groups (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL, owner TEXT NOT NULL, created_at INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE IF NOT EXISTS group_members (group_id INTEGER NOT NULL, username TEXT NOT NULL, role TEXT NOT NULL DEFAULT 'member', joined_at INTEGER NOT NULL, PRIMARY KEY(group_id,username), FOREIGN KEY(group_id) REFERENCES chat_groups(id))")
            db.execSQL("CREATE TABLE IF NOT EXISTS group_messages (id INTEGER PRIMARY KEY AUTOINCREMENT, group_id INTEGER NOT NULL, sender TEXT NOT NULL, body TEXT NOT NULL, created_at INTEGER NOT NULL)")
            db.execSQL("CREATE INDEX IF NOT EXISTS group_messages_group ON group_messages(group_id,id)")
            db.execSQL("CREATE TABLE IF NOT EXISTS channels (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL, description TEXT NOT NULL DEFAULT '', owner TEXT NOT NULL, created_at INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE IF NOT EXISTS channel_members (channel_id INTEGER NOT NULL, username TEXT NOT NULL, joined_at INTEGER NOT NULL, PRIMARY KEY(channel_id,username), FOREIGN KEY(channel_id) REFERENCES channels(id))")
            db.execSQL("CREATE TABLE IF NOT EXISTS channel_posts (id INTEGER PRIMARY KEY AUTOINCREMENT, channel_id INTEGER NOT NULL, sender TEXT NOT NULL, body TEXT NOT NULL, created_at INTEGER NOT NULL)")
            db.execSQL("CREATE INDEX IF NOT EXISTS channel_posts_channel ON channel_posts(channel_id,id)")
        }
        if (oldVersion < 5) {
            db.execSQL("CREATE TABLE IF NOT EXISTS channel_discussion_messages (id INTEGER PRIMARY KEY AUTOINCREMENT, channel_id INTEGER NOT NULL, sender TEXT NOT NULL, body TEXT NOT NULL, created_at INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE IF NOT EXISTS media_files (id INTEGER PRIMARY KEY AUTOINCREMENT, sender TEXT NOT NULL, target_type TEXT NOT NULL, target_id TEXT NOT NULL, recipient TEXT NOT NULL DEFAULT '', name TEXT NOT NULL, mime TEXT NOT NULL, path TEXT NOT NULL, size INTEGER NOT NULL, created_at INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE IF NOT EXISTS app_releases (id INTEGER PRIMARY KEY AUTOINCREMENT, version_code INTEGER NOT NULL, version_name TEXT NOT NULL, notes TEXT NOT NULL, apk_path TEXT NOT NULL, created_at INTEGER NOT NULL)")
            db.execSQL("CREATE INDEX IF NOT EXISTS media_target ON media_files(target_type,target_id)")
        }
        if (oldVersion < 6) {
            db.execSQL("CREATE TABLE IF NOT EXISTS notifications (id INTEGER PRIMARY KEY AUTOINCREMENT, recipient TEXT NOT NULL, type TEXT NOT NULL, created_at INTEGER NOT NULL, is_read INTEGER NOT NULL DEFAULT 0)")
            db.execSQL("CREATE INDEX IF NOT EXISTS notifications_recipient ON notifications(recipient,is_read,id)")
        }
        if (oldVersion < 7) {
            db.execSQL("ALTER TABLE users ADD COLUMN display_name TEXT NOT NULL DEFAULT ''")
            db.execSQL("ALTER TABLE users ADD COLUMN phone_number TEXT NOT NULL DEFAULT ''")
        }
        if (oldVersion < 8) {
            db.execSQL("CREATE TABLE IF NOT EXISTS auth_sessions (token TEXT PRIMARY KEY, username TEXT NOT NULL, created_at INTEGER NOT NULL, expires_at INTEGER NOT NULL)")
            db.execSQL("CREATE INDEX IF NOT EXISTS auth_sessions_expiry ON auth_sessions(expires_at)")
        }
        if (oldVersion < 9) {
            db.execSQL("CREATE TABLE IF NOT EXISTS message_hides (username TEXT NOT NULL, message_type TEXT NOT NULL, message_id INTEGER NOT NULL, PRIMARY KEY(username,message_type,message_id))")
            db.execSQL("CREATE TABLE IF NOT EXISTS conversation_hides (username TEXT NOT NULL, peer TEXT NOT NULL, hidden_at INTEGER NOT NULL, PRIMARY KEY(username,peer))")
        }
        if (oldVersion < 10) {
            db.execSQL("CREATE TABLE IF NOT EXISTS saved_messages (id INTEGER PRIMARY KEY AUTOINCREMENT, username TEXT NOT NULL, sender TEXT NOT NULL, body TEXT NOT NULL, original_time INTEGER NOT NULL, source_type TEXT NOT NULL, source_id TEXT NOT NULL, saved_at INTEGER NOT NULL)")
        }
        if (oldVersion < 11) {
            db.execSQL("CREATE TABLE IF NOT EXISTS support_messages (id INTEGER PRIMARY KEY AUTOINCREMENT, recipient TEXT NOT NULL, body TEXT NOT NULL, created_at INTEGER NOT NULL)")
            db.execSQL("CREATE INDEX IF NOT EXISTS support_messages_recipient ON support_messages(recipient,id)")
        }
        if (oldVersion < 12) {
            db.execSQL("CREATE TABLE IF NOT EXISTS support_messages (id INTEGER PRIMARY KEY AUTOINCREMENT, recipient TEXT NOT NULL, body TEXT NOT NULL, created_at INTEGER NOT NULL)")
            db.execSQL("CREATE INDEX IF NOT EXISTS support_messages_recipient ON support_messages(recipient,id)")
            db.execSQL("ALTER TABLE users ADD COLUMN verified INTEGER NOT NULL DEFAULT 0")
        }
        if (oldVersion < 13) {
            db.execSQL("ALTER TABLE users ADD COLUMN bio TEXT NOT NULL DEFAULT ''")
        }
        if (oldVersion < 14) {
            db.execSQL("ALTER TABLE users ADD COLUMN muted INTEGER NOT NULL DEFAULT 0")
        }
        if (oldVersion < 15) {
            db.execSQL("CREATE TABLE IF NOT EXISTS app_settings (setting_key TEXT PRIMARY KEY, setting_value TEXT NOT NULL)")
        }
        if (oldVersion < 16) {
            db.execSQL("ALTER TABLE chat_groups ADD COLUMN avatar_media_id INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE channels ADD COLUMN avatar_media_id INTEGER NOT NULL DEFAULT 0")
        }
        if (oldVersion < 17) {
            db.execSQL("CREATE TABLE IF NOT EXISTS app_settings (setting_key TEXT PRIMARY KEY, setting_value TEXT NOT NULL)")
        }
        if (oldVersion < 18) {
            db.execSQL("CREATE TABLE IF NOT EXISTS voice_rooms (room_id INTEGER PRIMARY KEY, owner TEXT NOT NULL, password_salt TEXT NOT NULL DEFAULT '', password_hash TEXT NOT NULL DEFAULT '', created_at INTEGER NOT NULL)")
        }
    }
}

class ServerService : Service() {
    private var engine: ApplicationEngine? = null
    private lateinit var database: NovaDatabase
    private val sessions = ConcurrentHashMap<String, String>()
    private val liveSockets = ConcurrentHashMap<String, CopyOnWriteArraySet<DefaultWebSocketServerSession>>()

    override fun onCreate() {
        super.onCreate()
        createChannel()
        database = NovaDatabase(this)
        val adminPrefs = getSharedPreferences("nova_server_admin", MODE_PRIVATE)
        if (adminPrefs.getString("local_admin_key", null).isNullOrBlank()) {
            val localKey = UUID.randomUUID().toString() + UUID.randomUUID().toString()
            adminPrefs.edit().putString("local_admin_key", localKey).apply()
        }
        val now = System.currentTimeMillis()
        val cursor = database.readableDatabase.rawQuery("SELECT token,username FROM auth_sessions WHERE expires_at>?", arrayOf(now.toString()))
        cursor.use { while (it.moveToNext()) sessions[it.getString(0)] = it.getString(1) }
        database.writableDatabase.delete("auth_sessions", "expires_at<=?", arrayOf(now.toString()))
    }

    private fun issueSession(username: String): String {
        val token = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val values = android.content.ContentValues().apply {
            put("token", token); put("username", username); put("created_at", now)
            put("expires_at", now + 90L * 24L * 60L * 60L * 1000L)
        }
        database.writableDatabase.insertWithOnConflict("auth_sessions", null, values, SQLiteDatabase.CONFLICT_REPLACE)
        sessions[token] = username
        return token
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIFICATION_ID, notification())
        getSharedPreferences("nova_server_admin", MODE_PRIVATE).edit().putString("server_start_state", "starting").putString("server_start_error", "").apply()
        if (engine == null) {
            try {
            engine = embeddedServer(CIO, host = "0.0.0.0", port = PORT) {
                install(WebSockets)
                routing {
                    get("/health") { call.respondText("""{"ok":true,"service":"NOVA"}""", ContentType.Application.Json) }
                    webSocket("/api/events") {
                        val user = authenticated(call)
                        if (user == null) {
                            close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "Authentication required"))
                            return@webSocket
                        }
                        val userSockets = liveSockets.getOrPut(user) { CopyOnWriteArraySet() }
                        userSockets.add(this)
                        database.writableDatabase.delete("user_presence", "username=?", arrayOf(user))
                        try {
                            send(Frame.Text("""{"type":"connected"}"""))
                            for (frame in incoming) {
                                if (frame is Frame.Close) break
                                if (frame !is Frame.Text) continue
                                val raw = frame.readText()
                                if (raw.length > 20000) {
                                    send(Frame.Text(JSONObject().put("type","error").put("error","Event is too large").toString()))
                                    continue
                                }
                                try {
                                    val event = JSONObject(raw)
                                    val type = event.optString("type")
                                    val allowed = setOf("call.invite","call.accept","call.reject","call.end","call.offer","call.answer","call.ice","call.reaction")
                                    if (type == "call.invite") {
                                        val mode = event.optJSONObject("data")?.optString("mode") ?: "audio"
                                        val feature = if (mode == "video") "video_calls" else "audio_calls"
                                        if (!featureEnabled(feature)) {
                                            send(Frame.Text(JSONObject().put("type", "error").put("error", if (feature == "video_calls") "تماس تصویری توسط مدیر غیرفعال شده است" else "تماس صوتی توسط مدیر غیرفعال شده است").toString()))
                                            continue
                                        }
                                    }
                                    if (type !in allowed) {
                                        send(Frame.Text(JSONObject().put("type","error").put("error","Unsupported event").toString()))
                                        continue
                                    }
                                    val target = event.optString("to").trim().lowercase()
                                    val groupId = event.optLong("groupId", -1L)
                                    val recipients = if (groupId > 0L) {
                                        if (!isGroupMember(groupId, user)) {
                                            send(Frame.Text(JSONObject().put("type","error").put("error","Group access denied").toString()))
                                            continue
                                        }
                                        val members = mutableListOf<String>()
                                        database.readableDatabase.rawQuery("SELECT username FROM group_members WHERE group_id=? AND username<>?", arrayOf(groupId.toString(), user)).use { c ->
                                            while (c.moveToNext()) members.add(c.getString(0))
                                        }
                                        members
                                    } else {
                                        if (target.isBlank() || target == user) {
                                            send(Frame.Text(JSONObject().put("type","error").put("error","A valid recipient is required").toString()))
                                            continue
                                        }
                                        val exists = database.readableDatabase.rawQuery("SELECT 1 FROM users WHERE username=? AND banned=0", arrayOf(target)).use { it.moveToFirst() }
                                        if (!exists) {
                                            send(Frame.Text(JSONObject().put("type","error").put("error","Recipient not found").toString()))
                                            continue
                                        }
                                        listOf(target)
                                    }
                                    val relay = JSONObject()
                                        .put("type", type)
                                        .put("from", user)
                                        .put("groupId", if (groupId > 0L) groupId else JSONObject.NULL)
                                        .put("data", event.optJSONObject("data") ?: JSONObject())
                                    recipients.forEach { recipient ->
                                        liveSockets[recipient]?.forEach { socket ->
                                            try { socket.send(Frame.Text(relay.toString())) } catch (_: Exception) { liveSockets[recipient]?.remove(socket) }
                                        }
                                        val notificationType = if (type == "call.invite") "incoming_call" else "call_event"
                                        if (type == "call.invite") {
                                            val values = android.content.ContentValues().apply {
                                                put("recipient", recipient); put("type", notificationType)
                                                put("created_at", System.currentTimeMillis()); put("is_read", 0)
                                            }
                                            database.writableDatabase.insert("notifications", null, values)
                                        }
                                    }
                                    send(Frame.Text(JSONObject().put("type","event.sent").put("eventType",type).put("recipients",recipients.size).toString()))
                                } catch (_: Exception) {
                                    send(Frame.Text(JSONObject().put("type","error").put("error","Invalid event payload").toString()))
                                }
                            }
                        } finally {
                            userSockets.remove(this)
                            if (userSockets.isEmpty()) {
                                liveSockets.remove(user, userSockets)
                                val presence = android.content.ContentValues().apply { put("username", user); put("last_seen_at", System.currentTimeMillis()) }
                                database.writableDatabase.insertWithOnConflict("user_presence", null, presence, SQLiteDatabase.CONFLICT_REPLACE)
                            }
                        }
                    }
                    get("/") { call.respondText("""{"name":"NOVA Server","api":"v1"}""", ContentType.Application.Json) }
                    get("/health") { call.respondText("""{"status":"ok","service":"NOVA-SERVER","version":"0.5.0","features":["media","channel-discussions","app-updates"]}""", ContentType.Application.Json) }
                    get("/api/features") { call.respondText(featureFlags().toString(), ContentType.Application.Json) }
                    get("/api/upload-limits") { call.respondText(uploadLimits().toString(), ContentType.Application.Json) }

                    get("/api/support/messages") {
                        val user = authenticated(call)
                        if (user == null) { call.respondText("""{"error":"Authentication required"}""", ContentType.Application.Json, HttpStatusCode.Unauthorized); return@get }
                        val cursor = database.readableDatabase.rawQuery("SELECT id,body,created_at FROM support_messages WHERE recipient=? ORDER BY id DESC LIMIT 100", arrayOf(user))
                        val result = JSONArray()
                        cursor.use { while (it.moveToNext()) result.put(JSONObject().put("id",it.getLong(0)).put("from","official_support").put("fromName","پشتیبانی رسمی").put("verified",true).put("text",it.getString(1)).put("time",it.getLong(2))) }
                        call.respondText(result.toString(), ContentType.Application.Json)
                    }

                    post("/admin/support-message") {
                        if (!requireOwner(call)) return@post
                        val input = JSONObject(call.receiveText())
                        val recipient = input.optString("recipient","*").trim().lowercase()
                        val body = input.optString("text").trim()
                        if (body.isBlank() || body.length > 4000) {
                            call.respondText("""{"error":"Message is required; max 4000 characters"}""", ContentType.Application.Json, HttpStatusCode.BadRequest)
                            return@post
                        }
                        val recipients = if (recipient == "*" || recipient == "all") {
                            val list = mutableListOf<String>()
                            database.readableDatabase.rawQuery("SELECT username FROM users WHERE banned=0", null).use { c -> while (c.moveToNext()) list.add(c.getString(0)) }
                            list
                        } else {
                            val exists = database.readableDatabase.rawQuery("SELECT 1 FROM users WHERE username=? AND banned=0", arrayOf(recipient)).use { it.moveToFirst() }
                            if (!exists) {
                                call.respondText("""{"error":"Recipient not found"}""", ContentType.Application.Json, HttpStatusCode.NotFound)
                                return@post
                            }
                            listOf(recipient)
                        }
                        val now = System.currentTimeMillis()
                        val db = database.writableDatabase
                        db.beginTransaction()
                        try {
                            recipients.forEach { target ->
                                val values = android.content.ContentValues().apply { put("recipient",target); put("body",body); put("created_at",now) }
                                db.insert("support_messages",null,values)
                            }
                            db.setTransactionSuccessful()
                        } finally { db.endTransaction() }
                        recipients.forEach { notifyLive(it,"message") }
                        call.respondText(JSONObject().put("sent",true).put("recipients",recipients.size).toString(), ContentType.Application.Json)
                    }

                    get("/api/notifications") {
                        val user = authenticated(call)
                        if (user == null) { call.respondText("""{"error":"Authentication required"}""", ContentType.Application.Json, HttpStatusCode.Unauthorized); return@get }
                        val limit = (call.request.queryParameters["limit"]?.toIntOrNull() ?: 50).coerceIn(1,100)
                        val cursor = database.readableDatabase.rawQuery("SELECT id,type,created_at FROM notifications WHERE recipient=? AND is_read=0 ORDER BY id DESC LIMIT ?", arrayOf(user,limit.toString()))
                        val result = JSONArray()
                        cursor.use { while (it.moveToNext()) result.put(JSONObject().put("id",it.getLong(0)).put("type",it.getString(1)).put("createdAt",it.getLong(2))) }
                        call.respondText(result.toString(), ContentType.Application.Json)
                    }

                    post("/api/notifications/read") {
                        val user = authenticated(call)
                        if (user == null) { call.respondText("""{"error":"Authentication required"}""", ContentType.Application.Json, HttpStatusCode.Unauthorized); return@post }
                        val changed = database.writableDatabase.update("notifications", android.content.ContentValues().apply { put("is_read",1) }, "recipient=? AND is_read=0", arrayOf(user))
                        call.respondText(JSONObject().put("markedRead",changed).toString(), ContentType.Application.Json)
                    }

                    get("/api/app-update") {
                        val latest = database.readableDatabase.rawQuery("SELECT version_code,version_name,notes,created_at,apk_path FROM app_releases ORDER BY version_code DESC LIMIT 1", null)
                        latest.use {
                            if (!it.moveToFirst()) {
                                call.respondText(JSONObject().put("available",false).put("versionCode",1).toString(), ContentType.Application.Json)
                            } else {
                                val current = call.request.queryParameters["versionCode"]?.toIntOrNull() ?: 1
                                val apk = File(it.getString(4))
                                val hash = if (apk.isFile) sha256(apk) else ""
                                call.respondText(JSONObject().put("available",it.getInt(0)>current).put("versionCode",it.getInt(0)).put("versionName",it.getString(1)).put("notes",it.getString(2)).put("createdAt",it.getLong(3)).put("sha256",hash).toString(), ContentType.Application.Json)
                            }
                        }
                    }

                    get("/api/app-update/download") {
                        val latest = database.readableDatabase.rawQuery("SELECT apk_path FROM app_releases ORDER BY version_code DESC LIMIT 1", null)
                        val path = latest.use { if (it.moveToFirst()) it.getString(0) else "" }
                        val file = File(path)
                        if (path.isBlank() || !file.exists()) call.respondText("""{"error":"No release uploaded"}""", ContentType.Application.Json, HttpStatusCode.NotFound)
                        else { call.response.header(HttpHeaders.ContentDisposition, "attachment; filename=nova-update.apk"); call.respondFile(file) }
                    }

                    post("/admin/app-update-file") {
                        if (!requireOwner(call)) return@post
                        val versionCode = call.request.queryParameters["versionCode"]?.toIntOrNull() ?: 0
                        val versionName = call.request.queryParameters["versionName"].orEmpty().trim().take(24)
                        val notes = call.request.queryParameters["notes"].orEmpty().trim().take(1000)
                        if (versionCode < 2 || versionName.isBlank()) {
                            call.respondText("""{"error":"کد نسخه و نام نسخه معتبر نیست"}""", ContentType.Application.Json, HttpStatusCode.BadRequest)
                            return@post
                        }
                        val latestCode = database.readableDatabase.rawQuery("SELECT MAX(version_code) FROM app_releases", null).use { if (it.moveToFirst()) it.getInt(0) else 0 }
                        if (versionCode <= latestCode) {
                            call.respondText("""{"error":"کد نسخه باید از نسخه منتشرشده فعلی بیشتر باشد"}""", ContentType.Application.Json, HttpStatusCode.Conflict)
                            return@post
                        }
                        val folder = File(filesDir, "releases").apply { mkdirs() }
                        val candidate = File(folder, "nova-" + versionCode + "-" + UUID.randomUUID() + "-check.apk")
                        try {
                            var received = 0L
                            var fileFound = false
                            call.receiveMultipart().forEachPart { part ->
                                try {
                                    if (part is PartData.FileItem && part.name == "apk") {
                                        if (fileFound) throw IllegalArgumentException("فقط یک فایل APK ارسال کن")
                                        fileFound = true
                                        part.streamProvider().use { input ->
                                            candidate.outputStream().buffered().use { output ->
                                                val buffer = ByteArray(64 * 1024)
                                                while (true) {
                                                    val count = input.read(buffer)
                                                    if (count < 0) break
                                                    received += count
                                                    if (received > 80L * 1024L * 1024L) throw IllegalArgumentException("حجم APK بیشتر از ۸۰ مگابایت است")
                                                    output.write(buffer, 0, count)
                                                }
                                            }
                                        }
                                    }
                                } finally { part.dispose() }
                            }
                            if (!fileFound || received < 1000L || !candidate.isFile) {
                                call.respondText("""{"error":"فایل APK دریافت نشد یا ناقص است"}""", ContentType.Application.Json, HttpStatusCode.BadRequest)
                                return@post
                            }
                            val signature = ByteArray(2)
                            candidate.inputStream().use { if (it.read(signature) != 2) throw IllegalArgumentException("فایل APK نامعتبر است") }
                            if (signature[0] != 0x50.toByte() || signature[1] != 0x4b.toByte()) {
                                call.respondText("""{"error":"فایل انتخاب‌شده APK معتبر نیست"}""", ContentType.Application.Json, HttpStatusCode.BadRequest)
                                return@post
                            }
                            @Suppress("DEPRECATION")
                            val archive = packageManager.getPackageArchiveInfo(candidate.absolutePath, 0)
                            if (archive == null || archive.packageName != "com.nova.messenger" || archive.versionCode != versionCode) {
                                call.respondText("""{"error":"نام بسته یا کد نسخه APK با NOVA Messenger مطابقت ندارد"}""", ContentType.Application.Json, HttpStatusCode.BadRequest)
                                return@post
                            }
                            val apk = File(folder, "nova-" + versionCode + ".apk")
                            if (apk.exists()) {
                                call.respondText("""{"error":"این کد نسخه قبلاً استفاده شده است"}""", ContentType.Application.Json, HttpStatusCode.Conflict)
                                return@post
                            }
                            if (!candidate.renameTo(apk)) throw IllegalStateException("ذخیره فایل APK ناموفق بود")
                            val values = android.content.ContentValues().apply {
                                put("version_code", versionCode)
                                put("version_name", versionName)
                                put("notes", notes)
                                put("apk_path", apk.absolutePath)
                                put("created_at", System.currentTimeMillis())
                            }
                            val inserted = database.writableDatabase.insert("app_releases", null, values)
                            if (inserted == -1L) {
                                apk.delete()
                                throw IllegalStateException("ثبت نسخه در پایگاه داده ناموفق بود")
                            }
                            call.respondText(JSONObject().put("uploaded", true).put("versionCode", versionCode)
                                .put("versionName", versionName).put("sha256", sha256(apk)).toString(), ContentType.Application.Json)
                        } catch (e: IllegalArgumentException) {
                            call.respondText(JSONObject().put("error", e.message ?: "فایل APK نامعتبر است").toString(), ContentType.Application.Json, HttpStatusCode.BadRequest)
                        } finally {
                            if (candidate.exists()) candidate.delete()
                        }
                    }

                    post("/admin/app-update") {
                        if (!requireOwner(call)) return@post
                        val input = JSONObject(call.receiveText())
                        val versionCode = input.optInt("versionCode", 0)
                        val versionName = input.optString("versionName").trim().take(24)
                        val notes = input.optString("notes").trim().take(1000)
                        val encoded = input.optString("apkBase64")
                        if (versionCode < 2 || versionName.isBlank() || encoded.isBlank() || encoded.length > 110000000) {
                            call.respondText("""{"error":"Provide versionCode >= 2, versionName and an APK under 80 MB"}""", ContentType.Application.Json, HttpStatusCode.BadRequest)
                            return@post
                        }
                        val bytes = try { Base64.decode(encoded, Base64.DEFAULT) } catch (_: Exception) { byteArrayOf() }
                        if (bytes.size < 1000 || bytes.size > 80 * 1024 * 1024 || bytes[0] != 0x50.toByte() || bytes[1] != 0x4b.toByte()) {
                            call.respondText("""{"error":"Invalid APK file or file is too large"}""", ContentType.Application.Json, HttpStatusCode.BadRequest)
                            return@post
                        }
                        val latestCode = database.readableDatabase.rawQuery("SELECT MAX(version_code) FROM app_releases", null).use { if (it.moveToFirst()) it.getInt(0) else 0 }
                        if (versionCode <= latestCode) {
                            call.respondText("""{"error":"Version code must be greater than the currently published version"}""", ContentType.Application.Json, HttpStatusCode.Conflict)
                            return@post
                        }
                        val folder = File(filesDir, "releases").apply { mkdirs() }
                        val candidate = File(folder, "nova-$versionCode-check.apk")
                        candidate.writeBytes(bytes)
                        try {
                            @Suppress("DEPRECATION")
                            val archive = packageManager.getPackageArchiveInfo(candidate.absolutePath, 0)
                            if (archive == null || archive.packageName != "com.nova.messenger" || archive.versionCode != versionCode) {
                                call.respondText("""{"error":"APK package name or version code does not match NOVA Messenger"}""", ContentType.Application.Json, HttpStatusCode.BadRequest)
                                return@post
                            }
                            val apk = File(folder, "nova-$versionCode.apk")
                            if (apk.exists()) apk.delete()
                            if (!candidate.renameTo(apk)) throw IllegalStateException("Could not save uploaded APK")
                            val values = android.content.ContentValues().apply { put("version_code",versionCode); put("version_name",versionName); put("notes",notes); put("apk_path",apk.absolutePath); put("created_at",System.currentTimeMillis()) }
                            database.writableDatabase.insert("app_releases",null,values)
                            call.respondText(JSONObject().put("uploaded",true).put("versionCode",versionCode).put("versionName",versionName).put("sha256",sha256(apk)).toString(), ContentType.Application.Json)
                        } finally {
                            if (candidate.exists()) candidate.delete()
                        }
                    }


                    post("/api/media/stream") {
                        val user = authenticated(call)
                        if (user == null) {
                            call.respondText("""{"error":"Authentication required"}""", ContentType.Application.Json, HttpStatusCode.Unauthorized)
                            return@post
                        }
                        if (!allowMessaging(call, user)) return@post

                        val params = call.request.queryParameters
                        val targetType = params["targetType"].orEmpty().lowercase()
                        val recipient = params["recipient"].orEmpty().trim().lowercase()
                        val targetId = params["targetId"].orEmpty().trim()
                        val name = params["name"].orEmpty().replace(Regex("[^A-Za-z0-9._ -]"), "_").take(80).ifBlank { "attachment" }
                        val mime = params["mime"].orEmpty().lowercase().take(100)
                        val asSticker = params["asSticker"] == "true"
                        if (mime.isBlank()) {
                            call.respondText("""{"error":"MIME type is required"}""", ContentType.Application.Json, HttpStatusCode.BadRequest)
                            return@post
                        }
                        if (asSticker && !mime.startsWith("image/")) {
                            call.respondText("""{"error":"Stickers must be images"}""", ContentType.Application.Json, HttpStatusCode.BadRequest)
                            return@post
                        }
                        val mediaKind = when {
                            mime.startsWith("image/") -> "photo"
                            mime.startsWith("video/") -> "video"
                            mime.startsWith("audio/") && name.startsWith("nova_voice_") -> "voice"
                            mime.startsWith("audio/") -> "audio"
                            else -> "file"
                        }
                        val mediaFeature = when (mediaKind) {
                            "photo" -> "photo_sharing"
                            "voice" -> "voice_messages"
                            else -> "file_sharing"
                        }
                        val mediaMessage = when (mediaFeature) {
                            "photo_sharing" -> "ارسال عکس توسط مدیر غیرفعال شده است"
                            "voice_messages" -> "ارسال پیام صوتی توسط مدیر غیرفعال شده است"
                            else -> "ارسال فایل توسط مدیر غیرفعال شده است"
                        }
                        if (!allowFeature(call, mediaFeature, mediaMessage)) return@post
                        val limits = uploadLimits()
                        val maxBytes = limits.optLong(mediaKind, 10L) * 1024L * 1024L

                        val allowed = when (targetType) {
                            "direct" -> recipient.isNotBlank() && database.readableDatabase.rawQuery("SELECT 1 FROM users WHERE username=? AND banned=0", arrayOf(recipient)).use { it.moveToFirst() }
                            "group" -> targetId.toLongOrNull()?.let { isGroupMember(it,user) } == true
                            "channel" -> targetId.toLongOrNull()?.let { id -> database.readableDatabase.rawQuery("SELECT owner FROM channels WHERE id=?",arrayOf(id.toString())).use { it.moveToFirst() && it.getString(0)==user } } == true
                            "group_avatar" -> targetId.toLongOrNull()?.let { id -> database.readableDatabase.rawQuery("SELECT owner FROM chat_groups WHERE id=?",arrayOf(id.toString())).use { it.moveToFirst() && it.getString(0)==user } } == true
                            "channel_avatar" -> targetId.toLongOrNull()?.let { id -> database.readableDatabase.rawQuery("SELECT owner FROM channels WHERE id=?",arrayOf(id.toString())).use { it.moveToFirst() && it.getString(0)==user } } == true
                            "discussion" -> targetId.toLongOrNull()?.let { id -> isChannelMember(id,user) } == true
                            else -> false
                        }
                        if (!allowed) {
                            call.respondText("""{"error":"You do not have permission to send media here"}""", ContentType.Application.Json, HttpStatusCode.Forbidden)
                            return@post
                        }

                        val folder = File(filesDir,"media").apply { mkdirs() }
                        val id = System.currentTimeMillis().toString() + "-" + UUID.randomUUID().toString().take(8)
                        val file = File(folder,id)
                        var total = 0L
                        try {
                            call.receiveStream().use { input ->
                                file.outputStream().buffered(64 * 1024).use { output ->
                                    val buffer = ByteArray(64 * 1024)
                                    while (true) {
                                        val count = input.read(buffer)
                                        if (count < 0) break
                                        total += count.toLong()
                                        if (total > maxBytes) {
                                            throw IllegalArgumentException("UPLOAD_LIMIT")
                                        }
                                        output.write(buffer,0,count)
                                    }
                                }
                            }
                            if (total <= 0L) throw IllegalArgumentException("EMPTY_UPLOAD")
                            val values = android.content.ContentValues().apply {
                                put("sender",user); put("target_type",targetType)
                                put("target_id",if(targetType=="direct") recipient else targetId)
                                put("recipient",recipient); put("name",name); put("mime",mime)
                                put("path",file.absolutePath); put("size",total); put("created_at",System.currentTimeMillis())
                            }
                            val mediaId = database.writableDatabase.insert("media_files",null,values)
                            if (mediaId <= 0L) throw IllegalStateException("Could not save media metadata")
                            if (targetType == "group_avatar") {
                                database.writableDatabase.execSQL("UPDATE chat_groups SET avatar_media_id=? WHERE id=?", arrayOf(mediaId,targetId.toLong()))
                            } else if (targetType == "channel_avatar") {
                                database.writableDatabase.execSQL("UPDATE channels SET avatar_media_id=? WHERE id=?", arrayOf(mediaId,targetId.toLong()))
                            } else {
                                val marker = if (asSticker) "[[sticker:$mediaId]]" else "[[media:$mediaId]]"
                                val stamp = System.currentTimeMillis()
                                when (targetType) {
                                    "direct" -> {
                                        val m=android.content.ContentValues().apply { put("sender",user); put("recipient",recipient); put("body",marker); put("created_at",stamp) }
                                        database.writableDatabase.insert("messages",null,m)
                                        notifyLive(recipient,"message")
                                    }
                                    "group" -> {
                                        val groupId=targetId.toLong()
                                        val m=android.content.ContentValues().apply { put("group_id",groupId); put("sender",user); put("body",marker); put("created_at",stamp) }
                                        val messageId = database.writableDatabase.insert("group_messages",null,m)
                                        if (messageId <= 0L) {
                                            database.writableDatabase.delete("media_files","id=?",arrayOf(mediaId.toString()))
                                            file.delete()
                                            call.respondText("""{"error":"ثبت پیوست در گروه ناموفق بود"}""",ContentType.Application.Json,HttpStatusCode.InternalServerError)
                                            return@post
                                        }
                                        notifyGroupMembers(groupId,"group_message",user)
                                    }
                                    "channel" -> {
                                        val channelId=targetId.toLong()
                                        val m=android.content.ContentValues().apply { put("channel_id",channelId); put("sender",user); put("body",marker); put("created_at",stamp) }
                                        database.writableDatabase.insert("channel_posts",null,m)
                                        notifyChannelMembers(channelId,"channel_post",user)
                                    }
                                    "discussion" -> {
                                        val channelId=targetId.toLong()
                                        val m=android.content.ContentValues().apply { put("channel_id",channelId); put("sender",user); put("body",marker); put("created_at",stamp) }
                                        database.writableDatabase.insert("channel_discussion_messages",null,m)
                                        notifyChannelMembers(channelId,"discussion_message",user)
                                    }
                                }
                            }
                            call.respondText(JSONObject().put("uploaded",true).put("mediaId",mediaId).put("name",name).put("size",total).toString(),ContentType.Application.Json)
                        } catch (e: IllegalArgumentException) {
                            file.delete()
                            if (e.message == "UPLOAD_LIMIT") {
                                call.respondText(JSONObject().put("error","حجم فایل از محدودیت تعیین‌شده بیشتر است").put("maxMB",limits.optLong(mediaKind,10L)).toString(),ContentType.Application.Json,HttpStatusCode.PayloadTooLarge)
                            } else {
                                call.respondText("""{"error":"Empty upload"}""",ContentType.Application.Json,HttpStatusCode.BadRequest)
                            }
                        } catch (e: Exception) {
                            file.delete()
                            throw e
                        }
                    }

                    post("/api/media") {
                        val user = authenticated(call)
                        if (user == null) { call.respondText("""{"error":"Authentication required"}""", ContentType.Application.Json, HttpStatusCode.Unauthorized); return@post }

                        if (!allowMessaging(call, user)) return@post
                        val input = JSONObject(call.receiveText())
                        val targetType = input.optString("targetType").lowercase()
                        val recipient = input.optString("recipient").trim().lowercase()
                        val targetId = input.optString("targetId").trim()
                        val name = input.optString("name").replace(Regex("[^A-Za-z0-9._ -]"), "_").take(80).ifBlank { "attachment" }
                        val mime = input.optString("mime").lowercase().take(100)
                        val mediaKind = when {
                            mime.startsWith("image/") -> "photo"
                            mime.startsWith("video/") -> "video"
                            mime.startsWith("audio/") && name.startsWith("nova_voice_") -> "voice"
                            mime.startsWith("audio/") -> "audio"
                            else -> "file"
                        }
                        val mediaFeature = when (mediaKind) {
                            "photo" -> "photo_sharing"
                            "voice" -> "voice_messages"
                            else -> "file_sharing"
                        }
                        val mediaMessage = when (mediaFeature) {
                            "photo_sharing" -> "ارسال عکس توسط مدیر غیرفعال شده است"
                            "voice_messages" -> "ارسال پیام صوتی توسط مدیر غیرفعال شده است"
                            else -> "ارسال فایل توسط مدیر غیرفعال شده است"
                        }
                        if (!allowFeature(call, mediaFeature, mediaMessage)) return@post
                        val limits = uploadLimits()
                        val maxBytes = limits.optLong(mediaKind, 10L) * 1024L * 1024L
                        val encoded = input.optString("data")
                        if (encoded.isBlank() || encoded.length > 70000000 || mime.isBlank()) {
                            call.respondText(JSONObject().put("error", "داده فایل نامعتبر یا بیش از حد بزرگ است").put("maxMB", limits.optLong(mediaKind,10L)).toString(), ContentType.Application.Json, HttpStatusCode.BadRequest); return@post
                        }
                        val bytes = try { Base64.decode(encoded, Base64.DEFAULT) } catch (_: Exception) { byteArrayOf() }
                        if (bytes.isEmpty() || bytes.size.toLong() > maxBytes) {
                            call.respondText(JSONObject().put("error", "حجم فایل از محدودیت تعیین‌شده بیشتر است").put("maxMB", limits.optLong(mediaKind,10L)).toString(), ContentType.Application.Json, HttpStatusCode.PayloadTooLarge); return@post
                        }
                        val allowed = when (targetType) {
                            "direct" -> recipient.isNotBlank() && database.readableDatabase.rawQuery("SELECT 1 FROM users WHERE username=? AND banned=0", arrayOf(recipient)).use { it.moveToFirst() }
                            "group" -> targetId.toLongOrNull()?.let { isGroupMember(it,user) } == true
                            "channel" -> targetId.toLongOrNull()?.let { id -> database.readableDatabase.rawQuery("SELECT owner FROM channels WHERE id=?",arrayOf(id.toString())).use { it.moveToFirst() && it.getString(0)==user } } == true
                            "group_avatar" -> targetId.toLongOrNull()?.let { id -> database.readableDatabase.rawQuery("SELECT owner FROM chat_groups WHERE id=?",arrayOf(id.toString())).use { it.moveToFirst() && it.getString(0)==user } } == true
                            "channel_avatar" -> targetId.toLongOrNull()?.let { id -> database.readableDatabase.rawQuery("SELECT owner FROM channels WHERE id=?",arrayOf(id.toString())).use { it.moveToFirst() && it.getString(0)==user } } == true
                            "discussion" -> targetId.toLongOrNull()?.let { id -> isChannelMember(id,user) } == true
                            else -> false
                        }
                        if (!allowed) { call.respondText("""{"error":"You do not have permission to send media here"}""", ContentType.Application.Json, HttpStatusCode.Forbidden); return@post }
                        val folder = File(filesDir,"media").apply { mkdirs() }
                        val id = System.currentTimeMillis().toString() + "-" + UUID.randomUUID().toString().take(8)
                        val file = File(folder,id)
                        file.writeBytes(bytes)
                        val values = android.content.ContentValues().apply { put("sender",user); put("target_type",targetType); put("target_id",if(targetType=="direct") recipient else targetId); put("recipient",recipient); put("name",name); put("mime",mime); put("path",file.absolutePath); put("size",bytes.size); put("created_at",System.currentTimeMillis()) }
                        val mediaId = database.writableDatabase.insert("media_files",null,values)
                        val asSticker = input.optBoolean("asSticker", false)
                        if (asSticker && !mime.startsWith("image/")) {
                            file.delete()
                            database.writableDatabase.delete("media_files", "id=?", arrayOf(mediaId.toString()))
                            call.respondText("""{"error":"Stickers must be images"}""", ContentType.Application.Json, HttpStatusCode.BadRequest)
                            return@post
                        }
                        val marker = if (asSticker) "[[sticker:$mediaId]]" else "[[media:$mediaId]]"
                        val stamp = System.currentTimeMillis()
                        if (targetType == "group_avatar") {
                            database.writableDatabase.execSQL("UPDATE chat_groups SET avatar_media_id=? WHERE id=?", arrayOf(mediaId, targetId.toLong()))
                        } else if (targetType == "channel_avatar") {
                            database.writableDatabase.execSQL("UPDATE channels SET avatar_media_id=? WHERE id=?", arrayOf(mediaId, targetId.toLong()))
                        } else when(targetType) {
                            "direct" -> {
                                val m=android.content.ContentValues().apply { put("sender",user); put("recipient",recipient); put("body",marker); put("created_at",stamp) }
                                database.writableDatabase.insert("messages",null,m)
                                notifyLive(recipient,"message")
                            }
                            "group" -> {
                                val groupId=targetId.toLong()
                                val m=android.content.ContentValues().apply { put("group_id",groupId); put("sender",user); put("body",marker); put("created_at",stamp) }
                                database.writableDatabase.insert("group_messages",null,m)
                                notifyGroupMembers(groupId,"group_message",user)
                            }
                            "channel" -> {
                                val channelId=targetId.toLong()
                                val m=android.content.ContentValues().apply { put("channel_id",channelId); put("sender",user); put("body",marker); put("created_at",stamp) }
                                database.writableDatabase.insert("channel_posts",null,m)
                                notifyChannelMembers(channelId,"channel_post",user)
                            }
                            "discussion" -> {
                                val channelId=targetId.toLong()
                                val m=android.content.ContentValues().apply { put("channel_id",channelId); put("sender",user); put("body",marker); put("created_at",stamp) }
                                database.writableDatabase.insert("channel_discussion_messages",null,m)
                                notifyChannelMembers(channelId,"discussion_message",user)
                            }
                        }
                        call.respondText(JSONObject().put("uploaded",true).put("mediaId",mediaId).put("name",name).put("size",bytes.size).toString(),ContentType.Application.Json)
                    }

                    post("/api/media/{id}/view") {
                        val user = authenticated(call)
                        if (user == null) { call.respondText("""{"error":"Authentication required"}""",ContentType.Application.Json,HttpStatusCode.Unauthorized); return@post }
                        val id = call.parameters["id"]?.toLongOrNull()
                        if (id == null) { call.respondText("""{"error":"Invalid media id"}""",ContentType.Application.Json,HttpStatusCode.BadRequest); return@post }
                        val row = database.readableDatabase.rawQuery("SELECT sender,target_type,target_id,recipient FROM media_files WHERE id=?",arrayOf(id.toString()))
                        var allowed = false
                        row.use { if (it.moveToFirst()) {
                            val sender=it.getString(0); val type=it.getString(1); val target=it.getString(2); val recipient=it.getString(3)
                            allowed = sender==user || when(type) {
                                "direct" -> user==recipient
                                "group","group_avatar" -> target.toLongOrNull()?.let { gid -> isGroupMember(gid,user) } == true
                                "channel","discussion","channel_avatar" -> target.toLongOrNull()?.let { cid -> isChannelMember(cid,user) } == true
                                else -> false
                            }
                        } }
                        if (!allowed) { call.respondText("""{"error":"Media not found or access denied"}""",ContentType.Application.Json,HttpStatusCode.NotFound); return@post }
                        database.writableDatabase.execSQL("INSERT OR IGNORE INTO media_views(media_id,username,viewed_at) VALUES(?,?,?)",arrayOf(id,user,System.currentTimeMillis()))
                        call.respondText(JSONObject().put("viewed",true).toString(),ContentType.Application.Json)
                    }

                    post("/api/media/{id}/download") {
                        val user = authenticated(call)
                        if (user == null) { call.respondText("""{"error":"Authentication required"}""",ContentType.Application.Json,HttpStatusCode.Unauthorized); return@post }
                        val id = call.parameters["id"]?.toLongOrNull()
                        if (id == null) { call.respondText("""{"error":"Invalid media id"}""",ContentType.Application.Json,HttpStatusCode.BadRequest); return@post }
                        val row = database.readableDatabase.rawQuery("SELECT sender,target_type,target_id,recipient,path FROM media_files WHERE id=?",arrayOf(id.toString()))
                        var allowed = false; var exists = false
                        row.use { if (it.moveToFirst()) {
                            exists = File(it.getString(4)).exists()
                            val sender=it.getString(0); val type=it.getString(1); val target=it.getString(2); val recipient=it.getString(3)
                            allowed = sender==user || when(type) {
                                "direct" -> user==recipient
                                "group","group_avatar" -> target.toLongOrNull()?.let { gid -> isGroupMember(gid,user) } == true
                                "channel","discussion","channel_avatar" -> target.toLongOrNull()?.let { cid -> isChannelMember(cid,user) } == true
                                else -> false
                            }
                        } }
                        if (!allowed || !exists) { call.respondText("""{"error":"Media not found or access denied"}""",ContentType.Application.Json,HttpStatusCode.NotFound); return@post }
                        database.writableDatabase.execSQL("INSERT INTO media_downloads(media_id,username,downloaded_at) VALUES(?,?,?)",arrayOf(id,user,System.currentTimeMillis()))
                        call.respondText(JSONObject().put("downloaded",true).toString(),ContentType.Application.Json)
                    }

                    get("/api/media/{id}/stats") {
                        val user = authenticated(call)
                        if (user == null) { call.respondText("""{"error":"Authentication required"}""",ContentType.Application.Json,HttpStatusCode.Unauthorized); return@get }
                        val id = call.parameters["id"]?.toLongOrNull()
                        if (id == null) { call.respondText("""{"error":"Invalid media id"}""",ContentType.Application.Json,HttpStatusCode.BadRequest); return@get }
                        val row = database.readableDatabase.rawQuery("SELECT sender,target_type,target_id,recipient,size FROM media_files WHERE id=?",arrayOf(id.toString()))
                        var allowed = false; var size = 0L
                        row.use { if (it.moveToFirst()) {
                            val sender=it.getString(0); val type=it.getString(1); val target=it.getString(2); val recipient=it.getString(3); size=it.getLong(4)
                            allowed = sender==user || when(type) {
                                "direct" -> user==recipient
                                "group","group_avatar" -> target.toLongOrNull()?.let { gid -> isGroupMember(gid,user) } == true
                                "channel","discussion","channel_avatar" -> target.toLongOrNull()?.let { cid -> isChannelMember(cid,user) } == true
                                else -> false
                            }
                        } }
                        if (!allowed) { call.respondText("""{"error":"Media not found or access denied"}""",ContentType.Application.Json,HttpStatusCode.NotFound); return@get }
                        val db=database.readableDatabase
                        val views=db.rawQuery("SELECT COUNT(*) FROM media_views WHERE media_id=?",arrayOf(id.toString())).use { if(it.moveToFirst()) it.getInt(0) else 0 }
                        val downloads=db.rawQuery("SELECT COUNT(*) FROM media_downloads WHERE media_id=?",arrayOf(id.toString())).use { if(it.moveToFirst()) it.getInt(0) else 0 }
                        call.respondText(JSONObject().put("mediaId",id).put("views",views).put("downloads",downloads).put("size",size).toString(),ContentType.Application.Json)
                    }

                    get("/api/media/{id}") {
                        val user = authenticated(call)
                        if (user == null) { call.respondText("""{"error":"Authentication required"}""",ContentType.Application.Json,HttpStatusCode.Unauthorized); return@get }
                        val id = call.parameters["id"]?.toLongOrNull()
                        if (id == null) { call.respondText("""{"error":"Invalid media id"}""",ContentType.Application.Json,HttpStatusCode.BadRequest); return@get }
                        val cursor = database.readableDatabase.rawQuery("SELECT sender,target_type,target_id,recipient,name,mime,path FROM media_files WHERE id=?",arrayOf(id.toString()))
                        var path=""; var mime="application/octet-stream"; var name="attachment"; var allowed=false
                        cursor.use { if(it.moveToFirst()) {
                            val sender=it.getString(0); val type=it.getString(1); val target=it.getString(2); val recipient=it.getString(3)
                            name=it.getString(4); mime=it.getString(5); path=it.getString(6)
                            allowed = sender==user || when(type) {
                                "direct" -> user==recipient
                                "group" -> target.toLongOrNull()?.let { gid -> isGroupMember(gid,user) } == true
                                "group_avatar" -> target.toLongOrNull()?.let { gid -> isGroupMember(gid,user) } == true
                                "channel","discussion" -> target.toLongOrNull()?.let { cid -> isChannelMember(cid,user) } == true
                                "channel_avatar" -> target.toLongOrNull()?.let { cid -> isChannelMember(cid,user) } == true
                                else -> false
                            }
                        } }
                        val file=File(path)
                        if(!allowed || !file.exists()) call.respondText("""{"error":"Media not found or access denied"}""",ContentType.Application.Json,HttpStatusCode.NotFound)
                        else {
                            call.response.header(HttpHeaders.ContentDisposition,"inline; filename=\"$name\"")
                            call.respondBytes(file.readBytes(),ContentType.parse(mime))
                        }
                    }

                    post("/admin/owner/login") {
                        val input=JSONObject(call.receiveText())
                        val username=input.optString("username").trim().lowercase()
                        val password=input.optString("password")
                        val cursor=database.readableDatabase.rawQuery("SELECT salt,password_hash,is_owner,banned FROM users WHERE username=?",arrayOf(username))
                        var valid=false
                        var isOwner=false
                        var banned=false
                        cursor.use { if(it.moveToFirst()) { valid=passwordHash(password,it.getString(0).hexToBytes())==it.getString(1); isOwner=it.getInt(2)==1; banned=it.getInt(3)==1 } }
                        if(!valid || !isOwner || banned) {
                            call.respondText("""{"error":"Invalid owner username or password"}""",ContentType.Application.Json,HttpStatusCode.Unauthorized)
                            return@post
                        }
                        val token = issueSession(username)
                        call.respondText(JSONObject().put("owner",username).put("token",token).toString(),ContentType.Application.Json)
                    }

                    post("/admin/owner") {
                        val input = JSONObject(call.receiveText())
                        val username = input.optString("username").trim().lowercase()
                        val password = input.optString("password")
                        val ownerExists = database.readableDatabase.rawQuery("SELECT 1 FROM users WHERE is_owner=1 LIMIT 1", null).use { it.moveToFirst() }
                        if (ownerExists) {
                            call.respondText("""{"error":"Owner has already been assigned"}""", ContentType.Application.Json, HttpStatusCode.Conflict)
                            return@post
                        }
                        val account = database.readableDatabase.rawQuery("SELECT salt,password_hash,banned FROM users WHERE username=?", arrayOf(username))
                        var validAccount = false
                        account.use {
                            if (it.moveToFirst()) {
                                validAccount = password.isNotBlank() &&
                                    passwordHash(password, it.getString(0).hexToBytes()) == it.getString(1) &&
                                    it.getInt(2) == 0
                            }
                        }
                        if (!validAccount) {
                            call.respondText("""{"error":"نام کاربری یا گذرواژه مدیر معتبر نیست"}""", ContentType.Application.Json, HttpStatusCode.Unauthorized)
                            return@post
                        }
                        val values = android.content.ContentValues().apply { put("is_owner", 1) }
                        val changed = database.writableDatabase.update("users", values, "username=? AND is_owner=0", arrayOf(username))
                        if (changed == 0) {
                            call.respondText("""{"error":"حساب مدیر پیدا نشد یا قبلاً تعیین شده است"}""", ContentType.Application.Json, HttpStatusCode.Conflict)
                        } else {
                            val token = issueSession(username)
                            call.respondText(JSONObject().put("owner", username).put("token", token).toString(), ContentType.Application.Json)
                        }
                    }

                    post("/admin/owner/assign") {
                        if (!requireOwner(call)) return@post
                        val input = JSONObject(call.receiveText())
                        val username = input.optString("username").trim().lowercase()
                        if (username.isBlank()) {
                            call.respondText("""{"error":"نام کاربری معتبر نیست"}""", ContentType.Application.Json, HttpStatusCode.BadRequest)
                            return@post
                        }
                        val account = database.readableDatabase.rawQuery("SELECT banned FROM users WHERE username=?", arrayOf(username))
                        var exists = false
                        var banned = false
                        account.use { if (it.moveToFirst()) { exists = true; banned = it.getInt(0) == 1 } }
                        if (!exists || banned) {
                            call.respondText(JSONObject().put("error", if (!exists) "حساب کاربری پیدا نشد" else "حساب مسدودشده نمی‌تواند مالک شود").toString(), ContentType.Application.Json, HttpStatusCode.Conflict)
                            return@post
                        }
                        val db = database.writableDatabase
                        db.beginTransaction()
                        try {
                            db.execSQL("UPDATE users SET is_owner=0 WHERE is_owner=1")
                            db.execSQL("UPDATE users SET is_owner=1 WHERE username=?", arrayOf(username))
                            db.setTransactionSuccessful()
                        } finally { db.endTransaction() }
                        call.respondText(JSONObject().put("owner", username).put("success", true).toString(), ContentType.Application.Json)
                    }

                    get("/admin/stats") {
                        if (!requireOwner(call)) return@get
                        fun countRows(sql: String): Int = database.readableDatabase.rawQuery(sql, null).use { if (it.moveToFirst()) it.getInt(0) else 0 }
                        val result = JSONObject()
                            .put("users", countRows("SELECT COUNT(*) FROM users"))
                            .put("online", liveSockets.keys.count { user -> liveSockets[user]?.isNotEmpty() == true })
                            .put("messages", countRows("SELECT COUNT(*) FROM messages"))
                            .put("groups", countRows("SELECT COUNT(*) FROM chat_groups"))
                            .put("channels", countRows("SELECT COUNT(*) FROM channels"))
                            .put("reports", countRows("SELECT COUNT(*) FROM reports WHERE status='open'"))
                        call.respondText(result.toString(), ContentType.Application.Json)
                    }

                    get("/admin/users") {
                        if (!requireOwner(call)) return@get
                        val cursor = database.readableDatabase.rawQuery("SELECT username,is_owner,banned,tags,verified,display_name,muted,phone_number FROM users ORDER BY username", null)
                        val result = JSONArray()
                        cursor.use {
                            while (it.moveToNext()) {
                                val username = it.getString(0)
                                val online = liveSockets[username]?.isNotEmpty() == true
                                result.put(JSONObject().put("username", username)
                                    .put("owner", it.getInt(1) == 1).put("banned", it.getInt(2) == 1)
                                    .put("tags", JSONArray(it.getString(3).split('|').filter { tag -> tag.isNotBlank() }))
                                    .put("verified", it.getInt(4) == 1).put("displayName", it.getString(5))
                                    .put("muted", it.getInt(6) == 1).put("phoneNumber",it.getString(7))
                                    .put("online", online))
                            }
                        }
                        call.respondText(result.toString(), ContentType.Application.Json)
                    }


                    delete("/admin/users/{username}") {
                        if (!requireOwner(call)) return@delete
                        val username = call.parameters["username"]?.trim()?.lowercase().orEmpty()
                        if (username.isBlank()) { call.respondText("""{"error":"Invalid username"}""",ContentType.Application.Json,HttpStatusCode.BadRequest); return@delete }
                        val isOwner = database.readableDatabase.rawQuery("SELECT is_owner FROM users WHERE username=?",arrayOf(username)).use { it.moveToFirst() && it.getInt(0)==1 }
                        if (isOwner) { call.respondText("""{"error":"Owner account cannot be deleted"}""",ContentType.Application.Json,HttpStatusCode.Forbidden); return@delete }
                        val db = database.writableDatabase
                        val mediaPaths = mutableListOf<String>()
                        db.rawQuery("SELECT path FROM media_files WHERE sender=?",arrayOf(username)).use { c -> while(c.moveToNext()) mediaPaths.add(c.getString(0)) }
                        db.beginTransaction()
                        try {
                            val groupIds = mutableListOf<String>()
                            db.rawQuery("SELECT id FROM chat_groups WHERE owner=?",arrayOf(username)).use { c -> while(c.moveToNext()) groupIds.add(c.getLong(0).toString()) }
                            groupIds.forEach { id -> db.delete("group_messages","group_id=?",arrayOf(id)); db.delete("group_members","group_id=?",arrayOf(id)); db.delete("voice_rooms","room_id=?",arrayOf(id)); db.delete("chat_groups","id=?",arrayOf(id)) }
                            val channelIds = mutableListOf<String>()
                            db.rawQuery("SELECT id FROM channels WHERE owner=?",arrayOf(username)).use { c -> while(c.moveToNext()) channelIds.add(c.getLong(0).toString()) }
                            channelIds.forEach { id -> db.delete("channel_posts","channel_id=?",arrayOf(id)); db.delete("channel_members","channel_id=?",arrayOf(id)); db.delete("channel_discussion_messages","channel_id=?",arrayOf(id)); db.delete("channels","id=?",arrayOf(id)) }
                            db.delete("messages","sender=? OR recipient=?",arrayOf(username,username))
                            db.delete("group_messages","sender=?",arrayOf(username))
                            db.delete("channel_posts","sender=?",arrayOf(username))
                            db.delete("channel_discussion_messages","sender=?",arrayOf(username))
                            db.delete("group_members","username=?",arrayOf(username))
                            db.delete("channel_members","username=?",arrayOf(username))
                            db.delete("auth_sessions","username=?",arrayOf(username))
                            db.delete("notifications","recipient=?",arrayOf(username))
                            db.delete("saved_messages","username=?",arrayOf(username))
                            db.delete("support_messages","recipient=?",arrayOf(username))
                            db.delete("reports","reporter=? OR reported=?",arrayOf(username,username))
                            db.delete("media_files","sender=?",arrayOf(username))
                            val removed = db.delete("users","username=?",arrayOf(username))
                            if (removed == 0) { db.endTransaction(); call.respondText("""{"error":"User not found"}""",ContentType.Application.Json,HttpStatusCode.NotFound); return@delete }
                            db.setTransactionSuccessful()
                        } finally { if (db.inTransaction()) db.endTransaction() }
                        sessions.entries.removeIf { it.value == username }
                        liveSockets.remove(username)?.forEach { try { it.close(CloseReason(CloseReason.Codes.NORMAL,"Account removed")) } catch (_:Exception) {} }
                        mediaPaths.forEach { try { File(it).delete() } catch (_:Exception) {} }
                        call.respondText(JSONObject().put("deleted",true).put("username",username).toString(),ContentType.Application.Json)
                    }

                    post("/admin/tags") {
                        if (!requireOwner(call)) return@post
                        val input = JSONObject(call.receiveText())
                        val username = input.optString("username").trim().lowercase()
                        val tag = input.optString("tag").trim().take(18)
                        if (tag.isBlank()) {
                            call.respondText("""{"error":"Tag is required"}""", ContentType.Application.Json, HttpStatusCode.BadRequest)
                            return@post
                        }
                        val cursor = database.readableDatabase.rawQuery("SELECT tags FROM users WHERE username=?", arrayOf(username))
                        var old = ""
                        cursor.use { if (it.moveToFirst()) old = it.getString(0) else {
                            call.respondText("""{"error":"User not found"}""", ContentType.Application.Json, HttpStatusCode.NotFound)
                            return@post
                        } }
                        val tags = (old.split('|').filter { it.isNotBlank() } + tag).distinct().take(5).joinToString("|")
                        val color = normalizeColor(input.optString("color", "#4CC9D8"))
                        val colorCursor = database.readableDatabase.rawQuery("SELECT tag_colors FROM users WHERE username=?", arrayOf(username))
                        var colorMap = JSONObject()
                        colorCursor.use { if (it.moveToFirst()) colorMap = JSONObject(it.getString(0)) }
                        colorMap.put(tag, color)
                        val values = android.content.ContentValues().apply { put("tags", tags); put("tag_colors", colorMap.toString()) }
                        database.writableDatabase.update("users", values, "username=?", arrayOf(username))
                        call.respondText(JSONObject().put("username", username).put("tags", JSONArray(tags.split('|').filter { it.isNotBlank() })).put("tagColors", colorMap).toString(), ContentType.Application.Json)
                    }

                    post("/admin/users/reset-password") {
                        if (!requireOwner(call)) return@post
                        val input = JSONObject(call.receiveText())
                        val username = input.optString("username").trim().lowercase()
                        if (username.isBlank()) {
                            call.respondText("""{"error":"Username required"}""", ContentType.Application.Json, HttpStatusCode.BadRequest)
                            return@post
                        }
                        val alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789"
                        val temporaryPassword = (1..14).map { alphabet[SecureRandom().nextInt(alphabet.length)] }.joinToString("")
                        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
                        val values = android.content.ContentValues().apply {
                            put("salt", salt.toHex())
                            put("password_hash", passwordHash(temporaryPassword, salt))
                        }
                        val changed = database.writableDatabase.update("users", values, "username=?", arrayOf(username))
                        if (changed == 0) {
                            call.respondText("""{"error":"User not found"}""", ContentType.Application.Json, HttpStatusCode.NotFound)
                        } else {
                            val activeTokens = mutableListOf<String>()
                            database.readableDatabase.rawQuery("SELECT token FROM auth_sessions WHERE username=?", arrayOf(username)).use { c -> while (c.moveToNext()) activeTokens.add(c.getString(0)) }
                            activeTokens.forEach { sessions.remove(it) }
                            database.writableDatabase.delete("auth_sessions", "username=?", arrayOf(username))
                            call.respondText(JSONObject().put("username", username).put("temporaryPassword", temporaryPassword).put("reset", true).toString(), ContentType.Application.Json)
                        }
                    }

                    post("/admin/verified") {
                        if (!requireOwner(call)) return@post
                        val input = JSONObject(call.receiveText())
                        val username = input.optString("username").trim().lowercase()
                        val verified = input.optBoolean("verified", true)
                        if (username.isBlank()) {
                            call.respondText("""{"error":"Username required"}""", ContentType.Application.Json, HttpStatusCode.BadRequest)
                            return@post
                        }
                        val changed = database.writableDatabase.update(
                            "users",
                            android.content.ContentValues().apply { put("verified", if (verified) 1 else 0) },
                            "username=?",
                            arrayOf(username)
                        )
                        if (changed == 0) {
                            call.respondText("""{"error":"User not found"}""", ContentType.Application.Json, HttpStatusCode.NotFound)
                        } else {
                            call.respondText(JSONObject().put("username", username).put("verified", verified).toString(), ContentType.Application.Json)
                        }
                    }

                    post("/admin/owner-color") {
                        if (!requireOwner(call)) return@post
                        val input = JSONObject(call.receiveText())
                        val color = normalizeColor(input.optString("color", "#5546A8"))
                        val ownerName = database.readableDatabase.rawQuery("SELECT username FROM users WHERE is_owner=1 LIMIT 1", null).use { if (it.moveToFirst()) it.getString(0) else "" }
                        if (ownerName.isBlank()) {
                            call.respondText("""{"error":"Owner not assigned"}""", ContentType.Application.Json, HttpStatusCode.NotFound)
                            return@post
                        }
                        val values = android.content.ContentValues().apply { put("owner_color", color) }
                        database.writableDatabase.update("users", values, "username=?", arrayOf(ownerName))
                        call.respondText(JSONObject().put("username", ownerName).put("ownerColor", color).toString(), ContentType.Application.Json)
                    }

                    get("/admin/features") {
                        if (!requireOwner(call)) return@get
                        call.respondText(featureFlags().toString(), ContentType.Application.Json)
                    }

                    get("/admin/upload-limits") {
                        if (!requireOwner(call)) return@get
                        call.respondText(uploadLimits().toString(), ContentType.Application.Json)
                    }

                    post("/admin/upload-limits") {
                        if (!requireOwner(call)) return@post
                        val input = JSONObject(call.receiveText())
                        val keys = setOf("photo", "video", "audio", "voice", "file")
                        val db = database.writableDatabase
                        keys.forEach { key ->
                            if (input.has(key)) {
                                val mb = input.optInt(key, -1)
                                if (mb !in 1..500) {
                                    call.respondText(JSONObject().put("error", "محدودیت هر نوع فایل باید بین ۱ تا ۵۰۰ مگابایت باشد").toString(), ContentType.Application.Json, HttpStatusCode.BadRequest)
                                    return@post
                                }
                                val row = android.content.ContentValues().apply {
                                    put("setting_key", "upload_limit_$key")
                                    put("setting_value", mb.toString())
                                }
                                db.insertWithOnConflict("app_settings", null, row, SQLiteDatabase.CONFLICT_REPLACE)
                            }
                        }
                        call.respondText(uploadLimits().toString(), ContentType.Application.Json)
                    }

                    post("/admin/features") {
                        if (!requireOwner(call)) return@post
                        val input = JSONObject(call.receiveText())
                        val allowedKeys = setOf("text_messages", "photo_sharing", "file_sharing", "voice_messages", "audio_calls", "video_calls", "groups", "channels")
                        val values = database.writableDatabase
                        values.beginTransaction()
                        try {
                            allowedKeys.forEach { key ->
                                if (input.has(key)) {
                                    val row = android.content.ContentValues().apply {
                                        put("setting_key", key)
                                        put("setting_value", if (input.optBoolean(key, true)) "1" else "0")
                                    }
                                    values.insertWithOnConflict("app_settings", null, row, SQLiteDatabase.CONFLICT_REPLACE)
                                }
                            }
                            values.setTransactionSuccessful()
                        } finally { values.endTransaction() }
                        call.respondText(featureFlags().toString(), ContentType.Application.Json)
                    }

                    post("/admin/ban") {
                        if (!requireOwner(call)) return@post
                        val input = JSONObject(call.receiveText())
                        val username = input.optString("username").trim().lowercase()
                        val banned = input.optBoolean("banned", true)
                        val isOwner = database.readableDatabase.rawQuery("SELECT is_owner FROM users WHERE username=?", arrayOf(username)).use { it.moveToFirst() && it.getInt(0) == 1 }
                        if (isOwner) {
                            call.respondText("""{"error":"Owner account cannot be banned"}""", ContentType.Application.Json, HttpStatusCode.Forbidden)
                            return@post
                        }
                        val values = android.content.ContentValues().apply { put("banned", if (banned) 1 else 0) }
                        val changed = database.writableDatabase.update("users", values, "username=?", arrayOf(username))
                        if (changed == 0) call.respondText("""{"error":"User not found"}""", ContentType.Application.Json, HttpStatusCode.NotFound)
                        else {
                            if (banned) sessions.entries.removeIf { it.value == username }
                            call.respondText(JSONObject().put("username", username).put("banned", banned).toString(), ContentType.Application.Json)
                        }
                    }

                    post("/admin/mute") {
                        if (!requireOwner(call)) return@post
                        val input = JSONObject(call.receiveText())
                        val username = input.optString("username").trim().lowercase()
                        val muted = input.optBoolean("muted", true)
                        val isOwner = database.readableDatabase.rawQuery("SELECT is_owner FROM users WHERE username=?", arrayOf(username)).use { it.moveToFirst() && it.getInt(0) == 1 }
                        if (isOwner) {
                            call.respondText("""{"error":"Owner account cannot be muted"}""", ContentType.Application.Json, HttpStatusCode.Forbidden)
                            return@post
                        }
                        val values = android.content.ContentValues().apply { put("muted", if (muted) 1 else 0) }
                        val changed = database.writableDatabase.update("users", values, "username=?", arrayOf(username))
                        if (changed == 0) call.respondText("""{"error":"User not found"}""", ContentType.Application.Json, HttpStatusCode.NotFound)
                        else call.respondText(JSONObject().put("username", username).put("muted", muted).toString(), ContentType.Application.Json)
                    }

                    get("/admin/reports") {
                        if (!requireOwner(call)) return@get
                        val cursor = database.readableDatabase.rawQuery("SELECT id,reporter,reported,reason,details,created_at,status FROM reports ORDER BY id DESC LIMIT 200", null)
                        val result = JSONArray()
                        cursor.use { while (it.moveToNext()) result.put(JSONObject().put("id",it.getLong(0)).put("reporter",it.getString(1)).put("reported",it.getString(2)).put("reason",it.getString(3)).put("details",it.getString(4)).put("time",it.getLong(5)).put("status",it.getString(6))) }
                        call.respondText(result.toString(), ContentType.Application.Json)
                    }


                    // Voice rooms share the existing authenticated group-call signaling transport.
                    post("/api/voice-rooms") {
                        val user = authenticated(call)
                        if (user == null) { call.respondText("""{"error":"Authentication required"}""", ContentType.Application.Json, HttpStatusCode.Unauthorized); return@post }
                        val canCreate = database.readableDatabase.rawQuery("SELECT is_owner,tags FROM users WHERE username=?", arrayOf(user)).use { c ->
                            c.moveToFirst() && (c.getInt(0) == 1 || c.getString(1).split('|').any { it.equals("ویسکال", true) || it.equals("voicecall", true) })
                        }
                        if (!canCreate) { call.respondText("""{"error":"برای ساخت اتاق باید تگ ویسکال داشته باشی"}""", ContentType.Application.Json, HttpStatusCode.Forbidden); return@post }
                        val input = JSONObject(call.receiveText())
                        val name = input.optString("name").trim().take(32)
                        val password = input.optString("password")
                        if (name.length < 2 || password.length > 64 || (password.isNotEmpty() && password.length < 4)) {
                            call.respondText("""{"error":"نام اتاق حداقل ۲ حرف و رمز حداقل ۴ حرف باشد"}""", ContentType.Application.Json, HttpStatusCode.BadRequest); return@post
                        }
                        val db = database.writableDatabase
                        db.beginTransaction()
                        try {
                            val groupValues = android.content.ContentValues().apply { put("name", name); put("owner", user); put("created_at", System.currentTimeMillis()) }
                            val roomId = db.insert("chat_groups", null, groupValues)
                            if (roomId <= 0L) throw IllegalStateException("ساخت اتاق ناموفق بود")
                            db.insert("group_members", null, android.content.ContentValues().apply { put("group_id", roomId); put("username", user); put("role", "owner"); put("joined_at", System.currentTimeMillis()) })
                            val salt = if (password.isNotEmpty()) ByteArray(16).also { java.security.SecureRandom().nextBytes(it) } else byteArrayOf()
                            db.insert("voice_rooms", null, android.content.ContentValues().apply {
                                put("room_id", roomId); put("owner", user); put("password_salt", salt.toHex()); put("password_hash", if (password.isNotEmpty()) passwordHash(password, salt) else ""); put("created_at", System.currentTimeMillis())
                            })
                            db.setTransactionSuccessful()
                            call.respondText(JSONObject().put("id", roomId).put("name", name).put("owner", user).put("locked", password.isNotEmpty()).toString(), ContentType.Application.Json)
                        } catch (e: Exception) {
                            call.respondText(JSONObject().put("error", e.message ?: "ساخت اتاق ناموفق بود").toString(), ContentType.Application.Json, HttpStatusCode.InternalServerError)
                        } finally { db.endTransaction() }
                    }

                    get("/api/voice-rooms") {
                        val user = authenticated(call)
                        if (user == null) { call.respondText("""{"error":"Authentication required"}""", ContentType.Application.Json, HttpStatusCode.Unauthorized); return@get }
                        val result = JSONArray()
                        database.readableDatabase.rawQuery("SELECT r.room_id,g.name,r.owner,r.password_hash,(SELECT COUNT(*) FROM group_members m WHERE m.group_id=r.room_id),EXISTS(SELECT 1 FROM group_members mine WHERE mine.group_id=r.room_id AND mine.username=?) FROM voice_rooms r JOIN chat_groups g ON g.id=r.room_id ORDER BY r.room_id DESC LIMIT 100", arrayOf(user)).use { c ->
                            while (c.moveToNext()) result.put(JSONObject().put("id",c.getLong(0)).put("name",c.getString(1)).put("owner",c.getString(2)).put("locked",c.getString(3).isNotEmpty()).put("members",c.getInt(4)).put("joined",c.getInt(5)==1))
                        }
                        call.respondText(result.toString(), ContentType.Application.Json)
                    }

                    post("/api/voice-rooms/{id}/join") {
                        val user = authenticated(call)
                        if (user == null) { call.respondText("""{"error":"Authentication required"}""", ContentType.Application.Json, HttpStatusCode.Unauthorized); return@post }
                        val id = call.parameters["id"]?.toLongOrNull()
                        if (id == null) { call.respondText("""{"error":"اتاق نامعتبر است"}""", ContentType.Application.Json, HttpStatusCode.BadRequest); return@post }
                        val input = JSONObject(call.receiveText())
                        var salt = ""; var hash = ""; var exists = false
                        database.readableDatabase.rawQuery("SELECT password_salt,password_hash FROM voice_rooms WHERE room_id=?", arrayOf(id.toString())).use { c ->
                            if (c.moveToFirst()) { exists=true; salt=c.getString(0); hash=c.getString(1) }
                        }
                        if (!exists) { call.respondText("""{"error":"اتاق پیدا نشد"}""", ContentType.Application.Json, HttpStatusCode.NotFound); return@post }
                        if (hash.isNotEmpty() && passwordHash(input.optString("password"), salt.hexToBytes()) != hash) {
                            call.respondText("""{"error":"رمز اتاق اشتباه است"}""", ContentType.Application.Json, HttpStatusCode.Forbidden); return@post
                        }
                        val validUser = database.readableDatabase.rawQuery("SELECT 1 FROM users WHERE username=? AND banned=0", arrayOf(user)).use { it.moveToFirst() }
                        if (!validUser) { call.respondText("""{"error":"حساب کاربری معتبر نیست"}""", ContentType.Application.Json, HttpStatusCode.Forbidden); return@post }
                        database.writableDatabase.insertWithOnConflict("group_members", null, android.content.ContentValues().apply { put("group_id",id); put("username",user); put("role","member"); put("joined_at",System.currentTimeMillis()) }, SQLiteDatabase.CONFLICT_IGNORE)
                        call.respondText(JSONObject().put("joined",true).put("groupId",id).toString(), ContentType.Application.Json)
                    }

                    delete("/api/voice-rooms/{id}") {
                        val user = authenticated(call)
                        if (user == null) { call.respondText("""{"error":"Authentication required"}""", ContentType.Application.Json, HttpStatusCode.Unauthorized); return@delete }
                        val id = call.parameters["id"]?.toLongOrNull()
                        if (id == null) { call.respondText("""{"error":"اتاق نامعتبر است"}""", ContentType.Application.Json, HttpStatusCode.BadRequest); return@delete }
                        val owner = database.readableDatabase.rawQuery("SELECT owner FROM voice_rooms WHERE room_id=?", arrayOf(id.toString())).use { c -> c.moveToFirst() && c.getString(0)==user }
                        val isAdmin = database.readableDatabase.rawQuery("SELECT is_owner FROM users WHERE username=?", arrayOf(user)).use { c -> c.moveToFirst() && c.getInt(0)==1 }
                        if (!owner && !isAdmin) { call.respondText("""{"error":"فقط سازنده اتاق یا مدیر می‌تواند آن را حذف کند"}""", ContentType.Application.Json, HttpStatusCode.Forbidden); return@delete }
                        val db=database.writableDatabase
                        db.beginTransaction()
                        try { db.delete("voice_rooms","room_id=?",arrayOf(id.toString())); db.delete("group_members","group_id=?",arrayOf(id.toString())); db.delete("group_messages","group_id=?",arrayOf(id.toString())); db.delete("chat_groups","id=?",arrayOf(id.toString())); db.setTransactionSuccessful() }
                        finally { db.endTransaction() }
                        call.respondText("""{"deleted":true}""",ContentType.Application.Json)
                    }

                    get("/admin/voice-rooms") {
                        if (!requireOwner(call)) return@get
                        val result=JSONArray()
                        database.readableDatabase.rawQuery("SELECT r.room_id,g.name,r.owner,r.password_hash,(SELECT COUNT(*) FROM group_members m WHERE m.group_id=r.room_id),r.created_at FROM voice_rooms r JOIN chat_groups g ON g.id=r.room_id ORDER BY r.room_id DESC",null).use { c ->
                            while(c.moveToNext()) result.put(JSONObject().put("id",c.getLong(0)).put("name",c.getString(1)).put("owner",c.getString(2)).put("locked",c.getString(3).isNotEmpty()).put("members",c.getInt(4)).put("createdAt",c.getLong(5)))
                        }
                        call.respondText(result.toString(),ContentType.Application.Json)
                    }


                    post("/admin/voice-rooms") {
                        if (!requireOwner(call)) return@post
                        val input = JSONObject(call.receiveText())
                        val name = input.optString("name").trim().take(32)
                        val password = input.optString("password")
                        if (name.length < 2 || password.length > 64 || (password.isNotEmpty() && password.length < 4)) {
                            call.respondText("""{"error":"نام اتاق حداقل ۲ حرف و رمز حداقل ۴ حرف باشد"}""",ContentType.Application.Json,HttpStatusCode.BadRequest); return@post
                        }
                        val salt = if (password.isNotEmpty()) ByteArray(16).also { SecureRandom().nextBytes(it) } else byteArrayOf()
                        val hash = if (password.isNotEmpty()) passwordHash(password,salt) else ""
                        val db = database.writableDatabase
                        val values = android.content.ContentValues().apply { put("name",name); put("owner","server-admin"); put("created_at",System.currentTimeMillis()) }
                        val id = db.insert("chat_groups",null,values)
                        val member = android.content.ContentValues().apply { put("group_id",id); put("username","server-admin"); put("role","owner"); put("joined_at",System.currentTimeMillis()) }
                        db.insert("group_members",null,member)
                        val room = android.content.ContentValues().apply { put("room_id",id); put("owner","server-admin"); put("password_salt",salt.toHex()); put("password_hash",hash); put("created_at",System.currentTimeMillis()) }
                        db.insert("voice_rooms",null,room)
                        call.respondText(JSONObject().put("id",id).put("name",name).put("owner","server-admin").put("locked",password.isNotEmpty()).toString(),ContentType.Application.Json)
                    }

                    delete("/admin/voice-rooms/{id}") {
                        if (!requireOwner(call)) return@delete
                        val id=call.parameters["id"]?.toLongOrNull()
                        if(id==null){call.respondText("""{"error":"Invalid room"}""",ContentType.Application.Json,HttpStatusCode.BadRequest);return@delete}
                        val db=database.writableDatabase
                        db.beginTransaction()
                        try { db.delete("voice_rooms","room_id=?",arrayOf(id.toString())); db.delete("group_members","group_id=?",arrayOf(id.toString())); db.delete("group_messages","group_id=?",arrayOf(id.toString())); db.delete("chat_groups","id=?",arrayOf(id.toString())); db.setTransactionSuccessful() }
                        finally { db.endTransaction() }
                        call.respondText("""{"deleted":true}""",ContentType.Application.Json)
                    }

                    post("/api/groups") {
                        val user = authenticated(call)
                        if (user == null) { call.respondText("""{"error":"Authentication required"}""", ContentType.Application.Json, HttpStatusCode.Unauthorized); return@post }
                        val input = JSONObject(call.receiveText())
                        val name = input.optString("name").trim().take(32)
                        if (name.length < 2) { call.respondText("""{"error":"Group name must be at least 2 characters"}""", ContentType.Application.Json, HttpStatusCode.BadRequest); return@post }
                        val values = android.content.ContentValues().apply { put("name", name); put("owner", user); put("created_at", System.currentTimeMillis()) }
                        val id = database.writableDatabase.insert("chat_groups", null, values)
                        val member = android.content.ContentValues().apply { put("group_id", id); put("username", user); put("role", "owner"); put("joined_at", System.currentTimeMillis()) }
                        database.writableDatabase.insert("group_members", null, member)
                        call.respondText(JSONObject().put("id", id).put("name", name).put("owner", user).toString(), ContentType.Application.Json)
                    }

                    get("/api/groups") {
                        val user = authenticated(call)
                        if (user == null) { call.respondText("""{"error":"Authentication required"}""", ContentType.Application.Json, HttpStatusCode.Unauthorized); return@get }
                        val cursor = database.readableDatabase.rawQuery("SELECT g.id,g.name,g.owner,(SELECT COUNT(*) FROM group_members m WHERE m.group_id=g.id),g.avatar_media_id,EXISTS(SELECT 1 FROM group_members mine WHERE mine.group_id=g.id AND mine.username=?) FROM chat_groups g ORDER BY g.id DESC LIMIT 100", arrayOf(user))
                        val result = JSONArray()
                        cursor.use { while (it.moveToNext()) result.put(JSONObject().put("id",it.getLong(0)).put("name",it.getString(1)).put("owner",it.getString(2)).put("members",it.getInt(3)).put("avatarMediaId",it.getLong(4)).put("joined",it.getInt(5)==1)) }
                        call.respondText(result.toString(), ContentType.Application.Json)
                    }


                    post("/api/groups/{id}/invite-links") {
                        val user = authenticated(call)
                        if (user == null) { call.respondText("""{"error":"Authentication required"}""", ContentType.Application.Json, HttpStatusCode.Unauthorized); return@post }
                        val id = call.parameters["id"]?.toLongOrNull()
                        if (id == null) { call.respondText("""{"error":"Invalid group"}""", ContentType.Application.Json, HttpStatusCode.BadRequest); return@post }
                        val owner = database.readableDatabase.rawQuery("SELECT owner FROM chat_groups WHERE id=?", arrayOf(id.toString())).use { it.moveToFirst() && it.getString(0) == user }
                        if (!owner) { call.respondText("""{"error":"Only the group owner can create invite links"}""", ContentType.Application.Json, HttpStatusCode.Forbidden); return@post }
                        val input = JSONObject(call.receiveText())
                        val expiresIn = input.optLong("expiresInSeconds", 0L).coerceIn(0L, 2592000L)
                        val maxUses = input.optInt("maxUses", 0).coerceIn(0, 10000)
                        val bytes = ByteArray(24).also { SecureRandom().nextBytes(it) }
                        val token = Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
                        val now = System.currentTimeMillis()
                        val expiresAt = if (expiresIn == 0L) 0L else now + expiresIn * 1000L
                        val values = android.content.ContentValues().apply {
                            put("token", token); put("entity_type", "group"); put("entity_id", id); put("created_by", user)
                            put("created_at", now); put("expires_at", expiresAt); put("max_uses", maxUses)
                        }
                        database.writableDatabase.insert("invite_links", null, values)
                        call.respondText(JSONObject().put("token", token).put("inviteUrl", "nova://join/" + token)
                            .put("expiresAt", expiresAt).put("maxUses", maxUses).put("uses", 0).toString(), ContentType.Application.Json)
                    }

                    get("/api/groups/{id}/invite-links") {
                        val user = authenticated(call)
                        if (user == null) { call.respondText("""{"error":"Authentication required"}""", ContentType.Application.Json, HttpStatusCode.Unauthorized); return@get }
                        val id = call.parameters["id"]?.toLongOrNull()
                        if (id == null) { call.respondText("""{"error":"Invalid group"}""", ContentType.Application.Json, HttpStatusCode.BadRequest); return@get }
                        val owner = database.readableDatabase.rawQuery("SELECT owner FROM chat_groups WHERE id=?", arrayOf(id.toString())).use { it.moveToFirst() && it.getString(0) == user }
                        if (!owner) { call.respondText("""{"error":"Only the group owner can view invite links"}""", ContentType.Application.Json, HttpStatusCode.Forbidden); return@get }
                        val rows = database.readableDatabase.rawQuery("SELECT token,created_at,expires_at,max_uses,uses,revoked FROM invite_links WHERE entity_type='group' AND entity_id=? ORDER BY created_at DESC", arrayOf(id.toString()))
                        val result = JSONArray()
                        rows.use { while (it.moveToNext()) result.put(JSONObject().put("token", it.getString(0)).put("inviteUrl", "nova://join/" + it.getString(0)).put("createdAt", it.getLong(1)).put("expiresAt", it.getLong(2)).put("maxUses", it.getInt(3)).put("uses", it.getInt(4)).put("revoked", it.getInt(5) == 1)) }
                        call.respondText(result.toString(), ContentType.Application.Json)
                    }

                    post("/api/channels/{id}/invite-links") {
                        val user = authenticated(call)
                        if (user == null) { call.respondText("""{"error":"Authentication required"}""", ContentType.Application.Json, HttpStatusCode.Unauthorized); return@post }
                        val id = call.parameters["id"]?.toLongOrNull()
                        if (id == null) { call.respondText("""{"error":"Invalid channel"}""", ContentType.Application.Json, HttpStatusCode.BadRequest); return@post }
                        val owner = database.readableDatabase.rawQuery("SELECT owner FROM channels WHERE id=?", arrayOf(id.toString())).use { it.moveToFirst() && it.getString(0) == user }
                        if (!owner) { call.respondText("""{"error":"Only the channel owner can create invite links"}""", ContentType.Application.Json, HttpStatusCode.Forbidden); return@post }
                        val input = JSONObject(call.receiveText())
                        val expiresIn = input.optLong("expiresInSeconds", 0L).coerceIn(0L, 2592000L)
                        val maxUses = input.optInt("maxUses", 0).coerceIn(0, 10000)
                        val bytes = ByteArray(24).also { SecureRandom().nextBytes(it) }
                        val token = Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
                        val now = System.currentTimeMillis()
                        val expiresAt = if (expiresIn == 0L) 0L else now + expiresIn * 1000L
                        val values = android.content.ContentValues().apply {
                            put("token", token); put("entity_type", "channel"); put("entity_id", id); put("created_by", user)
                            put("created_at", now); put("expires_at", expiresAt); put("max_uses", maxUses)
                        }
                        database.writableDatabase.insert("invite_links", null, values)
                        call.respondText(JSONObject().put("token", token).put("inviteUrl", "nova://join/" + token)
                            .put("expiresAt", expiresAt).put("maxUses", maxUses).put("uses", 0).toString(), ContentType.Application.Json)
                    }

                    get("/api/channels/{id}/invite-links") {
                        val user = authenticated(call)
                        if (user == null) { call.respondText("""{"error":"Authentication required"}""", ContentType.Application.Json, HttpStatusCode.Unauthorized); return@get }
                        val id = call.parameters["id"]?.toLongOrNull()
                        if (id == null) { call.respondText("""{"error":"Invalid channel"}""", ContentType.Application.Json, HttpStatusCode.BadRequest); return@get }
                        val owner = database.readableDatabase.rawQuery("SELECT owner FROM channels WHERE id=?", arrayOf(id.toString())).use { it.moveToFirst() && it.getString(0) == user }
                        if (!owner) { call.respondText("""{"error":"Only the channel owner can view invite links"}""", ContentType.Application.Json, HttpStatusCode.Forbidden); return@get }
                        val rows = database.readableDatabase.rawQuery("SELECT token,created_at,expires_at,max_uses,uses,revoked FROM invite_links WHERE entity_type='channel' AND entity_id=? ORDER BY created_at DESC", arrayOf(id.toString()))
                        val result = JSONArray()
                        rows.use { while (it.moveToNext()) result.put(JSONObject().put("token", it.getString(0)).put("inviteUrl", "nova://join/" + it.getString(0)).put("createdAt", it.getLong(1)).put("expiresAt", it.getLong(2)).put("maxUses", it.getInt(3)).put("uses", it.getInt(4)).put("revoked", it.getInt(5) == 1)) }
                        call.respondText(result.toString(), ContentType.Application.Json)
                    }

                    post("/api/invites/{token}/join") {
                        val user = authenticated(call)
                        if (user == null) { call.respondText("""{"error":"Authentication required"}""", ContentType.Application.Json, HttpStatusCode.Unauthorized); return@post }
                        val token = call.parameters["token"].orEmpty()
                        val db = database.writableDatabase
                        db.beginTransaction()
                        try {
                            val row = db.rawQuery("SELECT entity_type,entity_id,expires_at,max_uses,uses,revoked FROM invite_links WHERE token=?", arrayOf(token))
                            var type = ""
                            var entityId = 0L
                            var expiresAt = 0L
                            var maxUses = 0
                            var uses = 0
                            var revoked = true
                            row.use { if (it.moveToFirst()) { type=it.getString(0); entityId=it.getLong(1); expiresAt=it.getLong(2); maxUses=it.getInt(3); uses=it.getInt(4); revoked=it.getInt(5)==1 } }
                            if (type.isBlank() || revoked || (expiresAt > 0L && expiresAt <= System.currentTimeMillis()) || (maxUses > 0 && uses >= maxUses)) {
                                call.respondText("""{"error":"Invite link is invalid, expired, revoked, or already used"}""", ContentType.Application.Json, HttpStatusCode(410, "Gone"))
                                return@post
                            }
                            val exists = if (type == "group") db.rawQuery("SELECT 1 FROM chat_groups WHERE id=?", arrayOf(entityId.toString())).use { it.moveToFirst() }
                                else db.rawQuery("SELECT 1 FROM channels WHERE id=?", arrayOf(entityId.toString())).use { it.moveToFirst() }
                            if (!exists) { call.respondText("""{"error":"The invited chat no longer exists"}""", ContentType.Application.Json, HttpStatusCode(404, "Not Found")); return@post }
                            val values = android.content.ContentValues().apply {
                                if (type == "group") { put("group_id", entityId); put("username", user); put("role", "member"); put("joined_at", System.currentTimeMillis()) }
                                else { put("channel_id", entityId); put("username", user); put("joined_at", System.currentTimeMillis()) }
                            }
                            val table = if (type == "group") "group_members" else "channel_members"
                            val inserted = db.insertWithOnConflict(table, null, values, SQLiteDatabase.CONFLICT_IGNORE)
                            if (inserted != -1L) db.execSQL("UPDATE invite_links SET uses=uses+1 WHERE token=?", arrayOf(token))
                            db.setTransactionSuccessful()
                            call.respondText(JSONObject().put("joined", inserted != -1L).put("type", type).put("id", entityId).toString(), ContentType.Application.Json)
                        } finally { db.endTransaction() }
                    }

                    delete("/api/invite-links/{token}") {
                        val user = authenticated(call)
                        if (user == null) { call.respondText("""{"error":"Authentication required"}""", ContentType.Application.Json, HttpStatusCode.Unauthorized); return@delete }
                        val token = call.parameters["token"].orEmpty()
                        val row = database.readableDatabase.rawQuery("SELECT entity_type,entity_id FROM invite_links WHERE token=?", arrayOf(token))
                        var type = ""
                        var id = 0L
                        row.use { if (it.moveToFirst()) { type=it.getString(0); id=it.getLong(1) } }
                        if (type.isBlank()) { call.respondText("""{"error":"Invite link not found"}""", ContentType.Application.Json, HttpStatusCode.NotFound); return@delete }
                        val owner = if (type == "group") database.readableDatabase.rawQuery("SELECT owner FROM chat_groups WHERE id=?", arrayOf(id.toString())).use { it.moveToFirst() && it.getString(0) == user }
                            else database.readableDatabase.rawQuery("SELECT owner FROM channels WHERE id=?", arrayOf(id.toString())).use { it.moveToFirst() && it.getString(0) == user }
                        if (!owner) { call.respondText("""{"error":"Only the chat owner can revoke this link"}""", ContentType.Application.Json, HttpStatusCode.Forbidden); return@delete }
                        database.writableDatabase.execSQL("UPDATE invite_links SET revoked=1 WHERE token=?", arrayOf(token))
                        call.respondText("""{"revoked":true}""", ContentType.Application.Json)
                    }

                    post("/api/groups/{id}/join") {
                        val user = authenticated(call)
                        if (user == null) { call.respondText("""{"error":"Authentication required"}""", ContentType.Application.Json, HttpStatusCode.Unauthorized); return@post }
                        val id = call.parameters["id"]?.toLongOrNull()
                        if (id == null) { call.respondText("""{"error":"Invalid group"}""", ContentType.Application.Json, HttpStatusCode.BadRequest); return@post }
                        val exists = database.readableDatabase.rawQuery("SELECT 1 FROM chat_groups WHERE id=?", arrayOf(id.toString())).use { it.moveToFirst() }
                        if (!exists) { call.respondText("""{"error":"Group not found"}""", ContentType.Application.Json, HttpStatusCode.NotFound); return@post }
                        val values = android.content.ContentValues().apply { put("group_id",id); put("username",user); put("role","member"); put("joined_at",System.currentTimeMillis()) }
                        database.writableDatabase.insertWithOnConflict("group_members",null,values,SQLiteDatabase.CONFLICT_IGNORE)
                        call.respondText(JSONObject().put("joined",true).put("groupId",id).toString(),ContentType.Application.Json)
                    }

                    post("/api/groups/{id}/members") {
                        val user = authenticated(call)
                        if (user == null) { call.respondText("""{"error":"Authentication required"}""", ContentType.Application.Json, HttpStatusCode.Unauthorized); return@post }
                        val id = call.parameters["id"]?.toLongOrNull()
                        if (id == null) { call.respondText("""{"error":"Invalid group"}""", ContentType.Application.Json, HttpStatusCode.BadRequest); return@post }
                        val owner = database.readableDatabase.rawQuery("SELECT owner FROM chat_groups WHERE id=?", arrayOf(id.toString())).use { it.moveToFirst() && it.getString(0)==user }
                        if (!owner) { call.respondText("""{"error":"Only the group owner can add members"}""", ContentType.Application.Json, HttpStatusCode.Forbidden); return@post }
                        val memberName = JSONObject(call.receiveText()).optString("username").trim().lowercase()
                        val exists = database.readableDatabase.rawQuery("SELECT 1 FROM users WHERE username=? AND banned=0", arrayOf(memberName)).use { it.moveToFirst() }
                        if (!exists) { call.respondText("""{"error":"User not found"}""", ContentType.Application.Json, HttpStatusCode.NotFound); return@post }
                        val values = android.content.ContentValues().apply { put("group_id",id); put("username",memberName); put("role","member"); put("joined_at",System.currentTimeMillis()) }
                        val inserted = database.writableDatabase.insertWithOnConflict("group_members",null,values,SQLiteDatabase.CONFLICT_IGNORE)
                        call.respondText(JSONObject().put("added",inserted!=-1L).put("username",memberName).toString(),ContentType.Application.Json)
                    }

                    post("/api/groups/{id}/messages") {
                        val user = authenticated(call)
                        if (user == null) { call.respondText("""{"error":"Authentication required"}""", ContentType.Application.Json, HttpStatusCode.Unauthorized); return@post }
                        if (!allowFeature(call, "text_messages", "ارسال پیام متنی توسط مدیر غیرفعال شده است")) return@post

                        if (!allowMessaging(call, user)) return@post
                        val id = call.parameters["id"]?.toLongOrNull()
                        if (id == null || !isGroupMember(id,user)) { call.respondText("""{"error":"Group not found or access denied"}""", ContentType.Application.Json, HttpStatusCode.Forbidden); return@post }
                        val input = JSONObject(call.receiveText())
                        val body = input.optString("text").trim()
                        val replyToId = input.optLong("replyToId", 0L).takeIf { it > 0L }
                        if (replyToId != null && !database.readableDatabase.rawQuery("SELECT 1 FROM group_messages WHERE id=? AND group_id=?", arrayOf(replyToId.toString(),id.toString())).use { it.moveToFirst() }) { call.respondText("""{"error":"Reply target not found in this group"}""",ContentType.Application.Json,HttpStatusCode.BadRequest);return@post }
                        if (body.isBlank() || body.length>4000) { call.respondText("""{"error":"Message must be 1-4000 characters"}""", ContentType.Application.Json, HttpStatusCode.BadRequest); return@post }
                        val values = android.content.ContentValues().apply { put("group_id",id); put("sender",user); put("body",body); put("created_at",System.currentTimeMillis()); if (replyToId != null) put("reply_to_id",replyToId) }
                        val messageId = database.writableDatabase.insert("group_messages",null,values)
                        if (messageId <= 0L) {
                            call.respondText("""{"error":"ذخیره پیام گروه ناموفق بود"}""",ContentType.Application.Json,HttpStatusCode.InternalServerError)
                            return@post
                        }
                        notifyGroupMembers(id,"group_message",user)
                        call.respondText(JSONObject().put("sent",true).put("messageId",messageId).toString(),ContentType.Application.Json)
                    }

                    get("/api/groups/{id}/messages") {
                        val user = authenticated(call)
                        if (user == null) { call.respondText("""{"error":"Authentication required"}""", ContentType.Application.Json, HttpStatusCode.Unauthorized); return@get }
                        val id = call.parameters["id"]?.toLongOrNull()
                        if (id == null || !isGroupMember(id,user)) { call.respondText("""{"error":"Group not found or access denied"}""", ContentType.Application.Json, HttpStatusCode.Forbidden); return@get }
                        val cursor = database.readableDatabase.rawQuery("SELECT m.id,m.sender,m.body,m.created_at,u.is_owner,u.tags,u.tag_colors,u.owner_color,(SELECT owner FROM chat_groups WHERE id=m.group_id),m.reply_to_id,(SELECT body FROM group_messages r WHERE r.id=m.reply_to_id),(SELECT sender FROM group_messages r WHERE r.id=m.reply_to_id) FROM group_messages m JOIN users u ON u.username=m.sender WHERE m.group_id=? AND NOT EXISTS (SELECT 1 FROM message_hides h WHERE h.username=? AND h.message_type='group' AND h.message_id=m.id) ORDER BY m.id DESC LIMIT 100",arrayOf(id.toString(),user))
                        val result=JSONArray()
                        cursor.use { while(it.moveToNext()) { val tags=JSONArray(it.getString(5).split('|').filter{t->t.isNotBlank()}); val colors=JSONObject(it.getString(6)); if(it.getString(1)==it.getString(8)){tags.put("GROUP OWNER");colors.put("GROUP OWNER","#E6B84A")}; result.put(JSONObject().put("id",it.getLong(0)).put("from",it.getString(1)).put("text",it.getString(2)).put("time",it.getLong(3)).put("owner",it.getInt(4)==1).put("tags",tags).put("tagColors",colors).put("ownerColor",it.getString(7)).put("replyToId",it.getLong(9)).put("replyText",if(it.isNull(10)) "" else it.getString(10)).put("replySender",if(it.isNull(11)) "" else it.getString(11))) } }
                        call.respondText(result.toString(),ContentType.Application.Json)
                    }

                    post("/api/channels") {
                        val user=authenticated(call)
                        if(user==null){call.respondText("""{"error":"Authentication required"}""",ContentType.Application.Json,HttpStatusCode.Unauthorized);return@post}
                        val input=JSONObject(call.receiveText()); val name=input.optString("name").trim().take(32); val description=input.optString("description").trim().take(160)
                        if(name.length<2){call.respondText("""{"error":"Channel name must be at least 2 characters"}""",ContentType.Application.Json,HttpStatusCode.BadRequest);return@post}
                        val values=android.content.ContentValues().apply{put("name",name);put("description",description);put("owner",user);put("created_at",System.currentTimeMillis())}
                        val id=database.writableDatabase.insert("channels",null,values)
                        val member=android.content.ContentValues().apply{put("channel_id",id);put("username",user);put("joined_at",System.currentTimeMillis())}
                        database.writableDatabase.insert("channel_members",null,member)
                        call.respondText(JSONObject().put("id",id).put("name",name).put("owner",user).toString(),ContentType.Application.Json)
                    }

                    get("/api/channels") {
                        val user=authenticated(call)
                        if(user==null){call.respondText("""{"error":"Authentication required"}""",ContentType.Application.Json,HttpStatusCode.Unauthorized);return@get}
                        val cursor=database.readableDatabase.rawQuery("SELECT c.id,c.name,c.description,c.owner,(SELECT COUNT(*) FROM channel_members m WHERE m.channel_id=c.id),EXISTS(SELECT 1 FROM channel_members mine WHERE mine.channel_id=c.id AND mine.username=?),c.avatar_media_id,COALESCE(cs.visibility,'public'),COALESCE(cs.public_username,'') FROM channels c LEFT JOIN channel_settings cs ON cs.channel_id=c.id WHERE COALESCE(cs.visibility,'public')='public' OR EXISTS(SELECT 1 FROM channel_members mine2 WHERE mine2.channel_id=c.id AND mine2.username=?) ORDER BY c.id DESC",arrayOf(user,user))
                        val result=JSONArray()
                        cursor.use{while(it.moveToNext())result.put(JSONObject().put("id",it.getLong(0)).put("name",it.getString(1)).put("description",it.getString(2)).put("owner",it.getString(3)).put("members",it.getInt(4)).put("joined",it.getInt(5)==1).put("avatarMediaId",it.getLong(6)).put("visibility",it.getString(7)).put("publicUsername",it.getString(8)))}
                        call.respondText(result.toString(),ContentType.Application.Json)
                    }

                    get("/api/channels/{id}/stats") {
                        val user=authenticated(call)
                        if(user==null){call.respondText("""{"error":"Authentication required"}""",ContentType.Application.Json,HttpStatusCode.Unauthorized);return@get}
                        val id=call.parameters["id"]?.toLongOrNull()
                        if(id==null){call.respondText("""{"error":"Invalid channel"}""",ContentType.Application.Json,HttpStatusCode.BadRequest);return@get}
                        val owner=database.readableDatabase.rawQuery("SELECT owner FROM channels WHERE id=?",arrayOf(id.toString())).use{it.moveToFirst()&&it.getString(0)==user}
                        if(!owner){call.respondText("""{"error":"Only channel owner can view statistics"}""",ContentType.Application.Json,HttpStatusCode.Forbidden);return@get}
                        val db=database.readableDatabase
                        val members=db.rawQuery("SELECT COUNT(*) FROM channel_members WHERE channel_id=?",arrayOf(id.toString())).use{if(it.moveToFirst())it.getInt(0) else 0}
                        val posts=db.rawQuery("SELECT COUNT(*) FROM channel_posts WHERE channel_id=?",arrayOf(id.toString())).use{if(it.moveToFirst())it.getInt(0) else 0}
                        val views=db.rawQuery("SELECT COUNT(*) FROM channel_post_views v JOIN channel_posts p ON p.id=v.post_id WHERE p.channel_id=?",arrayOf(id.toString())).use{if(it.moveToFirst())it.getInt(0) else 0}
                        val result=JSONArray()
                        val rows=db.rawQuery("SELECT p.id,p.body,COUNT(v.username) FROM channel_posts p LEFT JOIN channel_post_views v ON v.post_id=p.id WHERE p.channel_id=? GROUP BY p.id ORDER BY p.id DESC LIMIT 20",arrayOf(id.toString()))
                        rows.use{while(it.moveToNext())result.put(JSONObject().put("messageId",it.getLong(0)).put("preview",it.getString(1).take(90)).put("views",it.getInt(2)))}
                        call.respondText(JSONObject().put("members",members).put("posts",posts).put("totalViews",views)
                            .put("mediaFiles",db.rawQuery("SELECT COUNT(*) FROM media_files WHERE target_type='channel' AND target_id=?",arrayOf(id.toString())).use{if(it.moveToFirst())it.getInt(0) else 0})
                            .put("mediaViews",db.rawQuery("SELECT COUNT(*) FROM media_views v JOIN media_files f ON f.id=v.media_id WHERE f.target_type='channel' AND f.target_id=?",arrayOf(id.toString())).use{if(it.moveToFirst())it.getInt(0) else 0})
                            .put("mediaDownloads",db.rawQuery("SELECT COUNT(*) FROM media_downloads d JOIN media_files f ON f.id=d.media_id WHERE f.target_type='channel' AND f.target_id=?",arrayOf(id.toString())).use{if(it.moveToFirst())it.getInt(0) else 0})
                            .put("topPosts",result).toString(),ContentType.Application.Json)
                    }

                    get("/api/channels/{id}/settings") {
                        val user=authenticated(call)
                        if(user==null){call.respondText("""{"error":"Authentication required"}""",ContentType.Application.Json,HttpStatusCode.Unauthorized);return@get}
                        val id=call.parameters["id"]?.toLongOrNull()
                        if(id==null){call.respondText("""{"error":"Invalid channel"}""",ContentType.Application.Json,HttpStatusCode.BadRequest);return@get}
                        val row=database.readableDatabase.rawQuery("SELECT c.owner,COALESCE(s.visibility,'public'),COALESCE(s.public_username,'') FROM channels c LEFT JOIN channel_settings s ON s.channel_id=c.id WHERE c.id=?",arrayOf(id.toString()))
                        var owner="";var visibility="public";var publicUsername=""
                        row.use{if(it.moveToFirst()){owner=it.getString(0);visibility=it.getString(1);publicUsername=it.getString(2)}else{call.respondText("""{"error":"Channel not found"}""",ContentType.Application.Json,HttpStatusCode.NotFound);return@get}}
                        if(owner!=user){call.respondText("""{"error":"Only channel owner can view settings"}""",ContentType.Application.Json,HttpStatusCode.Forbidden);return@get}
                        call.respondText(JSONObject().put("visibility",visibility).put("publicUsername",publicUsername).toString(),ContentType.Application.Json)
                    }

                    post("/api/channels/{id}/settings") {
                        val user=authenticated(call)
                        if(user==null){call.respondText("""{"error":"Authentication required"}""",ContentType.Application.Json,HttpStatusCode.Unauthorized);return@post}
                        val id=call.parameters["id"]?.toLongOrNull()
                        if(id==null){call.respondText("""{"error":"Invalid channel"}""",ContentType.Application.Json,HttpStatusCode.BadRequest);return@post}
                        val owner=database.readableDatabase.rawQuery("SELECT owner FROM channels WHERE id=?",arrayOf(id.toString())).use{it.moveToFirst()&&it.getString(0)==user}
                        if(!owner){call.respondText("""{"error":"Only channel owner can change settings"}""",ContentType.Application.Json,HttpStatusCode.Forbidden);return@post}
                        val input=JSONObject(call.receiveText())
                        val visibility=input.optString("visibility","private")
                        val publicUsername=input.optString("publicUsername").trim().lowercase()
                        if(visibility!="public"&&visibility!="private"){call.respondText("""{"error":"Invalid channel visibility"}""",ContentType.Application.Json,HttpStatusCode.BadRequest);return@post}
                        if(visibility=="public" && !Regex("^[a-z][a-z0-9_]{4,31}$").matches(publicUsername)){call.respondText("""{"error":"Public username must be 5-32 characters, start with a letter, and contain only a-z, 0-9 or underscore"}""",ContentType.Application.Json,HttpStatusCode.BadRequest);return@post}
                        if(visibility=="public"){
                            val taken=database.readableDatabase.rawQuery("SELECT channel_id FROM channel_settings WHERE public_username=? AND channel_id<>?",arrayOf(publicUsername,id.toString())).use{it.moveToFirst()}
                            if(taken){call.respondText("""{"error":"Public username is already taken"}""",ContentType.Application.Json,HttpStatusCode.Conflict);return@post}
                        }
                        val values=android.content.ContentValues().apply{put("channel_id",id);put("visibility",visibility);put("public_username",if(visibility=="public")publicUsername else "")}
                        database.writableDatabase.insertWithOnConflict("channel_settings",null,values,SQLiteDatabase.CONFLICT_REPLACE)
                        call.respondText(JSONObject().put("saved",true).put("visibility",visibility).put("publicUsername",if(visibility=="public")publicUsername else "").toString(),ContentType.Application.Json)
                    }

                    post("/api/channels/{id}/join") {
                        val user=authenticated(call)
                        if(user==null){call.respondText("""{"error":"Authentication required"}""",ContentType.Application.Json,HttpStatusCode.Unauthorized);return@post}
                        val id=call.parameters["id"]?.toLongOrNull()
                        if(id==null){call.respondText("""{"error":"Invalid channel"}""",ContentType.Application.Json,HttpStatusCode.BadRequest);return@post}
                        val channelVisibility=database.readableDatabase.rawQuery("SELECT COALESCE(s.visibility,'public') FROM channels c LEFT JOIN channel_settings s ON s.channel_id=c.id WHERE c.id=?",arrayOf(id.toString())).use{if(it.moveToFirst())it.getString(0) else ""}
                        if(channelVisibility.isBlank()){call.respondText("""{"error":"Channel not found"}""",ContentType.Application.Json,HttpStatusCode.NotFound);return@post}
                        if(channelVisibility=="private" && !isChannelMember(id,user)){call.respondText("""{"error":"This is a private channel. Use an invite link to join."}""",ContentType.Application.Json,HttpStatusCode.Forbidden);return@post}
                        val values=android.content.ContentValues().apply{put("channel_id",id);put("username",user);put("joined_at",System.currentTimeMillis())}
                        val inserted=database.writableDatabase.insertWithOnConflict("channel_members",null,values,SQLiteDatabase.CONFLICT_IGNORE)
                        call.respondText(JSONObject().put("joined",inserted!=-1L).toString(),ContentType.Application.Json)
                    }

                    post("/api/channels/{id}/discussion/messages") {
                        val user=authenticated(call)
                        if(user==null){call.respondText("""{"error":"Authentication required"}""",ContentType.Application.Json,HttpStatusCode.Unauthorized);return@post}
                        if (!allowFeature(call, "text_messages", "ارسال پیام متنی توسط مدیر غیرفعال شده است")) return@post

                        if (!allowMessaging(call, user)) return@post
                        val id=call.parameters["id"]?.toLongOrNull()
                        if(id==null||!isChannelMember(id,user)){call.respondText("""{"error":"Join the channel to use its discussion"}""",ContentType.Application.Json,HttpStatusCode.Forbidden);return@post}
                        val body=JSONObject(call.receiveText()).optString("text").trim()
                        if(body.isBlank()||body.length>4000){call.respondText("""{"error":"Message must be 1-4000 characters"}""",ContentType.Application.Json,HttpStatusCode.BadRequest);return@post}
                        val values=android.content.ContentValues().apply{put("channel_id",id);put("sender",user);put("body",body);put("created_at",System.currentTimeMillis())}
                        database.writableDatabase.insert("channel_discussion_messages",null,values)
                        notifyChannelMembers(id,"discussion_message",user)
                        call.respondText("""{"sent":true}""",ContentType.Application.Json)
                    }

                    get("/api/channels/{id}/discussion/messages") {
                        val user=authenticated(call)
                        if(user==null){call.respondText("""{"error":"Authentication required"}""",ContentType.Application.Json,HttpStatusCode.Unauthorized);return@get}
                        val id=call.parameters["id"]?.toLongOrNull()
                        if(id==null||!isChannelMember(id,user)){call.respondText("""{"error":"Join the channel to view its discussion"}""",ContentType.Application.Json,HttpStatusCode.Forbidden);return@get}
                        val cursor=database.readableDatabase.rawQuery("SELECT m.id,m.sender,m.body,m.created_at,u.is_owner,u.tags,u.tag_colors,u.owner_color FROM channel_discussion_messages m JOIN users u ON u.username=m.sender WHERE m.channel_id=? ORDER BY m.id DESC LIMIT 100",arrayOf(id.toString()))
                        val result=JSONArray()
                        cursor.use{while(it.moveToNext())result.put(JSONObject().put("id",it.getLong(0)).put("from",it.getString(1)).put("text",it.getString(2)).put("time",it.getLong(3)).put("owner",it.getInt(4)==1).put("tags",JSONArray(it.getString(5).split('|').filter{t->t.isNotBlank()})).put("tagColors",JSONObject(it.getString(6))).put("ownerColor",it.getString(7)))}
                        call.respondText(result.toString(),ContentType.Application.Json)
                    }

                    post("/api/channels/{id}/posts") {
                        val user=authenticated(call)
                        if(user==null){call.respondText("""{"error":"Authentication required"}""",ContentType.Application.Json,HttpStatusCode.Unauthorized);return@post}
                        if (!allowFeature(call, "text_messages", "ارسال پیام متنی توسط مدیر غیرفعال شده است")) return@post

                        if (!allowMessaging(call, user)) return@post
                        val id=call.parameters["id"]?.toLongOrNull()
                        if(id==null){call.respondText("""{"error":"Invalid channel"}""",ContentType.Application.Json,HttpStatusCode.BadRequest);return@post}
                        val owner=database.readableDatabase.rawQuery("SELECT owner FROM channels WHERE id=?",arrayOf(id.toString())).use{it.moveToFirst()&&it.getString(0)==user}
                        if(!owner){call.respondText("""{"error":"Only channel owner can publish"}""",ContentType.Application.Json,HttpStatusCode.Forbidden);return@post}
                        val input=JSONObject(call.receiveText())
                        val body=input.optString("text").trim()
                        val replyToId=input.optLong("replyToId",0L).takeIf{it>0L}
                        if(replyToId!=null && !database.readableDatabase.rawQuery("SELECT 1 FROM channel_posts WHERE id=? AND channel_id=?",arrayOf(replyToId.toString(),id.toString())).use{it.moveToFirst()}){call.respondText("""{"error":"Reply target not found in this channel"}""",ContentType.Application.Json,HttpStatusCode.BadRequest);return@post}
                        if(body.isBlank()||body.length>4000){call.respondText("""{"error":"Post must be 1-4000 characters"}""",ContentType.Application.Json,HttpStatusCode.BadRequest);return@post}
                        val values=android.content.ContentValues().apply{put("channel_id",id);put("sender",user);put("body",body);put("created_at",System.currentTimeMillis());if(replyToId!=null)put("reply_to_id",replyToId)}
                        val postId=database.writableDatabase.insert("channel_posts",null,values)
                        if(postId<=0L){call.respondText("""{"error":"ذخیره پست کانال ناموفق بود"}""",ContentType.Application.Json,HttpStatusCode.InternalServerError);return@post}
                        notifyChannelMembers(id,"channel_post",user)
                        call.respondText(JSONObject().put("published",true).put("messageId",postId).toString(),ContentType.Application.Json)
                    }

                    get("/api/channels/{id}/posts") {
                        val user=authenticated(call)
                        if(user==null){call.respondText("""{"error":"Authentication required"}""",ContentType.Application.Json,HttpStatusCode.Unauthorized);return@get}
                        val id=call.parameters["id"]?.toLongOrNull()
                        if(id==null){call.respondText("""{"error":"Invalid channel"}""",ContentType.Application.Json,HttpStatusCode.BadRequest);return@get}
                        val visibility=database.readableDatabase.rawQuery("SELECT COALESCE(s.visibility,'public') FROM channels c LEFT JOIN channel_settings s ON s.channel_id=c.id WHERE c.id=?",arrayOf(id.toString())).use{if(it.moveToFirst())it.getString(0) else ""}
                        if(visibility.isBlank()){call.respondText("""{"error":"Channel not found"}""",ContentType.Application.Json,HttpStatusCode.NotFound);return@get}
                        if(visibility=="private" && !isChannelMember(id,user)){call.respondText("""{"error":"Private channel access requires membership"}""",ContentType.Application.Json,HttpStatusCode.Forbidden);return@get}
                        database.writableDatabase.execSQL("INSERT OR IGNORE INTO channel_post_views(post_id,username,viewed_at) SELECT id,?,? FROM channel_posts WHERE channel_id=?",arrayOf(user,System.currentTimeMillis(),id))
                        val cursor=database.readableDatabase.rawQuery("SELECT p.id,p.sender,p.body,p.created_at,u.is_owner,u.tags,u.tag_colors,u.owner_color,(SELECT owner FROM channels WHERE id=p.channel_id),p.reply_to_id,(SELECT body FROM channel_posts r WHERE r.id=p.reply_to_id),(SELECT sender FROM channel_posts r WHERE r.id=p.reply_to_id) FROM channel_posts p JOIN users u ON u.username=p.sender WHERE p.channel_id=? AND NOT EXISTS (SELECT 1 FROM message_hides h WHERE h.username=? AND h.message_type='channel' AND h.message_id=p.id) ORDER BY p.id DESC LIMIT 100",arrayOf(id.toString(),user))
                        val result=JSONArray()
                        cursor.use{while(it.moveToNext()){val tags=JSONArray(it.getString(5).split('|').filter{t->t.isNotBlank()});val colors=JSONObject(it.getString(6));if(it.getString(1)==it.getString(8)){tags.put("CHANNEL OWNER");colors.put("CHANNEL OWNER","#E6B84A")};result.put(JSONObject().put("id",it.getLong(0)).put("from",it.getString(1)).put("text",it.getString(2)).put("time",it.getLong(3)).put("owner",it.getInt(4)==1).put("tags",tags).put("tagColors",colors).put("ownerColor",it.getString(7)).put("replyToId",it.getLong(9)).put("replyText",if(it.isNull(10)) "" else it.getString(10)).put("replySender",if(it.isNull(11)) "" else it.getString(11)))}}
                        call.respondText(result.toString(),ContentType.Application.Json)
                    }



                    delete("/api/chats/{peer}") {
                        val user = authenticated(call)
                        if (user == null) { call.respondText("""{"error":"Authentication required"}""", ContentType.Application.Json, HttpStatusCode.Unauthorized); return@delete }
                        val peer = call.parameters["peer"]?.trim()?.lowercase().orEmpty()
                        if (peer.isBlank() || peer == user) { call.respondText("""{"error":"Invalid conversation"}""", ContentType.Application.Json, HttpStatusCode.BadRequest); return@delete }
                        val db = database.writableDatabase
                        val exists = db.rawQuery("SELECT 1 FROM users WHERE username=?", arrayOf(peer)).use { it.moveToFirst() }
                        if (!exists) { call.respondText("""{"error":"User not found"}""", ContentType.Application.Json, HttpStatusCode.NotFound); return@delete }
                        db.beginTransaction()
                        try {
                            db.delete("messages", "(sender=? AND recipient=?) OR (sender=? AND recipient=?)", arrayOf(user,peer,peer,user))
                            db.delete("conversation_hides", "(username=? AND peer=?) OR (username=? AND peer=?)", arrayOf(user,peer,peer,user))
                            db.setTransactionSuccessful()
                        } finally { db.endTransaction() }
                        call.respondText(JSONObject().put("deleted",true).put("scope","everyone").toString(), ContentType.Application.Json)
                    }


                    post("/api/saved-messages") {
                        val user = authenticated(call)
                        if (user == null) { call.respondText("""{"error":"Authentication required"}""", ContentType.Application.Json, HttpStatusCode.Unauthorized); return@post }
                        val input = JSONObject(call.receiveText())
                        val body = input.optString("text").trim()
                        val sender = input.optString("sender").trim().take(40).ifBlank { user }
                        val sourceType = input.optString("sourceType").take(12).ifBlank { "direct" }
                        val sourceId = input.optString("sourceId").take(80)
                        val originalTime = input.optLong("originalTime", System.currentTimeMillis())
                        if (body.isBlank() || body.length > 4000) { call.respondText("""{"error":"Saved message must be 1-4000 characters"}""", ContentType.Application.Json, HttpStatusCode.BadRequest); return@post }
                        val values = android.content.ContentValues().apply {
                            put("username",user); put("sender",sender); put("body",body); put("original_time",originalTime)
                            put("source_type",sourceType); put("source_id",sourceId); put("saved_at",System.currentTimeMillis())
                        }
                        val id = database.writableDatabase.insert("saved_messages",null,values)
                        if(id<=0L){call.respondText("""{"error":"ذخیره پیام ناموفق بود"}""",ContentType.Application.Json,HttpStatusCode.InternalServerError);return@post}
                        call.respondText(JSONObject().put("saved",true).put("id",id).toString(),ContentType.Application.Json)
                    }

                    get("/api/saved-messages") {
                        val user = authenticated(call)
                        if (user == null) { call.respondText("""{"error":"Authentication required"}""", ContentType.Application.Json, HttpStatusCode.Unauthorized); return@get }
                        val cursor = database.readableDatabase.rawQuery("SELECT id,sender,body,original_time,source_type,source_id,saved_at FROM saved_messages WHERE username=? ORDER BY id DESC LIMIT 500",arrayOf(user))
                        val result = JSONArray()
                        cursor.use { while(it.moveToNext()) result.put(JSONObject().put("id",it.getLong(0)).put("from",it.getString(1)).put("text",it.getString(2)).put("time",it.getLong(3)).put("sourceType",it.getString(4)).put("sourceId",it.getString(5)).put("savedAt",it.getLong(6))) }
                        call.respondText(result.toString(),ContentType.Application.Json)
                    }

                    delete("/api/saved-messages/{id}") {
                        val user = authenticated(call)
                        if (user == null) { call.respondText("""{"error":"Authentication required"}""", ContentType.Application.Json, HttpStatusCode.Unauthorized); return@delete }
                        val id = call.parameters["id"]?.toLongOrNull()
                        if (id == null) { call.respondText("""{"error":"Invalid saved message"}""", ContentType.Application.Json, HttpStatusCode.BadRequest); return@delete }
                        val changed = database.writableDatabase.delete("saved_messages","id=? AND username=?",arrayOf(id.toString(),user))
                        if (changed == 0) call.respondText("""{"error":"Saved message not found"}""",ContentType.Application.Json,HttpStatusCode.NotFound)
                        else call.respondText(JSONObject().put("deleted",true).toString(),ContentType.Application.Json)
                    }

                    post("/api/chats/{peer}/hide") {
                        val user = authenticated(call)
                        if (user == null) { call.respondText("""{"error":"Authentication required"}""", ContentType.Application.Json, HttpStatusCode.Unauthorized); return@post }
                        val peer = call.parameters["peer"]?.trim()?.lowercase().orEmpty()
                        if (peer.isBlank() || peer == user) { call.respondText("""{"error":"Invalid conversation"}""", ContentType.Application.Json, HttpStatusCode.BadRequest); return@post }
                        val exists = database.readableDatabase.rawQuery("SELECT 1 FROM users WHERE username=?", arrayOf(peer)).use { it.moveToFirst() }
                        if (!exists) { call.respondText("""{"error":"User not found"}""", ContentType.Application.Json, HttpStatusCode.NotFound); return@post }
                        val values = android.content.ContentValues().apply { put("username", user); put("peer", peer); put("hidden_at", System.currentTimeMillis()) }
                        database.writableDatabase.insertWithOnConflict("conversation_hides", null, values, SQLiteDatabase.CONFLICT_REPLACE)
                        call.respondText(JSONObject().put("hidden", true).toString(), ContentType.Application.Json)
                    }

                    delete("/api/messages/{id}") {
                        val user = authenticated(call)
                        if (user == null) { call.respondText("""{"error":"Authentication required"}""", ContentType.Application.Json, HttpStatusCode.Unauthorized); return@delete }
                        val id = call.parameters["id"]?.toLongOrNull()
                        if (id == null) { call.respondText("""{"error":"Invalid message"}""", ContentType.Application.Json, HttpStatusCode.BadRequest); return@delete }
                        val scope = call.request.queryParameters["scope"] ?: "me"
                        val db = database.writableDatabase
                        val row = db.rawQuery("SELECT sender,recipient FROM messages WHERE id=?", arrayOf(id.toString()))
                        var sender = ""; var recipient = ""
                        row.use { if (it.moveToFirst()) { sender = it.getString(0); recipient = it.getString(1) } }
                        if (sender.isBlank() || (sender != user && recipient != user)) { call.respondText("""{"error":"Message not found"}""", ContentType.Application.Json, HttpStatusCode.NotFound); return@delete }
                        if (scope == "everyone") {
                            if (sender != user) { call.respondText("""{"error":"Only the sender can delete this message for everyone"}""", ContentType.Application.Json, HttpStatusCode.Forbidden); return@delete }
                            db.delete("messages", "id=?", arrayOf(id.toString()))
                            call.respondText(JSONObject().put("deleted", true).put("scope", "everyone").toString(), ContentType.Application.Json)
                        } else {
                            val values = android.content.ContentValues().apply { put("username", user); put("message_type", "direct"); put("message_id", id) }
                            db.insertWithOnConflict("message_hides", null, values, SQLiteDatabase.CONFLICT_IGNORE)
                            call.respondText(JSONObject().put("deleted", true).put("scope", "me").toString(), ContentType.Application.Json)
                        }
                    }


                    delete("/api/groups/{groupId}/messages/{messageId}") {
                        val user = authenticated(call)
                        if (user == null) { call.respondText("""{"error":"Authentication required"}""", ContentType.Application.Json, HttpStatusCode.Unauthorized); return@delete }
                        val groupId = call.parameters["groupId"]?.toLongOrNull()
                        val messageId = call.parameters["messageId"]?.toLongOrNull()
                        if (groupId == null || messageId == null || !isGroupMember(groupId,user)) { call.respondText("""{"error":"Message not found"}""", ContentType.Application.Json, HttpStatusCode.NotFound); return@delete }
                        val db = database.writableDatabase
                        val row = db.rawQuery("SELECT sender FROM group_messages WHERE id=? AND group_id=?", arrayOf(messageId.toString(),groupId.toString()))
                        var sender = ""
                        row.use { if (it.moveToFirst()) sender = it.getString(0) }
                        if (sender.isBlank()) { call.respondText("""{"error":"Message not found"}""", ContentType.Application.Json, HttpStatusCode.NotFound); return@delete }
                        val owner = db.rawQuery("SELECT owner FROM chat_groups WHERE id=?", arrayOf(groupId.toString())).use { it.moveToFirst() && it.getString(0)==user }
                        val scope = call.request.queryParameters["scope"] ?: "me"
                        if (scope == "everyone") {
                            if (sender != user && !owner) { call.respondText("""{"error":"Only the author or group owner can delete for everyone"}""", ContentType.Application.Json, HttpStatusCode.Forbidden); return@delete }
                            db.delete("group_messages", "id=? AND group_id=?", arrayOf(messageId.toString(),groupId.toString()))
                        } else {
                            db.insertWithOnConflict("message_hides", null, android.content.ContentValues().apply { put("username",user); put("message_type","group"); put("message_id",messageId) }, SQLiteDatabase.CONFLICT_IGNORE)
                        }
                        call.respondText(JSONObject().put("deleted",true).put("scope",scope).toString(), ContentType.Application.Json)
                    }

                    delete("/api/channels/{channelId}/posts/{postId}") {
                        val user = authenticated(call)
                        if (user == null) { call.respondText("""{"error":"Authentication required"}""", ContentType.Application.Json, HttpStatusCode.Unauthorized); return@delete }
                        val channelId = call.parameters["channelId"]?.toLongOrNull()
                        val postId = call.parameters["postId"]?.toLongOrNull()
                        if (channelId == null || postId == null) { call.respondText("""{"error":"Invalid post"}""", ContentType.Application.Json, HttpStatusCode.BadRequest); return@delete }
                        val db = database.writableDatabase
                        val member = isChannelMember(channelId,user)
                        if (!member) { call.respondText("""{"error":"Channel access denied"}""", ContentType.Application.Json, HttpStatusCode.Forbidden); return@delete }
                        val row = db.rawQuery("SELECT sender FROM channel_posts WHERE id=? AND channel_id=?", arrayOf(postId.toString(),channelId.toString()))
                        var sender = ""
                        row.use { if (it.moveToFirst()) sender = it.getString(0) }
                        if (sender.isBlank()) { call.respondText("""{"error":"Post not found"}""", ContentType.Application.Json, HttpStatusCode.NotFound); return@delete }
                        val owner = db.rawQuery("SELECT owner FROM channels WHERE id=?", arrayOf(channelId.toString())).use { it.moveToFirst() && it.getString(0)==user }
                        val scope = call.request.queryParameters["scope"] ?: "me"
                        if (scope == "everyone") {
                            if (!owner) { call.respondText("""{"error":"Only channel owner can delete a post for everyone"}""", ContentType.Application.Json, HttpStatusCode.Forbidden); return@delete }
                            db.delete("channel_posts", "id=? AND channel_id=?", arrayOf(postId.toString(),channelId.toString()))
                        } else {
                            db.insertWithOnConflict("message_hides", null, android.content.ContentValues().apply { put("username",user); put("message_type","channel"); put("message_id",postId) }, SQLiteDatabase.CONFLICT_IGNORE)
                        }
                        call.respondText(JSONObject().put("deleted",true).put("scope",scope).toString(), ContentType.Application.Json)
                    }

                    delete("/api/groups/{id}") {
                        val user = authenticated(call)
                        if (user == null) { call.respondText("""{"error":"Authentication required"}""", ContentType.Application.Json, HttpStatusCode.Unauthorized); return@delete }
                        val id = call.parameters["id"]?.toLongOrNull()
                        if (id == null) { call.respondText("""{"error":"Invalid group"}""", ContentType.Application.Json, HttpStatusCode.BadRequest); return@delete }
                        val owner = database.readableDatabase.rawQuery("SELECT owner FROM chat_groups WHERE id=?", arrayOf(id.toString())).use { it.moveToFirst() && it.getString(0) == user }
                        if (!owner) { call.respondText("""{"error":"Only the group owner can delete this group"}""", ContentType.Application.Json, HttpStatusCode.Forbidden); return@delete }
                        val db = database.writableDatabase
                        db.beginTransaction()
                        try {
                            db.delete("group_messages", "group_id=?", arrayOf(id.toString()))
                            db.delete("group_members", "group_id=?", arrayOf(id.toString()))
                            db.delete("chat_groups", "id=?", arrayOf(id.toString()))
                            db.setTransactionSuccessful()
                        } finally { db.endTransaction() }
                        call.respondText(JSONObject().put("deleted", true).toString(), ContentType.Application.Json)
                    }

                    delete("/api/channels/{id}") {
                        val user = authenticated(call)
                        if (user == null) { call.respondText("""{"error":"Authentication required"}""", ContentType.Application.Json, HttpStatusCode.Unauthorized); return@delete }
                        val id = call.parameters["id"]?.toLongOrNull()
                        if (id == null) { call.respondText("""{"error":"Invalid channel"}""", ContentType.Application.Json, HttpStatusCode.BadRequest); return@delete }
                        val owner = database.readableDatabase.rawQuery("SELECT owner FROM channels WHERE id=?", arrayOf(id.toString())).use { it.moveToFirst() && it.getString(0) == user }
                        if (!owner) { call.respondText("""{"error":"Only the channel owner can delete this channel"}""", ContentType.Application.Json, HttpStatusCode.Forbidden); return@delete }
                        val db = database.writableDatabase
                        db.beginTransaction()
                        try {
                            db.delete("channel_posts", "channel_id=?", arrayOf(id.toString()))
                            db.delete("channel_discussion_messages", "channel_id=?", arrayOf(id.toString()))
                            db.delete("channel_members", "channel_id=?", arrayOf(id.toString()))
                            db.delete("channels", "id=?", arrayOf(id.toString()))
                            db.setTransactionSuccessful()
                        } finally { db.endTransaction() }
                        call.respondText(JSONObject().put("deleted", true).toString(), ContentType.Application.Json)
                    }

                    post("/api/logout") {
                        val token = call.request.headers["Authorization"]?.removePrefix("Bearer ")
                        if (!token.isNullOrBlank()) {
                            sessions.remove(token)
                            database.writableDatabase.delete("auth_sessions", "token=?", arrayOf(token))
                        }
                        call.respondText("""{"loggedOut":true}""", ContentType.Application.Json)
                    }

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
                            val displayName = input.optString("displayName").trim().take(32).ifBlank { username }
                            val phoneNumber = input.optString("phoneNumber").trim().take(20)
                            if (phoneNumber.isNotBlank() && !phoneNumber.matches(Regex("\\+?[0-9]{7,19}"))) {
                                call.respondText("""{"error":"Phone number must contain 7-19 digits and optional leading +"}""", ContentType.Application.Json, HttpStatusCode.BadRequest)
                                return@post
                            }
                            val values = android.content.ContentValues().apply { put("username", username); put("salt", salt.toHex()); put("password_hash", hash); put("display_name", displayName); put("phone_number", phoneNumber) }
                            database.writableDatabase.insertOrThrow("users", null, values)
                            val token = issueSession(username)
                            call.respondText(profile(username).put("token", token).toString(), ContentType.Application.Json)
                        } catch (_: Exception) {
                            call.respondText("""{"error":"Username already exists"}""", ContentType.Application.Json, HttpStatusCode.Conflict)
                        }
                    }

                    post("/api/login") {
                        val input = JSONObject(call.receiveText())
                        val username = input.optString("username").trim().lowercase()
                        val password = input.optString("password")
                        val cursor = database.readableDatabase.rawQuery("SELECT salt,password_hash,banned FROM users WHERE username=?", arrayOf(username))
                        var valid = false; var banned = false
                        cursor.use { if (it.moveToFirst()) { valid = passwordHash(password, it.getString(0).hexToBytes()) == it.getString(1); banned = it.getInt(2) == 1 } }
                        if (banned) {
                            call.respondText("""{"error":"This account has been banned"}""", ContentType.Application.Json, HttpStatusCode.Forbidden)
                            return@post
                        }
                        if (!valid) {
                            call.respondText("""{"error":"Invalid username or password"}""", ContentType.Application.Json, HttpStatusCode.Unauthorized)
                            return@post
                        }
                        val token = issueSession(username)
                        call.respondText(profile(username).put("token", token).toString(), ContentType.Application.Json)
                    }

                    get("/api/chats") {
                        val user = authenticated(call)
                        if (user == null) { call.respondText("""{"error":"Authentication required"}""", ContentType.Application.Json, HttpStatusCode.Unauthorized); return@get }
                        val sql = """SELECT peer,
                            (SELECT display_name FROM users u WHERE u.username=peer),
                            (SELECT body FROM messages m WHERE (m.sender=? AND m.recipient=peer) OR (m.sender=peer AND m.recipient=?) ORDER BY m.id DESC LIMIT 1),
                            (SELECT created_at FROM messages m WHERE (m.sender=? AND m.recipient=peer) OR (m.sender=peer AND m.recipient=?) ORDER BY m.id DESC LIMIT 1),
                            (SELECT verified FROM users u WHERE u.username=peer),
                            (SELECT is_owner FROM users u WHERE u.username=peer)
                            FROM (SELECT recipient AS peer FROM messages WHERE sender=? UNION SELECT sender AS peer FROM messages WHERE recipient=?) p
                            WHERE NOT EXISTS (SELECT 1 FROM conversation_hides h WHERE h.username=? AND h.peer=p.peer AND h.hidden_at >= COALESCE((SELECT MAX(m.created_at) FROM messages m WHERE (m.sender=? AND m.recipient=p.peer) OR (m.sender=p.peer AND m.recipient=?)),0))
                            ORDER BY 4 DESC LIMIT 100"""
                        val cursor = database.readableDatabase.rawQuery(sql, arrayOf(user,user,user,user,user,user,user,user,user))
                        val result = JSONArray()
                        cursor.use { while (it.moveToNext()) result.put(JSONObject().put("username",it.getString(0)).put("displayName",it.getString(1)?.ifBlank { it.getString(0) } ?: it.getString(0)).put("lastMessage",it.getString(2) ?: "").put("lastTime",it.getLong(3)).put("verified",it.getInt(4)==1).put("owner",it.getInt(5)==1)) }
                        call.respondText(result.toString(), ContentType.Application.Json)
                    }

                    get("/api/users/search") {
                        val user = authenticated(call)
                        if (user == null) { call.respondText("""{"error":"Authentication required"}""", ContentType.Application.Json, HttpStatusCode.Unauthorized); return@get }
                        val query = call.request.queryParameters["q"]?.trim().orEmpty().take(32)
                        val cursor = database.readableDatabase.rawQuery("SELECT username,display_name FROM users WHERE (username LIKE ? OR display_name LIKE ?) AND username<>? AND banned=0 ORDER BY CASE WHEN username LIKE ? THEN 0 ELSE 1 END, username LIMIT 30", arrayOf("%" + query + "%", "%" + query + "%", user, query + "%"))
                        val result = JSONArray()
                        cursor.use { while (it.moveToNext()) result.put(JSONObject().put("username",it.getString(0)).put("displayName",it.getString(1)?.ifBlank { it.getString(0) } ?: it.getString(0))) }
                        call.respondText(result.toString(), ContentType.Application.Json)
                    }

                    get("/api/privacy") {
                        val username = authenticated(call)
                        if (username == null) {
                            call.respondText("""{"error":"Authentication required"}""", ContentType.Application.Json, HttpStatusCode.Unauthorized)
                            return@get
                        }
                        val cursor = database.readableDatabase.rawQuery("SELECT last_seen,phone_visibility,photo_visibility,read_receipts,forward_protection FROM user_privacy WHERE username=?", arrayOf(username))
                        val result = JSONObject()
                        cursor.use {
                            if (it.moveToFirst()) {
                                result.put("lastSeen", it.getString(0))
                                    .put("phoneVisibility", it.getString(1))
                                    .put("photoVisibility", it.getString(2))
                                    .put("readReceipts", it.getInt(3) == 1)
                                    .put("forwardProtection", it.getInt(4) == 1)
                            } else {
                                result.put("lastSeen", "everyone")
                                    .put("phoneVisibility", "nobody")
                                    .put("photoVisibility", "everyone")
                                    .put("readReceipts", true)
                                    .put("forwardProtection", false)
                            }
                        }
                        call.respondText(result.toString(), ContentType.Application.Json)
                    }

                    post("/api/privacy") {
                        val username = authenticated(call)
                        if (username == null) {
                            call.respondText("""{"error":"Authentication required"}""", ContentType.Application.Json, HttpStatusCode.Unauthorized)
                            return@post
                        }
                        val input = JSONObject(call.receiveText())
                        val lastSeen = input.optString("lastSeen", "everyone")
                        val phoneVisibility = input.optString("phoneVisibility", "nobody")
                        val photoVisibility = input.optString("photoVisibility", "everyone")
                        if (lastSeen !in listOf("everyone", "contacts", "nobody") ||
                            phoneVisibility !in listOf("everyone", "contacts", "nobody") ||
                            photoVisibility !in listOf("everyone", "contacts", "nobody")) {
                            call.respondText("""{"error":"Invalid privacy option"}""", ContentType.Application.Json, HttpStatusCode.BadRequest)
                            return@post
                        }
                        val values = android.content.ContentValues().apply {
                            put("username", username)
                            put("last_seen", lastSeen)
                            put("phone_visibility", phoneVisibility)
                            put("photo_visibility", photoVisibility)
                            put("read_receipts", if (input.optBoolean("readReceipts", true)) 1 else 0)
                            put("forward_protection", if (input.optBoolean("forwardProtection", false)) 1 else 0)
                        }
                        database.writableDatabase.insertWithOnConflict("user_privacy", null, values, SQLiteDatabase.CONFLICT_REPLACE)
                        call.respondText("""{"saved":true}""", ContentType.Application.Json)
                    }

                    post("/api/profile/update") {
                        val username = authenticated(call)
                        if (username == null) {
                            call.respondText("""{"error":"Authentication required"}""", ContentType.Application.Json, HttpStatusCode.Unauthorized)
                            return@post
                        }
                        val input = JSONObject(call.receiveText())
                        val displayName = input.optString("displayName").trim()
                        val phoneNumber = input.optString("phoneNumber").trim()
                        val bio = input.optString("bio").trim().take(160)
                        if (displayName.isBlank() || displayName.length > 32) {
                            call.respondText("""{"error":"Display name must be 1-32 characters"}""", ContentType.Application.Json, HttpStatusCode.BadRequest)
                            return@post
                        }
                        if (phoneNumber.isNotBlank() && !phoneNumber.matches(Regex("\\+?[0-9]{7,19}"))) {
                            call.respondText("""{"error":"Phone number must contain 7-19 digits and optional leading +"}""", ContentType.Application.Json, HttpStatusCode.BadRequest)
                            return@post
                        }
                        val values = android.content.ContentValues().apply {
                            put("display_name", displayName)
                            put("phone_number", phoneNumber)
                            put("bio", bio)
                        }
                        database.writableDatabase.update("users", values, "username=?", arrayOf(username))
                        call.respondText(profile(username).toString(), ContentType.Application.Json)
                    }

                    get("/api/profile") {
                        val username = call.request.queryParameters["username"]?.trim()?.lowercase().orEmpty()
                        if (username.isBlank()) {
                            call.respondText("""{"error":"Username required"}""", ContentType.Application.Json, HttpStatusCode.BadRequest)
                            return@get
                        }
                        val viewer = authenticated(call)
                        val cursor = database.readableDatabase.rawQuery(
                            "SELECT is_owner,banned,tags,tag_colors,owner_color,display_name,verified,bio,phone_number FROM users WHERE username=?",
                            arrayOf(username)
                        )
                        cursor.use {
                            if (!it.moveToFirst()) {
                                call.respondText("""{"error":"User not found"}""", ContentType.Application.Json, HttpStatusCode.NotFound)
                            } else {
                                val tags = JSONArray(it.getString(2).split('|').filter { tag -> tag.isNotBlank() })
                                val colors = JSONObject(it.getString(3))
                                val privacyCursor = database.readableDatabase.rawQuery(
                                    "SELECT phone_visibility FROM user_privacy WHERE username=?",
                                    arrayOf(username)
                                )
                                val phoneVisibility = privacyCursor.use { p -> if (p.moveToFirst()) p.getString(0) else "nobody" }
                                val canSeePhone = viewer == username || when (phoneVisibility) {
                                    "everyone" -> viewer != null
                                    "contacts" -> viewer != null && database.readableDatabase.rawQuery(
                                        "SELECT 1 FROM messages WHERE (sender=? AND recipient=?) OR (sender=? AND recipient=?) LIMIT 1",
                                        arrayOf(username, viewer, viewer, username)
                                    ).use { it.moveToFirst() }
                                    else -> false
                                }
                                val profile = JSONObject()
                                    .put("username", username)
                                    .put("displayName", it.getString(5).ifBlank { username })
                                    .put("owner", it.getInt(0) == 1)
                                    .put("banned", it.getInt(1) == 1)
                                    .put("tags", tags)
                                    .put("tagColors", colors)
                                    .put("ownerColor", it.getString(4))
                                    .put("verified", it.getInt(6) == 1)
                                    .put("bio", it.getString(7))
                                if (canSeePhone) profile.put("phoneNumber", it.getString(8))
                                val seenCursor = database.readableDatabase.rawQuery("SELECT last_seen FROM user_privacy WHERE username=?", arrayOf(username))
                                val seenVisibility = seenCursor.use { p -> if (p.moveToFirst()) p.getString(0) else "everyone" }
                                val isOnline = liveSockets[username]?.isNotEmpty() == true
                                val canSeeLastSeen = viewer == username || seenVisibility == "everyone" || (seenVisibility == "contacts" && viewer != null && database.readableDatabase.rawQuery("SELECT 1 FROM messages WHERE (sender=? AND recipient=?) OR (sender=? AND recipient=?) LIMIT 1", arrayOf(username, viewer, viewer, username)).use { it.moveToFirst() })
                                if (canSeeLastSeen) {
                                    val lastCursor = database.readableDatabase.rawQuery("SELECT last_seen_at FROM user_presence WHERE username=?", arrayOf(username))
                                    val lastAt = lastCursor.use { p -> if (p.moveToFirst()) p.getLong(0) else 0L }
                                    profile.put("online", isOnline).put("lastSeenAt", if (isOnline) 0L else lastAt)
                                }
                                call.respondText(profile.toString(), ContentType.Application.Json)
                            }
                        }
                    }

                    post("/api/reports") {
                        val reporter = authenticated(call)
                        if (reporter == null) { call.respondText("""{"error":"Authentication required"}""", ContentType.Application.Json, HttpStatusCode.Unauthorized); return@post }
                        val input = JSONObject(call.receiveText())
                        val reported = input.optString("username").trim().lowercase()
                        val reason = input.optString("reason").trim().take(60)
                        val details = input.optString("details").trim().take(500)
                        if (reported.isBlank() || reason.isBlank() || reported == reporter) {
                            call.respondText("""{"error":"Choose another user and a reason"}""", ContentType.Application.Json, HttpStatusCode.BadRequest); return@post
                        }
                        val values = android.content.ContentValues().apply { put("reporter", reporter); put("reported", reported); put("reason", reason); put("details", details); put("created_at", System.currentTimeMillis()) }
                        database.writableDatabase.insert("reports", null, values)
                        call.respondText("""{"submitted":true}""", ContentType.Application.Json)
                    }

                    post("/api/messages") {
                        val user = authenticated(call)
                        if (user == null) { call.respondText("""{"error":"Authentication required"}""", ContentType.Application.Json, HttpStatusCode.Unauthorized); return@post }
                        if (!allowFeature(call, "text_messages", "ارسال پیام متنی توسط مدیر غیرفعال شده است")) return@post

                        if (!allowMessaging(call, user)) return@post
                        val input = JSONObject(call.receiveText())
                        val recipient = input.optString("to").trim().lowercase()
                        val body = input.optString("text").trim()
                        val replyToId = input.optLong("replyToId", 0L).takeIf { it > 0L }
                        if (replyToId != null) {
                            val validReply = database.readableDatabase.rawQuery("SELECT 1 FROM messages WHERE id=? AND ((sender=? AND recipient=?) OR (sender=? AND recipient=?))", arrayOf(replyToId.toString(), user, recipient, recipient, user)).use { it.moveToFirst() }
                            if (!validReply) { call.respondText("""{"error":"Reply target not found in this chat"}""", ContentType.Application.Json, HttpStatusCode.BadRequest); return@post }
                        }
                        if (recipient.isBlank() || body.isBlank() || body.length > 4000) {
                            call.respondText("""{"error":"Recipient and message are required; max 4000 characters"}""", ContentType.Application.Json, HttpStatusCode.BadRequest); return@post
                        }
                        val exists = database.readableDatabase.rawQuery("SELECT 1 FROM users WHERE username=? AND banned=0", arrayOf(recipient)).use { it.moveToFirst() }
                        if (!exists) { call.respondText("""{"error":"Recipient not found"}""", ContentType.Application.Json, HttpStatusCode.NotFound); return@post }
                        val values = android.content.ContentValues().apply { put("sender", user); put("recipient", recipient); put("body", body); put("created_at", System.currentTimeMillis()); if (replyToId != null) put("reply_to_id", replyToId) }
                        val messageId = database.writableDatabase.insert("messages", null, values)
                        if (messageId <= 0L) {
                            call.respondText("""{"error":"ذخیره پیام خصوصی ناموفق بود"}""", ContentType.Application.Json, HttpStatusCode.InternalServerError)
                            return@post
                        }
                        notifyLive(recipient, "message")
                        call.respondText(JSONObject().put("sent",true).put("messageId",messageId).toString(), ContentType.Application.Json)
                    }

                    post("/api/messages/read") {
                        val user = authenticated(call)
                        if (user == null) { call.respondText("""{"error":"Authentication required"}""", ContentType.Application.Json, HttpStatusCode.Unauthorized); return@post }
                        val input = JSONObject(call.receiveText())
                        val other = input.optString("with").trim().lowercase()
                        if (other.isBlank()) { call.respondText("""{"error":"Conversation required"}""", ContentType.Application.Json, HttpStatusCode.BadRequest); return@post }
                        val allowed = database.readableDatabase.rawQuery("SELECT read_receipts FROM user_privacy WHERE username=?", arrayOf(user)).use { if (it.moveToFirst()) it.getInt(0)==1 else true }
                        if (allowed) {
                            val db = database.writableDatabase
                            val now = System.currentTimeMillis()
                            db.execSQL("INSERT OR REPLACE INTO message_reads(message_id,reader,read_at) SELECT id,?,? FROM messages WHERE sender=? AND recipient=?", arrayOf(user, now, other, user))
                            notifyLive(other, "read_receipt")
                        }
                        call.respondText(JSONObject().put("markedRead",true).put("receiptsAllowed",allowed).toString(), ContentType.Application.Json)
                    }

                    post("/api/reactions") {
                        val user=authenticated(call)
                        if(user==null){call.respondText("""{"error":"Authentication required"}""",ContentType.Application.Json,HttpStatusCode.Unauthorized);return@post}
                        val input=JSONObject(call.receiveText())
                        val type=input.optString("type")
                        val chatId=input.optString("chatId")
                        val messageId=input.optLong("messageId")
                        val emoji=input.optString("emoji")
                        if(type !in setOf("direct","group","channel") || chatId.isBlank() || messageId<=0L || emoji !in setOf("❤️","👍","👎","🔥","🥰","👏","😁","😂","😮","😢","🎉")){call.respondText("""{"error":"Invalid reaction"}""",ContentType.Application.Json,HttpStatusCode.BadRequest);return@post}
                        val db=database.writableDatabase
                        val exists=when(type){
                            "direct" -> db.rawQuery("SELECT 1 FROM messages WHERE id=? AND ((sender=? AND recipient=?) OR (sender=? AND recipient=?))",arrayOf(messageId.toString(),user,chatId,chatId,user)).use{it.moveToFirst()}
                            "group" -> chatId.toLongOrNull()?.let{id->isGroupMember(id,user)&&db.rawQuery("SELECT 1 FROM group_messages WHERE id=? AND group_id=?",arrayOf(messageId.toString(),id.toString())).use{it.moveToFirst()}}?:false
                            else -> chatId.toLongOrNull()?.let{id->isChannelMember(id,user)&&db.rawQuery("SELECT 1 FROM channel_posts WHERE id=? AND channel_id=?",arrayOf(messageId.toString(),id.toString())).use{it.moveToFirst()}}?:false
                        }
                        if(!exists){call.respondText("""{"error":"Message not found or access denied"}""",ContentType.Application.Json,HttpStatusCode.NotFound);return@post}
                        val current=db.rawQuery("SELECT emoji FROM message_reactions WHERE message_type=? AND chat_id=? AND message_id=? AND username=?",arrayOf(type,chatId,messageId.toString(),user)).use{if(it.moveToFirst())it.getString(0) else ""}
                        if(current==emoji) db.delete("message_reactions","message_type=? AND chat_id=? AND message_id=? AND username=?",arrayOf(type,chatId,messageId.toString(),user))
                        else {
                            val values=android.content.ContentValues().apply{put("message_type",type);put("chat_id",chatId);put("message_id",messageId);put("username",user);put("emoji",emoji);put("created_at",System.currentTimeMillis())}
                            db.insertWithOnConflict("message_reactions",null,values,SQLiteDatabase.CONFLICT_REPLACE)
                        }
                        call.respondText(JSONObject().put("saved",true).put("removed",current==emoji).toString(),ContentType.Application.Json)
                    }

                    get("/api/reactions") {
                        val user=authenticated(call)
                        if(user==null){call.respondText("""{"error":"Authentication required"}""",ContentType.Application.Json,HttpStatusCode.Unauthorized);return@get}
                        val type=call.request.queryParameters["type"].orEmpty()
                        val chatId=call.request.queryParameters["chatId"].orEmpty()
                        if(type !in setOf("direct","group","channel") || chatId.isBlank()){call.respondText("""{"error":"Invalid chat"}""",ContentType.Application.Json,HttpStatusCode.BadRequest);return@get}
                        val allowed=when(type){"direct"->database.readableDatabase.rawQuery("SELECT 1 FROM messages WHERE (sender=? AND recipient=?) OR (sender=? AND recipient=?) LIMIT 1",arrayOf(user,chatId,chatId,user)).use{it.moveToFirst()} ;"group"->chatId.toLongOrNull()?.let{isGroupMember(it,user)}?:false;else->chatId.toLongOrNull()?.let{isChannelMember(it,user)}?:false}
                        if(!allowed){call.respondText("""{"error":"Chat access denied"}""",ContentType.Application.Json,HttpStatusCode.Forbidden);return@get}
                        val rows=database.readableDatabase.rawQuery("SELECT message_id,emoji,COUNT(*),SUM(CASE WHEN username=? THEN 1 ELSE 0 END) FROM message_reactions WHERE message_type=? AND chat_id=? GROUP BY message_id,emoji ORDER BY message_id",arrayOf(user,type,chatId))
                        val result=JSONObject()
                        rows.use{while(it.moveToNext()){val key=it.getLong(0).toString();val list=result.optJSONArray(key)?:JSONArray().also{a->result.put(key,a)};list.put(JSONObject().put("emoji",it.getString(1)).put("count",it.getInt(2)).put("mine",it.getInt(3)>0))}}
                        call.respondText(result.toString(),ContentType.Application.Json)
                    }

                    post("/api/pins") {
                        val user=authenticated(call)
                        if(user==null){call.respondText("""{"error":"Authentication required"}""",ContentType.Application.Json,HttpStatusCode.Unauthorized);return@post}
                        val input=JSONObject(call.receiveText());val type=input.optString("type");val chatId=input.optString("chatId");val messageId=input.optLong("messageId")
                        if(type !in setOf("direct","group","channel") || chatId.isBlank() || messageId<=0L){call.respondText("""{"error":"Invalid pin request"}""",ContentType.Application.Json,HttpStatusCode.BadRequest);return@post}
                        val db=database.writableDatabase
                        val canPin=when(type){
                            "direct"->db.rawQuery("SELECT 1 FROM messages WHERE id=? AND ((sender=? AND recipient=?) OR (sender=? AND recipient=?))",arrayOf(messageId.toString(),user,chatId,chatId,user)).use{it.moveToFirst()}
                            "group"->chatId.toLongOrNull()?.let{id->db.rawQuery("SELECT 1 FROM chat_groups WHERE id=? AND owner=?",arrayOf(id.toString(),user)).use{it.moveToFirst()}&&db.rawQuery("SELECT 1 FROM group_messages WHERE id=? AND group_id=?",arrayOf(messageId.toString(),id.toString())).use{it.moveToFirst()}}?:false
                            else->chatId.toLongOrNull()?.let{id->db.rawQuery("SELECT 1 FROM channels WHERE id=? AND owner=?",arrayOf(id.toString(),user)).use{it.moveToFirst()}&&db.rawQuery("SELECT 1 FROM channel_posts WHERE id=? AND channel_id=?",arrayOf(messageId.toString(),id.toString())).use{it.moveToFirst()}}?:false
                        }
                        if(!canPin){call.respondText("""{"error":"Only chat participants or owners can pin this message"}""",ContentType.Application.Json,HttpStatusCode.Forbidden);return@post}
                        val values=android.content.ContentValues().apply{put("message_type",type);put("chat_id",chatId);put("message_id",messageId);put("pinned_by",user);put("pinned_at",System.currentTimeMillis())}
                        db.insertWithOnConflict("pinned_messages",null,values,SQLiteDatabase.CONFLICT_REPLACE)
                        call.respondText("""{"pinned":true}""",ContentType.Application.Json)
                    }

                    delete("/api/pins") {
                        val user=authenticated(call)
                        if(user==null){call.respondText("""{"error":"Authentication required"}""",ContentType.Application.Json,HttpStatusCode.Unauthorized);return@delete}
                        val type=call.request.queryParameters["type"].orEmpty();val chatId=call.request.queryParameters["chatId"].orEmpty()
                        val row=database.readableDatabase.rawQuery("SELECT message_id,pinned_by FROM pinned_messages WHERE message_type=? AND chat_id=?",arrayOf(type,chatId))
                        var pinnedBy="";row.use{if(it.moveToFirst())pinnedBy=it.getString(1)}
                        if(pinnedBy.isBlank()){call.respondText("""{"error":"No pinned message"}""",ContentType.Application.Json,HttpStatusCode.NotFound);return@delete}
                        val allowed=if(type=="direct")database.readableDatabase.rawQuery("SELECT 1 FROM messages WHERE (sender=? AND recipient=?) OR (sender=? AND recipient=?) LIMIT 1",arrayOf(user,chatId,chatId,user)).use{it.moveToFirst()} else if(type=="group")database.readableDatabase.rawQuery("SELECT 1 FROM chat_groups WHERE id=? AND owner=?",arrayOf(chatId,user)).use{it.moveToFirst()} else database.readableDatabase.rawQuery("SELECT 1 FROM channels WHERE id=? AND owner=?",arrayOf(chatId,user)).use{it.moveToFirst()}
                        if(!allowed){call.respondText("""{"error":"Only chat participants or owners can unpin this message"}""",ContentType.Application.Json,HttpStatusCode.Forbidden);return@delete}
                        database.writableDatabase.delete("pinned_messages","message_type=? AND chat_id=?",arrayOf(type,chatId))
                        call.respondText("""{"pinned":false}""",ContentType.Application.Json)
                    }

                    get("/api/pins") {
                        val user=authenticated(call)
                        if(user==null){call.respondText("""{"error":"Authentication required"}""",ContentType.Application.Json,HttpStatusCode.Unauthorized);return@get}
                        val type=call.request.queryParameters["type"].orEmpty();val chatId=call.request.queryParameters["chatId"].orEmpty()
                        val allowed=when(type){"direct"->database.readableDatabase.rawQuery("SELECT 1 FROM messages WHERE (sender=? AND recipient=?) OR (sender=? AND recipient=?) LIMIT 1",arrayOf(user,chatId,chatId,user)).use{it.moveToFirst()};"group"->chatId.toLongOrNull()?.let{isGroupMember(it,user)}?:false;"channel"->chatId.toLongOrNull()?.let{isChannelMember(it,user)}?:false;else->false}
                        if(!allowed){call.respondText("""{"error":"Chat access denied"}""",ContentType.Application.Json,HttpStatusCode.Forbidden);return@get}
                        val row=database.readableDatabase.rawQuery("SELECT p.message_id,p.pinned_by FROM pinned_messages p WHERE p.message_type=? AND p.chat_id=?",arrayOf(type,chatId))
                        val result=JSONObject().put("pinned",false)
                        row.use{if(it.moveToFirst())result.put("pinned",true).put("messageId",it.getLong(0)).put("pinnedBy",it.getString(1))}
                        call.respondText(result.toString(),ContentType.Application.Json)
                    }

                    put("/api/message-edit") {
                        val user=authenticated(call)
                        if(user==null){call.respondText("""{"error":"Authentication required"}""",ContentType.Application.Json,HttpStatusCode.Unauthorized);return@put}
                        val input=JSONObject(call.receiveText());val type=input.optString("type");val chatId=input.optString("chatId");val messageId=input.optLong("messageId");val body=input.optString("text").trim()
                        if(type !in setOf("direct","group","channel") || chatId.isBlank() || messageId<=0L || body.isBlank() || body.length>4000){call.respondText("""{"error":"Invalid message edit"}""",ContentType.Application.Json,HttpStatusCode.BadRequest);return@put}
                        val db=database.writableDatabase
                        val changed=when(type){
                            "direct"->db.update("messages",android.content.ContentValues().apply{put("body",body)},"id=? AND sender=? AND ((sender=? AND recipient=?) OR (sender=? AND recipient=?))",arrayOf(messageId.toString(),user,user,chatId,chatId,user))
                            "group"->db.update("group_messages",android.content.ContentValues().apply{put("body",body)},"id=? AND sender=? AND group_id=?",arrayOf(messageId.toString(),user,chatId))
                            else->db.update("channel_posts",android.content.ContentValues().apply{put("body",body)},"id=? AND sender=? AND channel_id=?",arrayOf(messageId.toString(),user,chatId))
                        }
                        if(changed<=0){call.respondText("""{"error":"Message not found or you cannot edit it"}""",ContentType.Application.Json,HttpStatusCode.Forbidden);return@put}
                        call.respondText("""{"edited":true}""",ContentType.Application.Json)
                    }

                    get("/api/messages") {
                        val user = authenticated(call)
                        if (user == null) { call.respondText("""{"error":"Authentication required"}""", ContentType.Application.Json, HttpStatusCode.Unauthorized); return@get }
                        val other = call.request.queryParameters["with"]?.trim()?.lowercase().orEmpty()
                        val cursor = database.readableDatabase.rawQuery("SELECT m.id,m.sender,m.recipient,m.body,m.created_at,u.is_owner,u.tags,u.tag_colors,u.owner_color,u.display_name,u.verified,m.reply_to_id,(SELECT body FROM messages r WHERE r.id=m.reply_to_id),(SELECT sender FROM messages r WHERE r.id=m.reply_to_id),EXISTS(SELECT 1 FROM message_reads mr WHERE mr.message_id=m.id AND mr.reader=m.recipient) FROM messages m JOIN users u ON u.username=m.sender WHERE ((m.sender=? AND m.recipient=?) OR (m.sender=? AND m.recipient=?)) AND NOT EXISTS (SELECT 1 FROM message_hides h WHERE h.username=? AND h.message_type='direct' AND h.message_id=m.id) AND m.created_at>COALESCE((SELECT hidden_at FROM conversation_hides ch WHERE ch.username=? AND ch.peer=?),0) ORDER BY m.id DESC LIMIT 100", arrayOf(user, other, other, user, user, user, other))
                        val result = JSONArray()
                        cursor.use { while (it.moveToNext()) result.put(JSONObject().put("id",it.getLong(0)).put("from",it.getString(1)).put("to",it.getString(2)).put("text",it.getString(3)).put("time",it.getLong(4)).put("owner",it.getInt(5)==1).put("tags",JSONArray(it.getString(6).split('|').filter { tag -> tag.isNotBlank() })).put("tagColors",JSONObject(it.getString(7))).put("ownerColor",it.getString(8)).put("fromName",it.getString(9).ifBlank { it.getString(1) }).put("verified",it.getInt(10)==1).put("replyToId",it.getLong(11)).put("replyText",if(it.isNull(12)) "" else it.getString(12)).put("replySender",if(it.isNull(13)) "" else it.getString(13)).put("read",it.getInt(14)==1)) }
                        call.respondText(result.toString(), ContentType.Application.Json)
                    }
                }
            }.start(wait = false)
            getSharedPreferences("nova_server_admin", MODE_PRIVATE).edit().putString("server_start_state", "started").apply()
            } catch (e: Exception) {
                engine = null
                getSharedPreferences("nova_server_admin", MODE_PRIVATE).edit().putString("server_start_state", "failed").putString("server_start_error", e.message ?: e.javaClass.simpleName).apply()
                stopSelf(startId)
            }
        }
        return START_STICKY
    }

    private fun featureFlags(): JSONObject {
        val defaults = linkedMapOf(
            "text_messages" to true,
            "photo_sharing" to true,
            "file_sharing" to true,
            "voice_messages" to true,
            "audio_calls" to true,
            "video_calls" to true,
            "groups" to true,
            "channels" to true
        )
        val cursor = database.readableDatabase.rawQuery("SELECT setting_key,setting_value FROM app_settings", null)
        cursor.use { while (it.moveToNext()) if (defaults.containsKey(it.getString(0))) defaults[it.getString(0)] = it.getString(1) == "1" }
        val result = JSONObject()
        defaults.forEach { (key, enabled) -> result.put(key, enabled) }
        return result
    }

    private fun uploadLimits(): JSONObject {
        val defaults = linkedMapOf("photo" to 50, "video" to 500, "audio" to 100, "voice" to 50, "file" to 500)
        val cursor = database.readableDatabase.rawQuery("SELECT setting_key,setting_value FROM app_settings WHERE setting_key LIKE 'upload_limit_%'", null)
        cursor.use {
            while (it.moveToNext()) {
                val key = it.getString(0).removePrefix("upload_limit_")
                val value = it.getString(1).toIntOrNull()
                if (defaults.containsKey(key) && value != null && value in 1..500) defaults[key] = value
            }
        }
        val result = JSONObject()
        defaults.forEach { (key, value) -> result.put(key, value) }
        return result
    }

    private fun featureEnabled(key: String): Boolean = featureFlags().optBoolean(key, true)

    private suspend fun allowFeature(call: ApplicationCall, key: String, message: String): Boolean {
        if (featureEnabled(key)) return true
        call.respondText(JSONObject().put("error", message).put("feature", key).toString(), ContentType.Application.Json, HttpStatusCode.Forbidden)
        return false
    }

    private fun isMuted(username: String): Boolean =
        database.readableDatabase.rawQuery("SELECT muted FROM users WHERE username=?", arrayOf(username)).use { it.moveToFirst() && it.getInt(0) == 1 }

    private suspend fun allowMessaging(call: ApplicationCall, username: String): Boolean {
        if (!isMuted(username)) return true
        call.respondText("""{"error":"ارسال پیام برای این حساب موقتاً غیرفعال شده است"}""", ContentType.Application.Json, HttpStatusCode.Forbidden)
        return false
    }

    private fun isGroupMember(id: Long, username: String): Boolean = database.readableDatabase.rawQuery("SELECT 1 FROM group_members WHERE group_id=? AND username=?", arrayOf(id.toString(),username)).use { it.moveToFirst() }
    private fun isChannelMember(id: Long, username: String): Boolean = database.readableDatabase.rawQuery("SELECT 1 FROM channel_members WHERE channel_id=? AND username=?", arrayOf(id.toString(),username)).use { it.moveToFirst() }

    private fun profile(username: String): JSONObject {
        val cursor = database.readableDatabase.rawQuery("SELECT is_owner,banned,tags,tag_colors,owner_color,display_name,phone_number,verified,bio FROM users WHERE username=?", arrayOf(username))
        cursor.use { if (it.moveToFirst()) return JSONObject().put("username", username).put("displayName", it.getString(5).ifBlank { username }).put("phoneNumber", it.getString(6)).put("owner", it.getInt(0) == 1).put("banned", it.getInt(1) == 1).put("tags", JSONArray(it.getString(2).split('|').filter { tag -> tag.isNotBlank() })).put("tagColors", JSONObject(it.getString(3))).put("ownerColor", it.getString(4)).put("verified", it.getInt(7) == 1).put("bio", it.getString(8)) }
        return JSONObject().put("username", username).put("owner", false).put("tags", JSONArray())
    }

    private suspend fun requireOwner(call: ApplicationCall): Boolean {
        val expected = getSharedPreferences("nova_server_admin", MODE_PRIVATE).getString("local_admin_key", null)
        val supplied = call.request.headers["X-NOVA-Local-Admin"]
        val localConsole = !expected.isNullOrBlank() && !supplied.isNullOrBlank() &&
            MessageDigest.isEqual(expected.toByteArray(Charsets.UTF_8), supplied.toByteArray(Charsets.UTF_8))
        if (localConsole) return true
        val username = authenticated(call)
        val owner = username != null && database.readableDatabase.rawQuery("SELECT is_owner FROM users WHERE username=?", arrayOf(username)).use { it.moveToFirst() && it.getInt(0) == 1 }
        if (!owner) call.respondText("""{"error":"Owner permission required"}""", ContentType.Application.Json, HttpStatusCode.Forbidden)
        return owner
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun normalizeColor(raw: String): String {
        val value = raw.trim().uppercase()
        return if (value.matches(Regex("#[0-9A-F]{6}"))) value else "#4CC9D8"
    }

    private suspend fun notifyGroupMembers(groupId: Long, type: String, actor: String) {
        val cursor = database.readableDatabase.rawQuery("SELECT username FROM group_members WHERE group_id=? AND username<>?", arrayOf(groupId.toString(),actor))
        val members = mutableListOf<String>()
        cursor.use { while (it.moveToNext()) members.add(it.getString(0)) }
        members.forEach { notifyLive(it,type) }
    }

    private suspend fun notifyChannelMembers(channelId: Long, type: String, actor: String) {
        val cursor = database.readableDatabase.rawQuery("SELECT username FROM channel_members WHERE channel_id=? AND username<>?", arrayOf(channelId.toString(),actor))
        val members = mutableListOf<String>()
        cursor.use { while (it.moveToNext()) members.add(it.getString(0)) }
        members.forEach { notifyLive(it,type) }
    }

    private suspend fun notifyLive(username: String, type: String) {
        val values = android.content.ContentValues().apply {
            put("recipient",username)
            put("type",type)
            put("created_at",System.currentTimeMillis())
            put("is_read",0)
        }
        database.writableDatabase.insert("notifications",null,values)
        val sockets = liveSockets[username] ?: return
        val payload = Frame.Text(JSONObject().put("type", type).toString())
        sockets.forEach { socket -> try { socket.send(payload) } catch (_: Exception) { sockets.remove(socket) } }
    }

    private fun authenticated(call: ApplicationCall): String? {
        val token = call.request.headers["Authorization"]?.removePrefix("Bearer ") ?: return null
        val username = sessions[token] ?: return null
        val valid = database.readableDatabase.rawQuery("SELECT 1 FROM auth_sessions WHERE token=? AND expires_at>?", arrayOf(token, System.currentTimeMillis().toString())).use { it.moveToFirst() }
        if (!valid) { sessions.remove(token); return null }
        val banned = database.readableDatabase.rawQuery("SELECT banned FROM users WHERE username=?", arrayOf(username)).use { it.moveToFirst() && it.getInt(0) == 1 }
        return if (banned) null else username
    }

    private fun passwordHash(password: String, salt: ByteArray): String {
        val spec = PBEKeySpec(password.toCharArray(), salt, 120000, 256)
        return try { SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded.toHex() } finally { spec.clearPassword() }
    }
    private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }
    private fun String.hexToBytes() = chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    override fun onDestroy() { engine?.stop(500,1000); engine=null; getSharedPreferences("nova_server_admin", MODE_PRIVATE).edit().putString("server_start_state", "stopped").apply(); sessions.clear(); if (::database.isInitialized) database.close(); super.onDestroy() }
    override fun onBind(intent: Intent?): IBinder? = null
    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CHANNEL_ID,"NOVA Server",NotificationManager.IMPORTANCE_LOW))
    }
    private fun notification(): Notification {
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Notification.Builder(this,CHANNEL_ID) else Notification.Builder(this)
        return builder.setContentTitle("سرور NOVA").setContentText("سرور محلی روی درگاه $PORT فعال است").setSmallIcon(android.R.drawable.stat_notify_sync).setOngoing(true).build()
    }
    companion object { const val PORT=8787; const val CHANNEL_ID="nova_server_channel"; const val NOTIFICATION_ID=8787 }
}
