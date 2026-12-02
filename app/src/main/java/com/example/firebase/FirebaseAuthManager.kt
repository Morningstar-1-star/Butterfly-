package com.example.firebase

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import com.example.R
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential.Companion.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.auth.auth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.security.MessageDigest

data class SigningDiagnosticInfo(
    val packageName: String,
    val sha1: String,
    val sha256: String,
    val expectedSha1: String,
    val webClientId: String,
    val isSha1Match: Boolean
)

object FirebaseAuthManager {

    private const val TAG = "Auth"
    // The SHA-1 registered in app/google-services.json for com.aistudio.butterfly.youtubeclient
    const val REGISTERED_FIREBASE_SHA1 = "1D:BD:CB:57:18:23:94:27:75:8E:D5:A9:45:DD:D4:98:2E:53:14:42"

    private val auth: FirebaseAuth
        get() = Firebase.auth

    private val _currentUser = MutableStateFlow<FirebaseUser?>(null)
    val currentUser: StateFlow<FirebaseUser?> = _currentUser.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _authError = MutableStateFlow<String?>(null)
    val authError: StateFlow<String?> = _authError.asStateFlow()

    @Volatile
    private var listenerAttached = false

    private val authStateListener = FirebaseAuth.AuthStateListener { firebaseAuth ->
        _currentUser.value = firebaseAuth.currentUser
    }

    fun ensureListening() {
        if (!listenerAttached) {
            synchronized(this) {
                if (!listenerAttached) {
                    try {
                        _currentUser.value = auth.currentUser
                        auth.addAuthStateListener(authStateListener)
                        listenerAttached = true
                    } catch (e: Exception) {
                        Log.w(TAG, "Deferred FirebaseAuth listener registration: ${e.message}")
                    }
                }
            }
        }
    }

    fun isFirebaseConfigured(context: Context): Boolean {
        val clientId = try {
            context.getString(R.string.default_web_client_id)
        } catch (_: Exception) {
            return false
        }
        return clientId.isNotBlank() && !clientId.startsWith("000000000000-")
    }

    /**
     * Reads the live APK signing certificate SHA-1 and SHA-256 at runtime so that
     * if an APK built on GitHub Actions or signed with a custom key fails Google Sign-In,
     * the exact SHA-1 / SHA-256 can be displayed and copied into Firebase Console.
     */
    fun getRuntimeSigningDiagnostics(context: Context): SigningDiagnosticInfo {
        val pkgName = context.packageName
        val webClientId = try {
            context.getString(R.string.default_web_client_id)
        } catch (_: Exception) {
            "missing"
        }
        var sha1 = "Unknown"
        var sha256 = "Unknown"
        try {
            val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val pkgInfo = context.packageManager.getPackageInfo(
                    pkgName,
                    PackageManager.GET_SIGNING_CERTIFICATES
                )
                pkgInfo.signingInfo?.apkContentsSigners
                    ?: pkgInfo.signingInfo?.signingCertificateHistory
            } else {
                @Suppress("DEPRECATION")
                val pkgInfo = context.packageManager.getPackageInfo(
                    pkgName,
                    PackageManager.GET_SIGNATURES
                )
                @Suppress("DEPRECATION")
                pkgInfo.signatures
            }
            val certBytes = signatures?.firstOrNull()?.toByteArray()
            if (certBytes != null) {
                sha1 = MessageDigest.getInstance("SHA-1")
                    .digest(certBytes)
                    .joinToString(":") { "%02X".format(it) }
                sha256 = MessageDigest.getInstance("SHA-256")
                    .digest(certBytes)
                    .joinToString(":") { "%02X".format(it) }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Unable to read APK signing certificate: ${e.message}")
        }
        val normalizedActual = sha1.replace(":", "").lowercase()
        val normalizedExpected = REGISTERED_FIREBASE_SHA1.replace(":", "").lowercase()
        return SigningDiagnosticInfo(
            packageName = pkgName,
            sha1 = sha1,
            sha256 = sha256,
            expectedSha1 = REGISTERED_FIREBASE_SHA1,
            webClientId = webClientId,
            isSha1Match = normalizedActual == normalizedExpected
        )
    }

    fun authStateFlow(): Flow<FirebaseUser?> = callbackFlow {
        val firebaseAuth = try {
            auth
        } catch (e: Exception) {
            Log.w(TAG, "FirebaseAuth unavailable for state flow: ${e.message}")
            trySend(null)
            close()
            return@callbackFlow
        }
        val listener = FirebaseAuth.AuthStateListener { fa ->
            trySend(fa.currentUser)
        }
        trySend(firebaseAuth.currentUser)
        firebaseAuth.addAuthStateListener(listener)
        awaitClose { firebaseAuth.removeAuthStateListener(listener) }
    }

