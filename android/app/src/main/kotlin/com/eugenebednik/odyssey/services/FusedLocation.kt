package com.eugenebednik.odyssey.services

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import com.eugenebednik.odyssey.core.Coordinate
import com.eugenebednik.odyssey.core.LocationError
import com.eugenebednik.odyssey.core.LocationProviding
import com.eugenebednik.odyssey.core.LocationWatch
import com.eugenebednik.odyssey.core.LocationWatching
import com.google.android.gms.location.CurrentLocationRequest
import com.google.android.gms.location.LocationAvailability
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.tasks.await

/**
 * One device fix, on request. Nothing is stored; the coordinate goes straight to the model. A
 * missing permission is asked for through [LocationPermission] (only a screen can show the
 * system dialog); refused, it is "denied". There is no deadline in here: the model has one, and it
 * starts when the question on screen has been answered.
 */
class FusedLocationProvider(private val context: Context, private val permission: LocationPermission) : LocationProviding {
    private val client by lazy { LocationServices.getFusedLocationProviderClient(context) }

    @OptIn(ExperimentalCoroutinesApi::class)
    @SuppressLint("MissingPermission") // Checked on the line before.
    override suspend fun currentLocation(): Coordinate {
        if (!context.hasLocationPermission() && !permission.request()) throw LocationError.Denied
        // A fix from the last minute is as good as a new one for "where am I", and it is instant.
        // High accuracy, because "balanced" never turns on GPS: outdoors without Wi-Fi it would find
        // nothing. One fix costs little battery.
        val request = CurrentLocationRequest.Builder()
            .setPriority(Priority.PRIORITY_HIGH_ACCURACY)
            .setMaxUpdateAgeMillis(60_000)
            .build()
        val fix = try {
            val cancel = CancellationTokenSource()
            client.getCurrentLocation(request, cancel.token).await(cancel)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: SecurityException) {
            throw LocationError.Denied
        } catch (_: Exception) {
            // Without Google's services on the phone, for one. It cannot tell, and that is all there is to say.
            throw LocationError.Unavailable
        }
        return Coordinate((fix ?: throw LocationError.Unavailable).latitude, fix.longitude)
    }
}

/** One watch of the device. [stop] ends it. */
fun interface DeviceWatch {
    fun stop()
}

/**
 * The person's own pin and a group trip both follow the phone, at the same time or not. The device is
 * watched once for both, and somebody who comes later hears the latest fix right away: a person who
 * stands still would otherwise not be heard of.
 */
class SharedLocationWatch(
    /** Runs what it is given a moment later, on the main thread. */
    private val soon: (() -> Unit) -> Unit = { work -> Handler(Looper.getMainLooper()).post(work) },
    private val device: (onFix: (Coordinate, Int?) -> Unit, onError: (Throwable) -> Unit) -> DeviceWatch,
) : LocationWatching {
    private class Listener(val onFix: (Coordinate, Int?) -> Unit, val onError: (Throwable) -> Unit)

    private val listeners = mutableListOf<Listener>()
    private var running: DeviceWatch? = null
    private var latest: Pair<Coordinate, Int?>? = null

    override fun watch(onFix: (Coordinate, Int?) -> Unit, onError: (Throwable) -> Unit): LocationWatch {
        val listener = Listener(onFix, onError)
        listeners += listener
        if (running == null) {
            val started = device(::fix, ::fail)
            // It may have said at once that there is nothing to watch.
            if (listeners.isEmpty()) started.stop() else running = started
        } else if (latest != null) {
            soon { latest?.let { (at, accuracy) -> if (listener in listeners) listener.onFix(at, accuracy) } }
        }
        return LocationWatch {
            listeners -= listener
            if (listeners.isEmpty()) end()
        }
    }

    private fun fix(at: Coordinate, accuracy: Int?) {
        latest = at to accuracy
        for (listener in listeners.toList()) listener.onFix(at, accuracy)
    }

    private fun fail(error: Throwable) {
        latest = null
        val told = listeners.toList()
        // "Cannot tell right now": it goes on. Anything else is the end of it.
        if (error !is LocationError.Unavailable) {
            listeners.clear()
            end()
        }
        for (listener in told) listener.onError(error)
    }

    private fun end() {
        running?.stop()
        running = null
        latest = null
    }
}

/**
 * Continuous position from the phone.
 *
 * Foreground only, deliberately, as on the iPhone: Odyssey asks for no background location
 * permission and runs no foreground service, and AppModel takes the watch down the moment the app
 * leaves the screen. That is what lets the privacy policy say "only while the app is open" and mean
 * it. It never asks for the permission either: only a press on something does.
 */
fun fusedLocationWatch(context: Context) = SharedLocationWatch { onFix, onError ->
    if (!context.packageManager.hasSystemFeature(PackageManager.FEATURE_LOCATION)) {
        onError(UnsupportedOperationException("This device has no location"))
        return@SharedLocationWatch DeviceWatch { }
    }
    if (!context.hasLocationPermission()) {
        onError(LocationError.Denied)
        return@SharedLocationWatch DeviceWatch { }
    }
    val client = LocationServices.getFusedLocationProviderClient(context)
    val callback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            val last = result.lastLocation ?: return
            // No accuracy means the phone could not work one out: say nothing rather than 0.
            onFix(Coordinate(last.latitude, last.longitude), if (last.hasAccuracy()) last.accuracy.roundToInt() else null)
        }

        override fun onLocationAvailability(now: LocationAvailability) {
            if (!now.isLocationAvailable) onError(LocationError.Unavailable)
        }
    }
    // Which end of the street someone is on is the whole point, so this is the one place Odyssey asks
    // for the better fix. Every five seconds, whether they moved or not: after a tunnel, somebody who
    // stands still has to be found again too.
    val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 5_000).build()
    try {
        client.requestLocationUpdates(request, callback, Looper.getMainLooper())
    } catch (_: SecurityException) {
        onError(LocationError.Denied)
    }
    DeviceWatch { client.removeLocationUpdates(callback) }
}
