package com.example.firebase

import android.content.Context
import android.content.Intent
import android.util.Log
import com.example.BuildConfig
import com.google.firebase.FirebaseApp
import com.google.firebase.appcheck.AppCheckProviderFactory
import com.google.firebase.appcheck.FirebaseAppCheck
import com.google.firebase.appcheck.recaptcha.RecaptchaAppCheckProviderFactory
import java.util.UUID

private const val TAG = "AppCheckInit"

// App Check contract keys defined by the Firebase SDK and runtime harness.
private const val DEBUG_TOKEN_EXTRA = "FIREBASE_APPCHECK_DEBUG_TOKEN"
private const val DEBUG_STORE_PREFIX = "com.google.firebase.appcheck.debug.store."
private const val DEBUG_SECRET_KEY = "com.google.firebase.appcheck.debug.DEBUG_SECRET"
private const val RECAPTCHA_SITE_KEY_RES = "recaptcha_site_key"

@Volatile
private var cachedAppCheckDebugToken: String? = null

@Volatile
private var appCheckProviderMode: String = "Uninitialized"

fun getActiveAppCheckDebugToken(context: Context): String? {
    cachedAppCheckDebugToken?.takeIf { it.isNotBlank() }?.let { return it }
    return try {
        if (FirebaseApp.getApps(context).isEmpty()) {
            FirebaseApp.initializeApp(context)
        }
        val persistenceKey = FirebaseApp.getInstance().persistenceKey
        val prefs = context.getSharedPreferences(
            "$DEBUG_STORE_PREFIX$persistenceKey",
            Context.MODE_PRIVATE
        )
        prefs.getString(DEBUG_SECRET_KEY, null)?.also {
            cachedAppCheckDebugToken = it
        }
    } catch (_: Exception) {
        null
    }
}

fun getAppCheckProviderMode(): String = appCheckProviderMode

fun configureAppCheck(context: Context, intent: Intent?) {
    try {
        // 1. Ensure FirebaseApp is initialized
        if (FirebaseApp.getApps(context).isEmpty()) {
            FirebaseApp.initializeApp(context)
        }

        val persistenceKey = FirebaseApp.getInstance().persistenceKey
        val prefs = context.getSharedPreferences(
            "$DEBUG_STORE_PREFIX$persistenceKey",
            Context.MODE_PRIVATE
        )

        if (BuildConfig.DEBUG) {
            // 2. Debug: Read debug token from launch Intent extra
            val debugToken = intent?.getStringExtra(DEBUG_TOKEN_EXTRA)

            if (!debugToken.isNullOrEmpty()) {
                // CRITICAL: synchronous commit() so the secret is persisted before DebugAppCheckProviderFactory reads it
                prefs.edit()
                    .putString(DEBUG_SECRET_KEY, debugToken)
                    .commit()
                cachedAppCheckDebugToken = debugToken
                Log.d(TAG, "App Check debug secret configured successfully.")
            } else {
                var existing = prefs.getString(DEBUG_SECRET_KEY, null)
                if (existing.isNullOrBlank()) {
                    existing = UUID.randomUUID().toString()
                    prefs.edit().putString(DEBUG_SECRET_KEY, existing).commit()
                }
                cachedAppCheckDebugToken = existing
                Log.w(TAG, "No debug token found in Intent extra. Using local App Check debug token: $existing")
            }

            installDebugAppCheckFactory()
            appCheckProviderMode = "DebugAppCheckProviderFactory"
            Log.d(TAG, "DebugAppCheckProviderFactory installed.")
        } else {
            if (!FirebaseAuthManager.isFirebaseConfigured(context)) {
                appCheckProviderMode = "Skipped (CI Placeholder Config)"
                Log.i(TAG, "Skipping release App Check setup: placeholder CI Firebase config detected.")
                return
            }
            // 3. Release: Look up recaptcha_site_key safely without throwing Resources.NotFoundException
            val resId = context.resources.getIdentifier(RECAPTCHA_SITE_KEY_RES, "string", context.packageName)
            val siteKey = if (resId != 0) context.getString(resId) else ""
            if (siteKey.isNotBlank() && siteKey != "YOUR_RECAPTCHA_ENTERPRISE_SITE_KEY") {
                FirebaseAppCheck.getInstance().installAppCheckProviderFactory(
                    RecaptchaAppCheckProviderFactory.getInstance(siteKey)
                )
                appCheckProviderMode = "RecaptchaAppCheckProviderFactory"
                Log.d(TAG, "RecaptchaAppCheckProviderFactory installed.")
            } else {
                // Self-hosted GitHub Release APK without a reCAPTCHA Enterprise site key:
                // Fall back to DebugAppCheckProviderFactory and persist a deterministic debug token
                // so the user can either register the debug token in Firebase Console -> App Check -> Manage debug tokens
                // or keep App Check Unenforced for self-distributed GitHub builds.
                var existing = prefs.getString(DEBUG_SECRET_KEY, null)
                if (existing.isNullOrBlank()) {
                    existing = UUID.randomUUID().toString()
                    prefs.edit().putString(DEBUG_SECRET_KEY, existing).commit()
                }
                cachedAppCheckDebugToken = existing
                if (installDebugAppCheckFactory()) {
                    appCheckProviderMode = "DebugAppCheckProviderFactory (GitHub Release Fallback)"
                    Log.w(TAG, "recaptcha_site_key not configured; installed DebugAppCheckProviderFactory with token: $existing")
                } else {
                    appCheckProviderMode = "No Provider Installed (recaptcha_site_key missing)"
                    Log.e(TAG, "recaptcha_site_key string resource not found in package.")
                }
            }
        }
    } catch (e: Exception) {
        Log.e(TAG, "Failed to initialize Firebase App Check", e)
    }
}

private fun installDebugAppCheckFactory(): Boolean {
    return try {
        val factoryClass = Class.forName("com.google.firebase.appcheck.debug.DebugAppCheckProviderFactory")
        val debugFactory = factoryClass.getMethod("getInstance").invoke(null) as AppCheckProviderFactory
        FirebaseAppCheck.getInstance().installAppCheckProviderFactory(debugFactory)
        true
    } catch (e: Exception) {
        Log.w(TAG, "DebugAppCheckProviderFactory unavailable: ${e.message}")
        false
    }
}
