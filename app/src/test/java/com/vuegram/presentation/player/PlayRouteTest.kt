package com.vuegram.presentation.player

import org.junit.Assert.assertEquals
import org.junit.Test

/** 4K goes to mpv when installed, else to software decoders first, on phone and TV alike; nothing else changes. */
class PlayRouteTest {
    @Test
    fun fourKWithMpvOpensMpv() {
        assertEquals(Player.PlayRoute.Mpv, Player.routeFor(2160, mpvInstalled = true))
    }

    @Test
    fun fourKWithoutMpvStartsSoftwareFirst() {
        assertEquals(
            Player.PlayRoute.BuiltInSoftwareFirst,
            Player.routeFor(3840, mpvInstalled = false)
        )
    }

    @Test
    fun tallerThan4KWithMpvOpensMpv() {
        assertEquals(Player.PlayRoute.Mpv, Player.routeFor(4320, mpvInstalled = true))
    }

    @Test
    fun hdVideoStaysBuiltIn() {
        assertEquals(Player.PlayRoute.BuiltIn, Player.routeFor(1080, mpvInstalled = true))
        assertEquals(Player.PlayRoute.BuiltIn, Player.routeFor(1080, mpvInstalled = false))
    }

    @Test
    fun unknownHeightStaysBuiltIn() {
        assertEquals(Player.PlayRoute.BuiltIn, Player.routeFor(0, mpvInstalled = true))
    }

    @Test
    fun justBelow4KStaysBuiltIn() {
        assertEquals(Player.PlayRoute.BuiltIn, Player.routeFor(2159, mpvInstalled = true))
    }
}
