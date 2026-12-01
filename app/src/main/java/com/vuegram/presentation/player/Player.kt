package com.vuegram.presentation.player

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import androidx.activity.result.ActivityResult
import androidx.activity.result.ActivityResultLauncher
import com.vuegram.R
import com.vuegram.data.diagnostics.EventLog
import com.vuegram.data.history.WatchHistory
import com.vuegram.data.stream.StreamDiagnostics
import com.vuegram.data.stream.StreamKeepAliveService
import com.vuegram.data.stream.TdStreamServer
import com.vuegram.domain.model.MediaItem
import com.vuegram.presentation.phone.DownloadedFile
import com.vuegram.presentation.phone.DownloadedFiles
import java.util.Locale

/**
 * Starts a video, streamed from Telegram by TdStreamServer, where the viewer stopped last time. It plays in the
 * built-in player ([PlayerActivity]) unless [play] is asked for mpv or VLC, which the built-in player also falls
 * back to for files it cannot decode. mpv is opened for a result and reports the position (ms) when it closes; see
 * mpv-android's intent API: http://mpv-android.github.io/mpv-android/intent.html
 *
 * A 4K video never starts in the built-in player with its hardware decoders first: on the phone and on the TV
 * they die on it before any error callback, so no retry can save it. It opens in mpv when installed, else in
 * VLC when installed (VLC is on Google Play for the TV, mpv is not), else the built-in player starts with
 * Android's software decoders first. The 1080p copy stays a manual Quality-menu choice only.
 *
 * A video already downloaded for offline viewing opens from the downloaded copy instead of the
 * stream (1.4.4), in the same player the route would have used — the downloaded videos are the
 * ones the stream struggles with, so a tap on one must never stream again.
 *
 * The keep-alive service runs only while an external player has the screen: the built-in player keeps this
 * process in the foreground by itself, and starting the service for it crashed the slow TV — the service's
 * onCreate waits on the main thread behind the player setup and misses its startForeground window. So the
 * service is started here, at tap time and before the stream and the player, only for an external route.
 */
object Player {
    /** When [play] last started a video; a second OK within [DOUBLE_PRESS_MS] is ignored. */
    private var lastPlayAt = 0L
    private const val DOUBLE_PRESS_MS = 1_500L
    private const val MPV = "is.xyz.mpv"
    private const val VLC = "org.videolan.vlc"

    /** 4K or taller: the height at which a video counts as 4K for routing. */
    const val UHD_MIN_HEIGHT = 2160

    /** A 4K marker in a title or filename, as its own token: 2160, 4K or 3840 — so "14k" does not count. */
    private val UHD_TITLE = Regex("(?i)(?:^|[^a-z0-9])(3840x2160|2160p?|4k|3840)(?:[^a-z0-9]|$)")

    /**
     * True when a video is 4K: from its height, or from a 4K marker in its title. TDLib reports the wrong
     * height for some 4K files (399 for a 2160p MKV), so the height alone cannot be trusted.
     */
    fun isUhd(title: String, videoHeight: Int): Boolean =
        videoHeight >= UHD_MIN_HEIGHT || UHD_TITLE.containsMatchIn(title)

    /** Where a video opens. */
    enum class PlayRoute {
        /** The built-in player, hardware decoders first. */
        BuiltIn,
        /** mpv: a 4K video, when mpv is installed. */
        Mpv,
        /** VLC: a 4K video, when mpv is not installed but VLC is. */
        Vlc,
        /** The built-in player with Android's software decoders first: a 4K video with no external player. */
        BuiltInSoftwareFirst
    }

    /**
     * Which player opens a video [videoHeight] pixels tall, titled [title]. A 4K video goes to mpv when it is
     * installed, else to VLC when that is installed, else to the built-in player with software decoders first —
     * the hardware decoders die on 4K before any error callback, so no retry can save it. Anything else plays
     * in the built-in player as before.
     */
    fun routeFor(videoHeight: Int, mpvInstalled: Boolean, title: String = "", vlcInstalled: Boolean = false): PlayRoute =
        when {
            !isUhd(title, videoHeight) -> PlayRoute.BuiltIn
            mpvInstalled -> PlayRoute.Mpv
            vlcInstalled -> PlayRoute.Vlc
            else -> PlayRoute.BuiltInSoftwareFirst
        }

    /** An external player the long-press menu can offer. */
    enum class ExternalPlayer { Mpv, Vlc }

    /** An external player that has the screen right now, if one does. */
    enum class ExternalKind { Mpv, Vlc }

