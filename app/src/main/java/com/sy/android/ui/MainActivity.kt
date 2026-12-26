package com.sy.android.ui

import androidx.compose.ui.graphics.asImageBitmap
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.draw.clip
import androidx.compose.ui.zIndex
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.runtime.mutableLongStateOf
import com.sy.android.data.EventKind
import com.sy.android.data.LIVE_WINDOW_MS
import com.sy.android.proto.hexToBytes
import com.sy.android.proto.toHex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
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
import com.sy.android.service.SyncServiceClient
import com.sy.android.service.SyncServiceState
import kotlinx.coroutines.launch
import rikka.shizuku.Shizuku
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {
    private lateinit var serviceClient: SyncServiceClient

    private val shizukuPermListener = Shizuku.OnRequestPermissionResultListener { _, grantResult ->
        if (grantResult == PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this, "Shizuku 已授权，切换到无感后台监听", Toast.LENGTH_SHORT).show()
            if (::serviceClient.isInitialized && serviceClient.state.value.running) {
                SyncForegroundService.sendAction(this, SyncForegroundService.ACTION_RELOAD_BACKEND)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        runCatching { Shizuku.addRequestPermissionResultListener(shizukuPermListener) }
        val config = SyConfig(applicationContext)
        val historyDb = HistoryDb.get(applicationContext)
        serviceClient = SyncServiceClient(applicationContext)

        setContent {
            MaterialTheme {
                SyMainApp(config = config, historyDb = historyDb, serviceClient = serviceClient)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        serviceClient.bind()
    }

    override fun onStop() {
        serviceClient.unbind()
        super.onStop()
    }

    override fun onDestroy() {
        runCatching { Shizuku.removeRequestPermissionResultListener(shizukuPermListener) }
        super.onDestroy()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SyMainApp(config: SyConfig, historyDb: HistoryDb, serviceClient: SyncServiceClient) {
    val context = LocalContext.current
    val serviceState by serviceClient.state.collectAsStateWithLifecycle()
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
                    icon = { Icon(SyIcons.Sync, contentDescription = null) },
                    label = { Text("同步") },
                )
                NavigationBarItem(
                    selected = tab == 1,
                    onClick = { tab = 1 },
                    icon = { Icon(SyIcons.History, contentDescription = null) },
                    label = { Text("历史") },
                )
                NavigationBarItem(
                    selected = tab == 2,
                    onClick = { tab = 2 },
                    icon = { Icon(SyIcons.Devices, contentDescription = null) },
                    label = { Text("设备") },
                )
                NavigationBarItem(
                    selected = tab == 3,
                    onClick = { tab = 3 },
                    icon = { Icon(SyIcons.Settings, contentDescription = null) },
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
                2 -> DevicesTab(config = config, serviceClient = serviceClient)
                3 -> SettingsTab(config = config, serviceRunning = serviceState.running)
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
            var currentServer by remember { mutableStateOf(config.server) }
            var currentFederated by remember { mutableStateOf(config.federated) }
            var showServerSwitch by remember { mutableStateOf(false) }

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
                    Text("圈子名：${config.username}", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "服务器：$currentServer${if (currentFederated) "（联合服务器群）" else ""}",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text("用户名：${config.deviceName}", style = MaterialTheme.typography.bodyMedium)
                    Text("剪贴板后端：${serviceState.backendName}", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "最近同步：${serviceState.lastSummary}",
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    OutlinedButton(
                        onClick = { showServerSwitch = true },
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    ) {
                        Text("切换服务器 / 联合模式（保留当前账号）")
                    }
                }
            }

            if (showServerSwitch) {
                var pickedIdx by remember {
                    mutableIntStateOf(
                        SERVER_PRESETS.indexOfFirst {
                            it.addr.equals(currentServer, ignoreCase = true) && it.federated == currentFederated
                        }.let { if (it >= 0) it else 2 }
                    )
                }
                AlertDialog(
                    onDismissRequest = { showServerSwitch = false },
                    title = { Text("切换同步服务器") },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                "无需清除数据或重新配对，切换后自动重连。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            SERVER_PRESETS.forEachIndexed { idx, preset ->
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    RadioButton(
                                        selected = pickedIdx == idx,
                                        onClick = { pickedIdx = idx },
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
                        }
                    },
                    confirmButton = {
                        Button(onClick = {
                            val p = SERVER_PRESETS[pickedIdx]
                            config.server = p.addr
                            p.pinnedSha256?.let { config.certSha256 = it }
                            config.federated = p.federated
                            currentServer = p.addr
                            currentFederated = p.federated
                            showServerSwitch = false
                            SyncForegroundService.sendAction(context, SyncForegroundService.ACTION_RECONNECT)
                            Toast.makeText(context, "已切换至：${p.label}", Toast.LENGTH_SHORT).show()
                        }) { Text("切换并重连") }
                    },
                    dismissButton = {
                        TextButton(onClick = { showServerSwitch = false }) { Text("取消") }
                    },
                )
            }

            AegisExportCard(config = config)
            CirclePanel(config, config.server, config.certSha256, config.username, null)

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

            ShizukuStatusCard(serviceRunning = serviceState.running)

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
private fun ShizukuStatusCard(serviceRunning: Boolean) {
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
                    if (granted && serviceRunning) {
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
    var enrollment by remember { mutableStateOf(config.pendingOtpauthUri) }
    val uri = enrollment ?: return
    val bitmap = remember(uri) {
        val sz = 360
        val matrix = com.google.zxing.qrcode.QRCodeWriter().encode(uri, com.google.zxing.BarcodeFormat.QR_CODE, sz, sz)
        val bmp = android.graphics.Bitmap.createBitmap(sz, sz, android.graphics.Bitmap.Config.RGB_565)
        val pixels = IntArray(sz * sz) {
            if (matrix[it % sz, it / sz]) android.graphics.Color.BLACK else android.graphics.Color.WHITE
        }
        bmp.setPixels(pixels, 0, sz, 0, 0, sz, sz)
        bmp
    }
    DisposableEffect(bitmap) {
        onDispose { if (!bitmap.isRecycled) bitmap.recycle() }
    }
    AlertDialog(
        onDismissRequest = {},
        properties = androidx.compose.ui.window.DialogProperties(securePolicy = androidx.compose.ui.window.SecureFlagPolicy.SecureOn),
        title = { Text("保存「${config.username}」的 Aegis 密钥") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("用 Aegis 扫码或在本机导入。确认保存后不再显示，请勿分享二维码。")
                androidx.compose.foundation.Image(bitmap.asImageBitmap(), "Aegis 配对二维码", Modifier.fillMaxWidth())
                TextButton(onClick = {
                    runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri)).setPackage("com.beemdevelopment.aegis"))
                    }.onFailure { Toast.makeText(context, "未找到 Aegis，请使用其他设备扫码", Toast.LENGTH_LONG).show() }
                }) { Text("在本机 Aegis 中打开") }
            }
        },
        confirmButton = { Button(onClick = {
            config.pendingOtpauthUri = null
            enrollment = null
        }) { Text("已保存，关闭") } },
    )
}

private data class ServerPreset(
    val label: String,
    val addr: String,
    val pinnedSha256: String?,
    val federated: Boolean = false,
)

private val SERVER_PRESETS = listOf(
    ServerPreset(
        label = "国内中继 (sync)",
        addr = "syclip.limnop.com:7788",
        pinnedSha256 = "b25d49602fc05b70cb2a4e2d2de8f2ca24b578edc00937490e1c1a220cddbf18",
        federated = false,
    ),
    ServerPreset(
        label = "海外中继 (vps)",
        addr = "sy.limnop.com:7788",
        pinnedSha256 = "b25d49602fc05b70cb2a4e2d2de8f2ca24b578edc00937490e1c1a220cddbf18",
        federated = false,
    ),
    ServerPreset(
        label = "以 syclip.limnop.com 为核心的联合服务器群",
        addr = "syclip.limnop.com:7788",
        pinnedSha256 = "b25d49602fc05b70cb2a4e2d2de8f2ca24b578edc00937490e1c1a220cddbf18",
        federated = true,
    ),
)

@Composable
private fun PairingCard(config: SyConfig, onPaired: () -> Unit) {
    val scope = rememberCoroutineScope()
    // 0..SERVER_PRESETS.lastIndex = preset, -1 = custom server (default to federated cluster)
    var selectedIdx by remember { mutableIntStateOf(2) }
    var customServer by remember { mutableStateOf("") }
    var customFingerprint by remember { mutableStateOf<String?>(null) }
    var isRegisterMode by remember { mutableStateOf(false) }
    var username by remember { mutableStateOf("") }
    var totpCode by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    val activeServer = if (selectedIdx in SERVER_PRESETS.indices) SERVER_PRESETS[selectedIdx].addr else customServer
    val activeFingerprint = if (selectedIdx in SERVER_PRESETS.indices) SERVER_PRESETS[selectedIdx].pinnedSha256 else customFingerprint
    val activeFederated = if (selectedIdx in SERVER_PRESETS.indices) SERVER_PRESETS[selectedIdx].federated else false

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
                    label = { Text(if (isRegisterMode) "新圈子名" else "圈子名") },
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
                                    config.federated = activeFederated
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
                    CirclePanel(config, activeServer, activeFingerprint, username, totpCode) { totpCode = "" }
                } else {
                    Text(
                        "提交后将自动创建独立同步圈并生成 Aegis TOTP 密钥（圈子名不可重复）。",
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
                                    config.federated = activeFederated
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
    val scope = rememberCoroutineScope()
    var items by remember { mutableStateOf<List<HistoryRecord>>(emptyList()) }
    var refreshTick by remember { mutableIntStateOf(0) }
    var expandedId by remember { mutableStateOf<String?>(null) }
    val fmt = remember { SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault()) }

    LaunchedEffect(historyVersion, refreshTick) {
        items = withContext(Dispatchers.IO) { historyDb.listMetadata(100) }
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
                        scope.launch {
                            val clip = when {
                                rec.localUri != null -> ClipData.newUri(context.contentResolver, rec.preview, Uri.parse(rec.localUri))
                                else -> withContext(Dispatchers.IO) { historyDb.getInlineText(rec.id) }
                                    ?.let { ClipData.newPlainText("sy", it) }
                            }
                            if (clip != null) {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(clip)
                                Toast.makeText(context, "已复制到剪贴板", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }) {
                        Icon(SyIcons.ContentCopy, contentDescription = "复制")
                    }
                    IconButton(onClick = {
                        scope.launch {
                            withContext(Dispatchers.IO) { historyDb.delete(rec.id) }
                            refreshTick++
                        }
                    }) {
                        Icon(SyIcons.Delete, contentDescription = "删除")
                    }
                }
                if (expanded && rec.localUri != null) HistoryPreview(rec)
            }
        }
    }
}

