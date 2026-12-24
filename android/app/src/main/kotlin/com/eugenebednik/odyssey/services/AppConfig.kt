package com.eugenebednik.odyssey.services

import com.eugenebednik.odyssey.BuildConfig

/** Build-time configuration from odyssey.properties (see odyssey.example.properties). */
object AppConfig {
    val apiBaseUrl: String = BuildConfig.API_BASE_URL.trim().ifEmpty { "http://10.0.2.2:8080" }

    /** False means the built-in placeholder map, as on the iPhone without a key. */
    val hasMapsKey: Boolean = BuildConfig.HAS_MAPS_KEY

    /**
     * The web OAuth client the ID token is addressed to. Public by design: it names the app
     * asking for a sign-in, and the API checks the same value again as the token's audience.
     */
    val googleWebClientId: String = BuildConfig.GOOGLE_WEB_CLIENT_ID.trim()

    /**
     * A test build against the API of a development machine, which has a stand-in for
     * Google. The live API refuses it.
     */
    val hasMockIdentity: Boolean = BuildConfig.DEBUG && Regex("^https?://(localhost|127\\.0\\.0\\.1|10\\.0\\.2\\.2)(:|/|$)").containsMatchIn(apiBaseUrl)
}
