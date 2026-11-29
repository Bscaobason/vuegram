package com.vuegram.app

import android.content.Context
import android.content.Intent
import com.vuegram.presentation.phone.PhoneMainActivity

/**
 * Starts VueGram again from its first screen in a fresh process. Used after logging out: TDLib closes its client then,
 * and a closed client can't be reused, so the simplest safe way to a new login is a new process. A language change
 * restarts the same way.
 *
 * The first screen depends on the device: the TV opens MainActivity, a phone opens PhoneMainActivity. The launcher
 * intent alone can't be trusted here: it would open the phone's entry on a TV, and the TV's entry is not a plain
 * launcher entry at all.
 */
object AppRestart {
    fun restart(context: Context) {
        val target = if (DeviceForm.isTelevision(context)) MainActivity::class.java else PhoneMainActivity::class.java
        val launch = Intent(context, target)
        context.startActivity(Intent.makeRestartActivityTask(launch.component))
        Runtime.getRuntime().exit(0)
    }
}
