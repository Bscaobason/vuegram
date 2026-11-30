package com.vuegram.presentation.player

import org.junit.Assert.assertEquals
import org.junit.Test

/** 4K on a phone goes to mpv when installed, else to software decoders first; nothing else changes. */
class PlayRouteTest {
    @Test
    fun fourKPhoneWithMpvOpensMpv() {
        assertEquals(Player.PlayRoute.Mpv, Player.routeFor(2160, mpvInstalled = true, isTelevision = false))
    }

    @Test
    fun fourKPhoneWithoutMpvStartsSoftwareFirst() {
        assertEquals(
            Player.PlayRoute.BuiltInSoftwareFirst,
            Player.routeFor(3840, mpvInstalled = false, isTelevision = false)
        )
    }

    @Test
    fun fourKOnTvStaysBuiltIn() {
        assertEquals(Player.PlayRoute.BuiltIn, Player.routeFor(2160, mpvInstalled = true, isTelevision = true))
        assertEquals(Player.PlayRoute.BuiltIn, Player.routeFor(2160, mpvInstalled = false, isTelevision = true))
    }

    @Test
    fun hdVideoStaysBuiltIn() {
        assertEquals(Player.PlayRoute.BuiltIn, Player.routeFor(1080, mpvInstalled = true, isTelevision = false))
        assertEquals(Player.PlayRoute.BuiltIn, Player.routeFor(1080, mpvInstalled = false, isTelevision = false))
    }

    @Test
    fun unknownHeightStaysBuiltIn() {
        assertEquals(Player.PlayRoute.BuiltIn, Player.routeFor(0, mpvInstalled = true, isTelevision = false))
    }

    @Test
    fun justBelow4KStaysBuiltIn() {
        assertEquals(Player.PlayRoute.BuiltIn, Player.routeFor(2159, mpvInstalled = true, isTelevision = false))
    }
}
