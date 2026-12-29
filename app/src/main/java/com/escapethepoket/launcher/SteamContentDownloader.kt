package com.escapethepoket.launcher

import android.content.Context
import android.os.PowerManager
import com.github.luben.zstd.Zstd
import `in`.dragonbra.javasteam.enums.EResult
import `in`.dragonbra.javasteam.steam.cdn.Client as CdnClient
import `in`.dragonbra.javasteam.steam.cdn.DepotChunk
import `in`.dragonbra.javasteam.steam.cdn.Server
import `in`.dragonbra.javasteam.steam.handlers.steamapps.PICSRequest
import `in`.dragonbra.javasteam.steam.handlers.steamapps.SteamApps
import `in`.dragonbra.javasteam.steam.handlers.steamapps.callback.PICSProductInfoCallback
import `in`.dragonbra.javasteam.steam.handlers.steamcontent.SteamContent
import `in`.dragonbra.javasteam.steam.handlers.steamuser.LogOnDetails
import `in`.dragonbra.javasteam.steam.handlers.steamuser.SteamUser
import `in`.dragonbra.javasteam.steam.handlers.steamuser.callback.LoggedOnCallback
import `in`.dragonbra.javasteam.steam.steamclient.SteamClient
import `in`.dragonbra.javasteam.steam.steamclient.configuration.SteamConfiguration
import `in`.dragonbra.javasteam.steam.steamclient.callbackmgr.CallbackManager
import `in`.dragonbra.javasteam.steam.steamclient.callbacks.ConnectedCallback
import `in`.dragonbra.javasteam.steam.steamclient.callbacks.DisconnectedCallback
import `in`.dragonbra.javasteam.types.ChunkData
import `in`.dragonbra.javasteam.types.DepotManifest
import `in`.dragonbra.javasteam.types.KeyValue
import `in`.dragonbra.javasteam.util.Adler32
import `in`.dragonbra.javasteam.util.SteamKitWebRequestException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.RandomAccessFile
import java.net.UnknownHostException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

data class DepotFetchResult(
    val appId: Int,
    val buildId: String,
    val depotIds: List<String>,
    val summary: String
)

data class DepotDownloadResult(
    val appId: Int,
    val buildId: String,
    val depotSummaries: List<String>,
    val failedDepots: List<String>,
    val totalFiles: Int,
    val totalUncompressedBytes: Long,
    val totalCompressedBytes: Long,
    val summary: String
)

private data class DepotTarget(
    val depotId: Int,
    val manifestId: Long
)

private fun formatMb(bytes: Long): String = "%.1f MB".format(bytes / 1024.0 / 1024.0)

private fun describeThrowable(t: Throwable): String {
    // Walk the whole cause chain so the root cause (e.g. the SecurityException
    // wrapped inside an ExceptionInInitializerError) is visible in the UI dialog.
    return buildString {
        var current: Throwable? = t
        var depth = 0
        while (current != null && depth < 10) {
            if (depth > 0) append(" <- ")
            append(current.javaClass.simpleName)
            append(": ")
            append(current.message ?: "null")
            current = current.cause
            depth++
        }
    }
}

private fun writeDownloadErrorLog(targetDir: File, t: Throwable) {
    try {
        targetDir.mkdirs()
        File(targetDir, "download_error.txt").writeText(
            buildString {
                appendLine("Escape the Poket - download error")
                appendLine(describeThrowable(t))
                appendLine()
                appendLine(t.stackTraceToString())
            }
        )
    } catch (_: Throwable) {
    }
}

/**
 * Verifies that the bundled Zstd native library can actually be loaded and used
 * on this device before starting a multi-gigabyte download. Returns an error
 * description, or null when Zstd works.
 */
private fun selfTestZstd(): String? {
    return try {
        val payload = "EscapeThePoketZstdSelfTest".toByteArray(Charsets.UTF_8)
        val compressed = Zstd.compress(payload)
        val decompressed = ByteArray(payload.size)
        val read = Zstd.decompress(decompressed, compressed)
        if (read == payload.size.toLong() && decompressed.contentEquals(payload)) {
            null
        } else {
            "Zstd self-test mismatch (read=$read, expected=${payload.size})"
        }
    } catch (t: Throwable) {
        "Zstd native load/test failed: ${describeThrowable(t)}"
    }
}

