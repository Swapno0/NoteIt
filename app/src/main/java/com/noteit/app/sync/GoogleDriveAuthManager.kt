@file:Suppress("DEPRECATION")

package com.noteit.app.sync

import android.content.Context
import android.content.Intent
import com.google.android.gms.auth.GoogleAuthException
import com.google.android.gms.auth.GoogleAuthUtil
import com.google.android.gms.auth.UserRecoverableAuthException
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInAccount
import com.google.android.gms.auth.api.signin.GoogleSignInClient
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.IOException
import kotlin.coroutines.resume

sealed interface AuthResult {
    data class Success(val email: String) : AuthResult
    data class Error(val message: String, val isSetupRequired: Boolean = false) : AuthResult
}

sealed interface TokenResult {
    data class Success(val token: String) : TokenResult
    data class RecoverableError(val intent: Intent?, val message: String) : TokenResult
    data class TransientNetworkError(val message: String) : TokenResult
    data class SignInRequired(val message: String) : TokenResult
}

class GoogleDriveAuthManager(private val context: Context) {

    @Volatile
    private var lastIssuedToken: String? = null

    companion object {
        const val DRIVE_FILE_SCOPE = "https://www.googleapis.com/auth/drive.file"
        const val DRIVE_APPDATA_SCOPE = "https://www.googleapis.com/auth/drive.appdata"
        private const val OAUTH_SCOPE_STRING = "oauth2:$DRIVE_FILE_SCOPE $DRIVE_APPDATA_SCOPE"
    }

    private fun buildClient(): GoogleSignInClient {
        val gso = GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
            .requestEmail()
            .requestScopes(Scope(DRIVE_FILE_SCOPE), Scope(DRIVE_APPDATA_SCOPE))
            .build()
        return GoogleSignIn.getClient(context, gso)
    }

    fun getSignInIntent(): Intent = buildClient().signInIntent

    fun getLastSignedInAccount(): GoogleSignInAccount? {
        return runCatching { GoogleSignIn.getLastSignedInAccount(context) }.getOrNull()
    }

    fun hasAppDataPermission(): Boolean {
        val account = getLastSignedInAccount() ?: return false
        return runCatching {
            GoogleSignIn.hasPermissions(account, Scope(DRIVE_APPDATA_SCOPE))
        }.getOrDefault(false)
    }

    fun handleSignInResult(data: Intent?): AuthResult {
        if (data == null) return AuthResult.Error("Sign-in cancelled")
        return try {
            val task = GoogleSignIn.getSignedInAccountFromIntent(data)
            val account = task.getResult(ApiException::class.java)
            val email = account.email
            if (email.isNullOrBlank()) {
                AuthResult.Error("Could not read Google account email.")
            } else {
                AuthResult.Success(email)
            }
        } catch (e: ApiException) {
            val isSetup = e.statusCode == 10 || e.statusCode == 12500
            val msg = if (isSetup) {
                "Google OAuth isn't configured for this build yet (status ${e.statusCode}). Follow GOOGLE_DRIVE_SETUP.md to register your Android OAuth Client ID and SHA-1."
            } else {
                "Google Sign-In failed (code ${e.statusCode}): ${e.localizedMessage ?: "Unknown error"}"
            }
            AuthResult.Error(msg, isSetupRequired = isSetup)
        } catch (e: Exception) {
            AuthResult.Error(e.localizedMessage ?: "Sign-in failed")
        }
    }

    suspend fun requestAccessToken(expectedEmail: String): TokenResult = withContext(Dispatchers.IO) {
        val account = getLastSignedInAccount()?.account
            ?: return@withContext TokenResult.SignInRequired("Please sign in to Google Drive in Settings.")
        if (!account.name.equals(expectedEmail, ignoreCase = true)) {
            return@withContext TokenResult.SignInRequired("Reconnect the original Google account for this library.")
        }
        try {
            val token = GoogleAuthUtil.getToken(context, account, OAUTH_SCOPE_STRING)
            if (token.isNullOrBlank()) {
                TokenResult.SignInRequired("Unable to obtain Google Drive access token. Please reconnect in Settings.")
            } else {
                lastIssuedToken = token
                TokenResult.Success(token)
            }
        } catch (e: UserRecoverableAuthException) {
            TokenResult.RecoverableError(e.intent, "Google Drive needs permission confirmation in Settings.")
        } catch (_: IOException) {
            TokenResult.TransientNetworkError("No internet connection — will retry automatically")
        } catch (_: GoogleAuthException) {
            TokenResult.SignInRequired("Google Drive authorization expired. Please sign in again.")
        } catch (_: SecurityException) {
            TokenResult.SignInRequired("Unable to access Google account. Please sign in again.")
        }
    }

    suspend fun getAccessToken(expectedEmail: String): String? =
        (requestAccessToken(expectedEmail) as? TokenResult.Success)?.token

    suspend fun invalidateToken(token: String) = withContext(Dispatchers.IO) {
        if (lastIssuedToken == token) lastIssuedToken = null
        runCatching { GoogleAuthUtil.clearToken(context, token) }
    }

    suspend fun clearCachedToken() = withContext(Dispatchers.IO) {
        val token = lastIssuedToken
        lastIssuedToken = null
        if (!token.isNullOrBlank()) {
            runCatching { GoogleAuthUtil.clearToken(context, token) }
        }
    }

    suspend fun signOut() {
        runCatching {
            suspendCancellableCoroutine { cont ->
                buildClient().signOut().addOnCompleteListener {
                    if (cont.isActive) cont.resume(Unit)
                }
            }
        }
    }
}
