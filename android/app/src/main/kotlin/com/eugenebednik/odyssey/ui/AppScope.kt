package com.eugenebednik.odyssey.ui

import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.CoroutineScope

/**
 * The scope model work runs in: the activity's ViewModel scope. A screen launches work here
 * rather than in its own composition scope, so closing a sheet does not cancel the request it
 * started (the iPhone's unstructured `Task {}` behaves the same way).
 */
val LocalAppScope = staticCompositionLocalOf<CoroutineScope> { error("No app scope provided") }
