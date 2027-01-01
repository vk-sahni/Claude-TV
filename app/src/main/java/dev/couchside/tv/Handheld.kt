package dev.couchside.tv

import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.view.View
import android.view.WindowInsets

/** True on phones and tablets, which get a single-column layout instead of the TV one. */
val Context.isHandheld: Boolean
    get() = packageManager.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN) &&
        !packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK) &&
        resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK != Configuration.UI_MODE_TYPE_TELEVISION

/** Android 15 draws apps behind the status bar and keyboard, so keep the content clear of them. */
fun Activity.padForSystemBars(root: View) {
    if (Build.VERSION.SDK_INT < 30) return
    root.setOnApplyWindowInsetsListener { view, insets ->
        val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
        view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
        WindowInsets.CONSUMED
    }
}
