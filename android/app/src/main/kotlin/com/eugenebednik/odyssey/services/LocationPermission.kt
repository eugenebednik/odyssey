package com.eugenebednik.odyssey.services

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.core.content.getSystemService
import androidx.core.location.LocationManagerCompat
import com.eugenebednik.odyssey.core.PermissionState
import kotlinx.coroutines.CompletableDeferred

/** True when the person has let Odyssey use the location while it is open (precise or approximate). */
fun Context.hasLocationPermission(): Boolean =
    ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

/** Location is switched on for the phone as a whole, whatever Odyssey may do with it. */
fun Context.locationIsOn(): Boolean = getSystemService<LocationManager>()?.let(LocationManagerCompat::isLocationEnabled) == true

/**
 * Whether the location may be used, and the phone's own question about it.
 *
 * Only the screen can show the question: it watches [pending], launches the request and passes the
 * answer to [answer]. Lives in the ViewModel, so a rotation mid-dialog does not lose it.
 */
class LocationPermission {
    /** A request waiting for the person to answer the system dialog. */
    var pending: CompletableDeferred<Boolean>? by mutableStateOf(null)
        private set

    /** The dialog for [pending] is already up; a rebuilt screen must not open a second one. */
    var isShowing = false

    /**
     * They said no since the app was opened. Android does not tell "never asked" from "asked, and
     * never again": after a new start the question is simply asked again, and a phone that no longer
     * shows it answers no by itself, at once.
     */
    private var refused = false

    /** [on] = location is switched on for the phone as a whole. Off is a no, too: nothing would come. */
    fun state(granted: Boolean, on: Boolean): PermissionState = when {
        !granted -> if (refused) PermissionState.Denied else PermissionState.Prompt
        !on -> PermissionState.Denied
        else -> PermissionState.Granted
    }

    fun state(context: Context) = state(context.hasLocationPermission(), context.locationIsOn())

    suspend fun request(): Boolean {
        // Two callers at once share one dialog.
        pending?.let { return it.await() }
        val answer = CompletableDeferred<Boolean>()
        pending = answer
        return try {
            answer.await()
        } finally {
            if (pending === answer) pending = null
            isShowing = false
        }
    }

    /** [tell] hears of the new state before whoever asked goes on: a deadline starts with it. */
    fun answer(granted: Boolean, tell: () -> Unit) {
        refused = !granted
        tell()
        pending?.complete(granted)
    }
}
