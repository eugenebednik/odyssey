package com.eugenebednik.odyssey

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.CompositionLocalProvider
import androidx.lifecycle.viewModelScope
import com.eugenebednik.odyssey.core.AppLink
import com.eugenebednik.odyssey.theme.OdysseyTheme
import com.eugenebednik.odyssey.ui.LocalAppScope
import com.eugenebednik.odyssey.ui.RootScreen

class MainActivity : ComponentActivity() {
    private val app: AppViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // A link that launched the app. Not again after a rotation: the model already has it.
        if (savedInstanceState == null) handle(intent)
        setContent {
            OdysseyTheme {
                CompositionLocalProvider(LocalAppScope provides app.viewModelScope) {
                    RootScreen(app, onSignIn = { app.signIn(this) })
                }
            }
        }
    }

    /** singleTask: a link tapped while Odyssey is open arrives here instead of a new screen. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent?) {
        intent ?: return
        intent.dataString?.let { AppLink.parse(it) }?.let(app::open)
        if (BuildConfig.DEBUG) {
            // `adb shell am start -n com.eugenebednik.odyssey/.MainActivity -e odysseyPlanLink ID`
            // opens a shared plan as a link would, without the "Open with" chooser a screenshot
            // run cannot answer. `odysseyInvite CODE` does the same for a trip, and
            // `odysseyPanel privacy|trip|…` opens that panel.
            intent.getStringExtra("odysseyPlanLink")?.let { app.open(AppLink.Plan(it)) }
            intent.getStringExtra("odysseyInvite")?.let { app.open(AppLink.Trip(it)) }
            intent.getStringExtra("odysseyPanel")?.let { app.debugPanel = it }
        }
    }
}
