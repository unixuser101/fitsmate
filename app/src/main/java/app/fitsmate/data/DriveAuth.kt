package app.fitsmate.data

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.tasks.await
import java.io.IOException

/**
 * Google sign-in for Drive. FitsMate asks only for `drive.file`: it can see and change the files
 * it uploads, nothing else in your Drive.
 */
object DriveAuth {
    const val SCOPE = "https://www.googleapis.com/auth/drive.file"
    private val request = AuthorizationRequest.builder().setRequestedScopes(listOf(Scope(SCOPE))).build()

    sealed interface Outcome {
        data class Token(val accessToken: String) : Outcome
        /** The user must approve in a Google screen first: launch this. */
        data class NeedsConsent(val intent: PendingIntent) : Outcome
    }

    suspend fun authorize(context: Context): Outcome {
        val result = Identity.getAuthorizationClient(context).authorize(request).await()
        if (result.hasResolution()) {
            return Outcome.NeedsConsent(result.pendingIntent ?: throw IOException("Google sign-in could not start"))
        }
        return Outcome.Token(result.accessToken ?: throw IOException("Google did not return an access token"))
    }

    /** Reads the result of the consent screen. */
    fun tokenFromConsent(context: Context, data: Intent?): String {
        val result = Identity.getAuthorizationClient(context).getAuthorizationResultFromIntent(data)
        return result.accessToken ?: throw IOException("Google did not return an access token")
    }

    /** A token without any UI, for background uploads. Null means the user must sign in again in the app. */
    suspend fun silentToken(context: Context): String? =
        (runCatching { authorize(context) }.getOrNull() as? Outcome.Token)?.accessToken

    fun isLinked(context: Context) = context.getSharedPreferences("fitsmate", Context.MODE_PRIVATE).getBoolean("driveLinked", false)
    fun setLinked(context: Context, linked: Boolean) =
        context.getSharedPreferences("fitsmate", Context.MODE_PRIVATE).edit().putBoolean("driveLinked", linked).apply()
}
