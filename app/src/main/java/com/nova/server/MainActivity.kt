package com.nova.server

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.net.Uri
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.ui.platform.LocalContext
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AdminPanelSettings
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.Report
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

private val Purple = Color(0xFF287FC1)
private const val API = "http://127.0.0.1:8787"

class MainActivity : ComponentActivity() {
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        setContent { androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Rtl) { ServerDashboard(this) } }
    }
}

private suspend fun serverApi(path:String, method:String="GET", body:JSONObject?=null, token:String?=null):String = withContext(Dispatchers.IO) {
    val c=URL(API+path).openConnection() as HttpURLConnection
    try {
        c.requestMethod=method; c.connectTimeout=10000; c.readTimeout=120000
        c.setRequestProperty("Content-Type","application/json")
        if(token!=null)c.setRequestProperty("Authorization","Bearer $token")
        if(body!=null){c.doOutput=true;c.outputStream.use{it.write(body.toString().toByteArray())}}
        val code=c.responseCode; val stream=if(code in 200..299)c.inputStream else c.errorStream
        val response=stream?.bufferedReader()?.use{it.readText()}?:"{}"
        if(code !in 200..299)throw IllegalStateException(JSONObject(response).optString("error","Request failed"))
        response
    } finally { c.disconnect() }
}

