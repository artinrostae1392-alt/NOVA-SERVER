package com.nova.server

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import java.net.NetworkInterface
import java.net.Inet4Address
import java.util.Collections
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

private const val SERVER_API = "http://127.0.0.1:8787"
internal object LocalAdminAccess { @Volatile var key: String = "" }
private val ServerTeal = Color(0xFF3390EC)
private val ServerInk = Color(0xFF182533)
private val ServerMuted = Color(0xFF718096)
private val ServerBg = Color(0xFFF4F7FB)

class MainActivity : ComponentActivity() {
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = android.graphics.Color.rgb(51, 144, 236)
        window.navigationBarColor = android.graphics.Color.rgb(255, 255, 255)
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        setContent { CompositionLocalProvider(androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Rtl) { ServerRoot() } }
    }
}

private suspend fun serverRequest(path: String, method: String = "GET", body: JSONObject? = null, token: String? = null): String = withContext(Dispatchers.IO) {
    val c = URL(SERVER_API + path).openConnection() as HttpURLConnection
    try {
        c.requestMethod = method
        c.connectTimeout = 8000
        c.readTimeout = 20000
        c.setRequestProperty("Content-Type", "application/json")
        if (token != null) c.setRequestProperty("Authorization", "Bearer " + token)
        if (path.startsWith("/admin/") && LocalAdminAccess.key.isNotBlank()) c.setRequestProperty("X-NOVA-Local-Admin", LocalAdminAccess.key)
        if (body != null) { c.doOutput = true; c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) } }
        val code = c.responseCode
        val stream = if (code in 200..299) c.inputStream else c.errorStream
        val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: "{}"
        if (code !in 200..299) throw IllegalStateException(JSONObject(text).optString("error", "درخواست ناموفق بود"))
        text
    } finally { c.disconnect() }
}

private suspend fun uploadNovaRelease(context: Context, uri: android.net.Uri, versionCode: Int, versionName: String, notes: String): JSONObject = withContext(Dispatchers.IO) {
    val boundary = "NOVA-" + System.currentTimeMillis() + "-" + java.util.UUID.randomUUID()
    val query = "versionCode=" + versionCode +
        "&versionName=" + URLEncoder.encode(versionName.trim(), "UTF-8") +
        "&notes=" + URLEncoder.encode(notes.trim(), "UTF-8")
    val connection = URL(SERVER_API + "/admin/app-update-file?" + query).openConnection() as HttpURLConnection
    try {
        connection.requestMethod = "POST"
        connection.connectTimeout = 15000
        connection.readTimeout = 120000
        connection.doOutput = true
        connection.setChunkedStreamingMode(64 * 1024)
        connection.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary)
        connection.setRequestProperty("X-NOVA-Local-Admin", LocalAdminAccess.key)
        val output = connection.outputStream
        output.write(("--" + boundary + "\r\n").toByteArray(Charsets.UTF_8))
        output.write("Content-Disposition: form-data; name=\"apk\"; filename=\"nova-release.apk\"\r\n".toByteArray(Charsets.UTF_8))
        output.write("Content-Type: application/vnd.android.package-archive\r\n\r\n".toByteArray(Charsets.UTF_8))
        var total = 0L
        context.contentResolver.openInputStream(uri)?.use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                total += count
                if (total > 80L * 1024L * 1024L) throw IllegalArgumentException("حجم APK بیشتر از ۸۰ مگابایت است")
                output.write(buffer, 0, count)
            }
        } ?: throw IllegalStateException("فایل انتخاب‌شده قابل خواندن نیست")
        if (total < 1000L) throw IllegalArgumentException("فایل APK خالی یا ناقص است")
        output.write(("\r\n--" + boundary + "--\r\n").toByteArray(Charsets.UTF_8))
        output.flush()
        output.close()
        val code = connection.responseCode
        val response = (if (code in 200..299) connection.inputStream else connection.errorStream)
            ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: "{}"
        if (code !in 200..299) throw IllegalStateException(JSONObject(response).optString("error", "انتشار نسخه ناموفق بود"))
        JSONObject(response)
    } finally { connection.disconnect() }
}

private fun readNovaNetworkAddresses(): List<Pair<String, String>> {
    return try {
        Collections.list(NetworkInterface.getNetworkInterfaces())
            .filter { it.isUp && !it.isLoopback }
            .flatMap { network ->
                val label = when {
                    network.name.startsWith("wlan", true) || network.name.startsWith("wifi", true) -> "Wi-Fi"
                    network.name.startsWith("rmnet", true) || network.name.startsWith("ccmni", true) || network.name.startsWith("pdp", true) -> "Mobile"
                    else -> "Network"
                }
                Collections.list(network.inetAddresses)
                    .filter { it is Inet4Address && !it.isLoopbackAddress && it.isSiteLocalAddress }
                    .mapNotNull { address -> address.hostAddress?.let { label to it } }
            }
            .distinctBy { it.second }
            .sortedBy { when (it.first) { "Wi-Fi" -> 0; "Mobile" -> 1; else -> 2 } }
    } catch (_: Exception) { emptyList() }
}

