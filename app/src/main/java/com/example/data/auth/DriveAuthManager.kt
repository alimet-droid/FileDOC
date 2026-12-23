package com.example.data.auth

import android.accounts.Account
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import com.example.data.model.DriveUser
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

sealed interface DriveAuthOutcome {
    data class Authorized(val accessToken: String) : DriveAuthOutcome
    data class NeedsUserConsent(val authorizationResult: AuthorizationResult) : DriveAuthOutcome
    data object Cancelled : DriveAuthOutcome
    data class Failed(val message: String, val statusCode: Int? = null) : DriveAuthOutcome
}

class DriveAuthManager(
    private val appContext: Context
) {
    private val credentialManager = CredentialManager.create(appContext)
    private val securePrefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val refreshMutex = Mutex()

    @Volatile
    private var currentAccessToken: String? = readDecryptedToken()

    @Volatile
    private var lastRefreshAttemptMs: Long = 0L

    fun getAccessToken(): String? = currentAccessToken

    fun setAccessToken(token: String?) {
        val cleaned = token?.trim()?.takeIf { it.isNotEmpty() }
        currentAccessToken = cleaned
        if (cleaned != null) {
            persistEncryptedToken(cleaned)
        } else {
            securePrefs.edit().remove(KEY_ENC_ACCESS_TOKEN).apply()
        }
    }

    fun hasPersistedDriveSession(): Boolean {
        val markedConnected = securePrefs.getBoolean(KEY_IS_CONNECTED, false)
        if (!markedConnected) return false
        val hasEmail = !securePrefs.getString(KEY_EMAIL, null).isNullOrBlank()
        val hasToken = !currentAccessToken.isNullOrBlank()
        return hasEmail || hasToken
    }

    fun getPersistedDriveUser(): DriveUser? {
        if (!hasPersistedDriveSession()) return null
        val email = securePrefs.getString(KEY_EMAIL, null).orEmpty()
        val name = securePrefs.getString(KEY_DISPLAY_NAME, null).orEmpty()
            .ifBlank { email.substringBefore('@').ifBlank { "Google Drive" } }
        val photo = securePrefs.getString(KEY_PHOTO_LINK, null)?.takeIf { it.isNotBlank() }
        return DriveUser(
            displayName = name,
            emailAddress = email.ifBlank { "Google Drive Bağlı" },
            photoLink = photo
        )
    }

    fun saveAuthorizedUser(user: DriveUser, accessToken: String? = currentAccessToken) {
        val cleanedToken = accessToken?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanedToken != null) {
            currentAccessToken = cleanedToken
            persistEncryptedToken(cleanedToken)
        }
        securePrefs.edit()
            .putBoolean(KEY_IS_CONNECTED, true)
            .putString(KEY_DISPLAY_NAME, user.displayName)
            .putString(KEY_EMAIL, user.emailAddress)
            .putString(KEY_PHOTO_LINK, user.photoLink.orEmpty())
            .apply()
    }

    fun clearTransientTokenOnly() {
        currentAccessToken = null
        securePrefs.edit().remove(KEY_ENC_ACCESS_TOKEN).apply()
    }

    fun clearSession() {
        currentAccessToken = null
        securePrefs.edit().clear().apply()
    }

    suspend fun clearSessionAndCredentials() {
        withContext(NonCancellable) {
            currentAccessToken = null
            securePrefs.edit().clear().apply()
            try {
                credentialManager.clearCredentialState(ClearCredentialStateRequest())
            } catch (e: Exception) {
                Log.w(TAG, "Failed to clear Credential Manager state: ${e.message}")
            }
        }
    }

    fun getPackageName(): String = appContext.packageName

    /**
     * Reads the current APK's signing certificate SHA-1 fingerprint (uppercase colon-separated).
     * Useful for diagnosing OAuth Android client mismatches (ApiException 8 / 10).
     */
    fun getAppSigningSha1(): String? {
        return runCatching {
            val pm = appContext.packageManager
            val certBytes: ByteArray? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val info = pm.getPackageInfo(
                    appContext.packageName,
                    PackageManager.GET_SIGNING_CERTIFICATES
                )
                val signingInfo = info.signingInfo
                val sigs = if (signingInfo != null && signingInfo.hasMultipleSigners()) {
                    signingInfo.apkContentsSigners
                } else {
                    signingInfo?.signingCertificateHistory
                }
                sigs?.firstOrNull()?.toByteArray()
            } else {
                @Suppress("DEPRECATION")
                val info = pm.getPackageInfo(
                    appContext.packageName,
                    PackageManager.GET_SIGNATURES
                )
                @Suppress("DEPRECATION")
                info.signatures?.firstOrNull()?.toByteArray()
            }
            if (certBytes == null) return@runCatching null
            val digest = MessageDigest.getInstance("SHA-1").digest(certBytes)
            digest.joinToString(":") { b -> "%02X".format(b) }
        }.getOrNull()
    }

    /**
     * Silently refreshes the Google Drive OAuth access token using Play Services AuthorizationClient
     * for the previously consented Google account (without showing any interactive consent UI).
     * Returns the fresh access token, or null if user consent/re-login is required or offline.
     */
    suspend fun refreshAccessTokenSilently(force: Boolean = false): String? {
        if (!hasPersistedDriveSession()) return null
        return refreshMutex.withLock {
            val now = System.currentTimeMillis()
            if (!force && !currentAccessToken.isNullOrBlank() && (now - lastRefreshAttemptMs) < 15_000L) {
                return@withLock currentAccessToken
            }
            lastRefreshAttemptMs = now
            val savedEmail = securePrefs.getString(KEY_EMAIL, null)
                ?.trim()
                ?.takeIf { it.contains('@') }

            // Try with saved account first; if Play Services returns Code 8 (account context mismatch),
            // fall back cleanly to an implicit account request.
            val attempts = buildList<Account?> {
                if (savedEmail != null) add(Account(savedEmail, "com.google"))
                add(null)
            }

            for (account in attempts) {
                try {
                    val requestBuilder = AuthorizationRequest.builder()
                        .setRequestedScopes(listOf(Scope(DRIVE_FULL_SCOPE)))
                    if (account != null) {
                        requestBuilder.setAccount(account)
                    }

                    val result = Identity.getAuthorizationClient(appContext)
                        .authorize(requestBuilder.build())
                        .await()

                    if (!result.hasResolution()) {
                        val freshToken = result.accessToken?.trim()?.takeIf { it.isNotEmpty() }
                        val hasDriveScope = result.grantedScopes.isEmpty() ||
                            result.grantedScopes.contains(DRIVE_FULL_SCOPE) ||
                            result.grantedScopes.contains(DRIVE_READONLY_SCOPE)
                        if (hasDriveScope && freshToken != null) {
                            currentAccessToken = freshToken
                            persistEncryptedToken(freshToken)
                            return@withLock freshToken
                        }
                    }
                    return@withLock null
                } catch (e: CancellationException) {
                    throw e
                } catch (e: ApiException) {
                    Log.w(TAG, "Silent Drive token refresh failed (code=${e.statusCode})")
                    if (e.statusCode == 8 && account != null) {
                        continue
                    }
                    return@withLock null
                } catch (e: Exception) {
                    Log.w(TAG, "Silent Drive token refresh failed: ${e.message}")
                    return@withLock null
                }
            }
            null
        }
    }

    /**
     * Direct Google Identity Services AuthorizationClient flow.
     * Calling AuthorizationClient directly (without pre-binding CredentialManager + setAccount)
     * avoids account-context mismatches that trigger Play Services ApiException 8 (INTERNAL_ERROR)
     * and handles account selection + Drive consent in one native flow.
     */
    suspend fun requestDriveAuthorization(activity: Activity): DriveAuthOutcome {
        return authorizeWithRetry(activity, allowStateResetRetry = true)
    }

    private suspend fun authorizeWithRetry(
        activity: Activity,
        allowStateResetRetry: Boolean
    ): DriveAuthOutcome {
        return try {
            val request = AuthorizationRequest.builder()
                .setRequestedScopes(listOf(Scope(DRIVE_FULL_SCOPE)))
                .build()

            val result = Identity.getAuthorizationClient(activity)
                .authorize(request)
                .await()

            evaluateAuthorizationResult(result)
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiException) {
            if (e.statusCode == 8 && allowStateResetRetry) {
                Log.w(TAG, "AuthorizationClient returned Code 8; clearing cached credential state and retrying once")
                runCatching {
                    credentialManager.clearCredentialState(ClearCredentialStateRequest())
                }
                return authorizeWithRetry(activity, allowStateResetRetry = false)
            }
            if (e.statusCode == 16) {
                return DriveAuthOutcome.Cancelled
            }
            DriveAuthOutcome.Failed(formatApiExceptionMessage(e.statusCode), e.statusCode)
        } catch (e: Exception) {
            DriveAuthOutcome.Failed(
                e.localizedMessage ?: "Google Drive bağlantısı başlatılamadı."
            )
        }
    }

    fun handleAuthorizationResultIntent(
        activity: Activity?,
        resultCode: Int,
        data: Intent?
    ): DriveAuthOutcome {
        if (data == null) {
            return DriveAuthOutcome.Cancelled
        }
        val client = if (activity != null) {
            Identity.getAuthorizationClient(activity)
        } else {
            Identity.getAuthorizationClient(appContext)
        }

        if (resultCode != Activity.RESULT_OK) {
            // Even when resultCode is RESULT_CANCELED, Play Services may attach a status code
            // inside the Intent (e.g. 16 for user cancel vs 8/10 for OAuth config/SHA-1 error).
            return try {
                val parsed = client.getAuthorizationResultFromIntent(data)
                if (!parsed.accessToken.isNullOrBlank()) {
                    evaluateAuthorizationResult(parsed)
                } else {
                    DriveAuthOutcome.Cancelled
                }
            } catch (e: ApiException) {
                if (e.statusCode == 16 || e.statusCode == 12501) {
                    DriveAuthOutcome.Cancelled
                } else {
                    DriveAuthOutcome.Failed(formatApiExceptionMessage(e.statusCode), e.statusCode)
                }
            } catch (_: Exception) {
                DriveAuthOutcome.Cancelled
            }
        }

        return try {
            val result = client.getAuthorizationResultFromIntent(data)
            evaluateAuthorizationResult(result)
        } catch (e: ApiException) {
            if (e.statusCode == 16 || e.statusCode == 12501) {
                DriveAuthOutcome.Cancelled
            } else {
                DriveAuthOutcome.Failed(formatApiExceptionMessage(e.statusCode), e.statusCode)
            }
        } catch (e: Exception) {
            DriveAuthOutcome.Failed(
                e.localizedMessage ?: "Yetkilendirme sonucu işlenemedi."
            )
        }
    }

    private fun evaluateAuthorizationResult(result: AuthorizationResult): DriveAuthOutcome {
        if (result.hasResolution()) {
            return DriveAuthOutcome.NeedsUserConsent(result)
        }
        val token = result.accessToken?.trim()?.takeIf { it.isNotEmpty() }
        val hasDriveScope = result.grantedScopes.isEmpty() ||
            result.grantedScopes.contains(DRIVE_FULL_SCOPE) ||
            result.grantedScopes.contains(DRIVE_READONLY_SCOPE)
        return when {
            !hasDriveScope -> DriveAuthOutcome.Failed(
                "Google onay ekranında Google Drive erişim kutucuğunu işaretlemeniz gerekiyor. Lütfen tekrar bağlanıp kutucuğu işaretleyin."
            )
            token != null -> {
                setAccessToken(token)
                DriveAuthOutcome.Authorized(token)
            }
            else -> DriveAuthOutcome.Failed("Google Drive erişim anahtarı döndürülmedi. Lütfen tekrar deneyin.")
        }
    }

    private fun formatApiExceptionMessage(statusCode: Int): String = when (statusCode) {
        8 -> "Google Play Hizmetleri yetkilendirmeyi tamamlayamadı (Kod: 8). Bu hata genellikle uygulamanın imza anahtarı (SHA-1) Google Cloud OAuth kaydıyla eşleşmediğinde veya Google Play Hizmetleri oturumu güncel olmadığında oluşur. Tekrar deneyebilir veya aşağıdaki erişim anahtarı seçeneğiyle bağlanabilirsiniz."
        10 -> "Google OAuth istemcisi bu uygulama imzası için doğrulanamadı (Kod: 10). Paket adı ve SHA-1 parmak izinin Google Cloud projesine ekli olduğundan emin olun veya erişim anahtarı ile bağlanın."
        16, 12501 -> "Google Drive yetkilendirmesi iptal edildi."
        7 -> "İnternet bağlantısı kurulamadı. Bağlantınızı kontrol edip tekrar deneyin."
        else -> "Google yetkilendirmesi başarısız oldu (Kod: $statusCode). Cihazda Google hesabı oturumu olduğundan emin olun veya erişim anahtarı ile bağlanın."
    }

    private fun persistEncryptedToken(token: String) {
        runCatching {
            val secretKey = getOrCreateKey()
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, secretKey)
            val iv = cipher.iv
            val encrypted = cipher.doFinal(token.toByteArray(StandardCharsets.UTF_8))
            val combined = ByteArray(1 + iv.size + encrypted.size)
            combined[0] = iv.size.toByte()
            System.arraycopy(iv, 0, combined, 1, iv.size)
            System.arraycopy(encrypted, 0, combined, 1 + iv.size, encrypted.size)
            val encoded = Base64.encodeToString(combined, Base64.NO_WRAP)
            securePrefs.edit().putString(KEY_ENC_ACCESS_TOKEN, encoded).apply()
        }.onFailure {
            Log.w(TAG, "Failed to encrypt Drive token in Keystore: ${it.message}")
        }
    }

    private fun readDecryptedToken(): String? {
        val encoded = securePrefs.getString(KEY_ENC_ACCESS_TOKEN, null) ?: return null
        return runCatching {
            val combined = Base64.decode(encoded, Base64.NO_WRAP)
            if (combined.size < 14) return null
            val ivLen = combined[0].toInt() and 0xFF
            if (ivLen < 12 || combined.size <= 1 + ivLen) return null
            val iv = combined.copyOfRange(1, 1 + ivLen)
            val ciphertext = combined.copyOfRange(1 + ivLen, combined.size)
            val secretKey = getOrCreateKey()
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
            String(cipher.doFinal(ciphertext), StandardCharsets.UTF_8)
        }.getOrNull()
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    companion object {
        private const val TAG = "DriveAuth"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "drivecine_google_drive_token_aes256_gcm"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128
        private const val PREFS_NAME = "drivecine_drive_session_secure"
        private const val KEY_IS_CONNECTED = "is_connected"
        private const val KEY_EMAIL = "account_email"
        private const val KEY_DISPLAY_NAME = "display_name"
        private const val KEY_PHOTO_LINK = "photo_link"
        private const val KEY_ENC_ACCESS_TOKEN = "enc_access_token"
        const val DRIVE_FULL_SCOPE = "https://www.googleapis.com/auth/drive"
        const val DRIVE_READONLY_SCOPE = "https://www.googleapis.com/auth/drive.readonly"
    }
}
