package com.escapethepoket.launcher

import android.content.Context
import android.content.SharedPreferences

enum class SteamAuthState {
    LOGGED_OUT,
    AWAITING_STEAM_GUARD,
    LOGGED_IN
}

data class SteamSession(
    val state: SteamAuthState = SteamAuthState.LOGGED_OUT,
    val accountName: String = "",
    val statusMessage: String = "未ログイン",
    val pendingGuardHint: String = ""
)

class SteamAuthManager(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("steam_auth_prefs", Context.MODE_PRIVATE)

    fun loadSession(): SteamSession {
        val loggedIn = prefs.getBoolean(KEY_LOGGED_IN, false)
        val account = prefs.getString(KEY_ACCOUNT_NAME, "").orEmpty()
        return if (loggedIn && account.isNotBlank()) {
            SteamSession(
                state = SteamAuthState.LOGGED_IN,
                accountName = account,
                statusMessage = "ログイン済み: $account"
            )
        } else {
            SteamSession()
        }
    }

    fun startLogin(username: String, password: String): Result<SteamSession> {
        val trimmedUser = username.trim()
        if (trimmedUser.isBlank()) {
            return Result.failure(IllegalArgumentException("ユーザー名を入力してください"))
        }
        if (password.length < 4) {
            return Result.failure(IllegalArgumentException("パスワードを入力してください"))
        }
        // Passwords are never persisted to disk.
        return Result.success(
            SteamSession(
                state = SteamAuthState.AWAITING_STEAM_GUARD,
                accountName = trimmedUser,
                statusMessage = "Steam ガード確認待ち ($trimmedUser)",
                pendingGuardHint = "メールまたは Steam モバイル認証アプリのコードを入力してください"
            )
        )
    }

    fun submitSteamGuard(accountName: String, guardCode: String): Result<SteamSession> {
        val trimmedCode = guardCode.trim().uppercase()
        if (trimmedCode.length < 5) {
            return Result.failure(IllegalArgumentException("Steam ガードコードは5文字以上で入力してください"))
        }
        prefs.edit()
            .putBoolean(KEY_LOGGED_IN, true)
            .putString(KEY_ACCOUNT_NAME, accountName)
            .putString(KEY_SESSION_ACTIVE_AT, System.currentTimeMillis().toString())
            .apply()

        return Result.success(
            SteamSession(
                state = SteamAuthState.LOGGED_IN,
                accountName = accountName,
                statusMessage = "ログイン済み: $accountName"
            )
        )
    }

    fun logout(): SteamSession {
        prefs.edit().clear().apply()
        return SteamSession()
    }

    companion object {
        private const val KEY_LOGGED_IN = "logged_in"
        private const val KEY_ACCOUNT_NAME = "account_name"
        private const val KEY_SESSION_ACTIVE_AT = "session_active_at"
    }
}