    fun clearError() {
        _authError.value = null
    }

    // 1. Silent Auto-Sign-In on Startup (separate request with single GetGoogleIdOption)
    fun attemptAutoSignIn(
        context: Context,
        scope: CoroutineScope,
        onAuthSuccess: (FirebaseUser) -> Unit = {},
        onUnauthenticated: () -> Unit = {}
    ) {
        if (!isFirebaseConfigured(context)) {
            onUnauthenticated()
            return
        }
        ensureListening()
        val existing = try {
            auth.currentUser
        } catch (_: Exception) {
            null
        }
        if (existing != null) {
            _currentUser.value = existing
            onAuthSuccess(existing)
            return
        }
        val activity = context.findActivity()
        if (activity == null) {
            onUnauthenticated()
            return
        }
        val clientId = context.getString(R.string.default_web_client_id)

        val credentialManager = CredentialManager.create(activity)
        val googleIdOption = GetGoogleIdOption.Builder()
            .setFilterByAuthorizedAccounts(true)
            .setServerClientId(clientId)
            .setAutoSelectEnabled(true)
            .build()
        val request = GetCredentialRequest.Builder()
            .addCredentialOption(googleIdOption)
            .build()

        scope.launch {
            try {
                val result = credentialManager.getCredential(activity, request)
                val cred = result.credential
                if (cred is CustomCredential && cred.type == TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
                    val token = GoogleIdTokenCredential.createFrom(cred.data).idToken
                    val authResult = auth.signInWithCredential(
                        GoogleAuthProvider.getCredential(token, null)
                    ).await()
                    val user = authResult.user
                    if (user != null) {
                        _currentUser.value = user
                        onAuthSuccess(user)
                    } else {
                        onUnauthenticated()
                    }
                } else {
                    onUnauthenticated()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                onUnauthenticated()
            }
        }
    }

    // 2. Interactive Google Sign-In (single GetSignInWithGoogleOption per request for API 36 responsiveness)
    fun signInWithGoogle(
        context: Context,
        scope: CoroutineScope,
        onAuthSuccess: (FirebaseUser) -> Unit = {},
        onAuthError: (String) -> Unit = {},
        onAuthCancelled: () -> Unit = {}
    ) {
        ensureListening()
        val activity = context.findActivity()
        if (activity == null) {
            val msg = "Unable to start Google Sign-In without an active Activity screen."
            _authError.value = msg
            onAuthError(msg)
            return
        }
        val clientId = try {
            context.getString(R.string.default_web_client_id)
        } catch (_: Exception) {
            val msg = "Google Sign-In configuration missing: default_web_client_id not found"
            _authError.value = msg
            onAuthError(msg)
            return
        }
        if (clientId.isBlank() || clientId.startsWith("000000000000-")) {
            val msg = "Firebase config missing in this CI build. Add GOOGLE_SERVICES_JSON secret in GitHub repository settings to enable Google Sign-In."
            _authError.value = msg
            onAuthError(msg)
            return
        }

        _isLoading.value = true
        _authError.value = null

        val credentialManager = CredentialManager.create(activity)
        val signInOption = GetSignInWithGoogleOption.Builder(serverClientId = clientId).build()
        val request = GetCredentialRequest.Builder()
            .addCredentialOption(signInOption)
            .build()

        scope.launch {
            try {
                val cred = credentialManager.getCredential(activity, request).credential
                if (cred is CustomCredential && cred.type == TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
                    val token = GoogleIdTokenCredential.createFrom(cred.data).idToken
                    val authResult = auth.signInWithCredential(
                        GoogleAuthProvider.getCredential(token, null)
                    ).await()
                    val user = authResult.user
                    _isLoading.value = false
                    if (user != null) {
                        _currentUser.value = user
                        onAuthSuccess(user)
                    } else {
                        val msg = "Sign-in succeeded but no Firebase user was returned."
                        _authError.value = msg
                        onAuthError(msg)
                    }
                } else {
                    _isLoading.value = false
                    val msg = "Unexpected credential type returned by Google Sign-In."
                    _authError.value = msg
                    onAuthError(msg)
                }
            } catch (e: GetCredentialCancellationException) {
                Log.w(TAG, "Google Sign-In flow cancelled or dismissed: ${e.message}", e)
                // When tapping an account in GetSignInWithGoogleOption immediately collapses on a phone,
                // Google Play Services often throws GetCredentialCancellationException if the APK's
                // SHA-1 does not match Firebase Console or if GetGoogleIdOption(filterByAuthorizedAccounts=false) is needed.
                val fallbackUser = tryUnfilteredGoogleIdFallback(activity, credentialManager, clientId)
                _isLoading.value = false
                if (fallbackUser != null) {
                    _currentUser.value = fallbackUser
                    onAuthSuccess(fallbackUser)
                } else {
                    val diag = getRuntimeSigningDiagnostics(activity)
                    val msg = if (!diag.isSha1Match) {
                        "Google Sign-In collapsed because this APK is signed with SHA-1 (${diag.sha1}) which is not registered in Firebase Console for ${diag.packageName}. Tap 'Copy SHA-1 & SHA-256' below and add it in Firebase Project Settings."
                    } else {
                        "Google Sign-In picker closed without completing (${e.message ?: "Cancelled"}). Check that Google Sign-In is enabled in Firebase Console -> Authentication -> Sign-in method, and verify the SHA-1 below."
                    }
                    _authError.value = msg
                    onAuthCancelled()
                }
            } catch (e: CancellationException) {
                _isLoading.value = false
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Google Sign-In failed", e)
                val fallbackUser = if (e is GetCredentialException) {
                    tryUnfilteredGoogleIdFallback(activity, credentialManager, clientId)
                } else null
                _isLoading.value = false
                if (fallbackUser != null) {
                    _currentUser.value = fallbackUser
                    onAuthSuccess(fallbackUser)
                } else {
                    val diag = getRuntimeSigningDiagnostics(activity)
                    val baseMsg = e.localizedMessage ?: "Google Sign-In failed"
                    val msg = if (!diag.isSha1Match) {
                        "$baseMsg — APK SHA-1 mismatch detected (${diag.sha1}). Add this SHA-1 to Firebase Console -> Project Settings -> ${diag.packageName}."
                    } else {
                        "$baseMsg (Package: ${diag.packageName}, SHA-1: ${diag.sha1})"
                    }
                    _authError.value = msg
                    onAuthError(msg)
                }
            }
        }
    }

    /**
     * Secondary single-option request using GetGoogleIdOption(filterByAuthorizedAccounts = false)
     * in case GetSignInWithGoogleOption was dismissed by a device Play Services quirk.
     */
    private suspend fun tryUnfilteredGoogleIdFallback(
        activity: Activity,
        credentialManager: CredentialManager,
        clientId: String
    ): FirebaseUser? {
        return try {
            val googleIdOption = GetGoogleIdOption.Builder()
                .setFilterByAuthorizedAccounts(false)
                .setServerClientId(clientId)
                .setAutoSelectEnabled(false)
                .build()
            val fallbackRequest = GetCredentialRequest.Builder()
                .addCredentialOption(googleIdOption)
                .build()
            val cred = credentialManager.getCredential(activity, fallbackRequest).credential
            if (cred is CustomCredential && cred.type == TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
                val token = GoogleIdTokenCredential.createFrom(cred.data).idToken
                val authResult = auth.signInWithCredential(
                    GoogleAuthProvider.getCredential(token, null)
                ).await()
                authResult.user
            } else {
                null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Unfiltered GetGoogleIdOption fallback also did not complete: ${e.message}")
            null
        }
    }

    // 3. Safe Sign-Out Flow: tear down listeners BEFORE Firebase.auth.signOut() inside NonCancellable
    fun signOut(
        context: Context,
        scope: CoroutineScope,
        beforeSignOut: suspend () -> Unit = {},
        onSignOutComplete: () -> Unit = {}
    ) {
        val credentialManager = CredentialManager.create(context.applicationContext)
        scope.launch {
            withContext(NonCancellable) {
                try {
                    beforeSignOut()
                    credentialManager.clearCredentialState(ClearCredentialStateRequest())
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to clear credential state: ${e.message}")
                } finally {
                    try {
                        auth.signOut()
                    } catch (e: Exception) {
                        Log.w(TAG, "Firebase signOut note: ${e.message}")
                    }
                    _currentUser.value = null
                    _authError.value = null
                    onSignOutComplete()
                }
            }
        }
    }

    private tailrec fun Context.findActivity(): Activity? = when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findActivity()
        else -> null
    }
}
