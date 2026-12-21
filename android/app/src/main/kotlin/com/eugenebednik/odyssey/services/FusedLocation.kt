package com.eugenebednik.odyssey.services

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Looper
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.eugenebednik.odyssey.core.Coordinate
import com.eugenebednik.odyssey.core.LocationError
import com.eugenebednik.odyssey.core.LocationProviding
import com.eugenebednik.odyssey.core.LocationWatch
import com.eugenebednik.odyssey.core.LocationWatching
import com.google.android.gms.location.CurrentLocationRequest
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import kotlin.math.roundToInt
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout

/** True when the person has let Odyssey use the location while it is open (precise or approximate). */
fun Context.hasLocationPermission(): Boolean =
    ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

/**
 * One device fix, on request. Nothing is stored; the coordinate goes straight to the model. A
 * missing permission is asked for through [LocationPermission] (only a screen can show the
 * system dialog); refused, it is "denied".
 */
class FusedLocationProvider(
    private val context: Context,
    /** Shows the system's permission dialog and waits for the answer; null fails straight away. */
    private val permission: LocationPermission? = null,
    private val timeoutMillis: Long = 12_000,
) : LocationProviding {
    private val client = LocationServices.getFusedLocationProviderClient(context)

    @SuppressLint("MissingPermission") // Checked on the line before.
    override suspend fun currentLocation(): Coordinate {
        if (!context.hasLocationPermission()) {
            // The wait for an answer is not part of the timeout below: reading the dialog is not
            // the phone being slow.
            permission?.request()
            if (!context.hasLocationPermission()) throw LocationError.Denied
        }
        val cancel = CancellationTokenSource()
        val fix = try {
            withTimeout(timeoutMillis) {
                // A fix from the last minute is as good as a new one for "where am I", and it is
                // instant: the iPhone's Core Location answers the same way. High accuracy, because
                // "balanced" never turns on GPS: outdoors without Wi-Fi it would find nothing,
                // where the iPhone's 100 m request would use GPS. One fix costs little battery.
                val request = CurrentLocationRequest.Builder()
                    .setPriority(Priority.PRIORITY_HIGH_ACCURACY)
                    .setMaxUpdateAgeMillis(60_000)
                    .setDurationMillis(timeoutMillis)
                    .build()
                client.getCurrentLocation(request, cancel.token).await()
            }
        } catch (_: TimeoutCancellationException) {
            cancel.cancel()
            throw LocationError.TimedOut
        } catch (_: SecurityException) {
            throw LocationError.Denied
        }
        // Null: location is switched off on the phone, or there is no fix to be had.
        fix ?: throw LocationError.Unavailable
        return Coordinate(fix.latitude, fix.longitude)
    }
}

/**
 * Continuous position, for sharing where you are inside a group trip.
 *
 * Foreground only, deliberately, as on the iPhone: Odyssey asks for no background location
 * permission and runs no foreground service, and the updates are taken down the moment the app
 * leaves the screen and put back when it returns. That is what lets the privacy policy say
 * "only while the app is open" and mean it.
 */
class FusedLocationWatcher(private val context: Context) : LocationWatching {
    private val client = LocationServices.getFusedLocationProviderClient(context)

    override fun watch(onFix: (Coordinate, Int?) -> Unit, onError: (Throwable) -> Unit): LocationWatch {
        if (!context.hasLocationPermission()) {
            onError(LocationError.Denied)
            return LocationWatch { }
        }
        val callback = object : LocationCallback() {
            override fun onLocationResult(result: LocationResult) {
                val last = result.lastLocation ?: return
                // No accuracy means the phone could not work one out: say nothing rather than 0.
                val accuracy = if (last.hasAccuracy()) last.accuracy.roundToInt() else null
                onFix(Coordinate(last.latitude, last.longitude), accuracy)
            }
        }
        // Which end of the street someone is on is the whole point, so this is the one place
        // Odyssey asks for the better fix, and only after a real move of 10 m.
        val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 5_000)
            .setMinUpdateDistanceMeters(10f)
            .build()

        var running = false
        @SuppressLint("MissingPermission")
        fun start() {
            if (running) return
            try {
                client.requestLocationUpdates(request, callback, Looper.getMainLooper())
                running = true
            } catch (_: SecurityException) {
                onError(LocationError.Denied)
            }
        }

        fun pause() {
            if (!running) return
            client.removeLocationUpdates(callback)
            running = false
        }

        val lifecycle = ProcessLifecycleOwner.get().lifecycle
        val observer = object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) = start()
            override fun onStop(owner: LifecycleOwner) = pause()
        }
        lifecycle.addObserver(observer) // Calls onStart at once when the app is on screen.
        return LocationWatch {
            lifecycle.removeObserver(observer)
            pause()
        }
    }
}
