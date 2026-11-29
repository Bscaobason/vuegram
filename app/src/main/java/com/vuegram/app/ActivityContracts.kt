package com.vuegram.app

/** A screen that wants Back first, e.g. to clear a search before leaving. Returns true when it used it. */
interface BackHandler {
    fun onBack(): Boolean
}

/** A screen with a search field: the remote's Search key starts voice search there. */
interface VoiceSearchHost {
    fun startVoiceSearch()
}
