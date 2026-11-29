package com.vuegram.presentation.player

import android.content.Intent
import androidx.activity.result.ActivityResultLauncher

/**
 * An activity that can open mpv for a result and record where it stopped when it closes
 * ([Player.onResult]). The two launcher activities both offer it — the TV's MainActivity and the phone's
 * PhoneMainActivity — so the chat and library screens play through this instead of naming either
 * activity: each flavor compiles only its own launcher.
 */
interface MpvHost {
    val playerLauncher: ActivityResultLauncher<Intent>
}
