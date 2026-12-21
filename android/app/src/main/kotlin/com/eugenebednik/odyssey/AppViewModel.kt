package com.eugenebednik.odyssey

import android.app.Activity
import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.viewModelScope
import com.eugenebednik.odyssey.core.ApiClient
import com.eugenebednik.odyssey.core.AppLink
import com.eugenebednik.odyssey.core.LegalModel
import com.eugenebednik.odyssey.core.PlanLinkModel
import com.eugenebednik.odyssey.core.PlannerModel
import com.eugenebednik.odyssey.core.TripModel
import com.eugenebednik.odyssey.services.AppConfig
import com.eugenebednik.odyssey.services.FusedLocationProvider
import com.eugenebednik.odyssey.services.FusedLocationWatcher
import com.eugenebednik.odyssey.services.GoogleSignIn
import com.eugenebednik.odyssey.services.KeystoreTokenStore
import com.eugenebednik.odyssey.services.LocationPermission
import com.eugenebednik.odyssey.services.SharedPreferencesLegalStore
import com.eugenebednik.odyssey.services.SharedPreferencesStore
import com.eugenebednik.odyssey.services.SharedPreferencesTrips
import kotlinx.coroutines.launch

/**
 * The app's models, built once and kept across rotation, the counterpart of OdysseyApp's @State.
 * Their work runs in [viewModelScope], on the main thread.
 */
class AppViewModel(application: Application) : AndroidViewModel(application) {
    val api = ApiClient(AppConfig.apiBaseUrl, accountStore = KeystoreTokenStore(application))
    val locationPermission = LocationPermission()
    val planner = PlannerModel(api, FusedLocationProvider(application, locationPermission), SharedPreferencesStore(application))
    val legal = LegalModel(api, SharedPreferencesLegalStore(application))
    private val tripStore = SharedPreferencesTrips(application)
    val trips = TripModel(api, FusedLocationWatcher(application), tripStore, tripStore, viewModelScope)
    val links = PlanLinkModel(api)
    private val google = GoogleSignIn()

    /**
     * Whether the launch-time "try the device first" has run. Kept here, not in the screen, so
     * turning the phone (which rebuilds the screen) does not locate again.
     */
    var triedDeviceLocation = false

    /** Debug builds only: a panel to open on launch, from `adb shell am start -e odysseyPanel privacy`. */
    var debugPanel: String? by mutableStateOf(null)

    /**
     * Sharing runs only while Odyssey is on screen. Leaving it stops the device reporting
     * without withdrawing consent (the position already sent ages out on its own), which is
     * what lets the privacy policy say "only while the app is open". The process lifecycle,
     * not the activity's, so turning the phone does not count as leaving.
     */
    private val leaving = object : DefaultLifecycleObserver {
        override fun onStop(owner: LifecycleOwner) = trips.stopWatching()
    }

    init {
        ProcessLifecycleOwner.get().lifecycle.addObserver(leaving)
        viewModelScope.launch { trips.restore() }
    }

    val canSignIn: Boolean get() = google.isConfigured

    /** A tapped trip or plan link: through App Links for https, or the odyssey:// scheme. */
    fun open(link: AppLink) {
        viewModelScope.launch {
            when (link) {
                is AppLink.Trip -> trips.open(link.code)
                is AppLink.Plan -> links.open(link.id)
            }
        }
    }

    /** Carries out "Sign in with Google" and hands the identity token to the trip model. */
    fun signIn(activity: Activity) {
        viewModelScope.launch {
            try {
                val identity = google.signIn(activity)
                trips.signIn("google", identity.idToken, identity.displayName)
            } catch (_: GoogleSignIn.Failure.Cancelled) {
                // Backing out of the sheet is not an error worth shouting about.
            } catch (failure: GoogleSignIn.Failure) {
                trips.reportSignInProblem(failure.message ?: "Could not sign in with Google. Try again.")
            }
        }
    }

    override fun onCleared() {
        ProcessLifecycleOwner.get().lifecycle.removeObserver(leaving)
    }
}
