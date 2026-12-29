package com.escapethepoket.launcher

enum class PerformancePreset(
    val label: String,
    val description: String,
    val width: Int,
    val height: Int,
    val texturePoolMb: Int,
    val screenPercentage: Int,
    val targetFps: Int,
    val viewDistanceScale: Float
) {
    ULTRA_LOW_60(
        label = "極限 60fps 狙い (480p / 4GB)",
        description = "Pixel 9a 空き RAM 約4GB 向け。画質を最小化してフレームレートを最優先。",
        width = 854,
        height = 480,
        texturePoolMb = 512,
        screenPercentage = 65,
        targetFps = 60,
        viewDistanceScale = 0.4f
    ),
    BALANCED_540P(
        label = "バランス (540p / 4GB)",
        description = "視認性とメモリ消費のバランス重視。マルチプレイ時の安定性寄り。",
        width = 960,
        height = 540,
        texturePoolMb = 640,
        screenPercentage = 75,
        targetFps = 45,
        viewDistanceScale = 0.55f
    ),
    STABLE_30(
        label = "安定 30fps (720p)",
        description = "重いマップでのクラッシュ回避を重視した設定。",
        width = 1280,
        height = 720,
        texturePoolMb = 768,
        screenPercentage = 60,
        targetFps = 30,
        viewDistanceScale = 0.5f
    )
}

/**
 * User-selectable depot download speed, mapped to how many chunks are
 * downloaded/decrypted/decompressed in parallel. More parallelism is
 * faster but uses more heap (each in-flight chunk holds compressed +
 * decompressed buffers) and drains more battery.
 */
enum class DownloadSpeed(
    val label: String,
    val description: String,
    val parallelChunks: Int
) {
    ULTRA_FAST(
        label = "超高速",
        description = "同時ダウンロード4件で最速。メモリ使用量が最も増えます（大きなチャンクでメモリ不足になる場合は「高速」へ）。",
        parallelChunks = 4
    ),
    FAST(
        label = "高速",
        description = "同時ダウンロード3件。速度とメモリ消費のバランス型。",
        parallelChunks = 3
    ),
    NORMAL(
        label = "普通",
        description = "同時ダウンロード2件（推奨）。安定性重視のデフォルト設定。",
        parallelChunks = 2
    ),
    SLOW(
        label = "おそい",
        description = "同時ダウンロード1件。発熱とバッテリー消費を最小限に抑えます。",
        parallelChunks = 1
    );

    companion object {
        fun fromName(name: String?): DownloadSpeed =
            entries.firstOrNull { it.name == name } ?: NORMAL
    }
}

data class LaunchOptions(
    val preset: PerformancePreset = PerformancePreset.ULTRA_LOW_60,
    val steamMultiplayer: Boolean = true,
    val disableSteamOverlay: Boolean = true,
    val forceDx11: Boolean = true,
    val enableVoiceChat: Boolean = true
)

object OptimizationGenerator {
    const val STEAM_APP_ID = "1943950"

    fun generateEngineIni(options: LaunchOptions): String {
        val p = options.preset
        return """
            [SystemSettings]
            ; Escape the Poket - Pixel 9a (Tensor G4 / Mali-G715 / ~4GB free RAM)
            r.Streaming.PoolSize=${p.texturePoolMb}
            r.Streaming.LimitPoolSizeToVRAM=1
            r.Streaming.FullyLoadUsedTextures=0
            r.ScreenPercentage=${p.screenPercentage}
            r.ViewDistanceScale=${p.viewDistanceScale}
            r.ShadowQuality=0
            r.Shadow.MaxResolution=256
            r.Shadow.CSM.MaxCascades=1
            r.Shadow.DistanceScale=0.25
            r.VolumetricFog=0
            r.Fog=1
            r.MotionBlurQuality=0
            r.BloomQuality=0
            r.DepthOfFieldQuality=0
            r.SSR.Quality=0
            r.AmbientOcclusionLevels=0
            r.PostProcessAAQuality=0
            r.MaxAnisotropy=1
            r.LensFlareQuality=0
            r.SceneColorFringeQuality=0
            r.DetailMode=0
            r.MaterialQualityLevel=0
            t.MaxFPS=${p.targetFps}
            r.VSync=0
            r.OneFrameThreadLag=1
            r.FinishCurrentFrame=0
            
            [/Script/Engine.RendererSettings]
            r.DefaultFeature.MotionBlur=False
            r.DefaultFeature.AmbientOcclusion=False
            r.DefaultFeature.Bloom=False
            r.DefaultFeature.AntiAliasing=0
        """.trimIndent()
    }

    fun generateGameUserSettingsIni(options: LaunchOptions): String {
        val p = options.preset
        return """
            [/Script/Engine.GameUserSettings]
            bUseVSync=False
            bUseDynamicResolution=True
            ResolutionSizeX=${p.width}
            ResolutionSizeY=${p.height}
            LastUserConfirmedResolutionSizeX=${p.width}
            LastUserConfirmedResolutionSizeY=${p.height}
            FullscreenMode=1
            LastConfirmedFullscreenMode=1
            FrameRateLimit=${p.targetFps}.000000
            
            [ScalabilityGroups]
            sg.ResolutionQuality=${p.screenPercentage}.000000
            sg.ViewDistanceQuality=0
            sg.AntiAliasingQuality=0
            sg.ShadowQuality=0
            sg.PostProcessQuality=0
            sg.TextureQuality=0
            sg.EffectsQuality=0
            sg.FoliageQuality=0
            sg.ShadingQuality=0
        """.trimIndent()
    }

    fun generateLaunchScript(options: LaunchOptions): String {
        val dxFlag = if (options.forceDx11) "-dx11" else ""
        val steamFlags = buildList {
            add("-silent")
            add("-no-browser")
            add("-nobigpicture")
            add("-nofriendsui")
            if (options.disableSteamOverlay) add("-no-overlay")
            add("-noreactlogin")
        }.joinToString(" ")

        val voiceNote = if (options.enableVoiceChat) {
            "export PULSE_LATENCY_MSEC=60"
        } else {
            "# Voice chat disabled"
        }

        val launchCmd = if (options.steamMultiplayer) {
            "wine steam.exe $steamFlags -applaunch $STEAM_APP_ID $dxFlag -windowed -ResX=${options.preset.width} -ResY=${options.preset.height}"
        } else {
            "wine Backrooms.exe $dxFlag -windowed -ResX=${options.preset.width} -ResY=${options.preset.height}"
        }

        return """
            #!/usr/bin/env bash
            # Escape the Poket - Pixel 9a (Mali-G715 / ~4GB free RAM) Launch Script
            set -euo pipefail
            
            # Box64 performance tuning for Tensor G4 (ARM64)
            export BOX64_DYNAREC=1
            export BOX64_DYNAREC_BIGBLOCK=1
            export BOX64_DYNAREC_SAFEFLAGS=1
            export BOX64_DYNAREC_FASTNAN=1
            export BOX64_DYNAREC_FASTROUND=1
            export BOX64_DYNAREC_X87DOUBLE=0
            export BOX64_LOG=0
            
            # DXVK / Vulkan settings for Mali-G715 (No Turnip)
            export DXVK_ASYNC=1
            export DXVK_STATE_CACHE=1
            export DXVK_HUD=fps
            export WINEESYNC=1
            export WINEFSYNC=0
            export WINEDEBUG=-all
            export STAGING_SHARED_MEMORY=1
            $voiceNote
            
            # Launch Escape the Backrooms (AppID: $STEAM_APP_ID)
            $launchCmd
        """.trimIndent()
    }
}
