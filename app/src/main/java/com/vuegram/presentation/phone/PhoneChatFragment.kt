package com.vuegram.presentation.phone

import android.app.AlertDialog
import android.content.Context
import android.content.res.Configuration
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.BidiFormatter
import android.text.format.DateUtils
import android.text.format.Formatter
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.core.os.bundleOf
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.vuegram.R
import com.vuegram.app.BackHandler
import com.vuegram.data.download.VideoDownload
import com.vuegram.data.history.WatchHistory
import com.vuegram.data.library.ChatInfo
import com.vuegram.data.library.ChatKind
import com.vuegram.data.library.ChatOrder
import com.vuegram.data.library.FeedCursor
import com.vuegram.data.library.FeedItem
import com.vuegram.data.library.FeedKind
import com.vuegram.data.library.GlobalCursor
import com.vuegram.data.library.GroupChat
import com.vuegram.data.library.LibraryRepository
import com.vuegram.data.library.VideoCursor
import com.vuegram.data.settings.AppSettings
import com.vuegram.domain.model.MediaItem
import com.vuegram.presentation.chat.MessageFeedAdapter
import com.vuegram.presentation.chat.PhotoViewerFragment
import com.vuegram.presentation.chat.VideoCardAdapter
import com.vuegram.presentation.player.MpvHost
import com.vuegram.presentation.player.Player
import com.vuegram.presentation.ui.Images
import com.vuegram.presentation.ui.StatusText

/**
 * One chat on a phone. By default its videos, newest first, as a touch grid (two columns folded,
 * more when there is room); with Settings › Show messages on, all its messages as a list of cards
 * (text, photos, videos, files). More load as the viewer scrolls near the end. The search field
 * narrows either view with Telegram's search.
 *
 * Opened with [newGlobal], the same screen shows video search results from every chat in the library
 * instead. In a two-pane library ([inDetail]) there is no Back button: tapping another chat replaces
 * this one. Otherwise Back (or the bar's back button) leaves the chat.
 */
class PhoneChatFragment : Fragment(R.layout.fragment_phone_chat), BackHandler {

    private var videos: VideoCardAdapter? = null
    private var feed: MessageFeedAdapter? = null
    private lateinit var status: TextView
    private lateinit var retry: Button
    private lateinit var search: EditText
    private var loadingView: View? = null
    private var grid: RecyclerView? = null
    private var cursor = VideoCursor()
    private var globalCursor = GlobalCursor()
    private var feedCursor = FeedCursor()
    private var query = ""
    /** Bumped on every new search, so results of an older one that arrive late are ignored. */
    private var generation = 0
    /** Content keys already shown by this search (global only): a repost on a later page stays hidden. */
    private val seenGlobal = HashSet<String>()
    private var loading = false
    /** The progress dialog of a download this screen re-attached to, and its poller; both go with the view. */
    private var downloadDialog: AlertDialog? = null
    private var downloadPoll: Runnable? = null
    private val downloadHandler = Handler(Looper.getMainLooper())
    private var emptyPages = 0
    /** The channel's description and follower count, once Telegram has said (null until then, and for people). */
    private var info: ChatInfo? = null
    private val onHistory: () -> Unit = { view?.post { refreshProgress() } }
    /** The chat a video comes from: this chat, or (in global search) the result's own chat. */
    private fun titleOf(item: MediaItem) = if (global) LibraryRepository.chatTitle(item.chatId) else chatTitle

