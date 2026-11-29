package com.vuegram.app

import com.vuegram.data.login.Login

/**
 * True when a restored launcher activity must drop its saved screens: only while TDLib itself is starting again
 * (Android ended VueGram in the background). While the viewer is mid-sign-in the saved onboarding screen — and
 * whatever they typed in it — is kept, and once signed in the saved library and chat screens are kept too.
 */
internal fun shouldDropSavedState(loginState: Login.State): Boolean = loginState == Login.State.Starting