    /**
     * Which external player is playing, if one is: set just before the launch, cleared when it
     * returns (or the launch fails). The launcher activity must not release the stream while
     * this is set — releasing it while mpv is still playing kills mpv's stream, which is what
     * the 1.4.2 log showed (404s on the loopback server while the player was still buffering).
     * The release waits for mpv's result callback instead; VLC has no callback, so its return
     * releases on resume.
     */
    @Volatile
    var externalKind: ExternalKind? = null
        private set

    /** An external player has just been opened for [kind]: the stream stays up while it plays. */
    fun beginExternal(kind: ExternalKind) {
        externalKind = kind
    }

    /** No external player is playing any more: the stream may be released again. */
    fun clearExternal() {
        externalKind = null
    }

    /**
     * True when mpv actually played the video: it closed with a position or a duration. With
     * neither, mpv never played the stream (it failed to open it) — nothing is recorded, so a
     * video is never marked watched by mistake.
     */
    fun resultPlayed(resultCode: Int, positionMs: Long?, durationMs: Long?): Boolean =
        resultCode == Activity.RESULT_OK && (positionMs != null || durationMs != null)

    /**
     * mpv closed without playing, and the built-in player had not played either: closing the
     * player now would vanish without a trace (1.4.2, file=2253) — the built-in player must
     * take over instead, retrying the stream or showing the error dialog.
     */
    fun shouldResumeBuiltIn(mpvPlayed: Boolean, hasPlayed: Boolean): Boolean = !mpvPlayed && !hasPlayed

    /**
     * The external players the long-press menu offers, in order: mpv first, then VLC. mpv is
     * offered only when installed — it is not on Google Play for the TV, so there is nowhere
     * to send a viewer to install it. VLC is always offered: it is on Google Play, so a tap
     * without it installed opens its store page instead of playing (see [vlcAction]).
     */
    fun externalPlayers(mpvInstalled: Boolean): List<ExternalPlayer> =
        buildList {
            if (mpvInstalled) add(ExternalPlayer.Mpv)
            add(ExternalPlayer.Vlc)
        }

    /** What an explicit "play in VLC" tap does. */
    enum class VlcAction { Play, Install }

    /**
     * Play when VLC is installed; open its Play Store page when it is not, so the viewer can
     * install it. Only an explicit tap takes the install path — the automatic 4K fallback
     * never does, it falls through to the built-in player, as before.
     */
    fun vlcAction(vlcInstalled: Boolean): VlcAction =
        if (vlcInstalled) VlcAction.Play else VlcAction.Install

    /** VLC on Google Play: the Play Store app when there is one, else the web page. */
    fun vlcStoreIntent(context: Context): Intent {
        val market = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$VLC"))
        if (market.resolveActivity(context.packageManager) != null) return market
        return Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$VLC"))
    }

