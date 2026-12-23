package com.eugenebednik.odyssey

import android.app.Activity
import android.app.Application
import android.text.format.DateFormat
import androidx.browser.auth.AuthTabIntent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.eugenebednik.odyssey.core.ApiClient
import com.eugenebednik.odyssey.core.AppModel
import com.eugenebednik.odyssey.core.HandOver
import com.eugenebednik.odyssey.core.LegalModel
import com.eugenebednik.odyssey.core.Message
import com.eugenebednik.odyssey.core.PermissionState
import com.eugenebednik.odyssey.core.TimeFormat
import com.eugenebednik.odyssey.services.AppConfig
import com.eugenebednik.odyssey.services.AppleSignIn
import com.eugenebednik.odyssey.services.FusedLocationProvider
import com.eugenebednik.odyssey.services.GoogleSignIn
import com.eugenebednik.odyssey.services.Identity
import com.eugenebednik.odyssey.services.KeystoreTokenStore
import com.eugenebednik.odyssey.services.LocationPermission
import com.eugenebednik.odyssey.services.SharedPreferencesLegalStore
import com.eugenebednik.odyssey.services.SharedPreferencesStore
import com.eugenebednik.odyssey.services.SharedPreferencesTrips
import com.eugenebednik.odyssey.services.SignInFailure
import com.eugenebednik.odyssey.services.dayFile
import com.eugenebednik.odyssey.services.fusedLocationWatch
import com.eugenebednik.odyssey.ui.LegalPage
import com.eugenebednik.odyssey.ui.Phone
import kotlinx.coroutines.launch

/**
 * The app's models, built once and kept across rotation, the counterpart of OdysseyApp's @State.
 * Their work runs in [viewModelScope], on the main thread. When the system closes the app in the
 * background all of this goes; the day comes back from its file (`dayFile`).
 */
class AppViewModel(application: Application) : AndroidViewModel(application) {
    private val api = ApiClient(AppConfig.apiBaseUrl, accountStore = KeystoreTokenStore(application))
    private val tripStore = SharedPreferencesTrips(application)
    private val google = GoogleSignIn()
    private val apple = AppleSignIn()
    val locationPermission = LocationPermission()
    val legal = LegalModel(api, SharedPreferencesLegalStore(application))

    val app = AppModel(
        api = api,
        location = FusedLocationProvider(application, locationPermission),
        watcher = fusedLocationWatch(application),
        preferences = SharedPreferencesStore(application),
        dayStore = dayFile(application),
        passes = tripStore,
        leftTrips = tripStore,
        scope = viewModelScope,
        defaultTimeFormat = if (DateFormat.is24HourFormat(application)) TimeFormat.H24 else TimeFormat.H12,
    )

    /** One of the four texts about Odyssey is open, over everything else. */
    var page: LegalPage? by mutableStateOf(null)

    // region The location

    /** What the phone says now. Each time the app comes to the front, and after its own question. */
    fun checkPermission() = app.permissionChanged(locationPermission.state(getApplication<Application>()))

    /** The phone's own question has been answered. */
    fun answered(granted: Boolean) = locationPermission.answer(granted, ::checkPermission)

    /** "Show me on the map". Pressing it is what the location is asked for, so the question comes now. */
    fun shareLocation() {
        viewModelScope.launch {
            if (locationPermission.state(getApplication<Application>()) != PermissionState.Granted) locationPermission.request()
            checkPermission()
            app.trips.startSharing()
        }
    }

    // endregion

    // region Signing in

    /** Something before the API was asked. What the API says is in `trips.error`. */
    var signInProblem: String? by mutableStateOf(null)
        private set

    /** Apple's page is open in the browser for this attempt. */
    private var attempt: AppleSignIn.Attempt? = null

    private fun signIn(provider: Phone.Provider, ask: suspend () -> Identity) {
        signInProblem = null
        app.trips.dismissError()
        viewModelScope.launch {
            try {
                val identity = ask()
                app.trips.signIn(provider.wire, identity.idToken, identity.displayName)
            } catch (_: SignInFailure.Cancelled) {
                // Backing out is a choice.
            } catch (failure: SignInFailure) {
                signInProblem = failure.message
            }
        }
    }

    fun signInWithGoogle(activity: Activity) = signIn(Phone.Provider.Google) {
        if (AppConfig.googleWebClientId.isEmpty() && AppConfig.hasMockIdentity) mock(Phone.Provider.Google) else google.signIn(activity)
    }

    /** [open] shows Apple's page in the browser that is named. The answer comes to [appleAnswered]. */
    fun signInWithApple(activity: Activity, open: (AppleSignIn.Attempt, browser: String) -> Unit) {
        if (AppConfig.hasMockIdentity) return signIn(Phone.Provider.Apple) { mock(Phone.Provider.Apple) }
        signInProblem = null
        app.trips.dismissError()
        try {
            val browser = AppleSignIn.browser(activity) ?: throw SignInFailure.Because(AppleSignIn.NEEDS_CHROME)
            open(apple.begin().also { attempt = it }, browser)
        } catch (failure: SignInFailure) {
            signInProblem = failure.message
        }
    }

    fun appleAnswered(resultCode: Int, answer: String?) {
        // None: the system closed the app while Apple's page was open. There is nothing to check the
        // answer against, so it is not used.
        val asked = attempt ?: return
        attempt = null
        signIn(Phone.Provider.Apple) {
            if (resultCode != AuthTabIntent.RESULT_OK || answer == null) throw AppleSignIn.failure(resultCode)
            apple.finish(asked, answer)
        }
    }

    /** What the API of a development machine takes for a sign-in. */
    private fun mock(provider: Phone.Provider) = Identity("mock:${provider.wire}-local:local@example.com:Traveller", null)

    // endregion

    // region Handing over

    /** The phone's own menu is up for this. Kept here, so that a rebuilt screen does not open it again. */
    var inMenu: HandOver? = null

    /** The share menu is closed. [sent] = something was chosen in it. */
    fun linkHandedOver(sent: Boolean) {
        if (app.planner.handOver !is HandOver.Link) return
        if (sent) app.planner.closeSheet()
        app.planner.handedOver(sent)
    }

    /** [open] = the file can be looked at; null = nobody chose where to put it, or it did not work. */
    fun pdfSaved(open: (() -> Unit)?) {
        if (app.planner.handOver !is HandOver.Pdf) return
        if (open != null) app.planner.closeSheet()
        app.planner.handedOver(open != null)
        if (open != null) app.planner.tell(Message("Your day is saved as a PDF.", action = Message.Action("Open", open), seconds = 10))
    }

    // endregion
}
