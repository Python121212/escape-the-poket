package com.escapethepoket.launcher

import `in`.dragonbra.javasteam.enums.EResult
import `in`.dragonbra.javasteam.steam.handlers.steamapps.PICSRequest
import `in`.dragonbra.javasteam.steam.handlers.steamapps.SteamApps
import `in`.dragonbra.javasteam.steam.handlers.steamapps.callback.PICSProductInfoCallback
import `in`.dragonbra.javasteam.steam.handlers.steamuser.LogOnDetails
import `in`.dragonbra.javasteam.steam.handlers.steamuser.SteamUser
import `in`.dragonbra.javasteam.steam.handlers.steamuser.callback.LoggedOnCallback
import `in`.dragonbra.javasteam.steam.steamclient.SteamClient
import `in`.dragonbra.javasteam.steam.steamclient.callbackmgr.CallbackManager
import `in`.dragonbra.javasteam.steam.steamclient.callbacks.ConnectedCallback
import `in`.dragonbra.javasteam.steam.steamclient.callbacks.DisconnectedCallback
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

data class DepotFetchResult(
    val appId: Int,
    val buildId: String,
    val depotIds: List<String>,
    val summary: String
)

class SteamContentDownloader {
    suspend fun fetchAppDepotInfo(
        appId: Int,
        username: String,
        refreshToken: String,
        targetDir: File,
        onProgress: (Float, String) -> Unit
    ): Result<DepotFetchResult> = withContext(Dispatchers.IO) {
        if (username.isBlank() || refreshToken.isBlank()) {
            return@withContext Result.failure(
                IllegalStateException("Steam セッションの refresh_token がありません。再ログインしてください。")
            )
        }

        val steamClient = SteamClient()
        val manager = CallbackManager(steamClient)
        val steamUser = steamClient.getHandler(SteamUser::class.java)
        val steamApps = steamClient.getHandler(SteamApps::class.java)

        var running = true
        var result: Result<DepotFetchResult>? = null

        manager.subscribe(ConnectedCallback::class.java) {
            onProgress(0.25f, "Steam CM サーバーに接続しました。トークンでログオン中...")
            steamUser?.logOn(
                LogOnDetails(
                    username = username,
                    accessToken = refreshToken,
                    shouldRememberPassword = true
                )
            )
        }

        manager.subscribe(DisconnectedCallback::class.java) {
            if (result == null) {
                result = Result.failure(IllegalStateException("Steam CM サーバーから切断されました。"))
            }
            running = false
        }

        manager.subscribe(LoggedOnCallback::class.java) { callback ->
            if (callback.result != EResult.OK) {
                result = Result.failure(
                    IllegalStateException("Steam CM ログオン失敗: ${callback.result}")
                )
                running = false
                steamClient.disconnect()
            } else {
                onProgress(0.55f, "Steam CM ログオン成功。AppID: $appId の Depot / Manifest 情報を取得中...")
                steamApps?.picsGetProductInfo(PICSRequest(appId), null)
            }
        }

        manager.subscribe(PICSProductInfoCallback::class.java) { callback ->
            val appInfo = callback.apps[appId]
            if (appInfo == null) {
                result = Result.failure(
                    IllegalStateException("AppID: $appId の ProductInfo を取得できませんでした。")
                )
            } else {
                // KeyValue.get() never returns null in JavaSteam 1.8.0:
                // a missing key yields the empty KeyValue.INVALID sentinel (name/value == null).
                val depotsNode = appInfo.keyValues["depots"]
                val branchesNode = depotsNode["branches"]
                val publicBranch = branchesNode["public"]
                val buildId = publicBranch["buildid"].value?.takeIf { it.isNotBlank() } ?: "unknown"
                val depotIds = depotsNode.children
                    .mapNotNull { it.name }
                    .filter { it.isNotEmpty() && it.all { ch -> ch.isDigit() } }

                targetDir.mkdirs()
                val infoFile = File(targetDir, "depot_info_$appId.txt")
                val summary = buildString {
                    appendLine("AppID: $appId")
                    appendLine("BuildID (public): $buildId")
                    appendLine("Depots: ${if (depotIds.isEmpty()) "なし" else depotIds.joinToString(", ")}")
                    appendLine("保存先: ${targetDir.absolutePath}")
                }
                infoFile.writeText(summary)

                onProgress(1f, "Depot / Manifest 情報の取得完了 (BuildID: $buildId)")
                result = Result.success(
                    DepotFetchResult(
                        appId = appId,
                        buildId = buildId,
                        depotIds = depotIds,
                        summary = summary.trim()
                    )
                )
            }
            running = false
            steamClient.disconnect()
        }

        try {
            onProgress(0.1f, "Steam CM サーバーへ接続中...")
            steamClient.connect()
            val deadline = System.currentTimeMillis() + 30_000L
            while (running && System.currentTimeMillis() < deadline) {
                manager.runWaitCallbacks(500L)
            }
            if (result == null) {
                steamClient.disconnect()
                result = Result.failure(IllegalStateException("Steam CM サーバー応答がタイムアウトしました。"))
            }
            result!!
        } catch (e: Exception) {
            try {
                steamClient.disconnect()
            } catch (_: Exception) {
            }
            Result.failure(
                IllegalStateException("JavaSteam 通信エラー: ${e.message ?: "不明なエラー"}")
            )
        }
    }
}