    /**
     * [fromStart] ignores the saved position; [useMpv] opens mpv instead of the built-in player;
     * [useVlc] opens VLC instead of the built-in player, or its Play Store page when VLC is not
     * installed (the menu always offers VLC). [launcher] receives mpv's result (MpvHost.playerLauncher).
     */
    fun play(
        context: Context,
        launcher: ActivityResultLauncher<Intent>,
        item: MediaItem,
        chatTitle: String,
        useMpv: Boolean = false,
        useVlc: Boolean = false,
        fromStart: Boolean = false,
        upNext: List<MediaItem> = emptyList(),
        previous: List<MediaItem> = emptyList()
    ) {
        // OK pressed twice before the player shows (slow TVs): one player, or the second loses the saved position.
        val now = SystemClock.elapsedRealtime()
        if (now - lastPlayAt < DOUBLE_PRESS_MS) {
            // A swallowed tap used to vanish without a trace; it is on record now, so a video
            // that "does nothing" when tapped can be told apart from one the player rejected.
            val line = "play tap ignored (double-press, ${now - lastPlayAt}ms after previous); " +
                "file=${item.fileId}; chatId=${item.chatId}, messageId=${item.messageId}"
            StreamDiagnostics.record(line)
            EventLog.event(line)
            return
        }
        lastPlayAt = now
        val height = item.videoHeight
        EventLog.event("play tap; file=${item.fileId}; chatId=${item.chatId}, messageId=${item.messageId}; useMpv=$useMpv; useVlc=$useVlc; height=$height")
        if (useVlc && vlcAction(hasVlc(context)) == VlcAction.Install) {
            // The menu always offers VLC, so this tap is a request to install it — not a
            // request to play here instead. Nothing is played and no stream is started.
            EventLog.event(
                "VLC is not installed, opening its Play Store page; file=${item.fileId}; " +
                    "chatId=${item.chatId}, messageId=${item.messageId}"
            )
            Toast.makeText(context, R.string.player_vlc_not_installed, Toast.LENGTH_LONG).show()
            context.startActivity(vlcStoreIntent(context))
            return
        }
        // A copy already downloaded for offline viewing plays instead of the stream: the
        // downloaded videos are the ones the stream struggles with (1.4.3: heavy videos still
        // close the built-in player, while the downloaded copy plays). No stream is started.
        val local = DownloadedFiles.findFor(context, item)
        if (local != null) {
            playLocal(context, launcher, item, local, useMpv, useVlc, height)
            return
        }
        val route = routeFor(height, hasMpv(context), item.title, hasVlc(context))
        if (route == PlayRoute.Mpv || route == PlayRoute.Vlc || useMpv || useVlc) {
            // An external player is about to have the screen, so the process needs the keep-alive
            // service — and it is started here, before the stream and the player setup, while the
            // main thread is still free. Starting it later, behind player setup, missed its
            // startForeground window on the slow TV and killed the app (1.3.9).
            StreamKeepAliveService.start(context)
        }
        val (url, resumeMs) = startStream(context, item, chatTitle, fromStart, height) ?: return
        try {
            val openInMpv = useMpv || route == PlayRoute.Mpv
            if (openInMpv) {
                val mpv = mpvIntent(context, url, item.title, resumeMs)
                if (mpv != null) {
                    if (route == PlayRoute.Mpv) {
                        EventLog.event("4K video, opening in mpv; file=${item.fileId}; height=$height; keepAliveForeground=${StreamKeepAliveService.isForeground}")
                    } else {
                        EventLog.event("opening in mpv from the menu; file=${item.fileId}; keepAliveForeground=${StreamKeepAliveService.isForeground}")
                    }
                    // mpv is about to have the screen: mark the session before the launch, so the
                    // launcher activity's onResume (which runs when mpv returns) does not release
                    // the stream mpv is still playing.
                    beginExternal(ExternalKind.Mpv)
                    launcher.launch(mpv)
                    return
                }
                // Asked for mpv and it is not installed: play here instead, as before — but a 4K
                // video still must not lead with the hardware decoder that dies on it.
                Toast.makeText(context, R.string.no_mpv, Toast.LENGTH_LONG).show()
            }
            val openInVlc = useVlc || route == PlayRoute.Vlc
            if (openInVlc) {
                val vlc = vlcIntent(context, url, item.title, resumeMs)
                if (vlc != null) {
                    if (route == PlayRoute.Vlc) {
                        EventLog.event("4K video, opening in VLC; file=${item.fileId}; height=$height; keepAliveForeground=${StreamKeepAliveService.isForeground}")
                    } else {
                        EventLog.event("opening in VLC from the menu; file=${item.fileId}; keepAliveForeground=${StreamKeepAliveService.isForeground}")
                    }
                    beginExternal(ExternalKind.Vlc)
                    // VLC reports no position when it closes, so it is started, not launched for
                    // a result: the pending resume entry is left alone instead of being cleared
                    // as "gave up before playing".
                    context.startActivity(vlc)
                    return
                }
                // VLC vanished between the check and the launch: fall through to the built-in
                // player, software decoders first for a 4K video, as when no external player is installed.
            }
            val softwareFirst = route == PlayRoute.BuiltInSoftwareFirst || route == PlayRoute.Vlc ||
                (openInMpv && isUhd(item.title, height)) || (openInVlc && isUhd(item.title, height))
            if (softwareFirst) {
                EventLog.event("4K video, no external player: software decoders first; file=${item.fileId}; height=$height")
                Toast.makeText(context, R.string.player_4k_no_external, Toast.LENGTH_LONG).show()
            }
            context.startActivity(
                PlayerActivity.intent(context, url, light(item), chatTitle, resumeMs, upNext, previous, softwareFirst = softwareFirst)
            )
        } catch (e: Exception) {
            // The player could not be opened at all: say so in the log, not just in logcat.
            StreamDiagnostics.record("could not open the player: ${e.javaClass.simpleName}: ${e.message}")
            Log.e("VueGram", "No player for the stream", e)
            WatchHistory.clearPending()
            clearExternal()
            Toast.makeText(context, R.string.no_player, Toast.LENGTH_LONG).show()
            TdStreamServer.release(context)
        }
    }

