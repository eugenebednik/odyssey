package com.eugenebednik.odyssey.services

import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import androidx.browser.auth.AuthTabIntent
import java.io.File
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/** Apple's page in the browser: what is asked, and which answers are believed. */
@RunWith(RobolectricTestRunner::class)
class AppleSignInTest {
    private val apple = AppleSignIn("com.eugenebednik.odyssey.web")

    private fun token(nonce: String): String {
        fun part(json: String) = Base64.getUrlEncoder().withoutPadding().encodeToString(json.encodeToByteArray())
        return "${part("""{"alg":"RS256"}""")}.${part("""{"sub":"001","nonce":"$nonce"}""")}.signature"
    }

    @Test
    fun asksForATokenAddressedToTheWebsite() {
        val asked = Uri.parse(apple.begin("state-1", "nonce-1").url)
        assertEquals("appleid.apple.com", asked.host)
        assertEquals("com.eugenebednik.odyssey.web", asked.getQueryParameter("client_id"))
        assertEquals("https://odyssey.eugenebednik.com/", asked.getQueryParameter("redirect_uri"))
        assertEquals("fragment", asked.getQueryParameter("response_mode"))
        assertEquals("nonce-1", asked.getQueryParameter("nonce"))
        assertEquals("state-1", asked.getQueryParameter("state"))
        // With a scope Apple would only answer with a form sent to the server.
        assertFalse("scope" in asked.queryParameterNames)
        assertTrue(apple.begin().url != apple.begin().url)
    }

    @Test
    fun believesOnlyTheAnswerToThisAttempt() {
        val attempt = apple.begin("state-1", "nonce-1")
        fun answer(state: String, nonce: String) = "https://odyssey.eugenebednik.com/#state=$state&code=c&id_token=${Uri.encode(token(nonce))}"
        val identity = apple.finish(attempt, answer("state-1", "nonce-1"))
        assertEquals(token("nonce-1"), identity.idToken)
        assertNull(identity.displayName)
        assertIs<SignInFailure.Because>(assertFailsWith<SignInFailure> { apple.finish(attempt, answer("state-2", "nonce-1")) })
        assertIs<SignInFailure.Because>(assertFailsWith<SignInFailure> { apple.finish(attempt, answer("state-1", "nonce-2")) })
        assertIs<SignInFailure.Because>(assertFailsWith<SignInFailure> { apple.finish(attempt, "https://odyssey.eugenebednik.com/") })
        // The token is behind the "#", where no server sees it.
        assertIs<SignInFailure.Because>(assertFailsWith<SignInFailure> { apple.finish(attempt, answer("state-1", "nonce-1").replace('#', '?')) })
    }

    @Test
    fun closingThePageIsNoError() {
        val attempt = apple.begin("state-1", "nonce-1")
        assertIs<SignInFailure.Cancelled>(assertFailsWith<SignInFailure> { apple.finish(attempt, "https://odyssey.eugenebednik.com/#state=state-1&error=user_cancelled_authorize") })
        assertIs<SignInFailure.Cancelled>(AppleSignIn.failure(AuthTabIntent.RESULT_CANCELED))
        // Until the website names this app's signing key, the answer cannot come back to it.
        assertIs<SignInFailure.Because>(AppleSignIn.failure(AuthTabIntent.RESULT_VERIFICATION_FAILED))
    }

    @Test
    fun aBuildWithoutTheNameOfTheWebsiteSaysSo() {
        assertIs<SignInFailure.Because>(assertFailsWith<SignInFailure> { AppleSignIn("").begin() })
    }

    /** Installs a browser, as the phone would list it. */
    private fun browser(name: String, isDefault: Boolean, authTab: Boolean) {
        val packages = shadowOf(RuntimeEnvironment.getApplication().packageManager)
        val service = ComponentName(name, "$name.Service")
        packages.addServiceIfNotPresent(service)
        packages.addIntentFilterForService(service, IntentFilter("android.support.customtabs.action.CustomTabsService").apply {
            if (authTab) addCategory("androidx.browser.auth.category.AuthTab")
        })
        if (!isDefault) return
        val page = ComponentName(name, "$name.Page")
        packages.addActivityIfNotPresent(page)
        packages.addIntentFilterForActivity(page, IntentFilter(Intent.ACTION_VIEW).apply {
            addCategory(Intent.CATEGORY_DEFAULT)
            addCategory(Intent.CATEGORY_BROWSABLE)
            addDataScheme("http")
        })
    }

    @Test
    fun opensInABrowserThatCanHandTheAnswerBack() {
        val context = RuntimeEnvironment.getApplication()
        assertNull(AppleSignIn.browser(context))
        // Their own cannot, and there is no other.
        browser("org.example.browser", isDefault = true, authTab = false)
        assertNull(AppleSignIn.browser(context))
        // Chrome is there as well, though it is not the one they use.
        browser("com.android.chrome", isDefault = false, authTab = true)
        assertEquals("com.android.chrome", AppleSignIn.browser(context))
    }

    @Test
    fun theirOwnBrowserComesFirst() {
        browser("org.example.browser", isDefault = true, authTab = true)
        browser("com.android.chrome", isDefault = false, authTab = true)
        assertEquals("org.example.browser", AppleSignIn.browser(RuntimeEnvironment.getApplication()))
    }

    /** From Android 11 on no browser is found without it, and nothing on this computer would tell. */
    @Test
    fun theManifestAsksToSeeTheBrowsers() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        assertTrue("android.support.customtabs.action.CustomTabsService" in manifest.substringAfter("<queries>").substringBefore("</queries>"))
    }
}