@Composable
private fun ServerDashboard(activity:MainActivity) {
    var running by remember { mutableStateOf(false) }
    var tab by remember { mutableIntStateOf(0) }
    var token by remember { mutableStateOf("") }
    var ownerName by remember { mutableStateOf("") }
    var ownerPassword by remember { mutableStateOf("") }
    var target by remember { mutableStateOf("") }
    var tag by remember { mutableStateOf("") }
    var tagColor by remember { mutableStateOf("#4CC9D8") }
    var ownerColor by remember { mutableStateOf("#5546A8") }
    var reportList by remember { mutableStateOf(listOf<String>()) }
    var userList by remember { mutableStateOf(listOf<String>()) }
    var notice by remember { mutableStateOf("برای مدیریت، سرور را روشن کنید.") }
    var owner by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var releaseVersionCode by remember { mutableStateOf("3") }
    var releaseVersionName by remember { mutableStateOf("0.5.0") }
    var releaseNotes by remember { mutableStateOf("بهبود عملکرد، رسانه و گفت‌وگوهای کانال") }
    var releaseApk by remember { mutableStateOf<String?>(null) }
    var releaseFileName by remember { mutableStateOf("") }
    val context=LocalContext.current
    val apkPicker=rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if(uri!=null) {
            try {
                val bytes=context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: byteArrayOf()
                if(bytes.size>80*1024*1024 || bytes.size<1000) { notice="حجم APK باید کمتر از ۸۰ مگابایت باشد"; releaseApk=null }
                else { releaseApk=Base64.encodeToString(bytes,Base64.NO_WRAP); releaseFileName="APK selected · ${bytes.size/1024/1024} MB"; notice="فایل APK آماده بارگذاری است" }
            } catch(e:Exception) { notice=e.message?:"خواندن APK ناموفق بود"; releaseApk=null }
        }
    }
    val scope= rememberCoroutineScope()
    val bg=Color(0xFFF3F6FB); val panel=Color(0xFFFFFFFF); val muted=Color(0xFF667085)

    MaterialTheme(colorScheme=lightColorScheme(primary=Purple,background=bg,surface=panel)) {
        Scaffold(containerColor=bg, bottomBar={
            NavigationBar(containerColor=panel) {
                NavigationBarItem(tab==0,{tab=0},icon={Icon(Icons.Filled.Dns,null)},label={Text("سرور")})
                NavigationBarItem(tab==1,{tab=1},icon={Icon(Icons.Filled.AdminPanelSettings,null)},label={Text("مدیریت")})
                NavigationBarItem(tab==2,{tab=2},icon={Icon(Icons.Filled.Group,null)},label={Text("کاربران")})
                NavigationBarItem(tab==3,{tab=3},icon={Icon(Icons.Filled.Report,null)},label={Text("گزارش‌ها")})
            }
        }) { padding ->
            Column(Modifier.fillMaxSize().background(bg).padding(padding).padding(horizontal=20.dp)) {
                Spacer(Modifier.height(18.dp))
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Box(Modifier.size(44.dp).background(Brush.linearGradient(listOf(Purple,Color(0xFF35C9D7)),),RoundedCornerShape(14.dp)),contentAlignment=Alignment.Center){Text("N",fontSize=25.sp,fontWeight=FontWeight.Black,color=Color(0xFF17212B))}
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)){Text("NOVA SERVER",fontSize=21.sp,fontWeight=FontWeight.Bold,color=Color(0xFF17212B));Text("مرکز کنترل",fontSize=12.sp,color=muted)}
                    if(owner) Surface(color=Color(0xFF42366F),shape=RoundedCornerShape(50)){Text("مدیر",modifier=Modifier.padding(horizontal=11.dp,vertical=6.dp),color=Color(0xFFC9BEFF),fontSize=10.sp,fontWeight=FontWeight.Bold)}
                }
                Spacer(Modifier.height(22.dp))
                when(tab) {
                    0 -> {
                        Card(colors=CardDefaults.cardColors(containerColor=panel),shape=RoundedCornerShape(24.dp)) {
                            Column(Modifier.fillMaxWidth().padding(20.dp)) {
                                Row(verticalAlignment=Alignment.CenterVertically){Box(Modifier.size(10.dp).background(if(running)Color(0xFF51D6A2) else Color(0xFFFFB45C),CircleShape));Spacer(Modifier.width(9.dp));Text(if(running)"سرور روشن است" else "سرور خاموش است",color=muted,fontSize=12.sp,fontWeight=FontWeight.Bold)}
                                Spacer(Modifier.height(12.dp));Text(if(running)"سرور شما در حال اجراست" else "سرور آماده اجراست",fontSize=22.sp,fontWeight=FontWeight.Bold,color=Color.White)
                                Text("رابط شبکه · درگاه ۸۷۸۷ (شبکه وای‌فای یکسان)",color=muted,fontSize=13.sp)
                                Spacer(Modifier.height(20.dp))
                                Button(onClick={val intent=Intent(activity,ServerService::class.java);if(!running){ContextCompat.startForegroundService(activity,intent);running=true;notice="سرور روشن شد"}else{activity.stopService(intent);running=false;owner=false;token="";notice="سرور خاموش شد"}},modifier=Modifier.fillMaxWidth()) {Text(if(running)"توقف سرور" else "راه‌اندازی سرور")}
                            }
                        }
                        Spacer(Modifier.height(14.dp))
                        Text("نمای کلی",color=Color.White,fontWeight=FontWeight.SemiBold,fontSize=17.sp)
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                            InfoTile("رابط برنامه","v1",Modifier.weight(1f))
                            InfoTile("درگاه","8787",Modifier.weight(1f))
                        }
                        Spacer(Modifier.height(14.dp))
                        Text("راه‌اندازی",color=Color.White,fontWeight=FontWeight.SemiBold)
                        Text("سرور را روشن کنید و حساب مدیر را یک‌بار ثبت کنید. گوشی باید روشن و متصل بماند.",color=muted,fontSize=13.sp)
                    }
                    1 -> {
                        Text("تنظیمات مدیر",fontSize=25.sp,fontWeight=FontWeight.Bold,color=Color.White)
                        Text("مدیر نقش‌ها، مسدودسازی و گزارش‌ها را مدیریت می‌کند.",color=muted,fontSize=13.sp)
                        Spacer(Modifier.height(14.dp))
                        if(!owner) {
                            OutlinedTextField(ownerName,{ownerName=it},label={Text("نام کاربری ثبت‌شده شما")},modifier=Modifier.fillMaxWidth())
                            Spacer(Modifier.height(8.dp))
                            Button(enabled=running&&!busy&&ownerName.isNotBlank(),onClick={scope.launch{busy=true;try{val r=JSONObject(serverApi("/admin/owner","POST",JSONObject().put("username",ownerName.trim().lowercase())));token=r.getString("token");owner=true;notice="Owner role assigned to @${r.getString("owner")}"; }catch(e:Exception){notice=e.message?:"ثبت مدیر ناموفق بود"};busy=false}},modifier=Modifier.fillMaxWidth()){Text("ثبت اولین مدیر")}
                            OutlinedTextField(ownerPassword,{ownerPassword=it},label={Text("گذرواژه مدیر فعلی")},singleLine=true,visualTransformation=PasswordVisualTransformation(),modifier=Modifier.fillMaxWidth())
                            OutlinedButton(enabled=running&&!busy&&ownerName.isNotBlank()&&ownerPassword.isNotBlank(),onClick={scope.launch{busy=true;try{val r=JSONObject(serverApi("/admin/owner/login","POST",JSONObject().put("username",ownerName.trim().lowercase()).put("password",ownerPassword)));token=r.getString("token");owner=true;notice="مدیر وارد شد: @${r.getString("owner")}";ownerPassword=""}catch(e:Exception){notice=e.message?:"ورود مدیر ناموفق بود"};busy=false}},modifier=Modifier.fillMaxWidth()){Text("ورود مدیر فعلی")}
                            Text("پس از راه‌اندازی دوباره سرور، با همان حساب و گذرواژه مدیر وارد شوید.",color=muted,fontSize=12.sp)
                                                        Text("این راه‌اندازی فقط یک‌بار انجام می‌شود؛ پیش از دادن دسترسی از آن استفاده کنید.",color=muted,fontSize=12.sp)
                            Divider(Modifier.padding(vertical=12.dp),color=Color(0xFFE2E8F0))

                        } else {
                            Surface(color=Color(0xFFEAF2FA),shape=RoundedCornerShape(18.dp)){Column(Modifier.fillMaxWidth().padding(16.dp)){Text("دسترسی مدیر فعال است",color=Color(0xFF7DE0B5),fontWeight=FontWeight.Bold);Text("می‌توانید برچسب تعیین کنید، حساب‌ها را مسدود و گزارش‌ها را بررسی کنید.",color=muted,fontSize=13.sp)}}
                            Spacer(Modifier.height(14.dp))
                            OutlinedTextField(target,{target=it},label={Text("نام کاربری برای مدیریت")},modifier=Modifier.fillMaxWidth())
                            OutlinedTextField(tag,{tag=it},label={Text("برچسب نمایشی (بدون دسترسی مدیریتی)")},modifier=Modifier.fillMaxWidth())
                            Text("رنگ برچسب",color=Color.White,fontWeight=FontWeight.SemiBold)
                            ColorChoices(tagColor) { tagColor=it }
                            Button(enabled=target.isNotBlank()&&tag.isNotBlank()&&!busy,onClick={scope.launch{busy=true;try{serverApi("/admin/tags","POST",JSONObject().put("username",target).put("tag",tag).put("color",tagColor),token);notice="برچسب رنگی اضافه شد"}catch(e:Exception){notice=e.message?:"ناموفق"};busy=false}},modifier=Modifier.fillMaxWidth()){Text("افزودن برچسب رنگی")}
                            Divider(Modifier.padding(vertical=12.dp),color=Color(0xFF29324A))
                            Text("رنگ نشان مدیر",color=Color.White,fontWeight=FontWeight.SemiBold)
                            ColorChoices(ownerColor) { ownerColor=it }
                            Button(enabled=!busy,onClick={scope.launch{busy=true;try{serverApi("/admin/owner-color","POST",JSONObject().put("color",ownerColor),token);notice="رنگ نشان مدیر تغییر کرد"}catch(e:Exception){notice=e.message?:"ناموفق"};busy=false}},modifier=Modifier.fillMaxWidth()){Text("ذخیره رنگ نشان مدیر")}
                            OutlinedButton(enabled=target.isNotBlank()&&!busy,onClick={scope.launch{busy=true;try{serverApi("/admin/ban","POST",JSONObject().put("username",target).put("banned",true),token);notice="کاربر مسدود شد"}catch(e:Exception){notice=e.message?:"ناموفق"};busy=false}},modifier=Modifier.fillMaxWidth()){Text("مسدود کردن کاربر")}
                            Divider(Modifier.padding(vertical=12.dp),color=Color(0xFF29324A))
                            Text("انتشار به‌روزرسانی نوا",color=Color.White,fontWeight=FontWeight.Bold)
                            Text("فایل APK جدید نوا را انتخاب کنید. کاربران از تنظیمات نوا می‌توانند آن را دریافت و نصب کنند.",color=muted,fontSize=12.sp)
                            OutlinedTextField(releaseVersionCode,{releaseVersionCode=it},label={Text("کد نسخه (باید افزایش یابد)")},singleLine=true,modifier=Modifier.fillMaxWidth())
                            OutlinedTextField(releaseVersionName,{releaseVersionName=it},label={Text("نام نسخه")},singleLine=true,modifier=Modifier.fillMaxWidth())
                            OutlinedTextField(releaseNotes,{releaseNotes=it},label={Text("توضیحات نسخه")},modifier=Modifier.fillMaxWidth())
                            OutlinedButton(onClick={apkPicker.launch("*/*")},modifier=Modifier.fillMaxWidth()){Text(if(releaseApk==null)"انتخاب فایل APK نوا" else releaseFileName)}
                            Button(enabled=owner&&!busy&&releaseApk!=null&&releaseVersionCode.toIntOrNull()!=null,onClick={scope.launch{busy=true;try{val result=JSONObject(serverApi("/admin/app-update","POST",JSONObject().put("versionCode",releaseVersionCode.toInt()).put("versionName",releaseVersionName).put("notes",releaseNotes).put("apkBase64",releaseApk),token));notice="نسخه نوا منتشر شد: ${result.optString("versionName")}";releaseApk=null;releaseFileName=""}catch(e:Exception){notice=e.message?:"انتشار نسخه ناموفق بود"};busy=false}},modifier=Modifier.fillMaxWidth()){Text("انتشار به‌روزرسانی برای کاربران نوا")}
                            OutlinedButton(onClick={owner=false;token=""}){Text("خروج از مدیریت")}
                        }
                    }
                    2 -> {
                        Row(verticalAlignment=Alignment.CenterVertically){Text("کاربران",fontSize=25.sp,fontWeight=FontWeight.Bold,color=Color.White);Spacer(Modifier.weight(1f));TextButton(onClick={scope.launch{busy=true;try{val a=JSONArray(serverApi("/admin/users",token=token));userList=(0 until a.length()).map{i->val o=a.getJSONObject(i);"${o.getString("username")} · "+if(o.optBoolean("owner"))"مدیر" else if(o.optBoolean("banned"))"BANNED" else "USER"};notice="فهرست کاربران به‌روز شد"}catch(e:Exception){notice=e.message?:"ناموفق"};busy=false}}){Text("تازه‌سازی")}}
                        if(!owner) Text("برای مشاهده فهرست، در بخش مدیریت وارد شوید.",color=muted)
                        LazyColumn(verticalArrangement=Arrangement.spacedBy(8.dp)){items(userList){Surface(color=panel,shape=RoundedCornerShape(14.dp)){Text(it,Modifier.fillMaxWidth().padding(15.dp),color=Color.White)}}}
                    }
                    else -> {
                        Row(verticalAlignment=Alignment.CenterVertically){Text("گزارش‌ها",fontSize=25.sp,fontWeight=FontWeight.Bold,color=Color.White);Spacer(Modifier.weight(1f));TextButton(onClick={scope.launch{busy=true;try{val a=JSONArray(serverApi("/admin/reports",token=token));reportList=(0 until a.length()).map{i->val o=a.getJSONObject(i);"#${o.getLong("id")} · @${o.getString("reporter")} → @${o.getString("reported")}\n${o.getString("reason")} · ${o.getString("details")}"};notice="گزارش‌ها به‌روز شدند"}catch(e:Exception){notice=e.message?:"ناموفق"};busy=false}}){Text("تازه‌سازی")}}
                        if(!owner) Text("فقط مدیر می‌تواند گزارش‌ها را ببیند.",color=muted)
                        LazyColumn(verticalArrangement=Arrangement.spacedBy(8.dp)){items(reportList){Surface(color=panel,shape=RoundedCornerShape(14.dp)){Text(it,Modifier.fillMaxWidth().padding(15.dp),color=Color.White,fontSize=13.sp)}}}
                    }
                }
                Spacer(Modifier.height(12.dp));Text(notice,color=muted,fontSize=11.sp,modifier=Modifier.padding(bottom=10.dp))
            }
        }
    }
}

@Composable private fun InfoTile(label:String,value:String,modifier:Modifier=Modifier){Surface(modifier=modifier,color=Color(0xFFFFFFFF),shape=RoundedCornerShape(18.dp)){Column(Modifier.padding(16.dp)){Text(label,color=Color(0xFF64748B),fontSize=11.sp);Text(value,color=Color.White,fontSize=21.sp,fontWeight=FontWeight.Bold)}}}


@Composable
private fun ColorChoices(selected:String,onSelect:(String)->Unit) {
    val colors=listOf("#5546A8","#E64C72","#E89B35","#28A879","#269BCB","#4CC9D8","#F0C64A","#E7EAF2")
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(9.dp),verticalAlignment=Alignment.CenterVertically) {
        colors.forEach { hex ->
            val color=Color(android.graphics.Color.parseColor(hex))
            Surface(onClick={onSelect(hex)},shape=CircleShape,color=color,modifier=Modifier.size(29.dp),border=if(selected.equals(hex,true)) androidx.compose.foundation.BorderStroke(3.dp,Color.White) else null) {}
        }
    }
    Text("انتخاب‌شده: $selected",color=Color(0xFF9AA6C0),fontSize=11.sp)
}