private fun fmtJoined(unixSec: Long): String =
    if (unixSec <= 0) "未知"
    else SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(unixSec * 1000))

/**
 * Star topology of the circle's devices. No live online state: a node's status
 * reflects only the latest probe event this device witnessed. Tap a node for a
 * detail bubble; double-tap to probe it; the red button probes everyone.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DevicesTab(config: SyConfig, serviceClient: SyncServiceClient) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val probeState by serviceClient.probeState.collectAsStateWithLifecycle()
    val serviceState by serviceClient.state.collectAsStateWithLifecycle()
    val sessionStart by serviceClient.serviceStartMs.collectAsStateWithLifecycle()
    val selfId = remember { config.deviceIdBytes().toHex() }
    val server = config.server
    val serverNodeId = "__server__"
    val density = LocalDensity.current

    // Real-time data-flow edges:
    // - sendIds: devices currently pushing data to server (device -> server)
    // - recvIds: devices currently receiving data from server (server -> device)
    val sendIds = remember(serviceState.activeSendIds) {
        serviceState.activeSendIds.split(',').filter { it.isNotEmpty() }.toSet()
    }
    val recvIds = remember(serviceState.activeRecvIds) {
        serviceState.activeRecvIds.split(',').filter { it.isNotEmpty() }.toSet()
    }
    val hasFlow = sendIds.isNotEmpty() || recvIds.isNotEmpty()
    var routePhase by remember { mutableFloatStateOf(-1f) }
    LaunchedEffect(hasFlow, lifecycleOwner) {
        if (!hasFlow) {
            routePhase = -1f
            return@LaunchedEffect
        }
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var p = 0f
            while (true) {
                routePhase = p
                delay(42L) // ~24 fps: smooth yet minimal CPU/battery overhead
                p = (p + 0.045f) % 1f
            }
        }
        routePhase = -1f
    }

    var selectedId by remember { mutableStateOf<String?>(null) }
    var kickConfirm by remember { mutableStateOf<Pair<String, String>?>(null) }
    var liveNowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var animStartMs by remember { mutableStateOf<Long?>(null) }
    var animOutgoing by remember { mutableStateOf(false) }
    var animElapsedMs by remember { mutableLongStateOf(-1L) }
    var lastSelfResponse by remember {
        mutableLongStateOf(probeState.events[selfId]?.takeIf { it.kind == EventKind.RESPONSE }?.unixMs ?: 0L)
    }

    // Wake up ONLY at the exact next LIVE_WINDOW_MS expiry, and ONLY while visible (STARTED).
    LaunchedEffect(probeState, sessionStart, lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                val now = System.currentTimeMillis()
                liveNowMs = now
                val nextExpiry = probeState.events.values
                    .asSequence()
                    .filter { it.kind == EventKind.RESPONSE && it.ok && it.unixMs >= sessionStart }
                    .map { it.unixMs + LIVE_WINDOW_MS }
                    .filter { it > now }
                    .minOrNull() ?: break
                delay((nextExpiry - now + 50L).coerceAtLeast(50L))
            }
        }
    }

    // Ripple animation runs ONLY during the 5s window and ONLY while visible (STARTED),
    // driving Canvas draw-phase updates without recomposing the whole tab.
    LaunchedEffect(animStartMs, lifecycleOwner) {
        val start = animStartMs ?: run {
            animElapsedMs = -1L
            return@LaunchedEffect
        }
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                val elapsed = System.currentTimeMillis() - start
                if (elapsed >= 5000L) {
                    animElapsedMs = -1L
                    break
                }
                animElapsedMs = elapsed
                withFrameMillis { }
            }
        }
        animElapsedMs = -1L
    }

    LaunchedEffect(probeState) {
        val r = probeState.events[selfId]?.takeIf { it.kind == EventKind.RESPONSE }?.unixMs ?: 0L
        if (r > lastSelfResponse) {
            animStartMs = System.currentTimeMillis(); animOutgoing = false; lastSelfResponse = r
        }
    }
    LaunchedEffect(Unit) { serviceClient.refreshDevices() }


    fun doProbe(target: ByteArray?) {
        serviceClient.requestProbe(target)
        animStartMs = System.currentTimeMillis(); animOutgoing = true
    }
    fun animating(id: String, start: Long): Boolean {
        if (id == selfId && animOutgoing) return true
        val ev = probeState.events[id] ?: return false
        return ev.unixMs >= start
    }
    fun status(id: String): Pair<String, Color> {
        val ev = probeState.events[id]
        return when {
            ev == null -> "· 未响应" to Color(0xFF757575)
            ev.kind == EventKind.REQUEST && ev.ok -> "↗ 请求成功" to Color(0xFFD32F2F)
            ev.kind == EventKind.REQUEST -> "× 请求失败" to Color(0xFFD32F2F)
            ev.kind == EventKind.RESPONSE && ev.ok && ev.unixMs >= sessionStart && liveNowMs - ev.unixMs <= LIVE_WINDOW_MS ->
                "↙ 响应成功" to Color(0xFF00C853)
            ev.kind == EventKind.RESPONSE && ev.ok -> "↙ 响应成功" to Color(0xFF757575)
            else -> "· 未响应" to Color(0xFF757575)
        }
    }

    var uploadTarget by remember { mutableStateOf<String?>(null) }
    val uploadPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri> ->
        val t = uploadTarget
        if (t != null && uris.isNotEmpty()) {
            val targetBytes = if (t == serverNodeId) null else t.hexToBytes()
            serviceClient.requestUpload(targetBytes, uris)
        }
        uploadTarget = null
    }
    val upload by serviceClient.uploadState.collectAsStateWithLifecycle()

    val devices = probeState.devices
    Column(Modifier.fillMaxSize()) {
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().clipToBounds()) {
            val wPx = with(density) { maxWidth.toPx() }
            val hPx = with(density) { maxHeight.toPx() }
            val cx = wPx / 2; val cy = hPx / 2
            val n = devices.size.coerceAtLeast(1)
            val rx = wPx / 2 - with(density) { 48.dp.toPx() }
            val ry = hPx / 2 - with(density) { 40.dp.toPx() }
            val positions = devices.mapIndexed { i, _ ->
                val angle = -PI / 2 + 2 * PI * i / n
                Offset(cx + rx * cos(angle).toFloat(), cy + ry * sin(angle).toFloat())
            }
            Canvas(Modifier.fillMaxSize()) {
                val center = Offset(cx, cy)
                positions.forEach { p ->
                    drawLine(
                        Color(0xFFBDBDBD), center, p,
                        strokeWidth = 1.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 8f)),
                    )
                }

                // Real-time data-flow animation (minimal):
                // Each active sender draws `sender -> server`; each active receiver draws `server -> receiver`.
                // Each segment stops independently as soon as that half of the data flow finishes.
                val u = routePhase
                if (u >= 0f && hasFlow) {
                    val sendColor = Color(0xFF2979FF)
                    val recvColor = Color(0xFF00C853)

                    fun drawSegment(a: Offset, b: Offset, color: Color) {
                        drawLine(
                            color = color.copy(alpha = 0.50f),
                            start = a, end = b,
                            strokeWidth = 2.dp.toPx(),
                            cap = StrokeCap.Round,
                        )
                        val dot = Offset(a.x + (b.x - a.x) * u, a.y + (b.y - a.y) * u)
                        drawCircle(color = color, radius = 3.5.dp.toPx(), center = dot)
                    }

                    fun drawNodeLight(pt: Offset, color: Color, strength: Float) {
                        if (strength <= 0.02f) return
                        drawCircle(
                            color = color.copy(alpha = strength * 0.70f),
                            radius = 20.dp.toPx(),
                            center = pt,
                            style = Stroke(width = 2.dp.toPx()),
                        )
                    }

                    var serverLit = false
                    devices.forEachIndexed { i, dev ->
                        val p = positions[i]
                        if (dev.deviceId in sendIds) {
                            drawSegment(p, center, sendColor)
                            drawNodeLight(p, sendColor, 1f - u)
                            if (!serverLit) {
                                drawNodeLight(center, sendColor, u)
                                serverLit = true
                            }
                        }
                        if (dev.deviceId in recvIds) {
                            drawSegment(center, p, recvColor)
                            drawNodeLight(p, recvColor, u)
                            if (!serverLit) {
                                drawNodeLight(center, recvColor, 1f - u)
                                serverLit = true
                            }
                        }
                    }
                }

                // Expanding ripples around animating nodes (icon stays fixed).
                val start = animStartMs
                val elapsed = animElapsedMs
                if (start != null && elapsed in 0L until 5000L) {
                    val baseR = 20.dp.toPx()
                    val expand = 26.dp.toPx()
                    val cycle = 1100f
                    devices.forEachIndexed { i, dev ->
                        if (animating(dev.deviceId, start)) {
                            val p = positions[i]
                            val (_, color) = status(dev.deviceId)
                            val t1 = (elapsed % cycle) / cycle
                            val t2 = ((elapsed + cycle / 2) % cycle) / cycle
                            for (t in listOf(t1, t2)) {
                                drawCircle(
                                    color = color.copy(alpha = (1f - t) * 0.55f),
                                    radius = baseR + t * expand,
                                    center = p,
                                    style = Stroke(width = 2.dp.toPx()),
                                )
                            }
                        }
                    }
                }
            }
            val isServerSel = selectedId == serverNodeId
            Column(
                Modifier
                    .offset { IntOffset((cx - with(density) { 44.dp.toPx() }).toInt(), (cy - with(density) { 28.dp.toPx() }).toInt()) }
                    .width(88.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (isServerSel) MaterialTheme.colorScheme.primary.copy(alpha = 0.15f) else Color.Transparent)
                    .clickable { selectedId = if (isServerSel) null else serverNodeId }
                    .padding(4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(SyIcons.Dns, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Text(if (config.federated && serviceState.activeRelays > 0) "联合群" else "服务器", fontSize = 12.sp)
                Text(server, fontSize = 9.sp, color = Color.Gray, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            devices.forEachIndexed { i, dev ->
                val p = positions[i]
                val (label, color) = status(dev.deviceId)
                val isSel = selectedId == dev.deviceId
                val isSelf = dev.deviceId == selfId
                Column(
                    Modifier
                        .offset { IntOffset((p.x - with(density) { 44.dp.toPx() }).toInt(), (p.y - with(density) { 30.dp.toPx() }).toInt()) }
                        .width(88.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (isSel) MaterialTheme.colorScheme.primary.copy(alpha = 0.15f) else Color.Transparent)
                        .combinedClickable(
                            onClick = { selectedId = dev.deviceId },
                            onDoubleClick = { if (!isSelf) doProbe(dev.deviceId.hexToBytes()) },
                        )
                        .padding(4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(
                        if (dev.deviceType == "phone") SyIcons.Smartphone else SyIcons.Computer,
                        contentDescription = null, tint = color, modifier = Modifier.size(24.dp),
                    )
                    Text(dev.name + if (isSelf) "·本机" else "", fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(label, fontSize = 9.sp, color = color, maxLines = 1)
                }
            }
            if (selectedId == serverNodeId) {
                var srvCardSize by remember { mutableStateOf(IntSize.Zero) }
                val marginPx = with(density) { 8.dp.toPx() }
                val cardW = if (srvCardSize.width > 0) srvCardSize.width.toFloat() else with(density) { 208.dp.toPx() }
                val cardH = if (srvCardSize.height > 0) srvCardSize.height.toFloat() else with(density) { 210.dp.toPx() }
                val bxPx = (cx - cardW / 2f).coerceIn(marginPx, (wPx - cardW - marginPx).coerceAtLeast(marginPx))
                val aboveY = cy - with(density) { 36.dp.toPx() } - cardH
                val belowY = cy + with(density) { 36.dp.toPx() }
                val byPx = (if (aboveY >= marginPx) aboveY else belowY)
                    .coerceIn(marginPx, (hPx - cardH - marginPx).coerceAtLeast(marginPx))
                Card(
                    Modifier
                        .offset { IntOffset(bxPx.toInt(), byPx.toInt()) }
                        .width(208.dp)
                        .heightIn(max = (maxHeight - 16.dp).coerceAtLeast(120.dp))
                        .onSizeChanged { srvCardSize = it }
                        .zIndex(10f),
                    elevation = CardDefaults.cardElevation(defaultElevation = 6.dp),
                ) {
                    Column(Modifier.verticalScroll(rememberScrollState()).padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("服务器状态", fontSize = 13.sp, modifier = Modifier.weight(1f))
                            IconButton(onClick = { selectedId = null }, modifier = Modifier.size(20.dp)) {
                                Icon(SyIcons.Close, contentDescription = "关闭", modifier = Modifier.size(14.dp))
                            }
                        }
                        Text("地址: $server", fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            "连接: ${serviceState.statusText}",
                            fontSize = 11.sp,
                            color = if (serviceState.connected) Color(0xFF00C853) else Color(0xFFD32F2F),
                        )
                        Text(
                            "模式: ${if (config.federated) "联合服务器群（主+${serviceState.activeRelays}）" else "单服务器"}",
                            fontSize = 11.sp,
                        )
                        Text("圈子: ${config.username}（${devices.size} 台设备）", fontSize = 11.sp, color = Color.Gray)
                        Button(
                            onClick = { uploadTarget = serverNodeId; uploadPicker.launch(arrayOf("*/*")) },
                            enabled = serviceState.connected && upload.phase != "active",
                            modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                        ) {
                            Text("发送文件给所有设备", fontSize = 12.sp)
                        }
                    }
                }
            }
            val selIdx = devices.indexOfFirst { it.deviceId == selectedId }
            if (selIdx >= 0) {
                val dev = devices[selIdx]
                val p = positions[selIdx]
                val (label, color) = status(dev.deviceId)
                var cardSize by remember(dev.deviceId) { mutableStateOf(IntSize.Zero) }
                val marginPx = with(density) { 8.dp.toPx() }
                val gapPx = with(density) { 12.dp.toPx() }
                val nodeHalfWPx = with(density) { 44.dp.toPx() }
                val cardW = if (cardSize.width > 0) cardSize.width.toFloat() else with(density) { 184.dp.toPx() }
                val fallbackHDp = if (dev.deviceId != selfId) 296.dp else 148.dp
                val cardH = if (cardSize.height > 0) cardSize.height.toFloat() else with(density) { fallbackHDp.toPx() }
                val maxX = (wPx - cardW - marginPx).coerceAtLeast(marginPx)
                val maxY = (hPx - cardH - marginPx).coerceAtLeast(marginPx)
                val preferredX = if (p.x < cx) p.x + nodeHalfWPx + gapPx else p.x - nodeHalfWPx - gapPx - cardW
                val bxPx = preferredX.coerceIn(marginPx, maxX)
                val preferredY = if (p.y < cy) p.y - with(density) { 16.dp.toPx() } else p.y - cardH + with(density) { 16.dp.toPx() }
                val byPx = preferredY.coerceIn(marginPx, maxY)
                Card(
                    Modifier
                        .offset { IntOffset(bxPx.toInt(), byPx.toInt()) }
                        .width(184.dp)
                        .heightIn(max = (maxHeight - 16.dp).coerceAtLeast(120.dp))
                        .onSizeChanged { cardSize = it }
                        .zIndex(10f),
                    elevation = CardDefaults.cardElevation(defaultElevation = 6.dp),
                ) {
                    Column(Modifier.verticalScroll(rememberScrollState()).padding(10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(dev.name, fontSize = 13.sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            IconButton(onClick = { selectedId = null }, modifier = Modifier.size(20.dp)) {
                                Icon(SyIcons.Close, contentDescription = "关闭", modifier = Modifier.size(14.dp))
                            }
                        }
                        Text("类型: ${if (dev.deviceType == "phone") "手机" else if (dev.deviceType == "computer") "电脑" else "未知"}", fontSize = 11.sp)
                        Text("系统: ${dev.os.ifBlank { "未知" }}", fontSize = 11.sp)
                        Text("加入: ${fmtJoined(dev.joinedUnix)}", fontSize = 11.sp)
                        Text("状态: $label", fontSize = 11.sp, color = color)
                        val ev = probeState.events[dev.deviceId]
                        Text("上次事件: ${ev?.let { fmtJoined(it.unixMs / 1000) } ?: "从未"}", fontSize = 10.sp, color = Color.Gray)
                        if (dev.deviceId != selfId) {
                            Button(onClick = { doProbe(dev.deviceId.hexToBytes()) }, modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) {
                                Text("请求响应", fontSize = 12.sp)
                            }
                            OutlinedButton(
                                onClick = { uploadTarget = dev.deviceId; uploadPicker.launch(arrayOf("*/*")) },
                                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                            ) { Text("上传文件", fontSize = 12.sp) }
                            OutlinedButton(
                                onClick = { kickConfirm = dev.deviceId to dev.name },
                                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFD32F2F)),
                            ) { Text("踢出圈子", fontSize = 12.sp) }
                        }
                    }
                }
            }
        }
        kickConfirm?.let { (targetId, targetName) ->
            AlertDialog(
                onDismissRequest = { kickConfirm = null },
                title = { Text("踢出设备") },
                text = { Text("确定将「$targetName」踢出当前圈子吗？该设备将立即断开连接并吊销授权，如需重新加入需再次通过 Aegis 验证码配对。") },
                confirmButton = {
                    Button(
                        onClick = {
                            serviceClient.kickDevice(targetId.hexToBytes())
                            kickConfirm = null
                            if (selectedId == targetId) selectedId = null
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFD32F2F)),
                    ) { Text("确认踢出") }
                },
                dismissButton = {
                    TextButton(onClick = { kickConfirm = null }) { Text("取消") }
                },
            )
        }
        Button(
            onClick = { doProbe(null) },
            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFD32F2F)),
        ) { Text("请求全体设备响应") }
        Text(
            "注意: 请求会向请求方暴露各设备连接状态",
            fontSize = 10.sp, color = Color.Gray, modifier = Modifier.padding(bottom = 4.dp),
        )
        when (upload.phase) {
            "active" -> {
                val pct = if (upload.total > 0) (upload.sent * 100 / upload.total).toInt() else 0
                Text("上传中 ${upload.name}: $pct% (${fmtBytes(upload.sent)}/${fmtBytes(upload.total)})", fontSize = 11.sp)
                LinearProgressIndicator(
                    progress = { upload.sent.toFloat() / upload.total.coerceAtLeast(1).toFloat() },
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                )
            }
            "error" -> Text("上传失败: ${upload.error}", fontSize = 11.sp, color = Color(0xFFD32F2F))
            "done" -> Text("已上传 ${upload.name}", fontSize = 11.sp, color = Color(0xFF00C853))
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
    var maxItemMib by remember { mutableStateOf((config.maxItemBytes / (1024 * 1024)).toString()) }
    var directMib by remember { mutableStateOf((config.directUploadMaxBytes / (1024 * 1024)).toString()) }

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
        Text("用户名与文件命名", style = MaterialTheme.typography.titleMedium)
        OutlinedTextField(
            value = deviceName,
            onValueChange = {
                deviceName = it
                config.deviceName = it
            },
            label = { Text("用户名（用于同步历史与图片命名）") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )

        HorizontalDivider()
        Text("同步文件存放位置", style = MaterialTheme.typography.titleMedium)
        Text("当前目录：$storageLabel", style = MaterialTheme.typography.bodyMedium)
        Text(
            "文件命名：保留原文件名，同名不同内容自动加 -2、-3 序号；图片等无名内容用时间戳命名",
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
                Icon(SyIcons.FolderOpen, contentDescription = null)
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
        Text("同步大小限制", style = MaterialTheme.typography.titleMedium)
        OutlinedTextField(
            value = maxItemMib,
            onValueChange = {
                maxItemMib = it
                it.trim().toLongOrNull()?.let { mib -> config.maxItemBytes = mib * 1024 * 1024 }
            },
            label = { Text("自动下载单条上限 (MiB)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            "自动同步时，超过此大小的内容不接收",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(
            value = directMib,
            onValueChange = {
                directMib = it
                it.trim().toLongOrNull()?.let { mib -> config.directUploadMaxBytes = mib * 1024 * 1024 }
            },
            label = { Text("定向上传上限 (MiB，0 = 无限)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            "在设备页选中设备上传文件，绕过自动下载上限、流式传输",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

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
