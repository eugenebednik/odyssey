package com.eugenebednik.odyssey.services

import android.app.Activity
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import java.security.SecureRandom
import java.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Who somebody is, as Apple or Google say. The API checks the token before believing any of it. */
data class Identity(val idToken: String, val displayName: String?)

/** Why nobody is signed in. The message is for the person who pressed the button. */
sealed class SignInFailure(message: String) : Exception(message) {
    /** They backed out. Not an error worth a word. */
    data object Cancelled : SignInFailure("Sign-in was cancelled.")
    class Because(message: String) : SignInFailure(message)
}

/** Made for one attempt, and to be found again in what comes back. */
internal fun randomToken(): String {
    val bytes = ByteArray(24).also { SecureRandom().nextBytes(it) }
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
}

/**
 * The nonce rides inside the token as a claim: a token that does not carry ours does not answer this
 * attempt. Read without verifying anything, which is the API's to do.
 */
internal fun nonceClaim(idToken: String): String? = runCatching {
    val json = Base64.getUrlDecoder().decode(idToken.split(".")[1]).decodeToString()
    Json.parseToJsonElement(json).jsonObject["nonce"]?.jsonPrimitive?.content
}.getOrNull()

/**
 * Sign in with Google, through Android's own account sheet (Credential Manager). Odyssey never
 * sees a password: Google hands back an ID token addressed to the web client, and the API checks
 * its signature against Google's published keys and its audience before believing any of it.
 * Nothing here decides who anybody is.
 */
class GoogleSignIn(private val webClientId: String = AppConfig.googleWebClientId) {
    suspend fun signIn(activity: Activity): Identity {
        if (webClientId.isEmpty()) throw SignInFailure.Because("Signing in with Google isn't set up in this build yet. Use Apple instead.")
        val nonce = randomToken()
        // The explicit "Sign in with Google" sheet: the person picks the account every time.
        // Phones get handed round, and joining a trip as the wrong person is worse than a tap.
        val option = GetSignInWithGoogleOption.Builder(webClientId).setNonce(nonce).build()
        val request = GetCredentialRequest.Builder().addCredentialOption(option).build()

        val credential = try {
            CredentialManager.create(activity).getCredential(activity, request).credential
        } catch (_: GetCredentialCancellationException) {
            throw SignInFailure.Cancelled
        } catch (_: NoCredentialException) {
            throw SignInFailure.Because("Add a Google account to this phone in Settings, then try again.")
        } catch (_: GetCredentialException) {
            throw SignInFailure.Because("Could not sign in with Google. Try again.")
        }

        if (credential !is CustomCredential || credential.type != GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
            throw SignInFailure.Because("Could not sign in with Google. Try again.")
        }
        val google = GoogleIdTokenCredential.createFrom(credential.data)
        // The nonce rides inside the token as a claim: a token that does not carry ours does
        // not answer this attempt.
        if (nonceClaim(google.idToken) != nonce) throw SignInFailure.Because("That sign-in did not match this attempt. Try again.")
        return Identity(google.idToken, google.displayName)
    }
}
