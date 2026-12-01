package com.vuegram.presentation.player

import android.app.Activity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The mpv hand-off: whether mpv played, when the built-in player takes over again, and the
 * external-player session the launcher activity watches before releasing the stream.
 */
class PlayerHandoffTest {
    @Test
    fun positionReportedMeansMpvPlayed() {
        assertTrue(Player.resultPlayed(Activity.RESULT_OK, positionMs = 1234L, durationMs = null))
    }

    @Test
    fun durationOnlyMeansMpvPlayed() {
        // The end of the video reports a duration but no position, so it was watched.
        assertTrue(Player.resultPlayed(Activity.RESULT_OK, positionMs = null, durationMs = 60_000L))
    }

    @Test
    fun positionZeroStillCountsAsPlayed() {
        assertTrue(Player.resultPlayed(Activity.RESULT_OK, positionMs = 0L, durationMs = null))
    }

    @Test
    fun neitherPositionNorDurationMeansMpvNeverPlayed() {
        assertFalse(Player.resultPlayed(Activity.RESULT_OK, positionMs = null, durationMs = null))
    }

    @Test
    fun cancelledResultMeansMpvNeverPlayed() {
        assertFalse(Player.resultPlayed(Activity.RESULT_CANCELED, positionMs = 1234L, durationMs = 60_000L))
    }

    @Test
    fun mpvAndBuiltInBothSilentResumesBuiltIn() {
        // 1.4.2, file=2253: mpv returned without playing and the built-in player had not
        // played either — closing then vanished without a trace.
        assertTrue(Player.shouldResumeBuiltIn(mpvPlayed = false, hasPlayed = false))
    }

    @Test
    fun mpvSilentAfterBuiltInPlayedCloses() {
        assertFalse(Player.shouldResumeBuiltIn(mpvPlayed = false, hasPlayed = true))
    }

    @Test
    fun mpvPlayedNeverResumesBuiltIn() {
        assertFalse(Player.shouldResumeBuiltIn(mpvPlayed = true, hasPlayed = false))
        assertFalse(Player.shouldResumeBuiltIn(mpvPlayed = true, hasPlayed = true))
    }

    @Test
    fun externalSessionStartsUnset() {
        Player.clearExternal()
        assertNull(Player.externalKind)
    }

    @Test
    fun beginExternalMarksMpv() {
        try {
            Player.beginExternal(Player.ExternalKind.Mpv)
            assertEquals(Player.ExternalKind.Mpv, Player.externalKind)
        } finally {
            Player.clearExternal()
        }
    }

    @Test
    fun beginExternalMarksVlc() {
        try {
            Player.beginExternal(Player.ExternalKind.Vlc)
            assertEquals(Player.ExternalKind.Vlc, Player.externalKind)
        } finally {
            Player.clearExternal()
        }
    }

    @Test
    fun clearExternalEndsTheSession() {
        Player.beginExternal(Player.ExternalKind.Mpv)
        Player.clearExternal()
        assertNull(Player.externalKind)
    }
}
