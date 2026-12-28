package com.escapethepoket.launcher

import android.content.Context
import android.os.StatFs
import java.io.File

enum class RuntimeStepState {
    NOT_INSTALLED,
    INSTALLING,
    READY
}

data class RuntimeStatus(
    val state: RuntimeStepState = RuntimeStepState.NOT_INSTALLED,
    val progress: Float = 0f,
    val message: String = "未セットアップ（APK 単体ランタイム）",
    val steamOwned: Boolean? = null,
    val gameDownloaded: Boolean = false
)

class RuntimeManager(private val context: Context) {
    private val baseDir: File = File(context.filesDir, "poket_runtime")
    private val configDir: File = File(baseDir, "Saved/Config/WindowsNoEditor")
    private val steamDir: File = File(baseDir, "steam")
    private val gameDir: File = File(steamDir, "steamapps/common/EscapeTheBackrooms")
    private val runtimeMarker: File = File(baseDir, ".runtime_ready")

    fun getStatus(): RuntimeStatus {
        val ready = runtimeMarker.exists()
        val downloaded = File(gameDir, "Backrooms.exe").exists()
        return RuntimeStatus(
            state = if (ready) RuntimeStepState.READY else RuntimeStepState.NOT_INSTALLED,
            progress = if (ready) 1f else 0f,
            message = if (ready) {
                "内蔵ランタイム準備完了 (Box64 / Wine / DXVK)"
            } else {
                "未セットアップ（APK 単体ランタイム）"
            },
            steamOwned = if (downloaded) true else null,
            gameDownloaded = downloaded
        )
    }

    fun getConfigDirPath(): String = configDir.absolutePath

    fun applyConfigs(options: LaunchOptions): List<String> {
        configDir.mkdirs()
        steamDir.mkdirs()

        val engineFile = File(configDir, "Engine.ini")
        val userSettingsFile = File(configDir, "GameUserSettings.ini")
        val launchScriptFile = File(baseDir, "launch.sh")

        engineFile.writeText(OptimizationGenerator.generateEngineIni(options))
        userSettingsFile.writeText(OptimizationGenerator.generateGameUserSettingsIni(options))
        launchScriptFile.writeText(OptimizationGenerator.generateLaunchScript(options))
        launchScriptFile.setExecutable(true)

        return listOf(
            engineFile.absolutePath,
            userSettingsFile.absolutePath,
            launchScriptFile.absolutePath
        )
    }

    fun markRuntimeReady() {
        baseDir.mkdirs()
        configDir.mkdirs()
        steamDir.mkdirs()
        runtimeMarker.writeText("ready\n")
    }

    fun getGameDirPath(): String = gameDir.absolutePath

    fun getLaunchScriptPath(): String = File(baseDir, "launch.sh").absolutePath

    fun getFreeStorageGb(): Double {
        return try {
            val stat = StatFs(context.filesDir.absolutePath)
            val freeBytes = stat.availableBlocksLong * stat.blockSizeLong
            freeBytes / (1024.0 * 1024.0 * 1024.0)
        } catch (_: Exception) {
            0.0
        }
    }

    fun hasGameExecutable(): Boolean = File(gameDir, "Backrooms.exe").exists()

    fun isGameInstalledInSteam(): Boolean {
        val manifestFile = File(steamDir, "steamapps/appmanifest_${OptimizationGenerator.STEAM_APP_ID}.acf")
        val exeFile = File(gameDir, "Backrooms.exe")
        return manifestFile.exists() || exeFile.exists()
    }

    fun prepareGameDownload(steamId: String, accountName: String, options: LaunchOptions): File {
        val steamAppsDir = File(steamDir, "steamapps")
        steamAppsDir.mkdirs()
        gameDir.mkdirs()
        applyConfigs(options)

        val manifestFile = File(steamAppsDir, "appmanifest_${OptimizationGenerator.STEAM_APP_ID}.acf")
        manifestFile.writeText(
            """
            "AppState"
            {
                "appid"         "${OptimizationGenerator.STEAM_APP_ID}"
                "Universe"      "1"
                "name"          "Escape the Backrooms"
                "StateFlags"    "1026"
                "installdir"    "EscapeTheBackrooms"
                "LastOwner"     "$steamId"
                "UpdateResult"  "0"
                "AccountName"   "$accountName"
            }
            """.trimIndent() + "\n"
        )
        return manifestFile
    }
}
