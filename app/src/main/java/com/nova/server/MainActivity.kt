package com.nova.server

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat

private val Purple = Color(0xFF7567F8)

class MainActivity : ComponentActivity() {
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        setContent {
            var running by remember { mutableStateOf(false) }
            MaterialTheme(colorScheme = darkColorScheme(primary = Purple, background = Color(0xFF0D1020), surface = Color(0xFF171B30))) {
                Column(Modifier.fillMaxSize().background(Color(0xFF0D1020)).padding(24.dp)) {
                    Spacer(Modifier.height(24.dp))
                    Text("NOVA", color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
                    Text("SERVER CONTROL", color = Color(0xFF9BA3BC), fontSize = 12.sp, letterSpacing = 3.sp)
                    Spacer(Modifier.height(34.dp))
                    Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF171B30)), shape = RoundedCornerShape(22.dp)) {
                        Column(Modifier.fillMaxWidth().padding(22.dp)) {
                            Text("Server status", color = Color(0xFF9BA3BC))
                            Spacer(Modifier.height(12.dp))
                            Text(if (running) "Running" else "Stopped", color = if (running) Color(0xFF65D6A5) else Color.White, fontSize = 30.sp, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.height(8.dp))
                            Text("Local API  •  Port 8787", color = Color(0xFF9BA3BC), fontSize = 13.sp)
                            Spacer(Modifier.height(22.dp))
                            Button(onClick = {
                                val intent = Intent(this@MainActivity, ServerService::class.java)
                                if (!running) {
                                    ContextCompat.startForegroundService(this@MainActivity, intent)
                                    running = true
                                } else {
                                    stopService(intent)
                                    running = false
                                }
                            }, modifier = Modifier.fillMaxWidth()) {
                                Text(if (running) "Stop server" else "Start server")
                            }
                        }
                    }
                    Spacer(Modifier.height(20.dp))
                    Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF171B30)), shape = RoundedCornerShape(22.dp)) {
                        Column(Modifier.fillMaxWidth().padding(20.dp)) {
                            Text("Health endpoint", color = Color.White, fontWeight = FontWeight.SemiBold)
                            Spacer(Modifier.height(8.dp))
                            Text("http://127.0.0.1:8787/health", color = Color(0xFF9BA3BC), fontSize = 13.sp)
                            Spacer(Modifier.height(8.dp))
                            Text("This first build exposes a basic local status endpoint only. Public internet access, accounts, messaging, database and secure admin controls are not ready yet.", color = Color(0xFF9BA3BC), fontSize = 12.sp)
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    Text("NOVA SERVER • 0.1.0", color = Color(0xFF737C96), modifier = Modifier.align(Alignment.CenterHorizontally), fontSize = 11.sp)
                }
            }
        }
    }
}
