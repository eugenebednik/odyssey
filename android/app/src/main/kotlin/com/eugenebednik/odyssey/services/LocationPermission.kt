package com.eugenebednik.odyssey.services

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CompletableDeferred

/**
 * Lets the location provider ask for the runtime permission and wait for the answer, the way
 * Core Location's prompt works on the iPhone. The model is "finding where you are" for the whole
 * time the system dialog is up, rather than showing "couldn't get your location" behind it.
 *
 * Only the screen can show the dialog: it watches [pending], launches the request and passes
 * the answer to [answer]. Lives in the ViewModel, so a rotation mid-dialog does not lose it.
 */
class LocationPermission {
    /** A request waiting for the person to answer the system dialog. */
    var pending: CompletableDeferred<Boolean>? by mutableStateOf(null)
        private set

    /** The dialog for [pending] is already up; a rebuilt screen must not open a second one. */
    var isShowing = false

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

    fun answer(granted: Boolean) {
        pending?.complete(granted)
    }
}
