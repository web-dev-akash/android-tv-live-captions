package com.sonytv.captions.mic

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {

    private val client by lazy { MicStreamClient(this) }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* UI reacts to permission state reactively */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
        setContent {
            MaterialTheme {
                MicScreen(client = client, scope = lifecycleScope)
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        client.stop()
    }
}

@Composable
fun MicScreen(
    client: MicStreamClient,
    scope: kotlinx.coroutines.CoroutineScope
) {
    val context = LocalContext.current
    val prefs   = remember { context.getSharedPreferences("mic_prefs", Context.MODE_PRIVATE) }

    var tvIp         by remember { mutableStateOf(prefs.getString("tv_ip", "") ?: "") }
    var status       by remember { mutableStateOf("Idle") }
    var isStreaming   by remember { mutableStateOf(false) }
    var isLocked      by remember { mutableStateOf(true) }
    var unlockSeconds by remember { mutableIntStateOf(3) }

    val hasPermission = ContextCompat.checkSelfPermission(
        context, Manifest.permission.RECORD_AUDIO
    ) == PackageManager.PERMISSION_GRANTED

    // Re-lock whenever streaming starts
    LaunchedEffect(isStreaming) {
        if (isStreaming) isLocked = true
    }

    // Auto-relock countdown after unlock
    LaunchedEffect(isLocked) {
        if (!isLocked) {
            unlockSeconds = 3
            repeat(3) {
                delay(1000)
                unlockSeconds--
            }
            isLocked = true
        }
    }

    Surface(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Text(
                text       = "Sony TV Mic",
                fontSize   = 28.sp,
                fontWeight = FontWeight.Bold
            )

            Spacer(Modifier.height(8.dp))

            Text(
                text     = "Streams your phone mic to the TV",
                fontSize = 14.sp,
                color    = Color.Gray
            )

            Spacer(Modifier.height(40.dp))

            OutlinedTextField(
                value         = tvIp,
                onValueChange = {
                    tvIp = it
                    prefs.edit().putString("tv_ip", it).apply()
                },
                label       = { Text("TV IP Address") },
                placeholder = { Text("192.168.x.x") },
                enabled     = !isStreaming,
                singleLine  = true,
                modifier    = Modifier.fillMaxWidth()
            )

            Spacer(Modifier.height(24.dp))

            // Lock row — only visible while streaming
            if (isStreaming) {
                OutlinedButton(
                    onClick  = { if (isLocked) isLocked = false },
                    modifier = Modifier.fillMaxWidth(),
                    colors   = ButtonDefaults.outlinedButtonColors(
                        contentColor = if (isLocked) Color.Gray else Color(0xFF2E7D32)
                    )
                ) {
                    Text(
                        text     = if (isLocked) "🔒  Tap to unlock Stop"
                                   else "🔓  Unlocked · re-locks in ${unlockSeconds}s",
                        fontSize = 15.sp
                    )
                }
                Spacer(Modifier.height(8.dp))
            }

            Button(
                onClick = {
                    if (!isStreaming) {
                        isStreaming = true
                        client.start(scope, tvIp) { s ->
                            status = s
                            if (s.startsWith("Error") || s == "Disconnected") {
                                isStreaming = false
                            }
                        }
                    } else {
                        client.stop()
                        isStreaming = false
                        status = "Idle"
                    }
                },
                enabled  = hasPermission && tvIp.isNotBlank() && (!isStreaming || !isLocked),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor        = if (isStreaming) Color(0xFFB71C1C)
                                           else MaterialTheme.colorScheme.primary,
                    disabledContainerColor = Color(0xFFB71C1C).copy(alpha = 0.35f)
                )
            ) {
                Text(
                    text     = if (isStreaming) "Stop" else "Start",
                    fontSize = 18.sp
                )
            }

            Spacer(Modifier.height(16.dp))

            Text(
                text  = if (!hasPermission) "Microphone permission required" else status,
                fontSize = 16.sp,
                color = when {
                    !hasPermission             -> Color(0xFFB71C1C)
                    status == "Streaming"      -> Color(0xFF2E7D32)
                    status.startsWith("Error") -> Color(0xFFB71C1C)
                    else                       -> Color.Gray
                }
            )
        }
    }
}
