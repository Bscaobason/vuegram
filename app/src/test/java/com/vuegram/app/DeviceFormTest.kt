package com.vuegram.app

import android.content.res.Configuration
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The fold decisions, as pure functions: a TV keeps the landscape Leanback UI, a phone follows the device. */
class DeviceFormTest {
    @Test
    fun televisionByLeanback() {
        assertTrue(DeviceForm.isTelevision(hasLeanbackFeature = true, uiModeType = Configuration.UI_MODE_TYPE_UNDEFINED))
    }

    @Test
    fun televisionByUiMode() {
        assertTrue(DeviceForm.isTelevision(hasLeanbackFeature = false, uiModeType = Configuration.UI_MODE_TYPE_TELEVISION))
    }

    @Test
    fun phoneIsNotTelevision() {
        assertFalse(DeviceForm.isTelevision(hasLeanbackFeature = false, uiModeType = Configuration.UI_MODE_TYPE_NORMAL))
        assertFalse(DeviceForm.isTelevision(hasLeanbackFeature = false, uiModeType = Configuration.UI_MODE_TYPE_UNDEFINED))
    }

    @Test
    fun wideNeeds600dp() {
        assertTrue(DeviceForm.isWide(600))
        assertFalse(DeviceForm.isWide(599))
    }
}
