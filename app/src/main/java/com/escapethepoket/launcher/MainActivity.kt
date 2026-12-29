package com.escapethepoket.launcher

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val STEAM_STORE_URL = "https://store.steampowered.com/app/1943950/Escape_the_Backrooms/"

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Color(0xFFE6C85C),
                    onPrimary = Color(0xFF1A180D),
                    background = Color(0xFF12110C),
                    surface = Color(0xFF1E1C14),
                    onBackground = Color(0xFFF2EEDB),
                    onSurface = Color(0xFFF2EEDB)
                )
            ) {
                EscapeThePoketApp()
            }
        }
    }
}

private enum class ConfigTab(val label: String) {
    ENGINE("Engine.ini"),
    USER_SETTINGS("GameUserSettings.ini"),
    LAUNCH("launch.sh")
}

@Composable
private fun EscapeThePoketApp() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val runtimeManager = remember { RuntimeManager(context) }
    val steamAuthManager = remember { SteamAuthManager(context) }

    var options by remember { mutableStateOf(LaunchOptions()) }
    var selectedTab by remember { mutableStateOf(ConfigTab.ENGINE) }
    var runtimeStatus by remember { mutableStateOf(runtimeManager.getStatus()) }
    var steamSession by remember { mutableStateOf(steamAuthManager.loadSession()) }
    var usernameInput by remember { mutableStateOf("") }
    var passwordInput by remember { mutableStateOf("") }
    var guardCodeInput by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    var authError by remember { mutableStateOf<String?>(null) }
    var showNotOwnedDialog by remember { mutableStateOf(false) }
    var showDownloadInfoDialog by remember { mutableStateOf(false) }
    var depotSummaryText by remember { mutableStateOf("") }
    val downloadState by DownloadService.state.collectAsState()
    var downloadSpeed by remember { mutableStateOf(DownloadSpeedSetting.load(context)) }
    var handledFinishedAtMs by remember { mutableStateOf(0L) }
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* Denied is fine too: the download still runs, notifications just stay hidden. */ }
    val freeStorageGb = remember(runtimeStatus) { runtimeManager.getFreeStorageGb() }

    // Reflect the background download service's progress/result in the UI.
    LaunchedEffect(downloadState) {
        when (val current = downloadState) {
            is DownloadState.Running -> {
                runtimeStatus = runtimeStatus.copy(
                    state = RuntimeStepState.INSTALLING,
                    progress = current.progress,
                    message = current.message
                )
            }
            is DownloadState.Finished -> {
                if (current.finishedAtMs > handledFinishedAtMs) {
                    handledFinishedAtMs = current.finishedAtMs
                    when {
                        current.cancelled -> {
                            runtimeStatus = runtimeManager.getStatus().copy(
                                message = "ダウンロードをキャンセルしました（再実行で再開できます）"
                            )
                        }
                        current.success -> {
                            depotSummaryText = current.summaryOrError
                            runtimeManager.markRuntimeReady()
                            runtimeStatus = runtimeManager.getStatus().copy(
                                message = "ダウンロード完了 (BuildID: ${current.buildId})"
                            )
                            showDownloadInfoDialog = true
                        }
                        else -> {
                            runtimeManager.markRuntimeReady()
                            depotSummaryText = "ダウンロードエラー: ${current.summaryOrError}\n" +
                                "途中まで保存されたデータは、再実行時に検証して不足分だけ再開します。"
                            runtimeStatus = runtimeManager.getStatus().copy(
                                message = "ダウンロードでエラーが発生しました（再実行で再開可能）"
                            )
                            showDownloadInfoDialog = true
                        }
                    }
                    DownloadService.clearFinished()
                }
            }
            DownloadState.Idle -> Unit
        }
    }

    val outputText = remember(options, selectedTab) {
        when (selectedTab) {
            ConfigTab.ENGINE -> OptimizationGenerator.generateEngineIni(options)
            ConfigTab.USER_SETTINGS -> OptimizationGenerator.generateGameUserSettingsIni(options)
            ConfigTab.LAUNCH -> OptimizationGenerator.generateLaunchScript(options)
        }
    }

    if (showDownloadInfoDialog) {
        val hasEnoughSpace = freeStorageGb >= 26.0
        AlertDialog(
            onDismissRequest = { showDownloadInfoDialog = false },
            title = { Text("ダウンロード結果（AppID: 1943950）") },
            text = {
                Text(
                    "Steam ライブラリで『Escape the Backrooms』の所有を確認しました。\n\n" +
                        "必要容量の目安: 約 25.5 GB\n" +
                        "端末の空き容量: %.1f GB (%s)\n\n".format(
                            freeStorageGb,
                            if (hasEnoughSpace) "十分" else "容量不足の可能性あり"
                        ) +
                        "保存先:\n${runtimeManager.getGameDirPath()}\n\n" +
                        (if (depotSummaryText.isNotBlank()) "取得・ダウンロード情報:\n$depotSummaryText\n\n" else "") +
                        "※ダウンロードはバックグラウンドで継続できます。完了・エラー時は通知します。アプリを最近使った項目から消すと停止します。途中まで保存されたデータは、再実行時に検証して不足分だけ再開します。"
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showDownloadInfoDialog = false
                        val intent = Intent(
                            Intent.ACTION_VIEW,
                            Uri.parse("https://store.steampowered.com/app/1943950/Escape_the_Backrooms/")
                        )
                        context.startActivity(intent)
                    }
                ) {
                    Text("Steam ページを開く")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDownloadInfoDialog = false }) {
                    Text("閉じる")
                }
            }
        )
    }

    if (showNotOwnedDialog) {
        AlertDialog(
            onDismissRequest = { showNotOwnedDialog = false },
            title = { Text("Steam に見つかりません") },
            text = {
                Text(
                    "Steam アカウント／ライブラリ内に『Escape the Backrooms』が見つかりませんでした。\n" +
                        "ゲームをダウンロードして遊ぶには、Steam ストアで購入してください。"
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showNotOwnedDialog = false
                        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(STEAM_STORE_URL))
                        context.startActivity(intent)
                    }
                ) {
                    Text("Steam で購入する")
                }
            },
            dismissButton = {
                TextButton(onClick = { showNotOwnedDialog = false }) {
                    Text("閉じる")
                }
            }
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .systemBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = "Escape the Poket",
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary
        )
        Text(
            text = "Pixel 9a (Tensor G4 / Mali-G715 / 空き RAM 約4GB) 向け\nWinlator / GameHub / Termux 不要の単体ランチャー",
            style = MaterialTheme.typography.bodySmall,
            color = Color(0xFFBDB69B)
        )

        // Steam account login card (username / password + Steam Guard)
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "Steam アカウントログイン",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = steamSession.statusMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (steamSession.state == SteamAuthState.LOGGED_IN) {
                        Color(0xFF8BE08B)
                    } else {
                        Color(0xFFBDB69B)
                    }
                )

                when (steamSession.state) {
                    SteamAuthState.LOGGED_OUT -> {
                        OutlinedTextField(
                            value = usernameInput,
                            onValueChange = {
                                usernameInput = it
                                authError = null
                            },
                            label = { Text("Steam ユーザー名") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = passwordInput,
                            onValueChange = {
                                passwordInput = it
                                authError = null
                            },
                            label = { Text("パスワード") },
                            singleLine = true,
                            visualTransformation = if (showPassword) {
                                VisualTransformation.None
                            } else {
                                PasswordVisualTransformation()
                            },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TextButton(onClick = { showPassword = !showPassword }) {
                                Text(if (showPassword) "パスワードを隠す" else "パスワードを表示")
                            }
                            Button(
                                onClick = {
                                    scope.launch {
                                        authError = null
                                        steamSession = steamSession.copy(
                                            state = SteamAuthState.CONNECTING,
                                            statusMessage = "Steam サーバーに接続中..."
                                        )
                                        val result = steamAuthManager.startLogin(
                                            usernameInput,
                                            passwordInput
                                        )
                                        result.onSuccess { session ->
                                            steamSession = session
                                            passwordInput = ""
                                            authError = null
                                        }.onFailure { err ->
                                            steamSession = SteamSession()
                                            authError = err.message
                                        }
                                    }
                                }
                            ) {
                                Text("ログイン")
                            }
                        }
                    }

                    SteamAuthState.CONNECTING -> {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }

                    SteamAuthState.AWAITING_STEAM_GUARD -> {
                        Text(
                            text = steamSession.pendingGuardHint,
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFFBDB69B)
                        )
                        if (steamSession.guardType == 2 || steamSession.guardType == 3) {
                            OutlinedTextField(
                                value = guardCodeInput,
                                onValueChange = {
                                    guardCodeInput = it
                                    authError = null
                                },
                                label = { Text("Steam ガードコード") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            OutlinedButton(
                                onClick = {
                                    steamSession = steamAuthManager.logout()
                                    guardCodeInput = ""
                                    authError = null
                                },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("キャンセル")
                            }
                            Button(
                                onClick = {
                                    scope.launch {
                                        val currentSession = steamSession
                                        val result = steamAuthManager.submitSteamGuard(
                                            currentSession,
                                            guardCodeInput
                                        )
                                        result.onSuccess { session ->
                                            steamSession = session
                                            guardCodeInput = ""
                                            authError = null
                                            Toast.makeText(
                                                context,
                                                "Steam にログインしました",
                                                Toast.LENGTH_SHORT
                                            ).show()
                                        }.onFailure { err ->
                                            authError = err.message
                                        }
                                    }
                                },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("認証する")
                            }
                        }
                    }

                    SteamAuthState.LOGGED_IN -> {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "アカウント連携中: ${steamSession.accountName}",
                                style = MaterialTheme.typography.bodyMedium
                            )
                            OutlinedButton(
                                onClick = {
                                    steamSession = steamAuthManager.logout()
                                    usernameInput = ""
                                    passwordInput = ""
                                    guardCodeInput = ""
                                    authError = null
                                }
                            ) {
                                Text("ログアウト")
                            }
                        }
                    }
                }

                authError?.let { msg ->
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFFFF8A80)
                    )
                }
            }
        }

        // Built-in standalone runtime & download section
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "内蔵ランタイム & Steam ダウンロード",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = runtimeStatus.message,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (runtimeStatus.state == RuntimeStepState.READY) {
                        Color(0xFF8BE08B)
                    } else {
                        Color(0xFFBDB69B)
                    }
                )
                if (runtimeStatus.state == RuntimeStepState.INSTALLING) {
                    LinearProgressIndicator(
                        progress = { runtimeStatus.progress },
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = {
                            if (runtimeStatus.state == RuntimeStepState.INSTALLING) return@Button
                            scope.launch {
                                runtimeStatus = runtimeStatus.copy(
                                    state = RuntimeStepState.INSTALLING,
                                    progress = 0.2f,
                                    message = "アプリ内ランタイム領域を初期化中..."
                                )
                                delay(300)
                                runtimeStatus = runtimeStatus.copy(
                                    progress = 0.6f,
                                    message = "Box64 / Wine / DXVK 最適化設定を適用中..."
                                )
                                runtimeManager.applyConfigs(options)
                                delay(300)
                                runtimeManager.markRuntimeReady()
                                runtimeStatus = runtimeManager.getStatus()
                                Toast.makeText(
                                    context,
                                    "内蔵ランタイムと設定を保存しました",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(
                            if (runtimeStatus.state == RuntimeStepState.READY) {
                                "設定を再適用"
                            } else {
                                "単体セットアップ"
                            }
                        )
                    }

                    OutlinedButton(
                        enabled = downloadState !is DownloadState.Running,
                        onClick = {
                            if (steamSession.state != SteamAuthState.LOGGED_IN) {
                                Toast.makeText(
                                    context,
                                    "先に Steam アカウントへログインしてください",
                                    Toast.LENGTH_SHORT
                                ).show()
                                return@OutlinedButton
                            }
                            if (downloadState is DownloadState.Running) {
                                return@OutlinedButton
                            }
                            if (Build.VERSION.SDK_INT >= 33 &&
                                ContextCompat.checkSelfPermission(
                                    context,
                                    Manifest.permission.POST_NOTIFICATIONS
                                ) != PackageManager.PERMISSION_GRANTED
                            ) {
                                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            }
                            scope.launch {
                              try {
                                runtimeStatus = runtimeStatus.copy(
                                    state = RuntimeStepState.INSTALLING,
                                    progress = 0.25f,
                                    message = "Steam ライブラリで所有状況を確認中..."
                                )
                                val result = steamAuthManager.checkGameOwnership()
                                result.onSuccess { owned ->
                                    if (owned) {
                                        runtimeManager.prepareGameDownload(
                                            steamId = steamSession.steamId,
                                            accountName = steamSession.accountName,
                                            options = options
                                        )
                                        runtimeStatus = runtimeStatus.copy(
                                            state = RuntimeStepState.INSTALLING,
                                            progress = 0.3f,
                                            message = "所有を確認！バックグラウンドでダウンロードを開始します..."
                                        )
                                        DownloadService.start(context)
                                        Toast.makeText(
                                            context,
                                            "バックグラウンドでダウンロードを開始しました",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    } else {
                                        runtimeStatus = runtimeManager.getStatus()
                                        showNotOwnedDialog = true
                                    }
                                }.onFailure { err ->
                                    runtimeStatus = runtimeManager.getStatus()
                                    Toast.makeText(
                                        context,
                                        err.message ?: "所有状況の確認に失敗しました",
                                        Toast.LENGTH_LONG
                                    ).show()
                                }
                              } catch (e: CancellationException) {
                                throw e
                              }
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("ダウンロード")
                    }
                }

                if (downloadState is DownloadState.Running) {
                    OutlinedButton(
                        onClick = { DownloadService.stop(context) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("ダウンロードをキャンセル")
                    }
                    Text(
                        text = "バックグラウンドでダウンロード中です。完了・エラー時は通知します（アプリを最近使った項目から消すと停止します）。充電しながらのダウンロードを推奨します。",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFFBDB69B)
                    )
                }
            }
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "パフォーマンスプリセット",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                PerformancePreset.entries.forEach { preset ->
                    FilterChip(
                        selected = options.preset == preset,
                        onClick = { options = options.copy(preset = preset) },
                        label = { Text(preset.label) },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                Text(
                    text = options.preset.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFFBDB69B)
                )
            }
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "ダウンロード速度",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                DownloadSpeed.entries.forEach { speed ->
                    FilterChip(
                        selected = downloadSpeed == speed,
                        onClick = {
                            downloadSpeed = speed
                            DownloadSpeedSetting.save(context, speed)
                        },
                        label = { Text(speed.label) },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                Text(
                    text = downloadSpeed.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFFBDB69B)
                )
            }
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "Steam / ランタイム設定",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                OptionToggle(
                    title = "Steam マルチプレイ (軽量フラグ)",
                    checked = options.steamMultiplayer,
                    onCheckedChange = { options = options.copy(steamMultiplayer = it) }
                )
                OptionToggle(
                    title = "Steam オーバーレイ無効化 (省メモリ)",
                    checked = options.disableSteamOverlay,
                    onCheckedChange = { options = options.copy(disableSteamOverlay = it) }
                )
                OptionToggle(
                    title = "DirectX 11 強制 (-dx11 / Mali 向け)",
                    checked = options.forceDx11,
                    onCheckedChange = { options = options.copy(forceDx11 = it) }
                )
                OptionToggle(
                    title = "近接ボイスチャット (PulseAudio 低遅延)",
                    checked = options.enableVoiceChat,
                    onCheckedChange = { options = options.copy(enableVoiceChat = it) }
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ConfigTab.entries.forEach { tab ->
                FilterChip(
                    selected = selectedTab == tab,
                    onClick = { selectedTab = tab },
                    label = { Text(tab.label, fontSize = 11.sp) }
                )
            }
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = Color(0xFF0E0D09)),
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = outputText,
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                lineHeight = 16.sp,
                color = Color(0xFFEAE3C2),
                modifier = Modifier.padding(12.dp)
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Button(
                onClick = { copyToClipboard(context, selectedTab.label, outputText) },
                modifier = Modifier.weight(1f)
            ) {
                Text("コピー")
            }
            OutlinedButton(
                onClick = { shareText(context, selectedTab.label, outputText) },
                modifier = Modifier.weight(1f)
            ) {
                Text("共有")
            }
        }

        Spacer(modifier = Modifier.height(8.dp))
    }
}

@Composable
private fun OptionToggle(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(text = title, style = MaterialTheme.typography.bodyMedium)
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

private fun copyToClipboard(context: Context, label: String, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
    Toast.makeText(context, "$label をコピーしました", Toast.LENGTH_SHORT).show()
}

private fun shareText(context: Context, title: String, text: String) {
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, title)
        putExtra(Intent.EXTRA_TEXT, text)
    }
    context.startActivity(Intent.createChooser(intent, "$title を共有"))
}
