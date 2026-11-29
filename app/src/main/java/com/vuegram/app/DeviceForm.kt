package com.vuegram.app

import android.app.UiModeManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration

/**
 * What kind of device VueGram runs on. A TV keeps the Leanback UI locked to landscape; a phone or tablet follows
 * the device, so folding a foldable (or rotating) never restarts the screen. The phone UI switches layout by width.
 *
 * The decisions are pure functions of what Android reports, so unit tests cover them without a device.
 */
object DeviceForm {
    /** A TV: the Leanback feature, or the UI mode saying so. */
    fun isTelevision(context: Context): Boolean =
        isTelevision(
            hasLeanbackFeature = context.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK),
            uiModeType = (context.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager)?.currentModeType
                ?: Configuration.UI_MODE_TYPE_UNDEFINED
        )

    fun isTelevision(hasLeanbackFeature: Boolean, uiModeType: Int): Boolean =
        hasLeanbackFeature || uiModeType == Configuration.UI_MODE_TYPE_TELEVISION

    /** Wide enough for two panes side by side (a tablet, or a foldable opened up). */
    fun isWide(context: Context): Boolean = isWide(context.resources.configuration.smallestScreenWidthDp)

    fun isWide(smallestScreenWidthDp: Int): Boolean = smallestScreenWidthDp >= WIDE_SMALLEST_DP

    /** The smallest width (dp) at which the phone UI shows two panes. */
    const val WIDE_SMALLEST_DP = 600
}