    /**
     * The downloaded copy, played instead of the stream: the built-in player opens it by its
     * content URI (as the Downloads screens do), and an external player gets the local file
     * instead of the loopback stream URL. No stream is started, so the built-in player needs
     * no keep-alive service; an external player still gets the service first, as on the stream
     * path, so the process stays up while it has the screen. No resume point or history entry,
     * as for a copy opened from Downloads — the local copy always starts from the beginning.
     */
    private fun playLocal(
        context: Context,
        launcher: ActivityResultLauncher<Intent>,
        item: MediaItem,
        local: DownloadedFile,
        useMpv: Boolean,
        useVlc: Boolean,
        height: Int
    ) {
        val route = routeFor(height, hasMpv(context), item.title, hasVlc(context))
        if (route == PlayRoute.Mpv || route == PlayRoute.Vlc || useMpv || useVlc) {
            // As on the stream path: started at tap time, before the launch, while the main
            // thread is still free.
            StreamKeepAliveService.start(context)
        }
        val openInMpv = useMpv || route == PlayRoute.Mpv
        if (openInMpv) {
            val mpv = mpvIntent(context, local.uri.toString(), item.title, 0L)
            if (mpv != null) {
                EventLog.event(
                    "playing local copy in mpv; file=${item.fileId}; chatId=${item.chatId}, " +
                        "messageId=${item.messageId}; keepAliveForeground=${StreamKeepAliveService.isForeground}"
                )
                // mpv is about to have the screen: mark the session before the launch, so the
                // launcher activity's onResume does not release anything while mpv is playing.
                beginExternal(ExternalKind.Mpv)
                launcher.launch(mpv)
                return
            }
            // Asked for mpv and it is not installed: play here instead, as before.
            Toast.makeText(context, R.string.no_mpv, Toast.LENGTH_LONG).show()
        }
        val openInVlc = useVlc || route == PlayRoute.Vlc
        if (openInVlc) {
            val vlc = vlcIntent(context, local.uri.toString(), item.title, 0L)
            if (vlc != null) {
                EventLog.event(
                    "playing local copy in VLC; file=${item.fileId}; chatId=${item.chatId}, " +
                        "messageId=${item.messageId}; keepAliveForeground=${StreamKeepAliveService.isForeground}"
                )
                beginExternal(ExternalKind.Vlc)
                // VLC reports no position when it closes, so it is started, not launched for
                // a result, as on the stream path.
                context.startActivity(vlc)
                return
            }
            // VLC vanished between the check and the launch: fall through to the built-in
            // player, as on the stream path.
        }
        EventLog.event(
            "playing local copy; file=${item.fileId}; chatId=${item.chatId}, " +
                "messageId=${item.messageId}; name=${local.name}"
        )
        context.startActivity(PlayerActivity.intentForLocal(context, local.uri, item.title))
    }

    /**
     * Starts streaming [item] (the previous video's file is deleted), remembers it as the one playing, and says where it
     * resumes. Returns the stream's URL and the position to start at, or null when the item has no file.
     * [height] is the video's height in pixels (0 when unknown), recorded with the stream start so a log can say
     * which videos were 4K.
     */
    fun startStream(context: Context, item: MediaItem, chatTitle: String, fromStart: Boolean = false, height: Int = 0): Pair<String, Long>? {
        val fileId = item.fileId
        if (fileId == null) {
            // A video with no file at all: say so in the log instead of silently not starting.
            StreamDiagnostics.record("no file for this video (chatId=${item.chatId}, messageId=${item.messageId})")
            return null
        }
        val url = TdStreamServer.start(context, fileId, height, TdStreamServer.mimeFor(item.title))
        val resumeMs = if (fromStart) 0L else WatchHistory.resumePositionMs(item.chatId, item.messageId)
        WatchHistory.setPending(item.chatId, item.messageId, item.title, chatTitle, item.durationSeconds * 1000L)
        if (resumeMs > 0) {
            Toast.makeText(context, context.getString(R.string.resuming_at, formatClock(resumeMs)), Toast.LENGTH_SHORT).show()
        }
        return url to resumeMs
    }

