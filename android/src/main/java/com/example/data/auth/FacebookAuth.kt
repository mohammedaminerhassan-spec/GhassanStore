package com.example.data.auth

import android.app.Activity
import androidx.activity.result.ActivityResultRegistryOwner
import com.facebook.CallbackManager
import com.facebook.FacebookCallback
import com.facebook.FacebookException
import com.facebook.AccessToken
import com.facebook.login.LoginManager
import com.facebook.login.LoginResult

// ─────────────────────────────────────────────────────────────────────────
// Singleton holder for the Facebook SDK pieces that need to survive
// across recompositions and activity restarts:
//  - CallbackManager (fed from MainActivity.onActivityResult legacy,
//    أو تلقائياً عبر ActivityResultRegistryOwner في الـ API الحديث)
//  - the active login callback
// ARCH: مصدر واحد للـ CallbackManager يمنع التسريبات
// ─────────────────────────────────────────────────────────────────────────
object FacebookAuth {

    val callbackManager: CallbackManager = CallbackManager.Factory.create()

    @Volatile
    private var pendingCallback: ((String) -> Unit)? = null

    fun registerCallback(onSuccess: (accessToken: String) -> Unit, onError: (String) -> Unit) {
        pendingCallback = onSuccess
        // P1-12 FIX: منع تراكم callbacks عند recomposition — إلغاء السابق قبل التسجيل
        // LoginManager يحتفظ بقائمة callbacks، والتسجيل المتكرر يسبب callbacks زائفة
        try {
            LoginManager.getInstance().unregisterCallback(callbackManager)
        } catch (_: Exception) {}
        LoginManager.getInstance().registerCallback(callbackManager, object : FacebookCallback<LoginResult> {
            override fun onSuccess(result: LoginResult) {
                val token = result.accessToken?.token
                if (token != null) {
                    onSuccess(token)
                } else {
                    onError("Facebook login returned no token")
                }
            }

            override fun onCancel() {
                onError("cancelled")
            }

            override fun onError(error: FacebookException) {
                onError(error.message ?: "Facebook login failed")
            }
        })
    }

    // P0-5 FIX: API حديثة عبر ActivityResultRegistryOwner (لا onActivityResult المهملة)
    // تُستخدم من Compose: (context as ActivityResultRegistryOwner).let { FacebookAuth.login(it) }
    // لا تحتاج MainActivity.onActivityResult — الـ SDK يتعامل مع النتيجة تلقائياً
    fun login(registryOwner: ActivityResultRegistryOwner) {
        if (AccessToken.isCurrentAccessTokenActive()) {
            LoginManager.getInstance().logOut()
        }
        LoginManager.getInstance().logInWithReadPermissions(
            registryOwner,
            callbackManager,
            listOf("email", "public_profile")
        )
    }

    // Legacy path — يُبقى فقط لتوافق MainActivity.onActivityResult الحالي
    // عند الهجرة الكاملة لـ login(registryOwner) احذف هذه الدالة
    @Suppress("DEPRECATION")
    fun login(activity: Activity) {
        if (AccessToken.isCurrentAccessTokenActive()) {
            LoginManager.getInstance().logOut()
        }
        LoginManager.getInstance().logInWithReadPermissions(
            activity,
            listOf("email", "public_profile")
        )
    }

    fun unregisterCallback() {
        pendingCallback = null
        try {
            LoginManager.getInstance().unregisterCallback(callbackManager)
        } catch (_: Exception) {}
    }

    fun logout() {
        try {
            LoginManager.getInstance().logOut()
        } catch (_: Exception) {}
    }
}