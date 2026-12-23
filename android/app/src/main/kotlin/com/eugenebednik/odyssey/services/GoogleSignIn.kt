package com.eugenebednik.odyssey.services

import android.app.Activity
import android.util.Base64
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import java.security.SecureRandom
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Sign in with Google, through Android's own account sheet (Credential Manager). Odyssey never
 * sees a password: Google hands back an ID token addressed to the web client, and the API checks
 * its signature against Google's published keys and its audience before believing any of it.
 * Nothing here decides who anybody is.
 */
class GoogleSignIn(private val webClientId: String = AppConfig.googleWebClientId) {
    sealed class Failure(message: String) : Exception(message) {
        data object NotConfigured : Failure("Sign-in with Google is not set up in this build.")
        data object Cancelled : Failure("Sign-in was cancelled.")

        /** The phone has no Google account to offer. */
        data object NoAccount : Failure("Add a Google account to this phone in Settings, then try again.")
        data class Unusable(val reason: String) : Failure(reason)
    }

    data class Identity(val idToken: String, val displayName: String?)

    val isConfigured: Boolean get() = webClientId.isNotEmpty()

    suspend fun signIn(activity: Activity): Identity {
        if (!isConfigured) throw Failure.NotConfigured
        val nonce = randomToken()
        // The explicit "Sign in with Google" sheet: the person picks the account every time.
        // Phones get handed round, and joining a trip as the wrong person is worse than a tap.
        val option = GetSignInWithGoogleOption.Builder(webClientId).setNonce(nonce).build()
        val request = GetCredentialRequest.Builder().addCredentialOption(option).build()

        val credential = try {
            CredentialManager.create(activity).getCredential(activity, request).credential
        } catch (_: GetCredentialCancellationException) {
            throw Failure.Cancelled
        } catch (_: NoCredentialException) {
            throw Failure.NoAccount
        } catch (error: GetCredentialException) {
            throw Failure.Unusable(error.message ?: "Google sign-in did not finish.")
        }

        if (credential !is CustomCredential || credential.type != GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
            throw Failure.Unusable("Google answered with something other than a sign-in.")
        }
        val google = GoogleIdTokenCredential.createFrom(credential.data)
        // The nonce rides inside the token as a claim: a token that does not carry ours does
        // not answer this attempt.
        if (nonceClaim(google.idToken) != nonce) throw Failure.Unusable("That sign-in did not match this attempt. Try again.")
        return Identity(google.idToken, google.displayName)
    }

    private fun randomToken(): String {
        val bytes = ByteArray(24).also { SecureRandom().nextBytes(it) }
        return Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    }

    private fun nonceClaim(idToken: String): String? = runCatching {
        val payload = idToken.split(".")[1]
        val json = Base64.decode(payload, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING).decodeToString()
        Json.parseToJsonElement(json).jsonObject["nonce"]?.jsonPrimitive?.content
    }.getOrNull()
}