    val chatId get() = requireArguments().getLong(ARG_ID)
    private val chatTitle get() = requireArguments().getString(ARG_TITLE).orEmpty()
    private val kind get() = ChatKind.entries.getOrNull(requireArguments().getInt(ARG_KIND)) ?: ChatKind.Group
    val isGlobal get() = requireArguments().getBoolean(ARG_GLOBAL)
    private val global get() = isGlobal
    private val inDetail get() = requireArguments().getBoolean(ARG_DETAIL)
    /** All messages instead of only videos; fixed when the chat opens, so a page never mixes the two. */
    private var feedMode = false
    private val isDone get() = when {
        global -> globalCursor.isDone
        feedMode -> feedCursor.done
        else -> cursor.isDone
    }
    private val itemCount get() = feed?.itemCount ?: videos?.itemCount ?: 0

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val args = requireArguments()
        feedMode = !global && args.getBoolean(ARG_FEED)
        val list = view.findViewById<RecyclerView>(R.id.grid).also { grid = it }
        loadingView = view.findViewById(R.id.loading)
        status = view.findViewById(R.id.status)
        retry = view.findViewById(R.id.retry)
        search = view.findViewById(R.id.search)
        StatusText.followConnection(view.findViewById(R.id.connection))
        view.findViewById<View>(R.id.back).apply {
            visibility = if (inDetail) View.GONE else View.VISIBLE
            setOnClickListener { requireActivity().onBackPressedDispatcher.onBackPressed() }
        }
        view.findViewById<Button>(R.id.refresh).setOnClickListener {
            // A pause after an earlier paging error doesn't hold back a refresh the viewer asked for.
            pausedUntil = 0L
            runSearch(query, force = true)
            if (!loading) {
                refreshDone?.invoke(false)
                refreshDone = null
            }
        }

        val avatar = view.findViewById<ImageView>(R.id.avatar)
        if (global) {
            view.findViewById<TextView>(R.id.chat_title).setText(R.string.search_all_title)
            view.findViewById<TextView>(R.id.chat_kind).setText(R.string.search_all_kind)
            avatar.visibility = View.GONE
            query = args.getString(ARG_QUERY).orEmpty()
            search.setText(query)
            search.setHint(R.string.search_all_hint)
        } else {
            view.findViewById<TextView>(R.id.chat_title).text = chatTitle
            view.findViewById<TextView>(R.id.chat_kind).text = kindLabel(kind)
            avatar.clipToOutline = true
            val photo = args.getInt(ARG_PHOTO).takeIf { it != 0 }
            Images.load(avatar, photo, null)
            loadInfo(view.findViewById(R.id.chat_kind))
        }

