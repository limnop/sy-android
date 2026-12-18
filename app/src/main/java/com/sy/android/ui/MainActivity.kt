package com.sy.android.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.DocumentsContract
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.documentfile.provider.DocumentFile
import com.sy.android.clipboard.ShizukuClipboardBackend
import com.sy.android.data.BackendPreference
import com.sy.android.data.Direction
import com.sy.android.data.HistoryDb
import com.sy.android.data.HistoryRecord
import com.sy.android.data.SyConfig
import com.sy.android.net.SyncPairing
import com.sy.android.service.SyncForegroundService
import com.sy.android.service.SyncServiceState
import kotlinx.coroutines.launch
import rikka.shizuku.Shizuku
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {
    private val shizukuPermListener = Shizuku.OnRequestPermissionResultListener { _, grantResult ->
        if (grantResult == PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this, "Shizuku 已授权，切换到无感后台监听", Toast.LENGTH_SHORT).show()
            if (SyncForegroundService.state.value.running) {
                SyncForegroundService.sendAction(this, SyncForegroundService.ACTION_RELOAD_BACKEND)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        runCatching { Shizuku.addRequestPermissionResultListener(shizukuPermListener) }
        val config = SyConfig(this)
        val historyDb = HistoryDb(this)

        setContent {
            MaterialTheme {
                SyMainApp(config = config, historyDb = historyDb)
            }
        }
    }

    override fun onDestroy() {
        runCatching { Shizuku.removeRequestPermissionResultListener(shizukuPermListener) }
        super.onDestroy()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SyMainApp(config: SyConfig, historyDb: HistoryDb) {
    val context = LocalContext.current
    val serviceState by SyncForegroundService.state.collectAsState()
    var tab by remember { mutableIntStateOf(0) }
    var isPaired by remember { mutableStateOf(config.isPaired()) }

    val notifPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {}

    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(title = { Text("SyClip") })
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = tab == 0,
                    onClick = { tab = 0 },
                    icon = { Icon(Icons.Default.Sync, contentDescription = null) },
                    label = { Text("同步") },
                )
                NavigationBarItem(
                    selected = tab == 1,
                    onClick = { tab = 1 },
                    icon = { Icon(Icons.Default.History, contentDescription = null) },
                    label = { Text("历史") },
                )
                NavigationBarItem(
                    selected = tab == 2,
                    onClick = { tab = 2 },
                    icon = { Icon(Icons.Default.Settings, contentDescription = null) },
                    label = { Text("设置") },
                )
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp),
        ) {
            when (tab) {
                0 -> SyncTab(
                    config = config,
                    serviceState = serviceState,
                    isPaired = isPaired,
                    onPairedChanged = { isPaired = it },
                )
                1 -> HistoryTab(historyDb = historyDb, historyVersion = serviceState.historyVersion)
                2 -> SettingsTab(config = config, serviceRunning = serviceState.running)
            }
        }
    }
}