@Composable
private fun ServerRoot() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var networkAddresses by remember { mutableStateOf(readNovaNetworkAddresses()) }
    val localServerAddress = networkAddresses.firstOrNull()?.second ?: "IP پیدا نشد"
    LaunchedEffect(Unit) {
        while (true) {
            networkAddresses = readNovaNetworkAddresses()
            delay(3000)
        }
    }
    var running by remember { mutableStateOf(false) }
    var tab by remember { mutableIntStateOf(0) }
    var voiceRooms by remember { mutableStateOf(listOf<JSONObject>()) }
    var voiceRoomName by remember { mutableStateOf("") }
    var voiceRoomPassword by remember { mutableStateOf("") }
    var token by remember { mutableStateOf<String?>(null) }
    var owner by remember { mutableStateOf("") }
    var ownerPassword by remember { mutableStateOf("") }
    var username by remember { mutableStateOf("") }
    var target by remember { mutableStateOf("") }
    var supportRecipient by remember { mutableStateOf("*") }
    var supportBody by remember { mutableStateOf("") }
    var tag by remember { mutableStateOf("") }
    var tagColor by remember { mutableStateOf("#168C83") }
    var notice by remember { mutableStateOf("برای شروع، سرور را روشن کن.") }
    var busy by remember { mutableStateOf(false) }
    var users by remember { mutableStateOf(listOf<JSONObject>()) }
    var userSearch by remember { mutableStateOf("") }
    var userFilter by remember { mutableStateOf("all") }
    var resetPasswordResult by remember { mutableStateOf("") }
    var resetPasswordUser by remember { mutableStateOf("") }
    var deleteUserTarget by remember { mutableStateOf("") }
    var reports by remember { mutableStateOf(listOf<String>()) }
    var stats by remember { mutableStateOf(JSONObject()) }
    var featureFlags by remember { mutableStateOf(JSONObject().put("text_messages",true).put("photo_sharing",true).put("file_sharing",true).put("voice_messages",true).put("audio_calls",true).put("video_calls",true).put("groups",true).put("channels",true)) }
    var uploadLimits by remember { mutableStateOf(JSONObject().put("photo",50).put("video",500).put("audio",100).put("voice",50).put("file",500)) }
    var photoLimit by remember { mutableStateOf("50") }
    var videoLimit by remember { mutableStateOf("500") }
    var audioLimit by remember { mutableStateOf("100") }
    var voiceLimit by remember { mutableStateOf("50") }
    var fileLimit by remember { mutableStateOf("500") }
    var versionCode by remember { mutableStateOf("20") }
    var versionName by remember { mutableStateOf("1.2.1" ) }
    var releaseNotes by remember { mutableStateOf("بهبودها و رفع اشکال‌ها") }
    var apkUri by remember { mutableStateOf<android.net.Uri?>(null) }
    var apkLabel by remember { mutableStateOf("انتخاب فایل APK") }
    val backupPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) {
            scope.launch {
                try {
                    notice = "در حال آماده‌سازی نسخه پشتیبان…"
                    context.stopService(Intent(context, ServerService::class.java))
                    running = false
                    delay(700)
                    withContext(Dispatchers.IO) {
                        val dbFile = context.getDatabasePath("nova.db")
                        if (!dbFile.exists()) throw IllegalStateException("فایل پایگاه داده پیدا نشد")
                        val output = context.contentResolver.openOutputStream(uri) ?: throw IllegalStateException("ساخت فایل پشتیبان ممکن نشد")
                        output.use { raw ->
                            ZipOutputStream(raw).use { zip ->
                                fun addFile(file: File, entryName: String) {
                                    if (!file.exists() || !file.isFile) return
                                    zip.putNextEntry(ZipEntry(entryName))
                                    FileInputStream(file).use { input -> input.copyTo(zip) }
                                    zip.closeEntry()
                                }
                                fun addDirectory(folder: File, prefix: String) {
                                    if (!folder.exists() || !folder.isDirectory) return
                                    folder.listFiles()?.forEach { child ->
                                        if (child.isDirectory) addDirectory(child, prefix + child.name + "/")
                                        else addFile(child, prefix + child.name)
                                    }
                                }
                                addFile(dbFile, "database/nova.db")
                                addFile(File(dbFile.absolutePath + "-wal"), "database/nova.db-wal")
                                addFile(File(dbFile.absolutePath + "-shm"), "database/nova.db-shm")
                                addDirectory(File(context.filesDir, "media"), "media/")
                                addDirectory(File(context.filesDir, "releases"), "releases/")
                            }
                        }
                    }
                    notice = "نسخه پشتیبان با موفقیت ذخیره شد. فایل ZIP را در جای امن نگه دار."
                } catch (e: Exception) { notice = e.message ?: "ساخت نسخه پشتیبان ناموفق بود" }
            }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            try {
                val size = context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
                if (size in 0..999L || size > 80L * 1024L * 1024L) {
                    notice = "حجم APK باید بین ۱ کیلوبایت تا ۸۰ مگابایت باشد"
                    apkUri = null
                } else {
                    apkUri = uri
                    apkLabel = "فایل انتخاب شد · " + if (size > 0) (size / 1024 / 1024).toString() + " MB" else "حجم نامشخص"
                    notice = "فایل آماده انتشار است؛ هنگام ارسال به‌صورت جریانی خوانده می‌شود"
                }
            } catch (e: Exception) { notice = e.message ?: "خواندن اطلاعات فایل ناموفق بود"; apkUri = null }
        }
    }

    LaunchedEffect(Unit) {
        val prefs = context.getSharedPreferences("nova_server_admin", android.content.Context.MODE_PRIVATE)
        val key = prefs.getString("local_admin_key", null) ?: java.util.UUID.randomUUID().toString() + java.util.UUID.randomUUID().toString()
        prefs.edit().putString("local_admin_key", key).apply()
        LocalAdminAccess.key = key
        token = "LOCAL_ADMIN"
        owner = "مدیریت محلی"
    }

    fun refreshStats() {
        val auth = token ?: return
        scope.launch {
            try { stats = JSONObject(serverRequest("/admin/stats", token = auth)); notice = "آمار به‌روز شد" }
            catch (e: Exception) { notice = e.message ?: "دریافت آمار ناموفق بود" }
        }
    }
    fun refreshFeatures() {
        val auth = token ?: return
        scope.launch {
            try {
                featureFlags = JSONObject(serverRequest("/admin/features", token = auth))
                uploadLimits = JSONObject(serverRequest("/admin/upload-limits", token = auth))
                photoLimit = uploadLimits.optInt("photo",50).toString()
                videoLimit = uploadLimits.optInt("video",500).toString()
                audioLimit = uploadLimits.optInt("audio",100).toString()
                voiceLimit = uploadLimits.optInt("voice",50).toString()
                fileLimit = uploadLimits.optInt("file",500).toString()
            } catch (e: Exception) { notice = e.message ?: "دریافت تنظیمات قابلیت‌ها ناموفق بود" }
        }
    }
    fun saveUploadLimits() {
        val auth = token ?: return
        val values = listOf(photoLimit, videoLimit, audioLimit, voiceLimit, fileLimit).map { it.toIntOrNull() }
        if (values.any { it == null || it !in 1..500 }) {
            notice = "محدودیت‌ها باید عددی بین ۱ تا ۵۰۰ مگابایت باشند"
            return
        }
        scope.launch {
            busy = true
            try {
                uploadLimits = JSONObject(serverRequest("/admin/upload-limits", "POST",
                    JSONObject().put("photo", values[0]!!).put("video", values[1]!!).put("audio", values[2]!!).put("voice", values[3]!!).put("file", values[4]!!), auth))
                notice = "محدودیت حجم فایل‌ها ذخیره شد"
            } catch (e: Exception) { notice = e.message ?: "ذخیره محدودیت‌ها ناموفق بود" }
            busy = false
        }
    }
    fun setFeature(key: String, enabled: Boolean) {
        val auth = token ?: return
        scope.launch {
            try {
                featureFlags = JSONObject(serverRequest("/admin/features", "POST", JSONObject().put(key, enabled), auth))
                notice = if (enabled) "قابلیت فعال شد" else "قابلیت برای همه کاربران غیرفعال شد"
            } catch (e: Exception) { notice = e.message ?: "ذخیره تنظیم قابلیت ناموفق بود" }
        }
    }

    fun refreshVoiceRooms() {
        val auth = token ?: return
        scope.launch {
            try {
                val rows = JSONArray(serverRequest("/admin/voice-rooms", token = auth))
                voiceRooms = (0 until rows.length()).map { rows.getJSONObject(it) }
            } catch (e: Exception) { notice = e.message ?: "دریافت اتاق‌ها ناموفق بود" }
        }
    }
    fun createVoiceRoomFromServer() {
        val auth = token ?: return
        if (voiceRoomName.trim().length < 2) { notice = "نام اتاق حداقل ۲ حرف باشد"; return }
        if (voiceRoomPassword.isNotEmpty() && voiceRoomPassword.length < 4) { notice = "رمز اتاق باید حداقل ۴ حرف باشد"; return }
        scope.launch {
            busy = true
            try {
                serverRequest("/admin/voice-rooms", "POST", JSONObject().put("name",voiceRoomName.trim()).put("password",voiceRoomPassword), auth)
                voiceRoomName = ""; voiceRoomPassword = ""
                refreshVoiceRooms()
                notice = "اتاق گفت‌وگوی صوتی ساخته شد"
            } catch (e: Exception) { notice = e.message ?: "ساخت اتاق ناموفق بود" }
            busy = false
        }
    }
    fun deleteVoiceRoomFromServer(id: Long) {
        val auth = token ?: return
        scope.launch {
            try {
                serverRequest("/admin/voice-rooms/" + id, "DELETE", token = auth)
                refreshVoiceRooms()
                notice = "اتاق حذف شد"
            } catch (e: Exception) { notice = e.message ?: "حذف اتاق ناموفق بود" }
        }
    }

    fun refreshUsers() {
        val auth = token ?: return
        scope.launch {
            try {
                val a = JSONArray(serverRequest("/admin/users", token = auth))
                users = (0 until a.length()).map { i -> a.getJSONObject(i) }
            } catch (e: Exception) { notice = e.message ?: "دریافت کاربران ناموفق بود" }
        }
    }
    fun refreshReports() {
        val auth = token ?: return
        scope.launch {
            try {
                val a = JSONArray(serverRequest("/admin/reports", token = auth))
                reports = (0 until a.length()).map { i ->
                    val o = a.getJSONObject(i)
                    "@" + o.optString("reporter") + "  ←  @" + o.optString("reported") + "\n" + o.optString("reason") + " · " + o.optString("details")
                }
            } catch (e: Exception) { notice = e.message ?: "دریافت گزارش‌ها ناموفق بود" }
        }
    }

    val visibleUsers = users.filter { user ->
        val query = userSearch.trim().removePrefix("@").lowercase()
        val matchesQuery = query.isBlank() ||
            user.optString("username").lowercase().contains(query) ||
            user.optString("displayName").lowercase().contains(query) ||
            user.optString("phoneNumber").lowercase().contains(query)
        val matchesFilter = when (userFilter) {
            "online" -> user.optBoolean("online")
            "banned" -> user.optBoolean("banned")
            "muted" -> user.optBoolean("muted")
            else -> true
        }
        matchesQuery && matchesFilter
    }

    MaterialTheme(colorScheme = lightColorScheme(primary = ServerTeal, background = ServerBg, surface = Color.White, onSurface = ServerInk, onBackground = ServerInk)) {
        if (resetPasswordResult.isNotBlank()) {
            AlertDialog(
                onDismissRequest = { resetPasswordResult = "" },
                title = { Text("رمز موقت حساب") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("رمز موقت برای @$resetPasswordUser ساخته شد. آن را فقط به صاحب حساب تحویل بده.")
                        SelectionContainer { Text(resetPasswordResult, color = ServerTeal, fontWeight = FontWeight.Bold) }
                        Text("این رمز قبلی نیست؛ رمز قبلی به دلیل امنیتی قابل مشاهده نیست.", color = ServerMuted, fontSize = 11.sp)
                    }
                },
                confirmButton = { TextButton(onClick = { resetPasswordResult = "" }) { Text("متوجه شدم") } }
            )
        }
        if (deleteUserTarget.isNotBlank()) {
            AlertDialog(
                onDismissRequest = { deleteUserTarget = "" },
                title = { Text("حذف کامل حساب") },
                text = { Text("حساب @$deleteUserTarget، نشست‌های ورود و داده‌های وابسته آن از سرور حذف می‌شوند. این کار قابل بازگشت نیست.") },
                confirmButton = {
                    TextButton(onClick = {
                        val targetUser = deleteUserTarget
                        deleteUserTarget = ""
                        scope.launch {
                            busy = true
                            try {
                                serverRequest("/admin/users/" + targetUser, "DELETE", token = token)
                                notice = "حساب @$targetUser حذف شد"
                                refreshUsers()
                                refreshStats()
                            } catch (e: Exception) { notice = e.message ?: "حذف حساب ناموفق بود" }
                            busy = false
                        }
                    }) { Text("حذف حساب", color = Color(0xFFCC4D59)) }
                },
                dismissButton = { TextButton(onClick = { deleteUserTarget = "" }) { Text("انصراف") } }
            )
        }
        Scaffold(
            containerColor = ServerBg,
            bottomBar = {
                NavigationBar(containerColor = Color.White, tonalElevation = 3.dp) {
                    NavigationBarItem(tab == 0, { tab = 0 }, icon = { Icon(Icons.Filled.Dashboard, null) }, label = { Text("داشبورد") }, colors = NavigationBarItemDefaults.colors(selectedIconColor = ServerTeal, selectedTextColor = ServerTeal, indicatorColor = Color(0xFFE5F1FF), unselectedIconColor = ServerMuted, unselectedTextColor = ServerMuted))
                    NavigationBarItem(tab == 1, { tab = 1 }, icon = { Icon(Icons.Filled.AdminPanelSettings, null) }, label = { Text("مدیریت") }, colors = NavigationBarItemDefaults.colors(selectedIconColor = ServerTeal, selectedTextColor = ServerTeal, indicatorColor = Color(0xFFE5F1FF), unselectedIconColor = ServerMuted, unselectedTextColor = ServerMuted))
                    NavigationBarItem(tab == 2, { tab = 2; refreshUsers() }, icon = { Icon(Icons.Filled.People, null) }, label = { Text("کاربران") }, colors = NavigationBarItemDefaults.colors(selectedIconColor = ServerTeal, selectedTextColor = ServerTeal, indicatorColor = Color(0xFFE5F1FF), unselectedIconColor = ServerMuted, unselectedTextColor = ServerMuted))
                    NavigationBarItem(tab == 3, { tab = 3; refreshReports() }, icon = { Icon(Icons.Filled.Flag, null) }, label = { Text("گزارش‌ها") }, colors = NavigationBarItemDefaults.colors(selectedIconColor = ServerTeal, selectedTextColor = ServerTeal, indicatorColor = Color(0xFFE5F1FF), unselectedIconColor = ServerMuted, unselectedTextColor = ServerMuted))
                    NavigationBarItem(tab == 4, { tab = 4 }, icon = { Icon(Icons.Filled.MarkEmailUnread, null) }, label = { Text("پشتیبانی") }, colors = NavigationBarItemDefaults.colors(selectedIconColor = ServerTeal, selectedTextColor = ServerTeal, indicatorColor = Color(0xFFE5F1FF), unselectedIconColor = ServerMuted, unselectedTextColor = ServerMuted))
                    NavigationBarItem(tab == 5, { tab = 5; refreshFeatures() }, icon = { Icon(Icons.Filled.Tune, null) }, label = { Text("امکانات") }, colors = NavigationBarItemDefaults.colors(selectedIconColor = ServerTeal, selectedTextColor = ServerTeal, indicatorColor = Color(0xFFE5F1FF), unselectedIconColor = ServerMuted, unselectedTextColor = ServerMuted))
                    NavigationBarItem(tab == 6, { tab = 6; refreshVoiceRooms() }, icon = { Icon(Icons.Filled.RecordVoiceOver, null) }, label = { Text("اتاق‌ها") }, colors = NavigationBarItemDefaults.colors(selectedIconColor = ServerTeal, selectedTextColor = ServerTeal, indicatorColor = Color(0xFFE5F1FF), unselectedIconColor = ServerMuted, unselectedTextColor = ServerMuted))
                }
            }
        ) { padding ->
            Column(Modifier.fillMaxSize().padding(padding)) {
                Row(Modifier.fillMaxWidth().background(ServerTeal).padding(horizontal = 20.dp, vertical = 17.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(46.dp).background(Color.White.copy(alpha = 0.18f), RoundedCornerShape(16.dp)), contentAlignment = Alignment.Center) {
                        Text("N", color = Color.White, fontWeight = FontWeight.Black, fontSize = 27.sp)
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("NOVA", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 22.sp, letterSpacing = 1.2.sp)
                        Text("مرکز مدیریت و کنترل سرور", color = Color(0xFFE5F2FF), fontSize = 11.sp)
                    }
                    Surface(color = if (running) Color(0xFFCBF4E4) else Color(0xFFFFE7CC), shape = RoundedCornerShape(20.dp)) {
                        Text(if (running) "فعال" else "متوقف", color = if (running) Color(0xFF16724E) else Color(0xFF98601C), modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                }
                when (tab) {
                    0 -> {
                        LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                            item {
                                Card(shape = RoundedCornerShape(26.dp), colors = CardDefaults.cardColors(containerColor = Color(0xFF174B78)), elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)) {
                                    Column(Modifier.fillMaxWidth().padding(20.dp)) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Box(Modifier.size(10.dp).background(if (running) Color(0xFF58D6A5) else Color(0xFFFFB45C), CircleShape))
                                            Spacer(Modifier.width(8.dp))
                                            Text(if (running) "سرویس در حال اجراست" else "سرویس آماده راه‌اندازی است", color = Color(0xFFDDEEFF), fontSize = 12.sp, fontWeight = FontWeight.Medium)
                                        }
                                        Spacer(Modifier.height(12.dp))
                                        Text(if (running) "سرور NOVA روشن است" else "سرور NOVA خاموش است", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 22.sp)
                                        Text("نشانی‌های شبکه محلی: " + (networkAddresses.joinToString("  |  ") { "${it.first}: ${it.second}" }.ifBlank { "IP پیدا نشد" }), color = Color(0xFFC6DDF2), fontSize = 11.sp)
                                        Text("درگاه: 8787 · آدرس‌ها با تغییر Wi-Fi یا اینترنت سیم‌کارت خودکار تازه می‌شوند.", color = Color(0xFFB6CECE), fontSize = 10.sp)
                                        Spacer(Modifier.height(18.dp))
                                        Button(
                                            onClick = {
                                                val intent = Intent(context, ServerService::class.java)
                                                if (!running) {
                                                    try {
                                                        ContextCompat.startForegroundService(context, intent)
                                                        running = false
                                                        notice = "در حال بررسی روشن‌شدن سرور…"
                                                        scope.launch {
                                                            var ready = false
                                                            var startError = ""
                                                            for (attempt in 0 until 12) {
                                                                delay(500)
                                                                try {
                                                                    serverRequest("/health")
                                                                    ready = true
                                                                    break
                                                                } catch (e: Exception) {
                                                                    startError = e.message ?: "اتصال برقرار نشد"
                                                                }
                                                            }
                                                            running = ready
                                                            if (ready) {
                                                                notice = "سرور با موفقیت روشن شد"
                                                                refreshStats(); refreshUsers(); refreshFeatures(); refreshVoiceRooms()
                                                            } else {
                                                                val prefs = context.getSharedPreferences("nova_server_admin", android.content.Context.MODE_PRIVATE)
                                                                val savedError = prefs.getString("server_start_error", "").orEmpty()
                                                                notice = "سرور روشن نشد: " + savedError.ifBlank { startError.ifBlank { "سرویس پاسخ نمی‌دهد. برنامه را کامل ببند و دوباره باز کن." } }
                                                            }
                                                        }
                                                    } catch (e: Exception) {
                                                        running = false
                                                        notice = "راه‌اندازی سرور ناموفق بود: " + (e.message ?: "خطای سیستم")
                                                    }
                                                } else {
                                                    context.stopService(intent)
                                                    running = false
                                                    token = "LOCAL_ADMIN"
                                                    notice = "سرور متوقف شد"
                                                }
                                            },
                                            modifier = Modifier.fillMaxWidth().height(49.dp),
                                            colors = ButtonDefaults.buttonColors(containerColor = if (running) Color(0xFFCF5964) else Color(0xFF21A879)),
                                            shape = RoundedCornerShape(15.dp)
                                        ) { Icon(if (running) Icons.Filled.Stop else Icons.Filled.PlayArrow, null); Spacer(Modifier.width(8.dp)); Text(if (running) "توقف سرور" else "روشن‌کردن سرور", fontWeight = FontWeight.Bold) }
                                        Spacer(Modifier.height(9.dp))
                                        OutlinedButton(
                                            onClick = {
                                                val connectionAddress = "http://" + localServerAddress + ":8787"
                                                val share = Intent(Intent.ACTION_SEND).apply {
                                                    type = "text/plain"
                                                    putExtra(Intent.EXTRA_TEXT, connectionAddress)
                                                }
                                                context.startActivity(Intent.createChooser(share, "اتصال به NOVA Messenger"))
                                                notice = "نشانی اتصال برای اشتراک‌گذاری آماده شد"
                                            },
                                            enabled = running && localServerAddress != "IP پیدا نشد",
                                            modifier = Modifier.fillMaxWidth().height(47.dp),
                                            shape = RoundedCornerShape(14.dp)
                                        ) {
                                            Icon(Icons.Filled.Link, null)
                                            Spacer(Modifier.width(8.dp))
                                            Text("اتصال به پیام‌رسان")
                                        }
                                        Text("با انتخاب NOVA Messenger، نشانی سرور خودکار در آن ذخیره می‌شود. برای دستگاه‌های دیگر، همین نشانی را می‌توانی به اشتراک بگذاری.", color = Color(0xFFB6CECE), fontSize = 10.sp)
                                    }
                                }
                            }
                            item {
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    StatCard("ثبت‌نام‌شده", stats.optInt("users").toString(), Icons.Filled.People, Modifier.weight(1f))
                                    StatCard("آنلاین", stats.optInt("online").toString(), Icons.Filled.Wifi, Modifier.weight(1f))
                                }
                            }
                            item {
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    StatCard("پیام‌ها", stats.optInt("messages").toString(), Icons.Filled.Chat, Modifier.weight(1f))
                                    StatCard("گروه‌ها", stats.optInt("groups").toString(), Icons.Filled.Groups, Modifier.weight(1f))
                                }
                            }
                            item {
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    StatCard("کانال‌ها", stats.optInt("channels").toString(), Icons.Filled.Campaign, Modifier.weight(1f))
                                    StatCard("گزارش باز", stats.optInt("reports").toString(), Icons.Filled.Flag, Modifier.weight(1f))
                                }
                            }
                            item {
                                OutlinedButton(onClick = { refreshStats() }, enabled = token != null, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
                                    Icon(Icons.Filled.Refresh, null); Spacer(Modifier.width(8.dp)); Text("به‌روزرسانی آمار")
                                }
                            }
                            item {
                                Card(shape = RoundedCornerShape(18.dp), colors = CardDefaults.cardColors(containerColor = Color.White)) {
                                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Text("پشتیبان‌گیری از اطلاعات", color = ServerInk, fontWeight = FontWeight.Bold)
                                        Text("یک فایل ZIP شامل حساب‌ها، پیام‌ها، گروه‌ها، کانال‌ها، فایل‌های رسانه‌ای و نسخه‌های منتشرشده می‌سازد. سرور موقتاً متوقف می‌شود. این فایل خصوصی است؛ آن را در اختیار دیگران قرار نده.", color = ServerMuted, fontSize = 11.sp)
                                        Button(onClick = { backupPicker.launch("NOVA-server-backup.zip") }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(13.dp)) {
                                            Icon(Icons.Filled.Backup, null); Spacer(Modifier.width(8.dp)); Text("ساخت و ذخیره نسخه پشتیبان")
                                        }
                                    }
                                }
                            }
                            item {
                                Surface(color = Color(0xFFE6F1F0), shape = RoundedCornerShape(16.dp)) {
                                    Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.Top) {
                                        Icon(Icons.Filled.Info, null, tint = ServerTeal)
                                        Spacer(Modifier.width(9.dp))
                                        Text("این نسخه سرور را روی همین گوشی اجرا می‌کند. برای دسترسی کاربران خارج از شبکه محلی، به میزبانی عمومی، دامنه و HTTPS نیاز است.", color = ServerInk, fontSize = 12.sp)
                                    }
                                }
                            }
                        }
                    }
                    1 -> {
                        LazyColumn(contentPadding = PaddingValues(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            item {
                                Card(shape = RoundedCornerShape(22.dp), colors = CardDefaults.cardColors(containerColor = Color(0xFFE7F1FF))) {
                                    Row(Modifier.fillMaxWidth().padding(17.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Box(Modifier.size(48.dp).background(Color.White, RoundedCornerShape(15.dp)), contentAlignment = Alignment.Center) {
                                            Icon(Icons.Filled.AdminPanelSettings, null, tint = ServerTeal, modifier = Modifier.size(27.dp))
                                        }
                                        Spacer(Modifier.width(13.dp))
                                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                            Text("مرکز مدیریت NOVA", color = ServerInk, fontWeight = FontWeight.ExtraBold, fontSize = 19.sp)
                                            Text("کنترل کاربران، نشان‌ها و انتشار نسخه؛ بدون ورود حساب مدیر", color = ServerMuted, fontSize = 11.sp)
                                        }
                                    }
                                }
                            }
                            if (token == null) {
                                item { Text("در حال آماده‌سازی دسترسی محلی…", color = ServerMuted) }
                            } else {
                                item {
                                    Surface(color = Color(0xFFE0F3EB), shape = RoundedCornerShape(16.dp)) {
                                        Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                                            Icon(Icons.Filled.VerifiedUser, null, tint = Color(0xFF16835D))
                                            Spacer(Modifier.width(9.dp))
                                            Column { Text("کنسول محلی فعال", color = Color(0xFF176B4F), fontWeight = FontWeight.Bold); Text("مدیریت امن روی همین دستگاه", color = Color(0xFF43846D), fontSize = 11.sp) }
                                        }
                                    }
                                }
                                item { OutlinedTextField(target, { target = it }, Modifier.fillMaxWidth(), label = { Text("نام کاربری هدف") }, singleLine = true) }
                                item {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Button(
                                            onClick = {
                                                busy = true
                                                scope.launch {
                                                    try {
                                                        serverRequest("/admin/verified", "POST", JSONObject().put("username", target.trim()).put("verified", true), token)
                                                        notice = "تیک آبی برای @" + target.trim() + " فعال شد"
                                                        refreshUsers()
                                                    } catch (e: Exception) { notice = e.message ?: "فعال‌سازی تیک آبی ناموفق بود" }
                                                    busy = false
                                                }
                                            },
                                            enabled = !busy && target.isNotBlank() && token != null,
                                            modifier = Modifier.weight(1f)
                                        ) { Icon(Icons.Filled.Verified, null); Spacer(Modifier.width(6.dp)); Text("دادن تیک آبی") }
                                        OutlinedButton(
                                            onClick = {
                                                busy = true
                                                scope.launch {
                                                    try {
                                                        serverRequest("/admin/verified", "POST", JSONObject().put("username", target.trim()).put("verified", false), token)
                                                        notice = "تیک آبی @" + target.trim() + " برداشته شد"
                                                        refreshUsers()
                                                    } catch (e: Exception) { notice = e.message ?: "برداشتن تیک آبی ناموفق بود" }
                                                    busy = false
                                                }
                                            },
                                            enabled = !busy && target.isNotBlank() && token != null,
                                            modifier = Modifier.weight(1f)
                                        ) { Icon(Icons.Filled.VerifiedUser, null); Spacer(Modifier.width(6.dp)); Text("برداشتن تیک") }
                                    }
                                }
                                item { OutlinedTextField(tag, { tag = it }, Modifier.fillMaxWidth(), label = { Text("برچسب کاربر") }, singleLine = true) }
                                item {
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        listOf("#168C83", "#4775C5", "#B66C91", "#C28A3C").forEach { hex ->
                                            val color = Color(android.graphics.Color.parseColor(hex))
                                            Surface(onClick = { tagColor = hex }, color = color, shape = CircleShape, modifier = Modifier.size(34.dp), border = if (tagColor == hex) androidx.compose.foundation.BorderStroke(3.dp, Color.DarkGray) else null) {}
                                        }
                                    }
                                }
                                item {
                                    Button(onClick = {
                                        busy = true
                                        scope.launch {
                                            try { serverRequest("/admin/tags", "POST", JSONObject().put("username", target).put("tag", tag).put("color", tagColor), token); notice = "برچسب اضافه شد"; tag = "" }
                                            catch (e: Exception) { notice = e.message ?: "ثبت برچسب ناموفق بود" }
                                            busy = false
                                        }
                                    }, enabled = !busy && target.isNotBlank() && tag.isNotBlank(), modifier = Modifier.fillMaxWidth()) { Text("افزودن برچسب") }
                                }
                                item {
                                    OutlinedButton(onClick = {
                                        busy = true
                                        scope.launch {
                                            try { serverRequest("/admin/ban", "POST", JSONObject().put("username", target).put("banned", true), token); notice = "کاربر مسدود شد"; refreshUsers() }
                                            catch (e: Exception) { notice = e.message ?: "مسدودسازی ناموفق بود" }
                                            busy = false
                                        }
                                    }, enabled = !busy && target.isNotBlank(), modifier = Modifier.fillMaxWidth()) { Icon(Icons.Filled.Block, null); Spacer(Modifier.width(8.dp)); Text("مسدودکردن کاربر") }
                                }
                                item { HorizontalDivider() }
                                item { Text("انتشار نسخه جدید NOVA", color = ServerInk, fontWeight = FontWeight.Bold, fontSize = 18.sp) }
                                item { OutlinedTextField(versionCode, { versionCode = it }, Modifier.fillMaxWidth(), label = { Text("کد نسخه") }, singleLine = true) }
                                item { OutlinedTextField(versionName, { versionName = it }, Modifier.fillMaxWidth(), label = { Text("نام نسخه") }, singleLine = true) }
                                item { OutlinedTextField(releaseNotes, { releaseNotes = it }, Modifier.fillMaxWidth(), label = { Text("توضیحات نسخه") }, minLines = 2) }
                                item { OutlinedButton(onClick = { picker.launch(arrayOf("application/vnd.android.package-archive", "application/octet-stream")) }, modifier = Modifier.fillMaxWidth()) { Icon(Icons.Filled.UploadFile, null); Spacer(Modifier.width(8.dp)); Text(apkLabel) } }
                                item {
                                    Button(onClick = {
                                        val selected = apkUri
                                        val code = versionCode.toIntOrNull()
                                        if (selected == null) { notice = "ابتدا فایل APK را انتخاب کن"; return@Button }
                                        if (code == null || code < 2 || versionName.isBlank()) { notice = "کد نسخه و نام نسخه معتبر وارد کن"; return@Button }
                                        busy = true
                                        scope.launch {
                                            try {
                                                val result = uploadNovaRelease(context, selected, code, versionName, releaseNotes)
                                                notice = "نسخه " + result.optString("versionName") + " منتشر شد"
                                                apkUri = null
                                                apkLabel = "انتخاب فایل APK"
                                            } catch (e: Exception) { notice = e.message ?: "انتشار ناموفق بود" }
                                            busy = false
                                        }
                                    }, enabled = !busy && apkUri != null && versionCode.toIntOrNull() != null, modifier = Modifier.fillMaxWidth()) {
                                        if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) else Text("انتشار برای کاربران")
                                    }
                                }
                                item { Text("مدیریت محلی این دستگاه فعال است؛ ورود حساب کاربری لازم نیست.", color = ServerMuted, fontSize = 11.sp) }
                            }
                        }
                    }
                    2 -> {
                        Column(Modifier.fillMaxSize().padding(16.dp)) {
                            Card(shape = RoundedCornerShape(21.dp), colors = CardDefaults.cardColors(containerColor = Color(0xFFE7F2FF))) {
                                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 13.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Box(Modifier.size(43.dp).background(Color(0xFF3390EC), RoundedCornerShape(14.dp)), contentAlignment = Alignment.Center) {
                                        Icon(Icons.Filled.People, null, tint = Color.White, modifier = Modifier.size(23.dp))
                                    }
                                    Spacer(Modifier.width(12.dp))
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text("مدیریت کاربران", color = ServerInk, fontWeight = FontWeight.Bold, fontSize = 20.sp)
                                        Text("${visibleUsers.size} نتیجه از ${users.size} حساب", color = ServerMuted, fontSize = 11.sp)
                                    }
                                    IconButton(onClick = { refreshUsers() }) { Icon(Icons.Filled.Refresh, null, tint = ServerTeal) }
                                }
                            }
                            if (token == null) Text("دسترسی محلی در حال آماده‌سازی است.", color = ServerMuted, fontSize = 12.sp)
                            OutlinedTextField(
                                value = userSearch,
                                onValueChange = { userSearch = it },
                                modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                                singleLine = true,
                                shape = RoundedCornerShape(15.dp),
                                placeholder = { Text("جست‌وجوی نام، نام کاربری یا شماره") },
                                leadingIcon = { Icon(Icons.Filled.Search, null) },
                                trailingIcon = { if (userSearch.isNotBlank()) IconButton(onClick = { userSearch = "" }) { Icon(Icons.Filled.Close, "پاک‌کردن جست‌وجو") } }
                            )
                            Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                                FilterChip(selected = userFilter == "all", onClick = { userFilter = "all" }, label = { Text("همه") })
                                FilterChip(selected = userFilter == "online", onClick = { userFilter = "online" }, label = { Text("آنلاین") })
                                FilterChip(selected = userFilter == "banned", onClick = { userFilter = "banned" }, label = { Text("مسدود") })
                                FilterChip(selected = userFilter == "muted", onClick = { userFilter = "muted" }, label = { Text("بی‌صدا") })
                            }
                            LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(top = 12.dp, bottom = 12.dp)) {
                                items(visibleUsers) { user ->
                                    Surface(color = Color.White, shape = RoundedCornerShape(15.dp)) {
                                        Column(Modifier.fillMaxWidth().padding(13.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Box(Modifier.size(44.dp).background(if (user.optBoolean("owner")) Color(0xFFDCEBFF) else Color(0xFFE8F4F1), CircleShape), contentAlignment = Alignment.Center) {
                                                    Text(user.optString("displayName").ifBlank { user.optString("username") }.take(1).uppercase(), color = if (user.optBoolean("owner")) Color(0xFF2677C9) else Color(0xFF21866D), fontWeight = FontWeight.Bold, fontSize = 18.sp)
                                                }
                                                Spacer(Modifier.width(11.dp))
                                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                                    Text(user.optString("displayName").ifBlank { user.optString("username") }, color = ServerInk, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                                                    Text("@" + user.optString("username"), color = ServerMuted, fontSize = 11.sp)
                                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                                        Surface(color = if (user.optBoolean("online")) Color(0xFFE0F4EA) else Color(0xFFF0F2F5), shape = RoundedCornerShape(20.dp)) {
                                                            Text(if (user.optBoolean("online")) "آنلاین" else "آفلاین", modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp), color = if (user.optBoolean("online")) Color(0xFF16835D) else ServerMuted, fontSize = 9.sp)
                                                        }
                                                        if (user.optBoolean("owner")) Text("مالک", color = Color(0xFF2677C9), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                                        else if (user.optBoolean("banned")) Text("مسدود", color = Color(0xFFCC4D59), fontSize = 10.sp)
                                                        else if (user.optBoolean("muted")) Text("بی‌صدا", color = ServerMuted, fontSize = 10.sp)
                                                    }
                                                    if (user.optString("phoneNumber").isNotBlank()) Text(user.optString("phoneNumber"), color = ServerMuted, fontSize = 10.sp)
                                                }
                                                IconButton(onClick = {
                                                    val clip = android.content.ClipData.newPlainText("NOVA user details", user.optString("displayName") + "\n@" + user.optString("username") + if (user.optString("phoneNumber").isNotBlank()) "\n" + user.optString("phoneNumber") else "")
                                                    context.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(clip)
                                                    notice = "نام، نام کاربری و شماره در کلیپ‌بورد کپی شد"
                                                }) { Icon(Icons.Filled.ContentCopy, "کپی اطلاعات", tint = ServerTeal) }
                                                if (user.optBoolean("verified")) Icon(Icons.Filled.Verified, "تأییدشده", tint = Color(0xFF2795E9))
                                            }
                                            OutlinedButton(
                                                onClick = {
                                                    busy = true
                                                    scope.launch {
                                                        try {
                                                            val result = JSONObject(serverRequest("/admin/users/reset-password", "POST", JSONObject().put("username", user.optString("username")), token))
                                                            resetPasswordUser = user.optString("username")
                                                            resetPasswordResult = result.optString("temporaryPassword")
                                                        } catch (e: Exception) { notice = e.message ?: "بازیابی رمز ناموفق بود" }
                                                        busy = false
                                                    }
                                                },
                                                enabled = !busy && token != null,
                                                modifier = Modifier.fillMaxWidth()
                                            ) { Icon(Icons.Filled.Key, null); Spacer(Modifier.width(6.dp)); Text("بازنشانی رمز حساب") }
                                            OutlinedButton(
                                                onClick = {
                                                    if (!user.optBoolean("owner")) {
                                                        busy = true
                                                        scope.launch {
                                                            try {
                                                                serverRequest("/admin/owner/assign", "POST", JSONObject().put("username", user.optString("username")), token)
                                                                notice = "مالک برنامه روی @" + user.optString("username") + " تنظیم شد"
                                                                refreshUsers()
                                                            } catch (e: Exception) { notice = e.message ?: "تنظیم مالک ناموفق بود" }
                                                            busy = false
                                                        }
                                                    }
                                                },
                                                enabled = !busy && token != null && !user.optBoolean("owner"),
                                                modifier = Modifier.fillMaxWidth()
                                            ) {
                                                Icon(Icons.Filled.AdminPanelSettings, null, tint = ServerTeal)
                                                Spacer(Modifier.width(6.dp))
                                                Text(if (user.optBoolean("owner")) "مالک فعلی برنامه" else "تنظیم به‌عنوان مالک برنامه")
                                            }
                                            if (!user.optBoolean("owner")) {
                                                OutlinedButton(onClick = { deleteUserTarget = user.optString("username") }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                                                    Icon(Icons.Filled.DeleteForever, null, tint = Color(0xFFCC4D59)); Spacer(Modifier.width(6.dp)); Text("حذف کامل حساب")
                                                }
                                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                    OutlinedButton(
                                                        onClick = {
                                                            val next = !user.optBoolean("banned")
                                                            busy = true
                                                            scope.launch {
                                                                try {
                                                                    serverRequest("/admin/ban", "POST", JSONObject().put("username", user.optString("username")).put("banned", next), token)
                                                                    notice = if (next) "کاربر مسدود شد" else "مسدودیت کاربر برداشته شد"
                                                                    refreshUsers()
                                                                } catch (e: Exception) { notice = e.message ?: "تغییر وضعیت مسدودیت ناموفق بود" }
                                                                busy = false
                                                            }
                                                        },
                                                        enabled = !busy && token != null,
                                                        modifier = Modifier.weight(1f)
                                                    ) { Text(if (user.optBoolean("banned")) "رفع مسدودیت" else "مسدود کردن") }
                                                    OutlinedButton(
                                                        onClick = {
                                                            val next = !user.optBoolean("muted")
                                                            busy = true
                                                            scope.launch {
                                                                try {
                                                                    serverRequest("/admin/mute", "POST", JSONObject().put("username", user.optString("username")).put("muted", next), token)
                                                                    notice = if (next) "ارسال پیام کاربر محدود شد" else "محدودیت پیام کاربر برداشته شد"
                                                                    refreshUsers()
                                                                } catch (e: Exception) { notice = e.message ?: "تغییر وضعیت سکوت ناموفق بود" }
                                                                busy = false
                                                            }
                                                        },
                                                        enabled = !busy && token != null,
                                                        modifier = Modifier.weight(1f)
                                                    ) { Text(if (user.optBoolean("muted")) "رفع سکوت" else "بی‌صدا کردن") }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    4 -> {
                        LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            item { Text("پیام پشتیبانی رسمی", color = ServerInk, fontWeight = FontWeight.Bold, fontSize = 23.sp) }
                            item {
                                Surface(color = Color(0xFFEAF2FF), shape = RoundedCornerShape(16.dp)) {
                                    Row(Modifier.fillMaxWidth().padding(13.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Filled.Verified, null, tint = Color(0xFF2478D4))
                                        Spacer(Modifier.width(9.dp))
                                        Text("پیام با نام «پشتیبانی رسمی» و نشان تأیید آبی در پیام‌رسان کاربران نمایش داده می‌شود.", color = ServerInk, fontSize = 12.sp)
                                    }
                                }
                            }
                            if (token == null) {
                                item { Text("برای ارسال پیام، ابتدا از بخش مدیریت وارد حساب مدیر شو.", color = ServerMuted, fontSize = 12.sp) }
                            } else {
                                item {
                                    Card(shape = RoundedCornerShape(20.dp), colors = CardDefaults.cardColors(containerColor = Color.White)) {
                                        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(11.dp)) {
                                            Text("گیرنده", color = ServerInk, fontWeight = FontWeight.Bold)
                                            OutlinedTextField(value = supportRecipient, onValueChange = { supportRecipient = it }, modifier = Modifier.fillMaxWidth(), label = { Text("نام کاربری یا * برای همه") }, supportingText = { Text("* یعنی ارسال برای تمام کاربران فعال") }, singleLine = true)
                                            OutlinedTextField(value = supportBody, onValueChange = { supportBody = it.take(4000) }, modifier = Modifier.fillMaxWidth(), label = { Text("متن پیام") }, placeholder = { Text("پیام رسمی را بنویس…") }, minLines = 4, maxLines = 8)
                                            Button(onClick = {
                                                busy = true
                                                scope.launch {
                                                    try {
                                                        val result = JSONObject(serverRequest("/admin/support-message", "POST", JSONObject().put("recipient", supportRecipient.trim().ifBlank { "*" }).put("text", supportBody.trim()), token))
                                                        notice = "پیام با موفقیت برای " + result.optInt("recipients") + " کاربر ارسال شد"
                                                        supportBody = ""
                                                    } catch (e: Exception) { notice = e.message ?: "ارسال پیام پشتیبانی ناموفق بود" }
                                                    busy = false
                                                }
                                            }, enabled = !busy && supportBody.isNotBlank() && supportRecipient.isNotBlank(), modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(13.dp)) {
                                                Icon(Icons.Filled.Send, null)
                                                Spacer(Modifier.width(8.dp))
                                                Text(if (supportRecipient.trim() == "*" || supportRecipient.trim().equals("all",true)) "ارسال برای همه کاربران" else "ارسال به این کاربر")
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    6 -> {
                        LazyColumn(contentPadding = PaddingValues(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            item { Text("اتاق‌های گفت‌وگوی گروهی", color = ServerInk, fontWeight = FontWeight.Bold, fontSize = 21.sp) }
                            item { Text("از اینجا می‌توانی اتاق بسازی یا هر اتاقی را از سرور حذف کنی. برای ساخت اتاق از برنامه پیام‌رسان، کاربر باید تگ «ویسکال» داشته باشد.", color = ServerMuted, fontSize = 12.sp) }
                            if (token == null) item { Text("دسترسی محلی در حال آماده‌سازی است.", color = ServerMuted) }
                            else {
                                item {
                                    Card(shape = RoundedCornerShape(20.dp), colors = CardDefaults.cardColors(containerColor = Color.White)) {
                                        Column(Modifier.fillMaxWidth().padding(15.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                                            Text("ساخت اتاق جدید", color = ServerInk, fontWeight = FontWeight.Bold)
                                            OutlinedTextField(value = voiceRoomName, onValueChange = { voiceRoomName = it.take(32) }, label = { Text("نام اتاق") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                                            OutlinedTextField(value = voiceRoomPassword, onValueChange = { voiceRoomPassword = it.take(64) }, label = { Text("رمز اتاق (اختیاری)") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                                            Button(onClick = { createVoiceRoomFromServer() }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Icon(Icons.Filled.Add, null); Spacer(Modifier.width(6.dp)); Text("ساخت اتاق") }
                                        }
                                    }
                                }
                                item {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text("اتاق‌های ساخته‌شده", color = ServerInk, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                                        IconButton(onClick = { refreshVoiceRooms() }) { Icon(Icons.Filled.Refresh, null, tint = ServerTeal) }
                                    }
                                }
                                items(voiceRooms) { room ->
                                    Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = Color.White)) {
                                        Row(Modifier.fillMaxWidth().padding(13.dp), verticalAlignment = Alignment.CenterVertically) {
                                            Column(Modifier.weight(1f)) {
                                                Text(room.optString("name"), color = ServerInk, fontWeight = FontWeight.SemiBold)
                                                Text("سازنده: @${room.optString("owner")} · اعضا: ${room.optInt("members")} · " + if (room.optBoolean("locked")) "رمزدار" else "بدون رمز", color = ServerMuted, fontSize = 10.sp)
                                            }
                                            IconButton(onClick = { deleteVoiceRoomFromServer(room.optLong("id")) }) { Icon(Icons.Filled.Delete, null, tint = Color(0xFFCC4D59)) }
                                        }
                                    }
                                }
                                if (voiceRooms.isEmpty()) item { Text("هنوز اتاقی ساخته نشده است.", color = ServerMuted, fontSize = 12.sp) }
                            }
                        }
                    }
                    5 -> {
                        LazyColumn(contentPadding = PaddingValues(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            item {
                                Card(shape = RoundedCornerShape(22.dp), colors = CardDefaults.cardColors(containerColor = Color(0xFFE7F1FF))) {
                                    Row(Modifier.fillMaxWidth().padding(17.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Box(Modifier.size(48.dp).background(Color.White, RoundedCornerShape(15.dp)), contentAlignment = Alignment.Center) {
                                            Icon(Icons.Filled.Tune, null, tint = ServerTeal, modifier = Modifier.size(26.dp))
                                        }
                                        Spacer(Modifier.width(13.dp))
                                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                            Text("کنترل قابلیت‌ها", color = ServerInk, fontWeight = FontWeight.ExtraBold, fontSize = 19.sp)
                                            Text("تنظیم سراسری امکانات و سقف ارسال فایل‌ها", color = ServerMuted, fontSize = 11.sp)
                                        }
                                    }
                                }
                            }
                            item {
                                Surface(color = Color(0xFFFFF6E5), shape = RoundedCornerShape(14.dp)) {
                                    Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.Top) {
                                        Icon(Icons.Filled.Info, null, tint = Color(0xFFB7791F), modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(8.dp))
                                        Text("تغییرات این صفحه روی همه کاربران اعمال می‌شود و محدودیت‌ها باید توسط سرور بررسی شوند.", color = ServerInk, fontSize = 11.sp)
                                    }
                                }
                            }
                            if (token == null) {
                                item { Text("دسترسی محلی در حال آماده‌سازی است.", color = ServerMuted, fontSize = 12.sp) }
                            } else {
                                item {
                                    Card(shape = RoundedCornerShape(20.dp), colors = CardDefaults.cardColors(containerColor = Color.White)) {
                                        Column(Modifier.fillMaxWidth().padding(15.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                            val options = listOf(
                                                Triple("text_messages", "پیام متنی", "ارسال پیام خصوصی، گروهی و بحث کانال"),
                                                Triple("photo_sharing", "ارسال عکس و استیکر", "ارسال تصویر و استیکر در گفتگوها"),
                                                Triple("file_sharing", "ارسال فایل و ویدئو", "ارسال ویدئو و فایل‌های رسانه‌ای"),
                                                Triple("voice_messages", "پیام صوتی و ویس", "ارسال فایل‌های صوتی و ویس"),
                                                Triple("audio_calls", "تماس صوتی", "شروع تماس‌های صوتی"),
                                                Triple("video_calls", "تماس تصویری", "شروع تماس‌های تصویری"),
                                                Triple("groups", "ساخت گروه", "ایجاد گروه‌های جدید"),
                                                Triple("channels", "ساخت کانال", "ایجاد کانال‌های جدید")
                                            )
                                            options.forEachIndexed { index, item ->
                                                if (index > 0) HorizontalDivider(color = Color(0xFFE9EEEE))
                                                Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                                    Column(Modifier.weight(1f)) {
                                                        Text(item.second, color = ServerInk, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                                                        Text(item.third, color = ServerMuted, fontSize = 10.sp)
                                                    }
                                                    Switch(
                                                        checked = featureFlags.optBoolean(item.first, true),
                                                        onCheckedChange = { setFeature(item.first, it) }
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                                item {
                                    Card(shape = RoundedCornerShape(20.dp), colors = CardDefaults.cardColors(containerColor = Color.White)) {
                                        Column(Modifier.fillMaxWidth().padding(15.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                                            Text("محدودیت حجم ارسال", color = ServerInk, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                                            Text("حداکثر حجم هر فایل بر حسب مگابایت. مقدار مجاز: ۱ تا ۵۰۰ مگابایت؛ محدودیت در خود سرور بررسی می‌شود.", color = ServerMuted, fontSize = 11.sp)
                                            OutlinedTextField(value = photoLimit, onValueChange = { photoLimit = it.filter(Char::isDigit).take(3) }, label = { Text("عکس و استیکر (MB)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                                            OutlinedTextField(value = videoLimit, onValueChange = { videoLimit = it.filter(Char::isDigit).take(3) }, label = { Text("ویدئو (MB)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                                            OutlinedTextField(value = audioLimit, onValueChange = { audioLimit = it.filter(Char::isDigit).take(3) }, label = { Text("فایل صوتی (MB)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                                            OutlinedTextField(value = voiceLimit, onValueChange = { voiceLimit = it.filter(Char::isDigit).take(3) }, label = { Text("پیام صوتی (MB)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                                            OutlinedTextField(value = fileLimit, onValueChange = { fileLimit = it.filter(Char::isDigit).take(3) }, label = { Text("سایر فایل‌ها (MB)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                                            Button(onClick = { saveUploadLimits() }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("ذخیره محدودیت‌ها") }
                                        }
                                    }
                                }
                                item {
                                    OutlinedButton(onClick = { refreshFeatures() }, modifier = Modifier.fillMaxWidth()) {
                                        Icon(Icons.Filled.Refresh, null); Spacer(Modifier.width(7.dp)); Text("دریافت دوباره وضعیت قابلیت‌ها")
                                    }
                                }
                            }
                        }
                    }
                    else -> {
                        Column(Modifier.fillMaxSize().padding(16.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("گزارش‌ها", color = ServerInk, fontWeight = FontWeight.Bold, fontSize = 23.sp, modifier = Modifier.weight(1f))
                                IconButton(onClick = { refreshReports() }) { Icon(Icons.Filled.Refresh, null, tint = ServerTeal) }
                            }
                            if (token == null) Text("فقط مدیر می‌تواند گزارش‌ها را مشاهده کند.", color = ServerMuted, fontSize = 12.sp)
                            LazyColumn(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                                items(reports) { report ->
                                    Surface(color = Color.White, shape = RoundedCornerShape(15.dp)) {
                                        Text(report, Modifier.fillMaxWidth().padding(15.dp), color = ServerInk, fontSize = 13.sp)
                                    }
                                }
                            }
                        }
                    }
                }
                if (notice.isNotBlank()) Text(notice, color = ServerMuted, fontSize = 11.sp, modifier = Modifier.fillMaxWidth().background(Color.White).padding(horizontal = 16.dp, vertical = 8.dp))
            }
        }
    }
}

@Composable
private fun StatCard(label: String, value: String, icon: androidx.compose.ui.graphics.vector.ImageVector, modifier: Modifier = Modifier) {
    Surface(modifier = modifier, color = Color.White, shape = RoundedCornerShape(21.dp), shadowElevation = 2.dp) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 17.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(34.dp).background(Color(0xFFEAF4FF), RoundedCornerShape(11.dp)), contentAlignment = Alignment.Center) {
                    Icon(icon, null, tint = ServerTeal, modifier = Modifier.size(19.dp))
                }
                Spacer(Modifier.width(9.dp))
                Text(label, color = ServerMuted, fontSize = 11.sp, fontWeight = FontWeight.Medium)
            }
            Spacer(Modifier.height(11.dp))
            Text(value, color = ServerInk, fontWeight = FontWeight.ExtraBold, fontSize = 27.sp)
        }
    }
}
