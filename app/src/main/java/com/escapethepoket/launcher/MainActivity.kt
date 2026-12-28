package com.escapethepoket.launcher

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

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
    var options by remember { mutableStateOf(LaunchOptions()) }
    var selectedTab by remember { mutableStateOf(ConfigTab.ENGINE) }

    val outputText = remember(options, selectedTab) {
        when (selectedTab) {
            ConfigTab.ENGINE -> OptimizationGenerator.generateEngineIni(options)
            ConfigTab.USER_SETTINGS -> OptimizationGenerator.generateGameUserSettingsIni(options)
            ConfigTab.LAUNCH -> OptimizationGenerator.generateLaunchScript(options)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = "Escape the Poket",
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary
        )
        Text(
            text = "Pixel 9a (Tensor G4 / Mali-G715 / 空き RAM 約4GB) 向け\nEscape the Backrooms (Steam) 最適化・起動設定ランチャー",
            style = MaterialTheme.typography.bodySmall,
            color = Color(0xFFBDB69B)
        )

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
                onClick = {
                    copyToClipboard(context, selectedTab.label, outputText)
                },
                modifier = Modifier.weight(1f)
            ) {
                Text("コピー")
            }
            OutlinedButton(
                onClick = {
                    shareText(context, selectedTab.label, outputText)
                },
                modifier = Modifier.weight(1f)
            ) {
                Text("共有")
            }
        }

        Spacer(modifier = Modifier.height(16.dp))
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
