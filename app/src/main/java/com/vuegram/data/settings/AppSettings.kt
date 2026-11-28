package com.vuegram.data.settings

import android.content.Context
import android.content.SharedPreferences

/**
 * The viewer's choices from the Settings screen. Show people and Show messages are off by default, so a fresh install
 * shows only groups and channels, and only their videos; Play next is on. Stored on the TV only.
 */
object AppSettings {
    private const val PREFS = "settings"
    private const val SHOW_PEOPLE = "show_people"
    private const val SHOW_MESSAGES = "show_messages"
    private const val PLAY_NEXT = "play_next"
    private const val FAST_STREAMING = "fast_streaming"

    private lateinit var prefs: SharedPreferences

    /** Goes up on every change, so a screen can tell whether it must reload after the viewer leaves Settings. */
    @Volatile var version = 0
        private set

    fun init(context: Context) {
        if (!::prefs.isInitialized) prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }

    /** The library also lists private chats with people (and Saved Messages), not only groups and channels. */
    var showPeople: Boolean
        get() = prefs.getBoolean(SHOW_PEOPLE, false)
        set(value) = put(SHOW_PEOPLE, value)

    /** A chat shows all its messages (text, photos, videos, files), not only its videos. */
    var showMessages: Boolean
        get() = prefs.getBoolean(SHOW_MESSAGES, false)
        set(value) = put(SHOW_MESSAGES, value)

    /** When a video ends, the chat's next one starts after a 10-second "Up next" countdown (on by default). */
    var playNext: Boolean
        get() = prefs.getBoolean(PLAY_NEXT, true)
        set(value) = put(PLAY_NEXT, value)

    /**
     * Faster streaming, off by default: a bigger player buffer (30-60 s, 64 MB, instead of 15-30 s, 32 MB)
     * and the next video in the queue is warmed up in TDLib's cache while the current one plays, so starting
     * it does not wait on the first bytes. On a 1 GB TV the bigger buffer costs RAM; leave it off there.
     */
    var fastStreaming: Boolean
        get() = prefs.getBoolean(FAST_STREAMING, false)
        set(value) = put(FAST_STREAMING, value)

    private fun put(key: String, value: Boolean) {
        prefs.edit().putBoolean(key, value).apply()
        version++
    }
}