class SteamContentDownloader(
    private val context: Context? = null
) {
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

        val steamClient = SteamClient(SteamHttp.newConfiguration())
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

    /**
     * Downloads the public (Windows) depots of [appId] from the Steam CDN into [targetDir].
     *
     * Flow: Steam CM logon (refresh token) -> CDN server list -> PICS app info
     * (depot manifest ids) -> per-depot decryption key + manifest request code ->
     * manifest download -> chunk download/decrypt/decompress/write.
     * Existing file content is validated per-chunk (Adler32), so re-running resumes
     * where a previous attempt stopped.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun downloadApp(
        appId: Int,
        username: String,
        refreshToken: String,
        targetDir: File,
        maxParallelChunks: Int = 2,
        onProgress: (Float, String) -> Unit
    ): Result<DepotDownloadResult> = withContext(Dispatchers.IO) {
        if (username.isBlank() || refreshToken.isBlank()) {
            return@withContext Result.failure(
                IllegalStateException("Steam セッションの refresh_token がありません。再ログインしてください。")
            )
        }
        val sessionScope: CoroutineScope = this

        val steamClient = SteamClient(SteamHttp.newConfiguration())
        val manager = CallbackManager(steamClient)
        val steamUser = steamClient.getHandler(SteamUser::class.java)
        val steamApps = steamClient.getHandler(SteamApps::class.java)
        val steamContent = steamClient.getHandler(SteamContent::class.java)
        if (steamUser == null || steamApps == null || steamContent == null) {
            return@withContext Result.failure(IllegalStateException("Steam ハンドラの初期化に失敗しました。"))
        }
        val steamAppsHandler: SteamApps = steamApps
        val steamContentHandler: SteamContent = steamContent

        val pumpRunning = AtomicBoolean(true)
        val logonDeferred = CompletableDeferred<Boolean>()
        val logonError = AtomicReference<String?>(null)

        manager.subscribe(ConnectedCallback::class.java) {
            try {
                steamUser?.logOn(
                    LogOnDetails(
                        username = username,
                        accessToken = refreshToken,
                        shouldRememberPassword = true
                    )
                )
            } catch (e: Throwable) {
                logonError.set(describeThrowable(e))
                if (!logonDeferred.isCompleted) logonDeferred.complete(false)
            }
        }
        manager.subscribe(DisconnectedCallback::class.java) {
            if (!logonDeferred.isCompleted) {
                logonError.set("Steam CM サーバーから切断されました")
                logonDeferred.complete(false)
            }
            pumpRunning.set(false)
        }
        manager.subscribe(LoggedOnCallback::class.java) { callback ->
            if (callback.result == EResult.OK) {
                if (!logonDeferred.isCompleted) logonDeferred.complete(true)
            } else {
                logonError.set("Steam CM ログオン失敗: ${callback.result}")
                if (!logonDeferred.isCompleted) logonDeferred.complete(false)
                pumpRunning.set(false)
            }
        }

        // Keep the CPU awake during a long download (released in finally).
        val wakeLock = try {
            val powerManager = context?.getSystemService(Context.POWER_SERVICE) as? PowerManager
            powerManager?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "EscapeThePoket:DepotDownload")?.apply {
                setReferenceCounted(false)
                acquire(12L * 60L * 60L * 1000L)
            }
        } catch (_: Exception) {
            null
        }

        var pumpJob: Job? = null
        var cdnClient: CdnClient? = null

        try {
            targetDir.mkdirs()

            // Fail fast (without crashing the app) if the Zstd native library
            // cannot be loaded on this device; depot chunks cannot be decoded without it.
            val zstdError = selfTestZstd()
            if (zstdError != null) {
                val failure = IllegalStateException(zstdError)
                writeDownloadErrorLog(targetDir, failure)
                return@withContext Result.failure(failure)
            }

            onProgress(0.05f, "Steam CM サーバーへ接続中...")
            cdnClient = CdnClient(steamClient)
            steamClient.connect()
            pumpJob = launch(SupervisorJob()) {
                try {
                    while (pumpRunning.get() && isActive) {
                        manager.runWaitCallbacks(200L)
                    }
                } catch (_: Throwable) {
                    pumpRunning.set(false)
                }
            }

            val loggedOn = withTimeoutOrNull(30_000L) { logonDeferred.await() } ?: false
            if (!loggedOn) {
                return@withContext Result.failure(
                    IllegalStateException(logonError.get() ?: "Steam CM ログオンがタイムアウトしました。")
                )
            }
            onProgress(0.12f, "Steam CM にログオンしました。CDN サーバーを取得中...")

            // --- CDN server list -------------------------------------------------
            val cellIdForServers: Int? = steamClient.configuration.cellID.takeIf { it > 0 }
            val allServers = withTimeoutOrNull(30_000L) {
                steamContentHandler.getServersForSteamPipe(
                    cellId = cellIdForServers,
                    maxNumServers = 25,
                    parentScope = sessionScope
                ).await()
            } ?: emptyList()
            val proxyServer = allServers.firstOrNull { it.useAsProxy }
            fun hostOf(server: Server): String = server.host ?: server.vHost ?: ""

            // Filter to usable SteamPipe servers and deduplicate entries that
            // point at the same host (dead hosts must not waste retry attempts).
            fun buildServerPool(all: List<Server>): List<Server> {
                var filtered = all
                    .filter { server ->
                        (server.allowedAppIds.isEmpty() || appId in server.allowedAppIds) &&
                            (server.type == "SteamCache" || server.type == "CDN")
                    }
                    .sortedBy { it.weightedLoad }
                if (filtered.isEmpty()) {
                    filtered = all.sortedBy { it.weightedLoad }
                }
                return filtered
                    .filter { hostOf(it).isNotBlank() }
                    .distinctBy { hostOf(it) }
            }

            var dedupedServers = buildServerPool(allServers)
            if (dedupedServers.isEmpty()) {
                return@withContext Result.failure(
                    IllegalStateException("Steam CDN サーバーを取得できませんでした。")
                )
            }

            // Hosts that failed DNS resolution are avoided for the rest of this
            // session; hosts that already served a request are preferred.
            val badHosts = ConcurrentHashMap.newKeySet<String>()
            val goodHosts = ConcurrentHashMap.newKeySet<String>()

            fun markBadHost(server: Server) {
                val h = hostOf(server)
                if (h.isNotBlank()) badHosts.add(h)
            }

            fun markGoodHost(server: Server) {
                val h = hostOf(server)
                if (h.isNotBlank()) goodHosts.add(h)
            }

            fun isDnsFailure(e: Throwable): Boolean {
                var t: Throwable? = e
                while (t != null) {
                    if (t is UnknownHostException) return true
                    t = t.cause
                }
                return false
            }

            val serverIndex = AtomicInteger(0)
            fun nextServer(): Server {
                val good = dedupedServers.filter { hostOf(it) in goodHosts }
                val pool = when {
                    good.isNotEmpty() -> good
                    else -> dedupedServers.filter { hostOf(it) !in badHosts }
                        .ifEmpty { dedupedServers }
                }
                val idx = serverIndex.getAndIncrement()
                return pool[((idx % pool.size) + pool.size) % pool.size]
            }

            // Chunk retry budget: enough attempts to walk past dead CDN hosts.
            val chunkMaxTries = maxOf(12, dedupedServers.size * 2)

            // If every server in the current pool is dead/overloaded, refetch
            // the SteamPipe server list (at most once a minute) and retry with
            // a fresh pool instead of failing the whole download.
            val serverRefreshMutex = Mutex()
            val lastServerRefreshAt = AtomicLong(0)
            suspend fun refreshServerPoolIfStale() {
                if (System.currentTimeMillis() - lastServerRefreshAt.get() < 60_000L) return
                if (!serverRefreshMutex.tryLock()) return
                try {
                    if (System.currentTimeMillis() - lastServerRefreshAt.get() < 60_000L) return
                    val fresh = withTimeoutOrNull(30_000L) {
                        steamContentHandler.getServersForSteamPipe(
                            cellId = cellIdForServers,
                            maxNumServers = 25,
                            parentScope = sessionScope
                        ).await()
                    } ?: return
                    val rebuilt = buildServerPool(fresh)
                    if (rebuilt.isNotEmpty()) {
                        dedupedServers = rebuilt
                        badHosts.clear()
                        lastServerRefreshAt.set(System.currentTimeMillis())
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Keep the current pool; chunk retries continue with it.
                } finally {
                    serverRefreshMutex.unlock()
                }
            }

            val authTokenCache = ConcurrentHashMap<Pair<Int, String>, String>()
            suspend fun fetchCdnAuthToken(depotId: Int, server: Server): String? {
                val host = hostOf(server)
                if (host.isBlank()) return null
                val key = depotId to host
                authTokenCache[key]?.let { return it }
                return try {
                    val cb = withTimeoutOrNull(20_000L) {
                        steamContentHandler.getCDNAuthToken(appId, depotId, host, sessionScope).await()
                    }
                    if (cb != null && cb.result == EResult.OK && cb.token.isNotBlank()) {
                        authTokenCache[key] = cb.token
                        cb.token
                    } else {
                        null
                    }
                } catch (_: Exception) {
                    null
                }
            }

            suspend fun downloadManifestWithRetries(
                target: DepotTarget,
                depotKey: ByteArray,
                manifestRequestCode: Long
            ): DepotManifest? {
                val client = cdnClient ?: return null
                var lastError: Throwable? = null
                var attempts = 0
                while (attempts < maxOf(10, dedupedServers.size)) {
                    ensureActive()
                    val server = nextServer()
                    var token = authTokenCache[target.depotId to hostOf(server)]
                    try {
                        val manifest = client.downloadManifest(
                            depotId = target.depotId,
                            manifestId = target.manifestId,
                            manifestRequestCode = manifestRequestCode.toULong(),
                            server = server,
                            depotKey = depotKey,
                            proxyServer = proxyServer,
                            cdnAuthToken = token
                        )
                        markGoodHost(server)
                        return manifest
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: SteamKitWebRequestException) {
                        lastError = e
                        if (isDnsFailure(e)) markBadHost(server)
                        if (e.statusCode == 403 && token == null) {
                            token = fetchCdnAuthToken(target.depotId, server)
                            if (token != null) {
                                try {
                                    val manifest = client.downloadManifest(
                                        depotId = target.depotId,
                                        manifestId = target.manifestId,
                                        manifestRequestCode = manifestRequestCode.toULong(),
                                        server = server,
                                        depotKey = depotKey,
                                        proxyServer = proxyServer,
                                        cdnAuthToken = token
                                    )
                                    markGoodHost(server)
                                    return manifest
                                } catch (e2: CancellationException) {
                                    throw e2
                                } catch (e2: Throwable) {
                                    lastError = e2
                                    if (isDnsFailure(e2)) markBadHost(server)
                                }
                            }
                        }
                    } catch (e: Throwable) {
                        lastError = e
                        if (isDnsFailure(e)) markBadHost(server)
                    }
                    attempts++
                }
                throw IllegalStateException(
                    "Manifest 取得失敗 (Depot ${target.depotId}): ${lastError?.let { describeThrowable(it) } ?: "不明なエラー"}"
                )
            }

            // --- App info (PICS) ---------------------------------------------------
            onProgress(0.16f, "AppID: $appId の Depot 情報を取得中...")
            var appAccessToken = 0L
            try {
                val tokensCb = withTimeoutOrNull(20_000L) {
                    steamAppsHandler.picsGetAccessTokens(appId).await()
                }
                appAccessToken = tokensCb?.appTokens?.get(appId) ?: 0L
            } catch (_: Exception) {
            }

            val picsRequest = PICSRequest(appId)
            if (appAccessToken != 0L) {
                picsRequest.accessToken = appAccessToken
            }
            val picsResult = withTimeoutOrNull(30_000L) {
                steamAppsHandler.picsGetProductInfo(picsRequest).await()
            } ?: return@withContext Result.failure(
                IllegalStateException("PICS AppInfo の取得がタイムアウトしました。")
            )
            val appKv: KeyValue = picsResult.results.firstNotNullOfOrNull { it.apps[appId]?.keyValues }
                ?: return@withContext Result.failure(
                    IllegalStateException("AppID: $appId の AppInfo を取得できませんでした。")
                )

            val depotsNode = appKv["depots"]
            val buildId = depotsNode["branches"]["public"]["buildid"].value
                ?.takeIf { it.isNotBlank() } ?: "unknown"

            // --- Select public Windows depots --------------------------------------
            val targets = mutableListOf<DepotTarget>()
            val skippedDepots = mutableListOf<String>()
            for (child in depotsNode.children) {
                val depotId = child.name?.toIntOrNull() ?: continue
                val gid = child["manifests"]["public"]["gid"].value?.toLongOrNull()
                if (gid == null) {
                    skippedDepots.add("$depotId (manifest なし)")
                    continue
                }
                val config = child["config"]
                if (config != KeyValue.INVALID) {
                    val osList = config["oslist"].value
                    if (!osList.isNullOrBlank()) {
                        val oses = osList.split(",").map { it.trim().lowercase() }
                        if ("windows" !in oses) {
                            skippedDepots.add("$depotId (os: $osList)")
                            continue
                        }
                    }
                    val osArch = config["osarch"].value
                    if (!osArch.isNullOrBlank() && osArch != "64") {
                        skippedDepots.add("$depotId (arch: $osArch)")
                        continue
                    }
                    val language = config["language"].value
                    if (!language.isNullOrBlank() && !language.equals("english", ignoreCase = true)) {
                        skippedDepots.add("$depotId (language: $language)")
                        continue
                    }
                }
                targets.add(DepotTarget(depotId, gid))
            }
            if (targets.isEmpty()) {
                return@withContext Result.failure(
                    IllegalStateException(
                        "ダウンロード可能な Windows Depot が見つかりませんでした。スキップ: ${skippedDepots.joinToString(", ")}"
                    )
                )
            }

            // --- Depot keys + manifests ---------------------------------------------
            onProgress(0.2f, "Depot ${targets.size} 件の Manifest を取得中...")
            val depotManifests = mutableListOf<Pair<DepotTarget, DepotManifest>>()
            val depotKeys = mutableMapOf<Int, ByteArray>()
            val failedDepots = mutableListOf<String>()
            val depotSummaries = mutableListOf<String>()

            for (target in targets) {
                ensureActive()
                val keyCb = withTimeoutOrNull(20_000L) {
                    steamAppsHandler.getDepotDecryptionKey(target.depotId, appId).await()
                }
                if (keyCb == null || keyCb.result != EResult.OK || keyCb.depotKey.size != 32) {
                    failedDepots.add("${target.depotId} (depot key 取得失敗: ${keyCb?.result})")
                    continue
                }
                val depotKey = keyCb.depotKey

                val requestCode = try {
                    withTimeoutOrNull(20_000L) {
                        steamContentHandler.getManifestRequestCode(
                            depotId = target.depotId,
                            appId = appId,
                            manifestId = target.manifestId,
                            branch = "public",
                            branchPasswordHash = null,
                            parentScope = sessionScope
                        ).await()
                    } ?: 0L
                } catch (_: Exception) {
                    0L
                }

                val manifest = try {
                    downloadManifestWithRetries(target, depotKey, requestCode)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failedDepots.add("${target.depotId} (${e.message})")
                    null
                } ?: continue

                depotManifests.add(target to manifest)
                depotKeys[target.depotId] = depotKey
                val depotUncompressed = manifest.files.sumOf { it.totalSize }
                val depotCompressed = manifest.files.sumOf { file ->
                    file.chunks.sumOf { it.compressedLength.toLong() }
                }
                depotSummaries.add(
                    "Depot ${target.depotId}: ${manifest.files.size} ファイル / ${formatMb(depotUncompressed)}"
                )
            }

            if (depotManifests.isEmpty()) {
                return@withContext Result.failure(
                    IllegalStateException(
                        "全ての Depot で Manifest 取得に失敗しました: ${failedDepots.joinToString("; ")}"
                    )
                )
            }

            val totalUncompressed = depotManifests.sumOf { (_, manifest) ->
                manifest.files.sumOf { it.totalSize }
            }
            val totalCompressed = depotManifests.sumOf { (_, manifest) ->
                manifest.files.sumOf { file -> file.chunks.sumOf { it.compressedLength.toLong() } }
            }
            val totalFiles = depotManifests.sumOf { (_, manifest) -> manifest.files.size }
            onProgress(
                0.22f,
                "ダウンロード開始: ${depotManifests.size} Depot / ${formatMb(totalUncompressed)}（圧縮 ${formatMb(totalCompressed)}）"
            )

            val downloadedCompressed = AtomicLong(0L)
            val completedUncompressed = AtomicLong(0L)
            val completedFiles = AtomicInteger(0)
            val lastProgressMs = AtomicLong(0L)

            fun reportProgress(force: Boolean = false) {
                val now = System.currentTimeMillis()
                val last = lastProgressMs.get()
                if (!force && now - last < 500L) return
                if (!lastProgressMs.compareAndSet(last, now)) return
                val downloaded = downloadedCompressed.get()
                val fraction = if (totalCompressed > 0L) {
                    (downloaded.toFloat() / totalCompressed.toFloat()).coerceIn(0f, 1f)
                } else if (totalUncompressed > 0L) {
                    (completedUncompressed.get().toFloat() / totalUncompressed.toFloat()).coerceIn(0f, 1f)
                } else {
                    0f
                }
                onProgress(
                    (0.22f + 0.76f * fraction).coerceIn(0f, 0.99f),
                    "ダウンロード中: ${formatMb(downloaded)} / ${formatMb(totalCompressed)}（展開後 ${formatMb(completedUncompressed.get())} / ${formatMb(totalUncompressed)}）"
                )
            }

            // Chunks in flight come from the user's DownloadSpeed setting
            // (超高速=4 / 高速=3 / 普通=2 / おそい=1). Each in-flight chunk holds
            // compressed + decompressed buffers (up to ~8MB apiece), so more
            // parallelism trades heap headroom and battery for speed.
            val semaphore = Semaphore(maxParallelChunks.coerceIn(1, 8))
            val canonicalTargetDir = targetDir.canonicalPath
            var grandFilesCompleted = 0

            // --- Download files per depot -------------------------------------------
            for ((target, manifest) in depotManifests) {
                ensureActive()
                val depotKey = depotKeys[target.depotId] ?: continue
                val client = cdnClient ?: continue

                // Directories first
                for (file in manifest.files) {
                    if (file.chunks.isEmpty() && file.linkTarget.isNullOrBlank()) {
                        val rel = file.fileName.replace('\\', '/').trim('/')
                        if (rel.isNotEmpty()) {
                            File(targetDir, rel).mkdirs()
                        }
                    }
                }

                for (file in manifest.files) {
                    ensureActive()
                    if (file.chunks.isEmpty()) {
                        // Symlink entries (best effort)
                        val linkTarget = file.linkTarget
                        if (!linkTarget.isNullOrBlank()) {
                            val rel = file.fileName.replace('\\', '/').trim('/')
                            val dest = File(targetDir, rel)
                            if (!dest.exists()) {
                                try {
                                    dest.parentFile?.mkdirs()
                                    android.system.Os.symlink(linkTarget, dest.absolutePath)
                                } catch (_: Exception) {
                                }
                            }
                        }
                        grandFilesCompleted++
                        completedFiles.incrementAndGet()
                        continue
                    }

                    val rel = file.fileName.replace('\\', '/').trim('/')
                    val dest = File(targetDir, rel)
                    if (!dest.canonicalPath.startsWith(canonicalTargetDir + File.separator)) {
                        failedDepots.add("${target.depotId}: 不正なパス $rel")
                        continue
                    }
                    dest.parentFile?.mkdirs()

                    val preExistingLength = if (dest.exists()) dest.length() else 0L
                    val raf = RandomAccessFile(dest, "rw")
                    try {
                        if (raf.length() != file.totalSize) {
                            raf.setLength(file.totalSize)
                        }

                        // Resume: keep chunks whose existing content already validates.
                        val needed = mutableListOf<ChunkData>()
                        for (chunk in file.chunks) {
                            var valid = false
                            if (preExistingLength > 0 && chunk.uncompressedLength > 0) {
                                try {
                                    val existing = ByteArray(chunk.uncompressedLength)
                                    raf.seek(chunk.offset)
                                    raf.readFully(existing)
                                    valid = Adler32.calculate(existing) == chunk.checksum
                                } catch (_: Exception) {
                                    valid = false
                                }
                            }
                            if (valid) {
                                downloadedCompressed.addAndGet(chunk.compressedLength.toLong())
                                completedUncompressed.addAndGet(chunk.uncompressedLength.toLong())
                            } else {
                                needed.add(chunk)
                            }
                        }

                        if (needed.isNotEmpty()) {
                            val writeLock = Any()
                            coroutineScope {
                                needed.map { chunk ->
                                    async {
                                        semaphore.withPermit {
                                            ensureActive()
                                            val encrypted = ByteArray(chunk.compressedLength)
                                            var downloadedBytes = 0
                                            var chunkError: Throwable? = null
                                            var tries = 0
                                            var refreshedForChunk = false
                                            while (downloadedBytes <= 0 && tries < chunkMaxTries) {
                                                ensureActive()
                                                val server = nextServer()
                                                var token = authTokenCache[target.depotId to hostOf(server)]
                                                try {
                                                    downloadedBytes = client.downloadDepotChunk(
                                                        depotId = target.depotId,
                                                        chunk = chunk,
                                                        server = server,
                                                        destination = encrypted,
                                                        depotKey = depotKey,
                                                        proxyServer = proxyServer,
                                                        cdnAuthToken = token
                                                    )
                                                    markGoodHost(server)
                                                } catch (e: CancellationException) {
                                                    throw e
                                                } catch (e: SteamKitWebRequestException) {
                                                    chunkError = e
                                                    if (isDnsFailure(e)) markBadHost(server)
                                                    if (e.statusCode == 403 && token == null) {
                                                        token = fetchCdnAuthToken(target.depotId, server)
                                                        if (token != null) {
                                                            try {
                                                                downloadedBytes = client.downloadDepotChunk(
                                                                    depotId = target.depotId,
                                                                    chunk = chunk,
                                                                    server = server,
                                                                    destination = encrypted,
                                                                    depotKey = depotKey,
                                                                    proxyServer = proxyServer,
                                                                    cdnAuthToken = token
                                                                )
                                                                markGoodHost(server)
                                                            } catch (e2: CancellationException) {
                                                                throw e2
                                                            } catch (e2: Throwable) {
                                                                chunkError = e2
                                                                if (isDnsFailure(e2)) markBadHost(server)
                                                            }
                                                        }
                                                    }
                                                } catch (e: Throwable) {
                                                    chunkError = e
                                                    if (isDnsFailure(e)) markBadHost(server)
                                                }
                                                tries++
                                                if (downloadedBytes <= 0 && tries >= chunkMaxTries && !refreshedForChunk) {
                                                    // Whole pool may be dead: refresh it once and retry.
                                                    refreshedForChunk = true
                                                    refreshServerPoolIfStale()
                                                    tries = 0
                                                }
                                            }
                                            if (downloadedBytes <= 0) {
                                                throw IllegalStateException(
                                                    "チャンク取得失敗 (Depot ${target.depotId} / $rel): ${chunkError?.let { describeThrowable(it) } ?: "不明なエラー"}"
                                                )
                                            }

                                            val decompressed = ByteArray(chunk.uncompressedLength)
                                            val written = try {
                                                DepotChunk.process(chunk, encrypted, decompressed, depotKey)
                                            } catch (e: CancellationException) {
                                                throw e
                                            } catch (e: Throwable) {
                                                // DepotChunk.process can surface LinkageErrors
                                                // (e.g. Zstd native load failures) which are not
                                                // Exceptions; convert them so the app does not crash.
                                                throw IllegalStateException(
                                                    "チャンク展開エラー (Depot ${target.depotId} / $rel): ${describeThrowable(e)}",
                                                    e
                                                )
                                            }
                                            synchronized(writeLock) {
                                                raf.seek(chunk.offset)
                                                raf.write(decompressed, 0, written)
                                            }
                                            downloadedCompressed.addAndGet(chunk.compressedLength.toLong())
                                            completedUncompressed.addAndGet(written.toLong())
                                            reportProgress()
                                        }
                                    }
                                }.awaitAll()
                            }
                        }
                    } finally {
                        raf.close()
                    }

                    // Verify whole-file SHA-1 when the manifest carries one.
                    if (file.fileHash.isNotEmpty()) {
                        try {
                            val digest = MessageDigest.getInstance("SHA-1")
                            dest.inputStream().use { input ->
                                val buf = ByteArray(1024 * 1024)
                                while (true) {
                                    val n = input.read(buf)
                                    if (n == -1) break
                                    digest.update(buf, 0, n)
                                }
                            }
                            if (!digest.digest().contentEquals(file.fileHash)) {
                                failedDepots.add("${target.depotId}: SHA-1 不一致 $rel")
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                        }
                    }
                    try {
                        dest.setExecutable(true)
                    } catch (_: Exception) {
                    }
                    grandFilesCompleted++
                    completedFiles.incrementAndGet()
                    reportProgress(force = true)
                }
            }

            val summary = buildString {
                appendLine("AppID: $appId / BuildID (public): $buildId")
                appendLine("保存先: ${targetDir.absolutePath}")
                appendLine("完了ファイル: $grandFilesCompleted / $totalFiles")
                appendLine("展開後サイズ: ${formatMb(totalUncompressed)} / 圧縮サイズ: ${formatMb(totalCompressed)}")
                depotSummaries.forEach { appendLine(it) }
                if (skippedDepots.isNotEmpty()) {
                    appendLine("スキップした Depot: ${skippedDepots.joinToString(", ")}")
                }
                if (failedDepots.isNotEmpty()) {
                    appendLine("失敗・警告: ${failedDepots.joinToString("; ")}")
                }
                appendLine("ゲーム本体の保存が完了しました。再実行すると検証して不足分だけ再ダウンロードします。")
            }

            onProgress(1f, "ダウンロード完了 (BuildID: $buildId)")
            Result.success(
                DepotDownloadResult(
                    appId = appId,
                    buildId = buildId,
                    depotSummaries = depotSummaries,
                    failedDepots = failedDepots,
                    totalFiles = grandFilesCompleted,
                    totalUncompressedBytes = totalUncompressed,
                    totalCompressedBytes = totalCompressed,
                    summary = summary.trim()
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // Catch Throwable (not just Exception) so LinkageErrors from native
            // library loading etc. are reported in the UI instead of crashing.
            writeDownloadErrorLog(targetDir, e)
            Result.failure(
                IllegalStateException("Depot ダウンロードエラー: ${describeThrowable(e)}")
            )
        } finally {
            pumpRunning.set(false)
            pumpJob?.cancel()
            try {
                cdnClient?.close()
            } catch (_: Throwable) {
            }
            try {
                steamClient.disconnect()
            } catch (_: Throwable) {
            }
            try {
                if (wakeLock?.isHeld == true) {
                    wakeLock.release()
                }
            } catch (_: Throwable) {
            }
        }
    }
}
