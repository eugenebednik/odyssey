package com.eugenebednik.odyssey.theme

import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

/**
 * "Remove animations" in the phone's accessibility settings sets the animator scale to 0: the
 * Android counterpart of Reduce Motion. What would move for as long as it is on screen is not
 * started at all then, and the map jumps. Read once per composition; the setting rarely changes
 * while a screen is up.
 */
@Composable
fun reducedMotion(): Boolean {
    val resolver = LocalContext.current.contentResolver
    return remember(resolver) { Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }
}
