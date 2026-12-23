package com.eugenebednik.odyssey.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.focus.FocusRequester
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * The scope model work runs in: the activity's ViewModel scope. A screen launches work here
 * rather than in its own composition scope, so closing a sheet does not cancel the request it
 * started (the iPhone's unstructured `Task {}` behaves the same way).
 */
val LocalAppScope = staticCompositionLocalOf<CoroutineScope> { error("No app scope provided") }

/** What a screen asks of the phone around it. The activity answers; the tests write down what was asked. */
interface Phone {
    /** The way somewhere: in the maps app of the phone, or the browser. */
    fun openMaps(url: String)

    /** A web page, in a tab over Odyssey. */
    fun openPage(url: String)

    /** Where the permission, or the location of the whole phone, can be switched on. */
    fun openSettings()

    /** To the phone's share menu. */
    fun send(text: String)

    fun signIn(provider: Provider)

    /** Why the last attempt to sign in came to nothing, before the API was asked. */
    val signInProblem: String?

    /** Location is off for the whole phone: then it is not the permission that is missing. */
    val locationIsOff: Boolean

    /** "Kept on this phone" */
    val isTablet: Boolean

    enum class Provider(val wire: String) { Apple("apple"), Google("google") }
}

val LocalPhone = staticCompositionLocalOf<Phone> { error("No phone provided") }

/** What the device is called in a sentence. */
val Phone.word: String get() = if (isTablet) "tablet" else "phone"

/** An event that starts something of the trip or of a link, which outlives the screen it was pressed on. */
@Composable
fun rememberAction(work: suspend () -> Unit): () -> Unit {
    val scope = LocalAppScope.current
    val latest by rememberUpdatedState(work)
    return remember(scope) { { scope.launch { latest() } } }
}

/** The field or the button that has the focus next. */
@Composable
fun rememberFocus(): FocusRequester = remember { FocusRequester() }