@Composable
private fun SyncTab(
    config: SyConfig,
    serviceState: SyncServiceState,
    isPaired: Boolean,
    onPairedChanged: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scroll = rememberScrollState()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (!isPaired) {
            PairingCard(config = config) {
                onPairedChanged(true)
                SyncForegroundService.start(context)
            }
        } else {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = if (serviceState.connected) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant
                    }
                ),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("状态：${serviceState.statusText}", style = MaterialTheme.typography.titleMedium)
                    Text("同步圈：${config.username}", style = MaterialTheme.typography.bodyMedium)
                    Text("服务器：${config.server}", style = MaterialTheme.typography.bodyMedium)
                    Text("设备来源名：${config.deviceName}", style = MaterialTheme.typography.bodyMedium)
                    Text("剪贴板后端：${serviceState.backendName}", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "最近同步：${serviceState.lastSummary}",
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            AegisExportCard(config = config)

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!serviceState.running) {
                    Button(
                        onClick = { SyncForegroundService.start(context) },
                        modifier = Modifier.weight(1f),
                    ) { Text("启动同步服务") }
                } else {
                    Button(
                        onClick = { SyncForegroundService.sendAction(context, SyncForegroundService.ACTION_TOGGLE_PAUSE) },
                        modifier = Modifier.weight(1f),
                    ) { Text(if (serviceState.paused) "恢复同步" else "暂停同步") }

                    OutlinedButton(
                        onClick = { SyncForegroundService.sendAction(context, SyncForegroundService.ACTION_STOP) },
                        modifier = Modifier.weight(1f),
                    ) { Text("停止服务") }
                }
            }

            Button(
                onClick = {
                    if (!serviceState.running) SyncForegroundService.start(context)
                    SyncForegroundService.sendAction(context, SyncForegroundService.ACTION_UPLOAD_NOW)
                    Toast.makeText(context, "正在读取并上传当前剪贴板", Toast.LENGTH_SHORT).show()
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("立即上传当前剪贴板")
            }

            ShizukuStatusCard()

            Spacer(Modifier.height(8.dp))
            var showUnpairConfirm by remember { mutableStateOf(false) }
            TextButton(
                onClick = { showUnpairConfirm = true },
            ) {
                Text("解除配对并重新配置服务器", color = MaterialTheme.colorScheme.error)
            }
            if (showUnpairConfirm) {
                AlertDialog(
                    onDismissRequest = { showUnpairConfirm = false },
                    title = { Text("确认解除配对？") },
                    text = { Text("解除配对后将停止同步并清除本机凭证，重新加入同步圈「${config.username}」需要使用 Aegis 验证码。") },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                showUnpairConfirm = false
                                SyncForegroundService.sendAction(context, SyncForegroundService.ACTION_STOP)
                                config.clearPairing()
                                onPairedChanged(false)
                            },
                        ) {
                            Text("确认解除", color = MaterialTheme.colorScheme.error)
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { showUnpairConfirm = false }) {
                            Text("取消")
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun ShizukuStatusCard() {
    val context = LocalContext.current
    var alive by remember { mutableStateOf(ShizukuClipboardBackend.isBinderAlive()) }
    var granted by remember { mutableStateOf(ShizukuClipboardBackend.isAvailable()) }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Shizuku 后台无感监听", style = MaterialTheme.typography.titleSmall)
            val msg = when {
                granted -> "已授权：后台剪贴板变化将通过 Shizuku 实时无感同步。"
                alive -> "Shizuku 已运行但尚未授权，点击下方按钮授权后即可后台自动同步。"
                else -> "未检测到运行中的 Shizuku（仍可自动接收同步，或通过通知栏/磁贴/分享手动上传）。"
            }
            Text(msg, style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (alive && !granted) {
                    Button(onClick = {
                        runCatching { Shizuku.requestPermission(1001) }
                    }) { Text("申请 Shizuku 权限") }
                }
                OutlinedButton(onClick = {
                    alive = ShizukuClipboardBackend.isBinderAlive()
                    granted = ShizukuClipboardBackend.isAvailable()
                    if (granted && SyncForegroundService.state.value.running) {
                        SyncForegroundService.sendAction(context, SyncForegroundService.ACTION_RELOAD_BACKEND)
                    }
                }) { Text("刷新状态") }
            }
        }
    }
}

@Composable
private fun AegisExportCard(config: SyConfig) {
    val context = LocalContext.current
    var secret by remember { mutableStateOf(config.pendingTotpSecret) }
    var otpUri by remember { mutableStateOf(config.pendingOtpauthUri) }
    if (secret.isNullOrBlank() || otpUri.isNullOrBlank()) return

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("保存 Aegis 验证码密钥", style = MaterialTheme.typography.titleSmall)
            Text(
                "你刚刚创建了新同步圈「${config.username}」。请把下方 TOTP 密钥导入 Aegis，后续其他设备只需「用户名 + Aegis 6位验证码」即可加入：",
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                secret!!,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(otpUri!!)))
                    }.onFailure {
                        Toast.makeText(context, "未找到 Aegis 或 TOTP 应用，请点复制密钥手动导入", Toast.LENGTH_LONG).show()
                    }
                }) { Text("一键导入 Aegis") }

                OutlinedButton(onClick = {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("totp", secret!!))
                    Toast.makeText(context, "已复制 Base32 密钥", Toast.LENGTH_SHORT).show()
                }) { Text("复制密钥") }
            }
            TextButton(onClick = {
                config.pendingTotpSecret = null
                config.pendingOtpauthUri = null
                secret = null
                otpUri = null
            }) { Text("我已在 Aegis 保存，隐藏此卡片") }
        }
    }
}

