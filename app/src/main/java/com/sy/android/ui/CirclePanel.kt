package com.sy.android.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.sy.android.data.SyConfig
import com.sy.android.net.SyncPairing
import kotlinx.coroutines.launch

@Composable
internal fun CirclePanel(config: SyConfig, server: String, pin: String, username: String,
                         code: String?, clearCode: () -> Unit = {}) {
    val user = username.trim().lowercase()
    key(server, pin, user) {
        val scope = rememberCoroutineScope()
        var stage by remember { mutableIntStateOf(0) }
        var typed by remember { mutableStateOf("") }
        var message by remember { mutableStateOf("") }
        var busy by remember { mutableStateOf(false) }
        var deadline by remember { mutableLongStateOf(0L) }
        var seconds by remember { mutableLongStateOf(0L) }
        val ready = !busy && user.isNotBlank() && (code == null || code.matches(Regex("[0-9]{6}")))
        fun submit(action: Int) {
            if (!ready) return
            val confirmation = typed
            stage = 0
            typed = ""
            busy = true
            scope.launch {
                try {
                    val keys = if (code == null) requireNotNull(config.loadKeys()) else null
                    val remaining = SyncPairing.control(server, pin, user, action, confirmation,
                        config.deviceIdBytes(), keys, code.orEmpty())
                    seconds = remaining
                    deadline = if (remaining > 0) android.os.SystemClock.elapsedRealtime() + 1000L * remaining else 0L
                    message = if (remaining > 0) "" else "「$user」没有待执行的注销"
                    clearCode()
                } catch (e: Exception) {
                    message = "操作未确认，请重新查询。 ${e.message.orEmpty()}"
                } finally { busy = false }
            }
        }
        val lifecycleOwner = LocalLifecycleOwner.current
        LaunchedEffect(deadline, lifecycleOwner) {
            if (deadline <= 0) return@LaunchedEffect
            lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (deadline > 0) {
                    seconds = ((deadline - android.os.SystemClock.elapsedRealtime() + 999) / 1000).coerceAtLeast(0)
                    if (seconds == 0L) { message = "时间已到，请重新查询服务器状态"; break }
                    kotlinx.coroutines.delay(1000)
                }
            }
        }
        LaunchedEffect(Unit) { if (code == null) submit(0) }
        Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
            if (code != null) Text("也可用上方圈子名和 Aegis 码管理注销，无需加入圈子。")
            if (message.isNotBlank()) Text(message)
            if (seconds > 0) Text("「$user」预计还剩 ${seconds / 60} 分 ${seconds % 60} 秒注销", color = MaterialTheme.colorScheme.error)
            Row {
                TextButton(enabled = ready, onClick = { submit(0) }) { Text("查询状态") }
                TextButton(enabled = ready, onClick = { submit(2) }) { Text("撤销注销") }
                TextButton(enabled = ready && seconds == 0L, onClick = { typed = ""; stage = 1 }) {
                    Text("注销圈子", color = MaterialTheme.colorScheme.error)
                }
            }
        }
        if (stage != 0) AlertDialog(
            onDismissRequest = { stage = 0 },
            title = { Text(if (stage == 1) "注销整个圈子？" else "最后确认") },
            text = {
                Column {
                    Text("$server · $user\n15 分钟后永久删除服务端圈子、密钥和所有设备授权。期间可撤销。本地历史不会被删除。")
                    if (stage == 2) OutlinedTextField(typed, { typed = it }, singleLine = true, label = { Text("再次输入圈子名") })
                }
            },
            dismissButton = { TextButton(onClick = { stage = 0 }) { Text("返回") } },
            confirmButton = {
                TextButton(enabled = stage == 1 || typed == user, onClick = {
                    if (stage == 1) stage = 2 else submit(1)
                }) { Text(if (stage == 1) "继续" else "确认注销") }
            }
        )
    }
}
