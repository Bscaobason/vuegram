package com.vuegram.app

import com.vuegram.data.login.Login
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A fold mid-sign-in must keep the typed keys, phone number or code; only a cold start drops saved screens. */
class SessionRestoreTest {
    @Test
    fun coldStartDropsSavedScreens() {
        assertTrue(shouldDropSavedState(Login.State.Starting))
    }

    @Test
    fun midSignInKeepsSavedScreens() {
        assertFalse(shouldDropSavedState(Login.State.NeedKeys))
        assertFalse(shouldDropSavedState(Login.State.EnterPhone))
        assertFalse(shouldDropSavedState(Login.State.EnterCode(Login.CodeSentTo.Sms)))
        assertFalse(shouldDropSavedState(Login.State.EnterPassword("")))
        assertFalse(shouldDropSavedState(Login.State.ScanQr(null)))
        assertFalse(shouldDropSavedState(Login.State.BadKeys))
    }

    @Test
    fun signedInKeepsSavedScreens() {
        assertFalse(shouldDropSavedState(Login.State.Ready))
    }
}
