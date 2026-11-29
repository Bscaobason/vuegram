package com.vuegram.presentation.phone

/**
 * The phone's launcher activity: it knows the current fold layout (one column, two panes, Flex Mode).
 * The library screen asks it for the mode instead of naming PhoneMainActivity, so the shared fragments
 * compile in both flavors — the TV flavor has no phone launcher at all.
 */
interface PhoneHost {
    fun layoutMode(): PhoneLayoutMode
}
