package com.escapethepoket.launcher

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.math.BigInteger
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.KeyFactory
import java.security.spec.RSAPublicKeySpec
import javax.crypto.Cipher

enum class SteamAuthState {
    LOGGED_OUT,
    CONNECTING,
    AWAITING_STEAM_GUARD,
    LOGGED_IN
}

data class SteamSession(
    val state: SteamAuthState = SteamAuthState.LOGGED_OUT,
    val accountName: String = "",
    val steamId: String = "",
    val statusMessage: String = "未ログイン",
    val pendingGuardHint: String = "",
    val clientId: String = "",
    val requestId: String = "",
    val guardType: Int = 0
)

class SteamAuthManager(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("steam_auth_prefs", Context.MODE_PRIVATE)

    fun loadSession(): SteamSession {
        val loggedIn = prefs.getBoolean(KEY_LOGGED_IN, false)
        val account = prefs.getString(KEY_ACCOUNT_NAME, "").orEmpty()
        val steamId = prefs.getString(KEY_STEAM_ID, "").orEmpty()
        return if (loggedIn && account.isNotBlank() && steamId.isNotBlank()) {
            SteamSession(
                state = SteamAuthState.LOGGED_IN,
                accountName = account,
                steamId = steamId,
                statusMessage = "ログイン済み: $account ($steamId)"
            )
        } else {
            SteamSession()
        }
    }

    suspend fun startLogin(username: String, password: String): Result<SteamSession> =
        withContext(Dispatchers.IO) {
            val trimmedUser = username.trim()
            if (trimmedUser.isBlank()) {
                return@withContext Result.failure(IllegalArgumentException("ユーザー名を入力してください"))
            }
            if (password.isBlank()) {
                return@withContext Result.failure(IllegalArgumentException("パスワードを入力してください"))
            }

            try {
                // 1. Get Steam RSA public key for password encryption
                val keyUrl = "$STEAM_API_BASE/IAuthenticationService/GetPasswordRSAPublicKey/v1/" +
                    "?account_name=${urlEncode(trimmedUser)}"
                val keyResp = httpGet(keyUrl)
                val keyJson = JSONObject(keyResp).getJSONObject("response")
                val modulusHex = keyJson.getString("publickey_mod")
                val exponentHex = keyJson.getString("publickey_exp")
                val timestamp = keyJson.getString("timestamp")

                // 2. Encrypt password with Steam RSA public key (PKCS1)
                val encryptedPassword = encryptPasswordRsa(password, modulusHex, exponentHex)

                // 3. Call BeginAuthSessionViaCredentials
                val beginUrl = "$STEAM_API_BASE/IAuthenticationService/BeginAuthSessionViaCredentials/v1/"
                val formBody = buildFormBody(
                    mapOf(
                        "account_name" to trimmedUser,
                        "encrypted_password" to encryptedPassword,
                        "encryption_timestamp" to timestamp,
                        "remember_login" to "true",
                        "platform_type" to "1",
                        "persistence" to "1",
                        "website_id" to "Client",
                        "device_friendly_name" to "Escape the Poket (Pixel 9a)"
                    )
                )
                val beginResp = httpPostForm(beginUrl, formBody)
                val beginJson = JSONObject(beginResp).getJSONObject("response")

                val clientId = beginJson.optString("client_id", "")
                val requestId = beginJson.optString("request_id", "")
                val steamId = beginJson.optString("steamid", "")

                if (clientId.isBlank() || requestId.isBlank()) {
                    return@withContext Result.failure(
                        IllegalStateException("Steam 認証に失敗しました。ユーザー名とパスワードを確認してください。")
                    )
                }

                // Determine confirmation type (2 = Email code, 3 = Mobile TOTP, 4 = Device confirm)
                val confirmations = beginJson.optJSONArray("allowed_confirmations")
                var guardType = 0
                var guardHint = "Steam ガードのコードを入力してください"
                if (confirmations != null && confirmations.length() > 0) {
                    val first = confirmations.getJSONObject(0)
                    guardType = first.optInt("confirmation_type", 0)
                    guardHint = when (guardType) {
                        2 -> "メールに届いた Steam ガードコードを入力してください"
                        3 -> "Steam モバイル認証アプリのコードを入力してください"
                        4 -> "Steam モバイルアプリでログイン承認後、「認証する」を押してください"
                        else -> "Steam ガードの確認を完了してください"
                    }
                }

                Result.success(
                    SteamSession(
                        state = SteamAuthState.AWAITING_STEAM_GUARD,
                        accountName = trimmedUser,
                        steamId = steamId,
                        statusMessage = "Steam ガード確認待ち ($trimmedUser)",
                        pendingGuardHint = guardHint,
                        clientId = clientId,
                        requestId = requestId,
                        guardType = guardType
                    )
                )
            } catch (e: Exception) {
                Result.failure(
                    IllegalStateException("Steam サーバー通信エラー: ${e.message ?: "不明なエラー"}")
                )
            }
        }

    suspend fun submitSteamGuard(
        session: SteamSession,
        guardCode: String
    ): Result<SteamSession> = withContext(Dispatchers.IO) {
        try {
            // If type is 2 (email) or 3 (TOTP), send code to Steam
            if (session.guardType == 2 || session.guardType == 3) {
                val trimmedCode = guardCode.trim().uppercase()
                if (trimmedCode.length < 5) {
                    return@withContext Result.failure(
                        IllegalArgumentException("Steam ガードコードは5文字以上で入力してください")
                    )
                }
                val updateUrl = "$STEAM_API_BASE/IAuthenticationService/UpdateAuthSessionWithSteamGuardCode/v1/"
                val updateBody = buildFormBody(
                    mapOf(
                        "client_id" to session.clientId,
                        "steamid" to session.steamId,
                        "code" to trimmedCode,
                        "code_type" to session.guardType.toString()
                    )
                )
                httpPostForm(updateUrl, updateBody)
            }

            // Poll for access_token / refresh_token
            val pollUrl = "$STEAM_API_BASE/IAuthenticationService/PollAuthSessionStatus/v1/"
            val pollBody = buildFormBody(
                mapOf(
                    "client_id" to session.clientId,
                    "request_id" to session.requestId
                )
            )
            val pollResp = httpPostForm(pollUrl, pollBody)
            val pollJson = JSONObject(pollResp).getJSONObject("response")
            val refreshToken = pollJson.optString("refresh_token", "")
            val accessToken = pollJson.optString("access_token", "")
            val accountName = pollJson.optString("account_name", session.accountName)

            if (refreshToken.isBlank() && accessToken.isBlank()) {
                return@withContext Result.failure(
                    IllegalStateException("まだ承認が完了していません。コードまたはモバイル承認を確認してください。")
                )
            }

            prefs.edit()
                .putBoolean(KEY_LOGGED_IN, true)
                .putString(KEY_ACCOUNT_NAME, accountName)
                .putString(KEY_STEAM_ID, session.steamId)
                .putString(KEY_REFRESH_TOKEN, refreshToken)
                .putString(KEY_ACCESS_TOKEN, accessToken)
                .apply()

            Result.success(
                SteamSession(
                    state = SteamAuthState.LOGGED_IN,
                    accountName = accountName,
                    steamId = session.steamId,
                    statusMessage = "ログイン済み: $accountName (${session.steamId})"
                )
            )
        } catch (e: Exception) {
            Result.failure(
                IllegalStateException("Steam ガード認証エラー: ${e.message ?: "不明なエラー"}")
            )
        }
    }

    fun logout(): SteamSession {
        prefs.edit().clear().apply()
        return SteamSession()
    }

    fun getAccessToken(): String = prefs.getString(KEY_ACCESS_TOKEN, "").orEmpty()

    fun getRefreshToken(): String = prefs.getString(KEY_REFRESH_TOKEN, "").orEmpty()

    fun getSteamId(): String = prefs.getString(KEY_STEAM_ID, "").orEmpty()

    suspend fun checkGameOwnership(
        appId: String = OptimizationGenerator.STEAM_APP_ID
    ): Result<Boolean> = withContext(Dispatchers.IO) {
        val accessToken = getAccessToken()
        val steamId = getSteamId()
        if (accessToken.isBlank() || steamId.isBlank()) {
            return@withContext Result.failure(
                IllegalStateException("Steam セッションが無効です。再ログインしてください。")
            )
        }
        try {
            val url = "$STEAM_API_BASE/IPlayerService/GetOwnedGames/v1/" +
                "?access_token=${urlEncode(accessToken)}" +
                "&steamid=${urlEncode(steamId)}" +
                "&include_appinfo=true" +
                "&include_played_free_games=true"
            val resp = httpGet(url)
            val responseObj = JSONObject(resp).optJSONObject("response")
                ?: return@withContext Result.failure(
                    IllegalStateException("Steam ライブラリを取得できませんでした。")
                )
            val games = responseObj.optJSONArray("games")
            if (games == null) {
                // Profile or game details may be private
                return@withContext Result.success(false)
            }
            val targetId = appId.toIntOrNull()
            for (i in 0 until games.length()) {
                val game = games.optJSONObject(i) ?: continue
                if (game.optInt("appid", -1) == targetId) {
                    return@withContext Result.success(true)
                }
            }
            Result.success(false)
        } catch (e: Exception) {
            Result.failure(
                IllegalStateException("ライブラリ確認エラー: ${e.message ?: "不明なエラー"}")
            )
        }
    }

    private fun encryptPasswordRsa(
        password: String,
        modulusHex: String,
        exponentHex: String
    ): String {
        val modulus = BigInteger(modulusHex, 16)
        val exponent = BigInteger(exponentHex, 16)
        val spec = RSAPublicKeySpec(modulus, exponent)
        val keyFactory = KeyFactory.getInstance("RSA")
        val publicKey = keyFactory.generatePublic(spec)
        val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
        cipher.init(Cipher.ENCRYPT_MODE, publicKey)
        val encrypted = cipher.doFinal(password.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(encrypted, Base64.NO_WRAP)
    }

    private fun httpGet(urlString: String): String {
        val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15000
            readTimeout = 15000
        }
        return readResponse(conn)
    }

    private fun httpPostForm(urlString: String, formBody: String): String {
        val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 15000
            readTimeout = 15000
            setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
        }
        conn.outputStream.use { it.write(formBody.toByteArray(Charsets.UTF_8)) }
        return readResponse(conn)
    }

    private fun readResponse(conn: HttpURLConnection): String {
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val body = stream?.let {
            BufferedReader(InputStreamReader(it, Charsets.UTF_8)).use { reader -> reader.readText() }
        }.orEmpty()
        conn.disconnect()
        if (code !in 200..299) {
            throw IllegalStateException("HTTP $code")
        }
        return body
    }

    private fun buildFormBody(params: Map<String, String>): String =
        params.entries.joinToString("&") { (k, v) -> "${urlEncode(k)}=${urlEncode(v)}" }

    private fun urlEncode(value: String): String =
        URLEncoder.encode(value, "UTF-8")

    companion object {
        private const val STEAM_API_BASE = "https://api.steampowered.com"
        private const val KEY_LOGGED_IN = "logged_in"
        private const val KEY_ACCOUNT_NAME = "account_name"
        private const val KEY_STEAM_ID = "steam_id"
        private const val KEY_REFRESH_TOKEN = "refresh_token"
        private const val KEY_ACCESS_TOKEN = "access_token"
    }
}
