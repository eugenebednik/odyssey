package com.eugenebednik.odyssey

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.browser.auth.AuthTabIntent
import androidx.browser.customtabs.CustomTabColorSchemeParams
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.graphics.toArgb
import androidx.core.app.PendingIntentCompat
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewModelScope
import com.eugenebednik.odyssey.core.HandOver
import com.eugenebednik.odyssey.core.Message
import com.eugenebednik.odyssey.core.Sheet
import com.eugenebednik.odyssey.services.AppConfig
import com.eugenebednik.odyssey.services.AppleSignIn
import com.eugenebednik.odyssey.services.hasLocationPermission
import com.eugenebednik.odyssey.services.locationIsOn
import com.eugenebednik.odyssey.theme.Nocturne
import com.eugenebednik.odyssey.theme.OdysseyTheme
import com.eugenebednik.odyssey.ui.LegalPage
import com.eugenebednik.odyssey.ui.LocalAppScope
import com.eugenebednik.odyssey.ui.LocalPhone
import com.eugenebednik.odyssey.ui.Phone
import com.eugenebednik.odyssey.ui.RootScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The one screen Android knows. It shows the app's models and does for them what only an activity
 * can: the phone's own questions, its share and save menus, the browser, and signing in.
 */
class MainActivity : ComponentActivity(), Phone {
    private val model: AppViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // Which app was chosen is not looked at, only that one was.
        ContextCompat.registerReceiver(this, chosen, IntentFilter(CHOSEN), ContextCompat.RECEIVER_NOT_EXPORTED)
        // A link that launched the app. Not again after a rotation: the model already has it.
        if (savedInstanceState == null) handle(intent)
        setContent {
            OdysseyTheme {
                CompositionLocalProvider(LocalAppScope provides model.viewModelScope, LocalPhone provides this) {
                    RootScreen(
                        app = model.app, legal = model.legal, page = model.page, onPage = { model.page = it }, onShareLocation = model::shareLocation,
                    )
                }
                val asked = model.locationPermission.pending
                LaunchedEffect(asked) {
                    if (asked == null || model.locationPermission.isShowing) return@LaunchedEffect
                    model.locationPermission.isShowing = true
                    askForLocation.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                }
                val done = model.app.planner.handOver
                LaunchedEffect(done) { if (done != null) handOver(done) }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // It can have been changed in the phone's settings meanwhile.
        model.checkPermission()
        model.app.cameOnScreen()
    }

    override fun onStop() {
        super.onStop()
        // Turning the phone rebuilds this screen; it is not leaving.
        if (!isChangingConfigurations) model.app.leftScreen()
    }

    override fun onDestroy() {
        super.onDestroy()
        unregisterReceiver(chosen)
    }

    // region Links

    /** singleTask: a link tapped while Odyssey is open arrives here instead of a new screen. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent?) {
        intent ?: return
        intent.dataString?.let(::open)
        if (BuildConfig.DEBUG) {
            // `adb shell am start -n com.eugenebednik.odyssey/.MainActivity -e odysseyPlanLink ID`
            // opens a shared day as a link would, without the "Open with" chooser a screenshot
            // run cannot answer. `odysseyInvite CODE` does the same for a trip, and
            // `odysseyPanel menu|how|privacy|cookies|terms` opens that.
            intent.getStringExtra("odysseyPlanLink")?.let { open("odyssey://p/$it") }
            intent.getStringExtra("odysseyInvite")?.let { open("odyssey://t/$it") }
            intent.getStringExtra("odysseyPanel")?.let { name ->
                model.page = LegalPage.entries.firstOrNull { it.name.equals(name, ignoreCase = true) }
                if (name == "menu") model.app.planner.openSheet(Sheet.Menu)
            }
        }
    }

    private fun open(url: String) {
        if (model.app.open(url)) model.page = null
    }

    // endregion

    // region The phone's own question about the location

    private val askForLocation = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        // An empty answer means the question was taken off the screen before it was answered. What
        // holds is what the phone says.
        model.answered(hasLocationPermission())
    }

    override val locationIsOff: Boolean get() = hasLocationPermission() && !locationIsOn()

    override fun openSettings() {
        val app = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
        go(if (locationIsOff) Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS) else app)
    }

    // endregion

    // region Out of the app

    override val isTablet: Boolean get() = resources.configuration.smallestScreenWidthDp >= 600

    override fun openMaps(url: String) = go(Intent(Intent.ACTION_VIEW, url.toUri()))

    override fun openPage(url: String) {
        val dark = CustomTabColorSchemeParams.Builder().setToolbarColor(Nocturne.canvas.toArgb()).setNavigationBarColor(Nocturne.canvas.toArgb()).build()
        val tab = CustomTabsIntent.Builder().setColorScheme(CustomTabsIntent.COLOR_SCHEME_DARK).setDefaultColorSchemeParams(dark).setShowTitle(true).build()
        try {
            tab.launchUrl(this, url.toUri())
        } catch (_: ActivityNotFoundException) {
            nothingToOpenWith()
        }
    }

    private fun go(intent: Intent) {
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            nothingToOpenWith()
        }
    }

    private fun nothingToOpenWith() = model.app.planner.tell(Message("This phone has no app that can open that. Install a browser, then try again.", seconds = 10))

    // endregion

    // region Sharing

    private fun sendIntent(text: String) = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)

    override fun send(text: String) = startActivity(Intent.createChooser(sendIntent(text), null))

    private val chosen = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = model.linkHandedOver(sent = true)
    }

    private val shareMenu = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        lifecycleScope.launch {
            // It says only that the menu is closed. [chosen] has been told by now if something was
            // picked in it, or is about to be.
            delay(500)
            model.linkHandedOver(sent = false)
        }
    }

    private val savePlace = registerForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { place -> writePdf(place) }

    private fun handOver(done: HandOver) {
        // The phone was turned while its menu is up: it is still there.
        if (model.inMenu === done) return
        model.inMenu = done
        try {
            when (done) {
                is HandOver.Link -> {
                    val told = PendingIntentCompat.getBroadcast(this, 0, Intent(CHOSEN).setPackage(packageName), 0, false)
                    shareMenu.launch(Intent.createChooser(sendIntent(done.link.url), null, told?.intentSender))
                }
                // Into a folder of their choice. Not through a copy in the app's own storage: the page
                // shows where the day starts, and nothing would ever take that copy away.
                is HandOver.Pdf -> savePlace.launch(done.filename)
            }
        } catch (_: ActivityNotFoundException) {
            model.linkHandedOver(sent = false)
            model.pdfSaved(null)
            nothingToOpenWith()
        }
    }

    private fun writePdf(place: Uri?) {
        val pdf = model.app.planner.handOver as? HandOver.Pdf
        lifecycleScope.launch {
            val written = place != null && withContext(Dispatchers.IO) {
                runCatching {
                    // Nothing to write: the system closed the app while the menu was open. An empty
                    // file would only be taken for the day.
                    if (pdf == null) DocumentsContract.deleteDocument(contentResolver, place)
                    contentResolver.openOutputStream(place).use { checkNotNull(it).write(checkNotNull(pdf).bytes) }
                }.isSuccess
            }
            model.pdfSaved(if (written) ({ go(Intent(Intent.ACTION_VIEW).setDataAndType(place, "application/pdf").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }) else null)
            if (place != null && !written) model.app.planner.tell(Message("I couldn't save the PDF there. Try another folder.", seconds = 10))
        }
    }

    // endregion

    // region Signing in

    /** Registered with the activity, so that the answer finds it again after a rotation. */
    private val applePage = AuthTabIntent.registerActivityResultLauncher(this) { model.appleAnswered(it.resultCode, it.resultUri?.toString()) }

    override fun signIn(provider: Phone.Provider) = when (provider) {
        Phone.Provider.Google -> model.signInWithGoogle(this)
        Phone.Provider.Apple -> model.signInWithApple(this) { attempt, browser ->
            AuthTabIntent.Builder().build().apply { intent.setPackage(browser) }.launch(applePage, attempt.url.toUri(), AppConfig.WEB_HOST, AppleSignIn.PATH)
        }
    }

    override val signInProblem: String? get() = model.signInProblem

    // endregion

    private companion object {
        const val CHOSEN = "com.eugenebednik.odyssey.LINK_SENT"
    }
}
