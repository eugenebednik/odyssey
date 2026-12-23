package com.eugenebednik.odyssey.services

import android.content.Context
import android.net.Uri
import androidx.browser.auth.AuthTabIntent
import androidx.browser.customtabs.CustomTabsClient
import com.eugenebednik.odyssey.core.Url

/**
 * Sign in with Apple. Apple has nothing for Android itself, so its own page opens in the browser, in
 * a tab that hands the answer straight back to the app (Chrome's Auth Tab) and nothing else: Odyssey
 * never sees what is typed there.
 *
 * It is the sign-in of the website, to the same address. The browser only gives the answer to an app
 * that the website names as its own (/.well-known/assetlinks.json), so it works once this app's
 * signing key is in there. As with Google, the token is not trusted here: the API checks its
 * signature against Apple's published keys, and who it is addressed to.
 */
class AppleSignIn(private val servicesId: String = AppConfig.appleServicesId) {
    /** One attempt: what was sent along has to come back with the answer. */
    class Attempt internal constructor(val url: String, internal val state: String, internal val nonce: String)

    /**
     * Without a scope, so without asking for a name and an address: with one, Apple answers only
     * with a form sent to the website's server. The API has a stand-in name for an account without one.
     */
    fun begin(state: String = randomToken(), nonce: String = randomToken()): Attempt {
        if (servicesId.isEmpty()) throw SignInFailure.Because("Signing in with Apple isn't set up in this build yet. Use Google instead.")
        val items = listOf(
            "client_id" to servicesId, "redirect_uri" to "https://${AppConfig.WEB_HOST}$PATH", "response_type" to "code id_token",
            "response_mode" to "fragment", "state" to state, "nonce" to nonce,
        )
        return Attempt("https://appleid.apple.com/auth/authorize?" + Url.query(items), state, nonce)
    }

    /** The page Apple sent the browser to when it was done: the answer stands behind the `#`. */
    fun finish(attempt: Attempt, answer: String): Identity {
        val items = answer.substringAfter('#', "").split('&').associate { it.substringBefore('=') to Uri.decode(it.substringAfter('=', "")) }
        if (items["error"] == "user_cancelled_authorize") throw SignInFailure.Cancelled
        val token = items["id_token"]?.takeIf { it.isNotEmpty() } ?: throw SignInFailure.Because("Could not sign in with Apple. Try again.")
        if (items["state"] != attempt.state || nonceClaim(token) != attempt.nonce) {
            throw SignInFailure.Because("That sign-in did not match this attempt. Try again.")
        }
        return Identity(token, null)
    }

    companion object {
        const val PATH = "/"

        /** In words, what became of the tab, when it did not come back with an answer. */
        fun failure(resultCode: Int): SignInFailure = when (resultCode) {
            AuthTabIntent.RESULT_CANCELED -> SignInFailure.Cancelled
            AuthTabIntent.RESULT_VERIFICATION_FAILED, AuthTabIntent.RESULT_VERIFICATION_TIMED_OUT ->
                SignInFailure.Because("Signing in with Apple doesn't work on Android yet. Use Google instead.")
            else -> SignInFailure.Because("Could not sign in with Apple. Try again.")
        }

        /**
         * The browser that can hand Apple's answer back to this app: the person's own, or else Chrome.
         * Another one would open the page as well, and then keep the answer to itself. Android tells
         * of browsers only because of the `queries` in the manifest.
         */
        fun browser(context: Context): String? =
            listOfNotNull(CustomTabsClient.getPackageName(context, null), CHROME).firstOrNull { CustomTabsClient.isAuthTabSupported(context, it) }

        private const val CHROME = "com.android.chrome"

        const val NEEDS_CHROME = "Signing in with Apple needs an up-to-date Chrome on this phone. Update it and try again, or use Google."
    }
}
