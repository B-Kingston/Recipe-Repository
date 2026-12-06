package com.reciperepository.app.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.widget.Toast
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.core.net.toUri
import com.reciperepository.app.R

/** Opens a source or sign-in page in a Custom Tab; a phone with no browser gets a short notice instead of a crash. */
fun Context.openUrl(url: String) {
    try {
        CustomTabsIntent.Builder().build().launchUrl(this, url.toUri())
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(this, R.string.no_browser, Toast.LENGTH_SHORT).show()
    }
}

/** [openUrl] bound to the current context, for passing down as a screen's onOpenUrl. */
@Composable
fun rememberOpenUrl(): (String) -> Unit {
    val context = LocalContext.current
    return { url -> context.openUrl(url) }
}