    /**
     * What plays after [item] when it ends: the videos posted after it in the same chat, oldest first (the way
     * episodes are posted), at most [UP_NEXT_MAX] of them, passed light (without their tiny previews).
     */
    fun upNext(item: MediaItem, loaded: List<MediaItem>): List<MediaItem> =
        loaded.asSequence()
            .filter { it.chatId == item.chatId && it.messageId != item.messageId && it.fileId != null }
            .filter { it.date > item.date || (it.date == item.date && it.messageId > item.messageId) }
            .sortedWith(compareBy({ it.date }, { it.messageId }))
            .take(UP_NEXT_MAX)
            .map(::light)
            .toList()

    /** What Previous goes back to from [item]: the videos posted before it in the same chat, the nearest first. */
    fun previous(item: MediaItem, loaded: List<MediaItem>): List<MediaItem> =
        loaded.asSequence()
            .filter { it.chatId == item.chatId && it.messageId != item.messageId && it.fileId != null }
            .filter { it.date < item.date || (it.date == item.date && it.messageId < item.messageId) }
            .sortedWith(compareByDescending<MediaItem> { it.date }.thenByDescending { it.messageId })
            .take(UP_NEXT_MAX)
            .map(::light)
            .toList()

    /**
     * A video as it travels to the player: without its tiny preview and caption (the player shows only the title), and
     * with the title cut to [TITLE_MAX], so up to 61 of them stay far below Android's limit for an intent.
     */
    private fun light(item: MediaItem) =
        item.copy(miniThumbnailBytes = null, thumbnailPath = null, caption = "", title = item.title.take(TITLE_MAX))

    private const val TITLE_MAX = 200

    private const val UP_NEXT_MAX = 30

    /** mpv for [url] at [resumeMs], or null when mpv is not installed. */
    fun mpvIntent(context: Context, url: String, title: String, resumeMs: Long): Intent? {
        if (!hasMpv(context)) return null
        return Intent(Intent.ACTION_VIEW)
            .setDataAndType(Uri.parse(url), "video/*")
            .setClassName(MPV, "$MPV.MPVActivity")
            .putExtra("title", title)
            .apply { if (resumeMs > 0) putExtra("position", resumeMs.toInt()) }
            .grantReadIfContent()
    }

    /**
     * mpv has closed. Back or Home report a position (and the duration); the end of the video reports a duration but
     * no position, so it was watched. With neither, mpv never played the stream (it failed to open it): nothing is
     * recorded, so a video is never marked watched by mistake. Returns whether mpv actually played.
     */
    fun onResult(result: ActivityResult): Boolean {
        val data = result.data
        val position = data?.takeIf { result.resultCode == Activity.RESULT_OK && it.hasExtra("position") }
            ?.getIntExtra("position", 0)?.toLong()
        val duration = data?.takeIf { result.resultCode == Activity.RESULT_OK && it.hasExtra("duration") }
            ?.getIntExtra("duration", 0)?.toLong()?.takeIf { it > 0 }
        val played = resultPlayed(result.resultCode, position, duration)
        if (played) WatchHistory.finishPending(position, duration) else WatchHistory.clearPending()
        return played
    }

    fun formatClock(ms: Long): String {
        val total = ms / 1000
        val h = total / 3600
        val m = total % 3600 / 60
        val s = total % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s) else String.format(Locale.US, "%d:%02d", m, s)
    }

    /** VLC for [url] at [resumeMs], or null when VLC is not installed. */
    fun vlcIntent(context: Context, url: String, title: String, resumeMs: Long): Intent? {
        if (!hasVlc(context)) return null
        return Intent(Intent.ACTION_VIEW)
            .setDataAndType(Uri.parse(url), "video/*")
            .setPackage(VLC)
            .putExtra("title", title)
            .apply { if (resumeMs > 0) putExtra("position", resumeMs.toInt()) }
            .grantReadIfContent()
    }

    /**
     * A downloaded copy is a content URI: the player opening it needs a read grant, or it
     * cannot read a file another app owns. An http stream URL needs no grant.
     */
    private fun Intent.grantReadIfContent(): Intent = apply {
        if (data?.scheme == "content") addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    /** mpv is installed and its player screen can be opened (not only the package present). */
    fun hasMpv(context: Context): Boolean {
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse("http://127.0.0.1/"), "video/*")
            .setClassName(MPV, "$MPV.MPVActivity")
        return intent.resolveActivity(context.packageManager) != null
    }

    /** VLC is installed and can open a video stream. */
    fun hasVlc(context: Context): Boolean {
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse("http://127.0.0.1/"), "video/*")
            .setPackage(VLC)
        return intent.resolveActivity(context.packageManager) != null
    }
}
