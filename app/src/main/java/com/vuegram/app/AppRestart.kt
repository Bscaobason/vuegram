package com.vuegram.app

import android.content.Context
import android.content.Intent
import com.vuegram.BuildConfig

/**
 * Starts VueGram again from its first screen in a fresh process. Used after logging out: TDLib closes its client then,
 * and a closed client can't be reused, so the simplest safe way to a new login is a new process. A language change
 * restarts the same way.
 *
 * The first screen is the flavor's own launcher activity, named by class name: each flavor compiles only its own
 * activity, so the other one cannot be referenced here. (The launcher intent alone can't be trusted: it would open
 * the phone's entry on a TV, and the TV's entry is not a plain launcher entry at all.)
 */
object AppRestart {
    fun restart(context: Context) {
        val target = if (BuildConfig.FLAVOR == "tv") "com.vuegram.app.MainActivity"
        else "com.vuegram.presentation.phone.PhoneMainActivity"
        val launch = Intent().setClassName(context, target)
        context.startActivity(Intent.makeRestartActivityTask(launch.component))
        Runtime.getRuntime().exit(0)
    }
}