        list.itemAnimator = null
        list.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                if (dy <= 0) return
                val manager = recyclerView.layoutManager as? LinearLayoutManager ?: return
                if (manager.findLastVisibleItemPosition() >= itemCount - PRELOAD) loadMore()
            }
        })
        if (feedMode) {
            list.layoutManager = LinearLayoutManager(requireContext())
            feed = MessageFeedAdapter(
                onFocus = { _, _, _, _ -> },
                onClick = ::openFeedItem,
                onLongClick = { item -> item.media?.takeIf { item.kind == FeedKind.Video }?.let(::showVideoMenu) }
            ).also { list.adapter = it }
        } else {
            list.layoutManager = GridLayoutManager(requireContext(), spanCount())
            videos = createVideoAdapter(spanCount()).also { list.adapter = it }
        }
        if (feedMode && !global) search.setHint(R.string.search_messages_hint)
        if (!feedMode && !global) search.setHint(R.string.search_chat_hint)
        setUpOrder(view.findViewById(R.id.order))

        search.setOnEditorActionListener { _, actionId, event ->
            val enter = event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE || enter) {
                runSearch(search.text.toString().trim())
                true
            } else {
                false
            }
        }
        retry.setOnClickListener {
            retry.visibility = View.GONE
            loadMore(force = true)
        }
        WatchHistory.addListener(onHistory)
        loadMore()
        reattachDownload()
    }

    override fun onDestroyView() {
        downloadPoll?.let { downloadHandler.removeCallbacks(it) }
        downloadPoll = null
        downloadDialog?.takeIf { it.isShowing }?.dismiss()
        downloadDialog = null
        refreshDone = null
        grid = null
        loadingView = null
        WatchHistory.removeListener(onHistory)
        super.onDestroyView()
    }

    override fun onResume() {
        super.onResume()
        // Back from the player: progress may have changed.
        refreshProgress()
    }

    /**
     * Folded or unfolded while the chat is open: the grid gains or loses a column. The loaded videos
     * move to a fresh adapter, so the cards are the right size; the scroll position is kept.
     */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (feedMode) return
        val list = grid ?: return
        val old = videos ?: return
        val state = list.layoutManager?.onSaveInstanceState()
        val span = spanCount()
        list.layoutManager = GridLayoutManager(requireContext(), span)
        videos = createVideoAdapter(span).also {
            list.adapter = it
            it.append(old.videos)
        }
        list.layoutManager?.onRestoreInstanceState(state)
    }

    /** Two columns folded, more when there is room; three in a two-pane detail, whatever the width. */
    private fun spanCount(): Int {
        if (inDetail) return DETAIL_SPAN
        return when (resources.configuration.screenWidthDp) {
            in 0 until 400 -> 2
            in 400 until 600 -> 3
            else -> 4
        }
    }

    private fun createVideoAdapter(span: Int) = VideoCardAdapter(
        span = span,
        onFocus = { _, _, _, _ -> },
        onClick = { item -> play(item) },
        onLongClick = ::showVideoMenu
    )

    private fun refreshProgress() {
        videos?.refreshProgress()
        feed?.refreshProgress()
    }

    /** Back clears an active search first; only then does it leave the chat. */
    override fun onBack(): Boolean {
        if (global || query.isEmpty()) return false
        search.setText("")
        runSearch("")
        return true
    }

    /** Searches this chat (or every chat) for [text]; [force] loads again even when [text] is the current search. */
    private fun runSearch(text: String, force: Boolean = false) {
        hideKeyboard()
        if (global && text.isEmpty()) return
        if (!force && text == query && itemCount > 0) return
        query = text
        generation++
        cursor = VideoCursor(oldestFirst = oldestFirst)
        globalCursor = GlobalCursor()
        seenGlobal.clear()
        feedCursor = FeedCursor()
        loading = false
        emptyPages = 0
        videos?.clear()
        feed?.clear()
        retry.visibility = View.GONE
        loadMore()
    }

    /**
     * Called once a refresh's first page is shown (with false when it failed).
     */
    private var refreshDone: ((Boolean) -> Unit)? = null

    /** After an error while paging, no automatic loading until then (Retry still works): Telegram may be limiting. */
    private var pausedUntil = 0L

    private fun loadMore(force: Boolean = false) {
        if (loading || isDone) return
        if (!force && SystemClock.elapsedRealtime() < pausedUntil) return
        loading = true
        val requested = generation
        if (itemCount == 0) {
            // A search says what it is doing; the first page shows a spinner instead.
            if (query.isNotEmpty()) status.setText(R.string.chat_searching) else {
                status.text = null
                loadingView?.visibility = View.VISIBLE
            }
        }
        // Runs on the main thread with the page that arrived; [append] adds it to whichever adapter is in use.
        fun onPage(error: String?, advance: () -> Unit, append: () -> Unit) {
            view?.post {
                if (!isAdded || requested != generation) return@post
                loading = false
                loadingView?.visibility = View.GONE
                val refreshing = refreshDone != null
                refreshDone?.invoke(error == null)
                refreshDone = null
                advance()
                val before = itemCount
                append()
                val added = itemCount - before
                if (added > 0) emptyPages = 0
                when {
                    // Nothing new on this page (only service messages, or documents that aren't videos): look a few
                    // pages further by itself, or scrolling to the end of the list would never ask for more.
                    added == 0 && error == null && !isDone && ++emptyPages < MAX_EMPTY_PAGES -> loadMore()
                    itemCount > 0 -> {
                        status.text = null
                        // A later page failed: the list keeps what it has and asks again on scrolling, after a pause.
                        if (error != null) pausedUntil = SystemClock.elapsedRealtime() + PAGING_PAUSE_MS
                    }
                    // Telegram refused or failed: say why, and offer to try again (it never loops by itself).
                    error != null -> {
                        status.text = StatusText.error(requireContext(), error)
                        retry.visibility = View.VISIBLE
                    }
                    query.isNotEmpty() -> status.text = getString(R.string.search_no_results, query)
                    else -> status.setText(if (feedMode) R.string.feed_empty else R.string.chat_empty)
                }
            }
        }
        when {
            global -> LibraryRepository.searchAll(query, globalCursor) { items, next, error ->
                onPage(error, { globalCursor = next }) {
                    // [searchAll] dedups within a page; a repost on a later page is caught here.
                    videos?.append(items.filter { seenGlobal.add(LibraryRepository.dedupKey(it)) })
                }
            }
            feedMode -> LibraryRepository.loadFeed(chatId, feedCursor, query, withSenders = kind == ChatKind.Group) { items, next, error ->
                onPage(error, { feedCursor = next }) { feed?.append(items) }
            }
            else -> LibraryRepository.loadVideos(chatId, cursor, query) { items, next, error ->
                onPage(error, { cursor = next }) { videos?.append(items) }
            }
        }
    }

    /** The chat's videos oldest first (remembered per chat in [ChatOrder], and kept for searches in it); not in Show messages or "Search all channels". */
    private var oldestFirst = false

    /** The Newest first / Oldest first button: OK flips the order and loads the videos again from the other end. */
    private fun setUpOrder(button: Button) {
        if (global || feedMode) return
        oldestFirst = ChatOrder.isOldestFirst(chatId)
        cursor = cursor.copy(oldestFirst = oldestFirst)
        button.visibility = View.VISIBLE
        button.setText(if (oldestFirst) R.string.order_oldest else R.string.order_newest)
        button.setOnClickListener {
            // One order at a time: a second press while the first page loads would start a second chain of requests.
            if (loading) return@setOnClickListener
            oldestFirst = !oldestFirst
            ChatOrder.setOldestFirst(chatId, oldestFirst)
            button.setText(if (oldestFirst) R.string.order_oldest else R.string.order_newest)
            // Same search, other order: start over from the other end.
            runSearch(query, force = true)
        }
    }

    /** "Channel · 12,345 subscribers", or just "Channel" while the count is unknown. */
    private fun followersLine(): String {
        val count = info?.memberCount?.takeIf { it > 0 } ?: return kindLabel(kind)
        val followers = resources.getQuantityString(
            if (kind == ChatKind.Channel) R.plurals.chat_subscribers else R.plurals.chat_members, count,
            java.text.NumberFormat.getIntegerInstance().format(count)
        )
        return getString(R.string.chat_kind_count, kindLabel(kind), followers)
    }

    /** Who follows the chat, in the header's kind line ("CHANNEL · 12,345 SUBSCRIBERS"), once Telegram says. */
    private fun loadInfo(kindView: TextView) {
        LibraryRepository.chatInfo(chatId) { found ->
            view?.post {
                if (!isAdded || found == null) return@post
                info = found
                if (found.memberCount > 0) kindView.text = followersLine()
            }
        }
    }

    private fun play(item: MediaItem) {
        (activity as? MpvHost)?.let {
            Player.play(requireContext(), it.playerLauncher, item, titleOf(item), upNext = upNext(item), previous = previous(item))
        }
    }

    /** The videos loaded in this chat that were posted after [item], for the player's "Up next". */
    private fun upNext(item: MediaItem): List<MediaItem> = if (global) emptyList() else Player.upNext(item, loadedVideos())

    /** The videos loaded in this chat that were posted before [item], for the player's Previous. */
    private fun previous(item: MediaItem): List<MediaItem> = if (global) emptyList() else Player.previous(item, loadedVideos())

    private fun loadedVideos(): List<MediaItem> =
        videos?.videos ?: feed?.items.orEmpty().filter { it.kind == FeedKind.Video }.mapNotNull { it.media }

    /** Tap on a message: play a video, open a photo full screen, or read the whole text. */
    private fun openFeedItem(item: FeedItem) {
        val media = item.media
        when {
            item.kind == FeedKind.Video && media != null -> play(media)
            item.kind == FeedKind.Photo && media != null -> openPhoto(item)
            item.text.isNotBlank() -> {
                AlertDialog.Builder(requireContext(), android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle(feedMeta(item))
                    .setMessage(item.text)
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
            }
        }
    }

    /**
     * The photo viewer steps through the photos loaded so far around [item] (at most [PHOTO_WINDOW] of them). They are
     * passed without their tiny previews, so the viewer's saved state stays far below Android's limit. It opens over
     * the whole phone, on the activity's screens, so Back returns to this chat wherever it sits.
     */
    private fun openPhoto(item: FeedItem) {
        val photos = feed?.items.orEmpty().filter { it.kind == FeedKind.Photo && it.media != null }
        val at = photos.indexOfFirst { it.messageId == item.messageId }.coerceAtLeast(0)
        val from = (at - PHOTO_WINDOW / 2).coerceAtLeast(0)
        val window = photos.subList(from, minOf(photos.size, from + PHOTO_WINDOW))
        val light = window.mapNotNull {
            it.media?.copy(miniThumbnailBytes = null, thumbnailPath = null, caption = it.media.caption.take(CAPTION_MAX))
        }
        requireActivity().supportFragmentManager.beginTransaction()
            .setCustomAnimations(android.R.anim.fade_in, android.R.anim.fade_out, android.R.anim.fade_in, android.R.anim.fade_out)
            .add(R.id.main_browse_fragment, PhotoViewerFragment.newInstance(light, at - from, chatTitle))
            .addToBackStack(null)
            .commit()
    }

    /** Long press on a video: play it in mpv (only when installed) or VLC (always offered — without VLC
     * installed the tap opens its Play Store page), from the start, or change whether it counts as
     * watched. A video already downloaded also offers to delete the exported copy. */
    private fun showVideoMenu(item: MediaItem) {
        val main = activity as? MpvHost ?: return
        val watched = WatchHistory.get(item.chatId, item.messageId)?.watched == true
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        for (player in Player.externalPlayers(Player.hasMpv(requireContext()))) {
            when (player) {
                Player.ExternalPlayer.Mpv -> actions += getString(R.string.menu_play_mpv) to {
                    Player.play(requireContext(), main.playerLauncher, item, titleOf(item), useMpv = true)
                }
                Player.ExternalPlayer.Vlc -> actions += getString(R.string.menu_play_vlc) to {
                    Player.play(requireContext(), main.playerLauncher, item, titleOf(item), useVlc = true)
                }
            }
        }
        actions += getString(R.string.menu_from_start) to {
            Player.play(requireContext(), main.playerLauncher, item, titleOf(item), fromStart = true, upNext = upNext(item), previous = previous(item))
        }
        actions += getString(R.string.menu_download) to { downloadVideo(item) }
        DownloadedFiles.find(requireContext(), VideoDownload.fileNameFor(item.title, item.messageId))?.let { file ->
            actions += getString(R.string.menu_delete_download) to { confirmDeleteDownload(file) }
        }
        actions += getString(if (watched) R.string.menu_mark_unwatched else R.string.menu_mark_watched) to {
            WatchHistory.setWatched(
                item.chatId, item.messageId, item.title, titleOf(item), item.durationSeconds * 1000L, !watched
            )
        }
        AlertDialog.Builder(requireContext(), android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(item.title)
            .setItems((actions.map { it.first } + getString(R.string.menu_cancel)).toTypedArray()) { _, which ->
                actions.getOrNull(which)?.second?.invoke()
            }
            .show()
    }

    private fun confirmDeleteDownload(file: DownloadedFile) {
        AlertDialog.Builder(requireContext(), android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(R.string.downloads_delete_title)
            .setMessage(getString(R.string.downloads_delete_confirm, file.name))
            .setPositiveButton(R.string.downloads_delete) { _, _ ->
                if (DownloadedFiles.delete(requireContext(), file)) {
                    Toast.makeText(requireContext(), R.string.downloads_deleted, Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton(R.string.menu_cancel, null)
            .show()
    }

    /**
     * Downloads [item] for offline viewing, with a progress dialog the viewer can cancel (Cancel
     * in the dialog stops the download; its partial copy is discarded). The finished dialog says
     * where the file was saved, so it can be found again in the phone's Downloads.
     */
    private fun downloadVideo(item: MediaItem) {
        if (VideoDownload.isDownloading) {
            Toast.makeText(requireContext(), R.string.download_running, Toast.LENGTH_SHORT).show()
            return
        }
        val context = requireContext()
        val dialog = AlertDialog.Builder(context, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(item.title)
            .setMessage(getString(R.string.download_unknown_size))
            .setNegativeButton(R.string.menu_cancel) { _, _ -> VideoDownload.cancel() }
            .setCancelable(false)
            .show()
        VideoDownload.download(
            context.applicationContext,
            item,
            onProgress = { downloaded, total ->
                if (!isAdded || !dialog.isShowing) return@download
                dialog.setMessage(downloadProgressText(context, downloaded, total))
            },
            onDone = { _, location ->
                if (dialog.isShowing) dialog.dismiss()
                if (!isAdded) return@download
                AlertDialog.Builder(requireContext(), android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle(item.title)
                    .setMessage(getString(R.string.download_saved, location))
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
            },
            onError = { message ->
                if (dialog.isShowing) dialog.dismiss()
                if (!isAdded) return@download
                Toast.makeText(requireContext(), getString(R.string.download_failed, message), Toast.LENGTH_LONG).show()
            }
        )
    }

    /** "12 MB / 48 MB", or "Downloading…" while Telegram has not said the size yet. */
    private fun downloadProgressText(context: Context, downloaded: Long, total: Long): String =
        if (total > 0) getString(
            R.string.download_progress,
            Formatter.formatShortFileSize(context, downloaded),
            Formatter.formatShortFileSize(context, total)
        ) else getString(R.string.download_unknown_size)

    /**
     * A download started before Android recreated this screen: its progress dialog is gone, but the download itself
     * runs on (VideoDownload is process-wide). Show the progress again, from the download's own snapshot, so the
     * viewer can still see it and cancel it; when it ends, the outcome shows as usual. (Same as the TV chat.)
     */
    private fun reattachDownload() {
        val current = VideoDownload.current ?: return
        val context = requireContext()
        val dialog = AlertDialog.Builder(context, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(current.title)
            .setMessage(downloadProgressText(context, current.downloadedBytes, current.totalBytes))
            .setNegativeButton(R.string.menu_cancel) { _, _ -> VideoDownload.cancel() }
            .setCancelable(false)
            .show()
        downloadDialog = dialog
        val poll = object : Runnable {
            override fun run() {
                if (!isAdded || !dialog.isShowing) return
                val now = VideoDownload.current
                if (now == null) {
                    dialog.dismiss()
                    downloadDialog = null
                    when (val result = VideoDownload.lastResult) {
                        is VideoDownload.Result.Done -> if (isAdded) AlertDialog.Builder(requireContext(), android.R.style.Theme_DeviceDefault_Dialog_Alert)
                            .setTitle(result.name)
                            .setMessage(getString(R.string.download_saved, result.location))
                            .setPositiveButton(android.R.string.ok, null)
                            .show()
                        is VideoDownload.Result.Failed -> if (isAdded) Toast.makeText(requireContext(), getString(R.string.download_failed, result.message), Toast.LENGTH_LONG).show()
                        null -> Unit
                    }
                    return
                }
                dialog.setMessage(downloadProgressText(context, now.downloadedBytes, now.totalBytes))
                downloadHandler.postDelayed(this, 500)
            }
        }
        downloadPoll = poll
        downloadHandler.postDelayed(poll, 500)
    }

    private fun hideKeyboard() {
        val imm = requireContext().getSystemService(InputMethodManager::class.java)
        imm?.hideSoftInputFromWindow(search.windowToken, 0)
    }

    private fun kindLabel(kind: ChatKind) = getString(
        when (kind) {
            ChatKind.Channel -> R.string.kind_channel
            ChatKind.Group -> R.string.kind_group
            ChatKind.Person -> R.string.kind_person
            ChatKind.Saved -> R.string.kind_saved
        }
    )

    private fun feedMeta(item: FeedItem): String {
        val parts = mutableListOf<String>()
        if (item.sender.isNotBlank()) parts += BidiFormatter.getInstance().unicodeWrap(item.sender)
        if (item.date > 0) {
            parts += DateUtils.formatDateTime(
                requireContext(), item.date * 1000L,
                DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH
            )
        }
        item.media?.takeIf { item.kind == FeedKind.Video }?.let { parts += meta(it) }
        return parts.filter { it.isNotBlank() }.joinToString("  ·  ")
    }

    private fun meta(item: MediaItem): String {
        val parts = mutableListOf<String>()
        if (global) titleOf(item).takeIf { it.isNotEmpty() }?.let { parts += BidiFormatter.getInstance().unicodeWrap(it) }
        VideoCardAdapter.formatDuration(item.durationSeconds).takeIf { it.isNotEmpty() }?.let(parts::add)
        if (item.date > 0 && !feedMode) {
            parts += DateUtils.formatDateTime(
                requireContext(), item.date * 1000L,
                DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH
            )
        }
        if (item.fileSizeBytes > 0) parts += Formatter.formatShortFileSize(requireContext(), item.fileSizeBytes)
        WatchHistory.get(item.chatId, item.messageId)?.let { entry ->
            parts += when {
                entry.watched -> getString(R.string.meta_watched)
                entry.durationMs > 0 -> minutes(entry.remainingMs).let { resources.getQuantityString(R.plurals.meta_left, it, it) }
                else -> getString(R.string.meta_stopped_at, Player.formatClock(entry.positionMs))
            }
        }
        return parts.joinToString("  ·  ")
    }

    companion object {
        private const val PAGING_PAUSE_MS = 10_000L
        private const val PRELOAD = 6
        private const val PHOTO_WINDOW = 100
        /** The photo viewer shows three lines of a caption; more would only weigh on its saved state. */
        private const val CAPTION_MAX = 400
        private const val MAX_EMPTY_PAGES = 5
        /** The grid's columns in a two-pane detail, whatever the window's width. */
        private const val DETAIL_SPAN = 3
        private const val ARG_ID = "id"
        private const val ARG_TITLE = "title"
        private const val ARG_KIND = "kind"
        private const val ARG_PHOTO = "photo"
        private const val ARG_GLOBAL = "global"
        private const val ARG_QUERY = "query"
        private const val ARG_FEED = "feed"
        private const val ARG_DETAIL = "detail"

        fun minutes(ms: Long) = ((ms + 59_999) / 60_000).toInt()

        /** Video search results for [query] from every chat in the library. */
        fun newGlobal(query: String, inDetail: Boolean = false) = PhoneChatFragment().apply {
            arguments = bundleOf(ARG_GLOBAL to true, ARG_QUERY to query, ARG_DETAIL to inDetail)
        }

        /** [chat]'s videos, or all its messages when Settings › Show messages is on. */
        fun newInstance(chat: GroupChat, inDetail: Boolean) = PhoneChatFragment().apply {
            arguments = bundleOf(
                ARG_ID to chat.id,
                ARG_TITLE to chat.title,
                ARG_KIND to chat.kind.ordinal,
                ARG_PHOTO to (chat.photoFileId ?: 0),
                ARG_FEED to AppSettings.showMessages,
                ARG_DETAIL to inDetail
            )
        }
    }
}
