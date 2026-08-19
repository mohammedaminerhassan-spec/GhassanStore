package com.example.data.auth

import android.app.Activity
import com.facebook.CallbackManager
import com.facebook.FacebookCallback
import com.facebook.FacebookException
import com.facebook.AccessToken
import com.facebook.login.LoginManager
import com.facebook.login.LoginResult

// ─────────────────────────────────────────────────────────────────────────
// Singleton holder for the Facebook SDK pieces that need to survive
// across recompositions and activity restarts:
//  - CallbackManager (fed from MainActivity.onActivityResult)
//  - the active login callback
// ─────────────────────────────────────────────────────────────────────────
object FacebookAuth {

    val callbackManager: CallbackManager = CallbackManager.Factory.create()

    @Volatile
    private var pendingCallback: ((String) -> Unit)? = null

    fun registerCallback(onSuccess: (accessToken: String) -> Unit, onError: (String) -> Unit) {
        pendingCallback = onSuccess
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

    fun login(activity: Activity) {
        if (AccessToken.isCurrentAccessTokenActive()) {
            LoginManager.getInstance().logOut()
        }
        LoginManager.getInstance().logInWithReadPermissions(
            activity,
            listOf("email", "public_profile")
        )
    }

    fun logout() {
        try {
            LoginManager.getInstance().logOut()
        } catch (_: Exception) {}
    }
}