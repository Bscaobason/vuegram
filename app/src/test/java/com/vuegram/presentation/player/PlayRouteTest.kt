package com.vuegram.presentation.player

import org.junit.Assert.assertEquals
import org.junit.Test

/** 4K goes to mpv when installed, else VLC, else software decoders first, on phone and TV alike; nothing else changes. */
class PlayRouteTest {
    @Test
    fun fourKWithMpvOpensMpv() {
        assertEquals(Player.PlayRoute.Mpv, Player.routeFor(2160, mpvInstalled = true))
    }

    @Test
    fun fourKWithMpvAndVlcPrefersMpv() {
        assertEquals(Player.PlayRoute.Mpv, Player.routeFor(2160, mpvInstalled = true, vlcInstalled = true))
    }

    @Test
    fun fourKWithVlcOnlyOpensVlc() {
        assertEquals(Player.PlayRoute.Vlc, Player.routeFor(2160, mpvInstalled = false, vlcInstalled = true))
    }

    @Test
    fun fourKWithoutEitherStartsSoftwareFirst() {
        assertEquals(
            Player.PlayRoute.BuiltInSoftwareFirst,
            Player.routeFor(3840, mpvInstalled = false, vlcInstalled = false)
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
        assertEquals(Player.PlayRoute.BuiltIn, Player.routeFor(1080, mpvInstalled = false, vlcInstalled = true))
    }

    @Test
    fun unknownHeightStaysBuiltIn() {
        assertEquals(Player.PlayRoute.BuiltIn, Player.routeFor(0, mpvInstalled = true))
    }

    @Test
    fun justBelow4KStaysBuiltIn() {
        assertEquals(Player.PlayRoute.BuiltIn, Player.routeFor(2159, mpvInstalled = true))
    }

    @Test
    fun fourKTitleWithWrongHeightOpensMpv() {
        // The 1.3.7 log: TDLib reported height 399 for a 2160p MKV, so the height alone never routed it.
        val title = "A_Record_Of_A_Mortals_Journey_To_Immortality_4K_10Bit_HDR_202_TMPĐ_kimngonx5.mkv_420080"
        assertEquals(Player.PlayRoute.Mpv, Player.routeFor(399, mpvInstalled = true, title))
        assertEquals(
            Player.PlayRoute.BuiltInSoftwareFirst,
            Player.routeFor(399, mpvInstalled = false, title)
        )
    }

    @Test
    fun fourKTitleWithVlcOnlyOpensVlc() {
        val title = "A_Record_Of_A_Mortals_Journey_To_Immortality_4K_10Bit_HDR_202_TMPĐ_kimngonx5.mkv_420080"
        assertEquals(
            Player.PlayRoute.Vlc,
            Player.routeFor(399, mpvInstalled = false, title, vlcInstalled = true)
        )
    }

    @Test
    fun plainTitleWithWrongHeightStaysBuiltIn() {
        assertEquals(Player.PlayRoute.BuiltIn, Player.routeFor(399, mpvInstalled = true, "Family video 2024"))
    }

    @Test
    fun twentyOneSixtyPTitleOpensMpv() {
        assertEquals(
            Player.PlayRoute.Mpv,
            Player.routeFor(1080, mpvInstalled = true, "Show S08E26 2160p Bilibili WEB-DL")
        )
    }

    @Test
    fun threeEightFourZeroByTwentyOneSixtyTitleOpensMpv() {
        assertEquals(Player.PlayRoute.Mpv, Player.routeFor(1080, mpvInstalled = true, "Clip 3840x2160"))
    }

    @Test
    fun fourteenKTitleIsNot4K() {
        assertEquals(Player.PlayRoute.BuiltIn, Player.routeFor(1080, mpvInstalled = true, "14k gold"))
        assertEquals(Player.PlayRoute.BuiltIn, Player.routeFor(1080, mpvInstalled = true, "Movie 214K"))
    }

    @Test
    fun isUhdNeedsHeightOrMarker() {
        assertEquals(true, Player.isUhd("anything", 2160))
        assertEquals(true, Player.isUhd("Movie 4K", 1080))
        assertEquals(false, Player.isUhd("anything", 0))
        assertEquals(false, Player.isUhd("14k gold", 1080))
    }

    @Test
    fun menuOffersBothPlayersWhenBothInstalled() {
        assertEquals(
            listOf(Player.ExternalPlayer.Mpv, Player.ExternalPlayer.Vlc),
            Player.externalPlayers(mpvInstalled = true, vlcInstalled = true)
        )
    }

    @Test
    fun menuOffersOnlyMpvWhenVlcMissing() {
        assertEquals(
            listOf(Player.ExternalPlayer.Mpv),
            Player.externalPlayers(mpvInstalled = true, vlcInstalled = false)
        )
    }

    @Test
    fun menuOffersOnlyVlcWhenMpvMissing() {
        assertEquals(
            listOf(Player.ExternalPlayer.Vlc),
            Player.externalPlayers(mpvInstalled = false, vlcInstalled = true)
        )
    }

    @Test
    fun menuOffersNeitherWhenNeitherInstalled() {
        assertEquals(
            emptyList<Player.ExternalPlayer>(),
            Player.externalPlayers(mpvInstalled = false, vlcInstalled = false)
        )
    }
}