private data class ServerPreset(
    val label: String,
    val addr: String,
    val pinnedSha256: String?,
)

private val SERVER_PRESETS = listOf(
    ServerPreset(
        label = "主服务器 (sync)",
        addr = "123.249.80.39:7788",
        pinnedSha256 = "b25d49602fc05b70cb2a4e2d2de8f2ca24b578edc00937490e1c1a220cddbf18",
    ),
)

@Composable
private fun PairingCard(config: SyConfig, onPaired: () -> Unit) {
    val scope = rememberCoroutineScope()
    // 0..SERVER_PRESETS.lastIndex = preset, -1 = custom server
    var selectedIdx by remember { mutableIntStateOf(0) }
    var customServer by remember { mutableStateOf("") }
    var customFingerprint by remember { mutableStateOf<String?>(null) }
    var isRegisterMode by remember { mutableStateOf(false) }
    var username by remember { mutableStateOf("") }
    var totpCode by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    val activeServer = if (selectedIdx in SERVER_PRESETS.indices) SERVER_PRESETS[selectedIdx].addr else customServer
    val activeFingerprint = if (selectedIdx in SERVER_PRESETS.indices) SERVER_PRESETS[selectedIdx].pinnedSha256 else customFingerprint

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("选择同步服务器", style = MaterialTheme.typography.titleMedium)

            SERVER_PRESETS.forEachIndexed { idx, preset ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    RadioButton(
                        selected = selectedIdx == idx,
                        onClick = { selectedIdx = idx; error = null },
                    )
                    Column {
                        Text(preset.label, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            preset.addr,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                RadioButton(
                    selected = selectedIdx == -1,
                    onClick = { selectedIdx = -1; error = null },
                )
                Text("自定义服务器", style = MaterialTheme.typography.bodyMedium)
            }

            if (selectedIdx == -1) {
                OutlinedTextField(
                    value = customServer,
                    onValueChange = { customServer = it; customFingerprint = null; error = null },
                    label = { Text("服务器地址 (ip:port)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (customFingerprint == null) {
                    Button(
                        enabled = !busy && customServer.isNotBlank(),
                        onClick = {
                            busy = true; error = null
                            scope.launch {
                                runCatching { SyncPairing.probeFingerprint(customServer) }
                                    .onSuccess { customFingerprint = it }
                                    .onFailure { error = "连接失败：${it.message}" }
                                busy = false
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(if (busy) "正在获取证书指纹..." else "连接并验证证书指纹 (TOFU)") }
                } else {
                    Text("服务端证书 SHA-256 指纹：", style = MaterialTheme.typography.labelMedium)
                    Text(
                        customFingerprint!!,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }

            if (activeFingerprint != null) {
                HorizontalDivider()
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!isRegisterMode) {
                        Button(onClick = { isRegisterMode = false; error = null }, modifier = Modifier.weight(1f)) {
                            Text("加入已有圈子")
                        }
                        OutlinedButton(onClick = { isRegisterMode = true; error = null }, modifier = Modifier.weight(1f)) {
                            Text("创建新圈子")
                        }
                    } else {
                        OutlinedButton(onClick = { isRegisterMode = false; error = null }, modifier = Modifier.weight(1f)) {
                            Text("加入已有圈子")
                        }
                        Button(onClick = { isRegisterMode = true; error = null }, modifier = Modifier.weight(1f)) {
                            Text("创建新圈子")
                        }
                    }
                }

                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it; error = null },
                    label = { Text(if (isRegisterMode) "新用户名（唯一同步圈标识）" else "用户名（同步圈）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                if (!isRegisterMode) {
                    OutlinedTextField(
                        value = totpCode,
                        onValueChange = { totpCode = it; error = null },
                        label = { Text("Aegis 6位验证码") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Button(
                        enabled = !busy && username.isNotBlank() && totpCode.trim().length >= 6,
                        onClick = {
                            busy = true; error = null
                            scope.launch {
                                runCatching {
                                    val devId = config.deviceIdBytes()
                                    val keys = SyncPairing.joinCircle(
                                        addr = activeServer,
                                        certSha256 = activeFingerprint,
                                        username = username,
                                        totpCode = totpCode,
                                        deviceName = config.deviceName,
                                        deviceId = devId,
                                    )
                                    config.server = activeServer
                                    config.certSha256 = activeFingerprint
                                    config.username = username.trim().lowercase()
                                    config.pendingTotpSecret = null
                                    config.pendingOtpauthUri = null
                                    config.saveKeys(keys)
                                }.onSuccess {
                                    onPaired()
                                }.onFailure {
                                    error = "加入失败：${it.message}"
                                }
                                busy = false
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(if (busy) "正在校验 Aegis 验证码..." else "验证并加入同步圈") }
                } else {
                    Text(
                        "提交后将自动创建独立同步圈并生成 Aegis TOTP 密钥（用户名不可重复）。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Button(
                        enabled = !busy && username.isNotBlank(),
                        onClick = {
                            busy = true; error = null
                            scope.launch {
                                runCatching {
                                    val devId = config.deviceIdBytes()
                                    val res = SyncPairing.registerCircle(
                                        addr = activeServer,
                                        certSha256 = activeFingerprint,
                                        username = username,
                                        deviceName = config.deviceName,
                                        deviceId = devId,
                                    )
                                    config.server = activeServer
                                    config.certSha256 = activeFingerprint
                                    config.username = username.trim().lowercase()
                                    config.pendingTotpSecret = res.totpSecret
                                    config.pendingOtpauthUri = res.otpauthUri
                                    config.saveKeys(res.keys)
                                }.onSuccess {
                                    onPaired()
                                }.onFailure {
                                    error = "注册失败：${it.message}"
                                }
                                busy = false
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(if (busy) "正在创建同步圈..." else "创建同步圈并生成 Aegis 密钥") }
                }
            }

            error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        }
    }
}

@Composable
private fun HistoryTab(historyDb: HistoryDb, historyVersion: Long) {
    val context = LocalContext.current
    var items by remember { mutableStateOf<List<HistoryRecord>>(emptyList()) }
    var refreshTick by remember { mutableIntStateOf(0) }
    var expandedId by remember { mutableStateOf<String?>(null) }
    val fmt = remember { SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault()) }

    LaunchedEffect(historyVersion, refreshTick) {
        items = historyDb.list(100)
    }

    if (items.isEmpty()) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("暂无同步历史", style = MaterialTheme.typography.bodyLarge)
        }
        return
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(items, key = { it.id }) { rec ->
            val expanded = expandedId == rec.id
            val previewAction = if (expanded) "收起预览" else "展开预览"
            val card = if (rec.localUri == null) Modifier else Modifier.clickable(
                onClickLabel = previewAction,
            ) { expandedId = if (expanded) null else rec.id }
            Card(modifier = card.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        val arrow = if (rec.direction == Direction.UP) "↑" else "↓"
                        Text(
                            "$arrow ${rec.source} · ${rec.kind} · ${fmtBytes(rec.totalBytes)} · ${fmt.format(Date(rec.createdMs))}",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            rec.preview,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        rec.localDisplayPath?.let { path ->
                            Text(
                                "文件：$path",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (rec.localUri != null) {
                            Text(
                                if (expanded) "收起预览  ⌃" else "展开预览  ⌄",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                    IconButton(onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        val clip = when {
                            rec.inlineText != null -> ClipData.newPlainText("sy", rec.inlineText)
                            rec.localUri != null -> ClipData.newUri(context.contentResolver, rec.preview, Uri.parse(rec.localUri))
                            else -> null
                        }
                        if (clip != null) {
                            cm.setPrimaryClip(clip)
                            Toast.makeText(context, "已复制到剪贴板", Toast.LENGTH_SHORT).show()
                        }
                    }) {
                        Icon(Icons.Default.ContentCopy, contentDescription = "复制")
                    }
                    IconButton(onClick = {
                        historyDb.delete(rec.id)
                        refreshTick++
                    }) {
                        Icon(Icons.Default.Delete, contentDescription = "删除")
                    }
                }
                if (expanded && rec.localUri != null) HistoryPreview(rec)
            }
        }
    }
}

@Composable
private fun SettingsTab(config: SyConfig, serviceRunning: Boolean) {
    val context = LocalContext.current
    val scroll = rememberScrollState()
    var deviceName by remember { mutableStateOf(config.deviceName) }
    var storageLabel by remember { mutableStateOf(config.storageDisplayLabel) }
    var backendPref by remember { mutableStateOf(config.backendPreference) }
    var ignoreSensitive by remember { mutableStateOf(config.ignoreSensitive) }
    var autoStart by remember { mutableStateOf(config.autoStart) }

    val folderPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        if (uri != null) {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            runCatching { context.contentResolver.takePersistableUriPermission(uri, flags) }
            val label = DocumentFile.fromTreeUri(context, uri)?.name
                ?: uri.lastPathSegment
                ?: uri.toString()
            config.storageTreeUri = uri
            config.storageDisplayLabel = label
            storageLabel = label
            Toast.makeText(context, "已设置同步目录：$label", Toast.LENGTH_SHORT).show()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("设备与命名", style = MaterialTheme.typography.titleMedium)
        OutlinedTextField(
            value = deviceName,
            onValueChange = {
                deviceName = it
                config.deviceName = it
            },
            label = { Text("本机来源名称（用于 时间-来源-后缀 命名）") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )

        HorizontalDivider()
        Text("同步文件存放位置", style = MaterialTheme.typography.titleMedium)
        Text("当前目录：$storageLabel", style = MaterialTheme.typography.bodyMedium)
        Text(
            "文件命名格式：YYYYMMDD-HHMMSS-<来源>.<后缀>",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                val initial = DocumentsContract.buildDocumentUri(
                    "com.android.externalstorage.documents",
                    "primary:Download",
                )
                folderPicker.launch(initial)
            }) {
                Icon(Icons.Default.FolderOpen, contentDescription = null)
                Text(" 选择自定义文件夹")
            }
            OutlinedButton(onClick = {
                config.storageTreeUri = null
                config.storageDisplayLabel = "Download/SyClip（默认）"
                storageLabel = config.storageDisplayLabel
                Toast.makeText(context, "已恢复默认目录 Download/SyClip", Toast.LENGTH_SHORT).show()
            }) {
                Text("恢复默认")
            }
        }

        HorizontalDivider()
        Text("剪贴板读取后端", style = MaterialTheme.typography.titleMedium)
        BackendPreference.entries.forEach { pref ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                RadioButton(
                    selected = backendPref == pref,
                    onClick = {
                        backendPref = pref
                        config.backendPreference = pref
                        if (serviceRunning) {
                            SyncForegroundService.sendAction(context, SyncForegroundService.ACTION_RELOAD_BACKEND)
                        }
                    },
                )
                Text(pref.label, style = MaterialTheme.typography.bodyMedium)
            }
        }

        HorizontalDivider()
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("忽略密码管理器敏感内容", style = MaterialTheme.typography.bodyMedium)
                Text("过滤带有 IS_SENSITIVE 标记的剪贴板条目", style = MaterialTheme.typography.bodySmall)
            }
            Switch(
                checked = ignoreSensitive,
                onCheckedChange = { ignoreSensitive = it; config.ignoreSensitive = it },
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("开机自动启动同步服务", style = MaterialTheme.typography.bodyMedium)
            Switch(
                checked = autoStart,
                onCheckedChange = { autoStart = it; config.autoStart = it },
            )
        }

        HorizontalDivider()
        Text("后台保活", style = MaterialTheme.typography.titleMedium)
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val ignoringBattery = pm.isIgnoringBatteryOptimizations(context.packageName)
        OutlinedButton(
            onClick = {
                runCatching {
                    val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                        .setData(Uri.parse("package:${context.packageName}"))
                    context.startActivity(intent)
                }.onFailure {
                    context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                }
            },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(if (ignoringBattery) "已加入电池优化白名单 ✓" else "申请忽略电池优化（推荐）")
        }
    }
}

private fun fmtBytes(bytes: Long): String = when {
    bytes >= 1024 * 1024 -> String.format(Locale.US, "%.1f MiB", bytes / (1024.0 * 1024.0))
    bytes >= 1024 -> String.format(Locale.US, "%.1f KiB", bytes / 1024.0)
    else -> "$bytes B"
}
