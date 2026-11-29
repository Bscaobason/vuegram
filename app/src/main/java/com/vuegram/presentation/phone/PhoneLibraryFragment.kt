package com.vuegram.presentation.phone

import android.app.AlertDialog
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.vuegram.R
import com.vuegram.app.BackHandler
import com.vuegram.core.Texts
import com.vuegram.data.history.WatchEntry
import com.vuegram.data.history.WatchHistory
import com.vuegram.data.library.GroupChat
import com.vuegram.data.library.HiddenChats
import com.vuegram.data.library.LibraryRepository
import com.vuegram.data.library.PinnedChats
import com.vuegram.data.settings.AppSettings
import com.vuegram.data.update.Updates
import com.vuegram.domain.model.MediaItem
import com.vuegram.presentation.chat.VideoCardAdapter
import com.vuegram.presentation.player.MpvHost
import com.vuegram.presentation.player.Player
import com.vuegram.presentation.ui.StatusText
import com.vuegram.presentation.update.UpdateDialogs

/**
 * The first screen on a phone: a search field, Continue watching as a row that scrolls sideways,
 * then the pinned chats and every other group and channel (and person, with Settings › Show
 * people on), most recently active first. Tap a chat to open it; a long press pins or hides it.
 *
 * Folded it is one column and a chat opens full screen. Unfolded it is two panes (the wide layout,
 * layout-sw600dp): the chat list on the left, the open chat on the right. Half-opened the panes
 * stack, the chat on top and the list below, on the hinge. Folding or unfolding re-inflates this
 * screen to pick the wide layout or leave it; the loaded chats and the open chat survive that, the
 * activity never restarts.
 */
class PhoneLibraryFragment : Fragment(R.layout.fragment_phone_library), BackHandler {

    private var chats: List<GroupChat> = emptyList()
    private var continueEntries: List<WatchEntry> = emptyList()
    private var continueMedia: List<MediaItem> = emptyList()
    private var showHidden = false
    private var settingsVersion = -1
    /** The chat open in the detail pane (two panes), or opened full screen; kept across a re-inflation. */
    private var selectedChat: GroupChat? = null
    private var mode = PhoneLayoutMode.SINGLE
    private var chatAdapter: PhoneChatListAdapter? = null
    private var continueAdapter: VideoCardAdapter? = null
    private var search: EditText? = null
    /** Called once a refresh has been shown, with false when it failed. */
    private var refreshDone: ((Boolean) -> Unit)? = null
    /** Watch history changed while the library was out of sight (behind the player or a chat). */
    private var historyChanged = false
    private val onHistory: () -> Unit = {
        view?.post {
            if (isHidden || !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) historyChanged = true
            else loadContinue()
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        mode = (activity as? PhoneHost)?.layoutMode() ?: PhoneLayoutMode.SINGLE
        view.findViewById<TextView>(R.id.phone_title).setText(R.string.library_title)
        StatusText.followConnection(view.findViewById(R.id.connection))
        view.findViewById<Button>(R.id.refresh).setOnClickListener { refresh() }
        view.findViewById<Button>(R.id.retry).setOnClickListener { loadChats() }
        checkForUpdate(view.findViewById(R.id.update_pill))

        search = view.findViewById<EditText>(R.id.search).apply {
            // Typing narrows the channel list on the spot (diacritics don't matter: "hoat" finds
            // "Hoạt Hình"); Enter still searches every channel, as before.
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    rebuild()
                }
            })
            // The field's text comes back after a re-inflation (folding): filter by it once it is back.
            post { if (isAdded) rebuild() }
            setOnEditorActionListener { _, actionId, event ->
                val enter = event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
                if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE || enter) {
                    val text = text.toString().trim()
                    hideKeyboard()
                    if (text.isNotEmpty()) openSearch(text)
                    true
                } else {
                    false
                }
            }
        }

        val continueList = view.findViewById<RecyclerView>(R.id.continue_list)
        continueList.layoutManager = LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false)
        continueList.itemAnimator = null
        continueAdapter = VideoCardAdapter(
            span = CONTINUE_SPAN,
            onFocus = { _, _, _, _ -> },
            onClick = ::playContinue,
            onLongClick = ::showContinueMenu
        ).also { continueList.adapter = it }

        val list = view.findViewById<RecyclerView>(R.id.chat_list)
        list.layoutManager = LinearLayoutManager(requireContext())
        list.itemAnimator = null
        chatAdapter = PhoneChatListAdapter(::openChat, ::showChatMenu, ::toggleHidden).also { list.adapter = it }

        applyPaneArrangement()
        // A re-inflation after folding or unfolding: the chats are already loaded, just show them again.
        if (chats.isEmpty()) loadChats() else {
            rebuild()
            bindContinue()
        }
        WatchHistory.addListener(onHistory)
    }

    override fun onDestroyView() {
        refreshDone = null
        search = null
        chatAdapter = null
        continueAdapter = null
        WatchHistory.removeListener(onHistory)
        super.onDestroyView()
    }

    override fun onStart() {
        super.onStart()
        if (historyChanged) {
            historyChanged = false
            loadContinue()
        }
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (!hidden) {
            // Back from Settings with a change: the list itself may differ (people shown or not).
            if (settingsVersion != AppSettings.version) loadChats()
            loadContinue()
        }
    }

    /**
     * The window folded, unfolded, or half-opened. Between one column and two panes the layout file
     * itself changes (layout-sw600dp), so the view is re-inflated; the chats and the open chat are
     * kept in fields and shown again. Between the two wide arrangements only the panes move.
     */
    fun onLayoutModeChanged(newMode: PhoneLayoutMode) {
        if (!isAdded) return
        val wasWide = mode != PhoneLayoutMode.SINGLE
        val isWide = newMode != PhoneLayoutMode.SINGLE
        mode = newMode
        if (wasWide != isWide) {
            parentFragmentManager.beginTransaction().detach(this).attach(this).commit()
            return
        }
        if (isWide) applyPaneArrangement()
    }

    /** Two panes: side by side, or stacked on the hinge with the open chat on top. */
    private fun applyPaneArrangement() {
        val root = view ?: return
        // The single-column layout has no panes at all.
        val panes = root.findViewById<LinearLayout>(R.id.panes) ?: return
        val list = root.findViewById<View>(R.id.list_pane) ?: return
        val detail = root.findViewById<View>(R.id.detail_pane) ?: return
        when (mode) {
            PhoneLayoutMode.SINGLE -> return
            PhoneLayoutMode.TWO_PANE -> {
                panes.orientation = LinearLayout.HORIZONTAL
                orderPanes(panes, list, detail, listFirst = true)
                setPaneLayout(list, detail, horizontal = true, listWeight = 1f, detailWeight = 1.5f)
            }
            PhoneLayoutMode.FLEX -> {
                panes.orientation = LinearLayout.VERTICAL
                orderPanes(panes, list, detail, listFirst = false)
                setPaneLayout(list, detail, horizontal = false, listWeight = 1f, detailWeight = 1f)
            }
        }
        showSelectedInDetail()
    }

    private fun orderPanes(panes: LinearLayout, list: View, detail: View, listFirst: Boolean) {
        val first = if (listFirst) list else detail
        if (panes.getChildAt(0) !== first) {
            panes.removeView(first)
            panes.addView(first, 0)
        }
    }

    private fun setPaneLayout(list: View, detail: View, horizontal: Boolean, listWeight: Float, detailWeight: Float) {
        list.layoutParams = LinearLayout.LayoutParams(
            if (horizontal) 0 else LinearLayout.LayoutParams.MATCH_PARENT,
            if (horizontal) LinearLayout.LayoutParams.MATCH_PARENT else 0, listWeight
        )
        detail.layoutParams = LinearLayout.LayoutParams(
            if (horizontal) 0 else LinearLayout.LayoutParams.MATCH_PARENT,
            if (horizontal) LinearLayout.LayoutParams.MATCH_PARENT else 0, detailWeight
        )
    }

    /** Loads the chat list (with people when Settings › Show people is on); on failure says why and offers Retry. */
    private fun loadChats() {
        val root = view ?: return
        val status = root.findViewById<TextView>(R.id.status)
        val retry = root.findViewById<Button>(R.id.retry)
        val loading = root.findViewById<View>(R.id.loading)
        retry.visibility = View.GONE
        settingsVersion = AppSettings.version
        if (chats.isEmpty()) {
            status.text = null
            loading.visibility = View.VISIBLE
        }
        LibraryRepository.loadGroups(withPeople = AppSettings.showPeople) { loaded, error ->
            root.post {
                if (!isAdded) return@post
                loading.visibility = View.GONE
                chats = loaded
                when {
                    error != null && loaded.isEmpty() -> {
                        status.text = StatusText.error(requireContext(), error)
                        retry.visibility = View.VISIBLE
                    }
                    loaded.isEmpty() -> status.setText(R.string.library_empty)
                    else -> status.text = null
                }
                finishRefresh(error == null)
                rebuild()
                loadContinue()
            }
        }
    }

    private fun finishRefresh(ok: Boolean = true) {
        refreshDone?.invoke(ok)
        refreshDone = null
    }

    private fun refresh() {
        refreshDone = { ok ->
            if (ok) Toast.makeText(requireContext(), R.string.refresh_done_channels, Toast.LENGTH_SHORT).show()
        }
        // While Telegram asks VueGram to slow down nothing is asked, so no "up to date" either.
        if (!LibraryRepository.expireLatest()) {
            refreshDone = null
            return
        }
        loadChats()
        loadContinue()
    }

    /** Rebuilds the chat list from chats, pinned and hidden, keeping the selected chat highlighted.
     * Whatever is typed in the search field narrows it (folded, so diacritics don't matter); empty
     * shows everything, as before. */
    private fun rebuild() {
        val adapter = chatAdapter ?: return
        val query = search?.text?.toString().orEmpty().trim()
        val folded = Texts.fold(query)
        val matches: (GroupChat) -> Boolean = { folded.isEmpty() || Texts.fold(it.title).contains(folded) }
        val hidden = HiddenChats.ids()
        val byId = chats.associateBy { it.id }
        val pinned = PinnedChats.ids().filter { it !in hidden }.mapNotNull { byId[it] }.filter(matches)
        val pinnedIds = pinned.mapTo(HashSet()) { it.id }
        val rest = chats.filter { it.id !in hidden && it.id !in pinnedIds && matches(it) }
        val hiddenChats = chats.filter { it.id in hidden && matches(it) }
        val rows = mutableListOf<PhoneChatRow>()
        if (pinned.isNotEmpty()) {
            rows += PhoneChatRow.Header(getString(R.string.section_pinned))
            rows += pinned.map { PhoneChatRow.Chat(it) }
        }
        if (rest.isNotEmpty()) {
            rows += PhoneChatRow.Header(
                getString(if (AppSettings.showPeople) R.string.section_all_chats else R.string.section_chats)
            )
            rows += rest.map { PhoneChatRow.Chat(it) }
        }
        if (hiddenChats.isNotEmpty()) {
            rows += PhoneChatRow.HiddenToggle(hiddenChats.size, showHidden)
            if (showHidden) rows += hiddenChats.map { PhoneChatRow.Chat(it) }
        }
        adapter.rows = rows
        adapter.selectedId = selectedChat?.id
        // Filtering only: a query with no matches says so, instead of an empty list with no word.
        // With no query the status is left as it is (loading, an error, or "no chats").
        if (folded.isNotEmpty()) {
            view?.findViewById<TextView>(R.id.status)?.text =
                if (rows.none { it is PhoneChatRow.Chat }) getString(R.string.search_no_results, query) else null
        }
    }

    private fun toggleHidden() {
        showHidden = !showHidden
        rebuild()
    }

    /** Looks up the videos on Continue Watching again (titles and thumbnails come from Telegram). */
    private fun loadContinue() {
        val entries = WatchHistory.continueWatching(CONTINUE_MAX)
        continueEntries = entries
        if (entries.isEmpty()) {
            continueMedia = emptyList()
            bindContinue()
            return
        }
        LibraryRepository.loadMessages(entries.map { it.chatId to it.messageId }) { found ->
            view?.post {
                if (!isAdded) return@post
                continueMedia = entries.mapNotNull { found[it.chatId to it.messageId] }
                bindContinue()
            }
        }
    }

    private fun bindContinue() {
        val section = view?.findViewById<View>(R.id.continue_section) ?: return
        section.visibility = if (continueMedia.isEmpty()) View.GONE else View.VISIBLE
        val adapter = continueAdapter ?: return
        adapter.clear()
        adapter.append(continueMedia)
    }

    private fun playContinue(item: MediaItem) {
        val entry = continueEntries.firstOrNull { it.chatId == item.chatId && it.messageId == item.messageId }
        (activity as? MpvHost)?.let {
            Player.play(requireContext(), it.playerLauncher, item, entry?.chatTitle.orEmpty())
        }
    }

    /** Long press on a Continue Watching card: take it off, or mark it watched. */
    private fun showContinueMenu(item: MediaItem) {
        AlertDialog.Builder(requireContext(), android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(item.title)
            .setItems(
                arrayOf(getString(R.string.menu_mark_watched), getString(R.string.menu_remove), getString(R.string.menu_cancel))
            ) { _, which ->
                when (which) {
                    0 -> WatchHistory.markWatched(item.chatId, item.messageId)
                    1 -> WatchHistory.forget(item.chatId, item.messageId)
                }
            }
            .show()
    }

    private fun openChat(chat: GroupChat) {
        selectedChat = chat
        chatAdapter?.selectedId = chat.id
        when (mode) {
            PhoneLayoutMode.SINGLE -> {
                // Hide rather than replace, so Back returns to the same place in the list.
                parentFragmentManager.beginTransaction()
                    .setCustomAnimations(android.R.anim.fade_in, android.R.anim.fade_out, android.R.anim.fade_in, android.R.anim.fade_out)
                    .hide(this)
                    .add(R.id.main_browse_fragment, PhoneChatFragment.newInstance(chat, inDetail = false))
                    .addToBackStack(null)
                    .commit()
            }
            PhoneLayoutMode.TWO_PANE, PhoneLayoutMode.FLEX -> showSelectedInDetail()
        }
    }

    /** The open chat in the detail pane, or the "choose a chat" text when there is none. */
    private fun showSelectedInDetail() {
        val root = view ?: return
        val container = root.findViewById<View>(R.id.detail_container) ?: return
        val empty = root.findViewById<TextView>(R.id.detail_empty) ?: return
        val chat = selectedChat
        if (chat == null) {
            empty.visibility = View.VISIBLE
            container.visibility = View.GONE
            removeDetailFragment()
            return
        }
        empty.visibility = View.GONE
        container.visibility = View.VISIBLE
        val current = childFragmentManager.findFragmentById(R.id.detail_container) as? PhoneChatFragment
        if (current?.chatId == chat.id && !current.isGlobal) return
        childFragmentManager.beginTransaction()
            .replace(R.id.detail_container, PhoneChatFragment.newInstance(chat, inDetail = true))
            .commit()
    }

    private fun removeDetailFragment() {
        val current = childFragmentManager.findFragmentById(R.id.detail_container) ?: return
        childFragmentManager.beginTransaction().remove(current).commit()
    }

    /** Long press on a chat: hide it, or take a hidden one back; a visible one can be pinned or hidden. */
    private fun showChatMenu(chat: GroupChat) {
        val hidden = chat.id in HiddenChats.ids()
        val actions = if (hidden) {
            listOf(getString(R.string.menu_unhide) to {
                HiddenChats.setHidden(chat.id, false)
            })
        } else {
            listOf(
                getString(if (PinnedChats.isPinned(chat.id)) R.string.menu_unpin else R.string.menu_pin) to {
                    PinnedChats.setPinned(chat.id, !PinnedChats.isPinned(chat.id))
                },
                getString(R.string.menu_hide) to {
                    HiddenChats.setHidden(chat.id, true)
                    PinnedChats.setPinned(chat.id, false)
                }
            )
        }
        val labels = actions.map { it.first } + getString(R.string.menu_cancel)
        AlertDialog.Builder(requireContext(), android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(chat.title)
            .setItems(labels.toTypedArray()) { _, which ->
                actions.getOrNull(which)?.let { (_, action) ->
                    action()
                    if (selectedChat?.id == chat.id && HiddenChats.isHidden(chat.id)) {
                        selectedChat = null
                        chatAdapter?.selectedId = null
                        showSelectedInDetail()
                    }
                    rebuild()
                }
            }
            .show()
    }

    /** Results from every group and channel; Back returns here. In two panes they open on the right. */
    private fun openSearch(query: String) {
        when (mode) {
            PhoneLayoutMode.SINGLE -> {
                parentFragmentManager.beginTransaction()
                    .setCustomAnimations(android.R.anim.fade_in, android.R.anim.fade_out, android.R.anim.fade_in, android.R.anim.fade_out)
                    .hide(this)
                    .add(R.id.main_browse_fragment, PhoneChatFragment.newGlobal(query))
                    .addToBackStack(null)
                    .commit()
            }
            PhoneLayoutMode.TWO_PANE, PhoneLayoutMode.FLEX -> {
                selectedChat = null
                chatAdapter?.selectedId = null
                val root = view ?: return
                root.findViewById<TextView>(R.id.detail_empty)?.visibility = View.GONE
                root.findViewById<View>(R.id.detail_container)?.visibility = View.VISIBLE
                childFragmentManager.beginTransaction()
                    .replace(R.id.detail_container, PhoneChatFragment.newGlobal(query, inDetail = true))
                    .commit()
            }
        }
    }

    /**
     * Back on the library: a chat open in the detail pane closes first, then a search in progress is
     * cleared; only then does Back leave the library.
     */
    override fun onBack(): Boolean {
        if (mode != PhoneLayoutMode.SINGLE &&
            childFragmentManager.findFragmentById(R.id.detail_container) != null
        ) {
            selectedChat = null
            chatAdapter?.selectedId = null
            removeDetailFragment()
            view?.findViewById<TextView>(R.id.detail_empty)?.visibility = View.VISIBLE
            view?.findViewById<View>(R.id.detail_container)?.visibility = View.GONE
            return true
        }
        val field = search
        if (field != null && field.text.isNotEmpty()) {
            field.setText("")
            return true
        }
        return false
    }

    private fun hideKeyboard() {
        val field = search ?: return
        requireContext().getSystemService(InputMethodManager::class.java)
            ?.hideSoftInputFromWindow(field.windowToken, 0)
    }

    /**
     * Updates, the quiet way (like SmartTube): on the first start of a new version, "What's new"; then release builds
     * look for a newer VueGram on GitHub at most every 12 hours and download it in the background. Once it is ready the
     * header's pill says so and VueGram asks once: Install now or Later.
     */
    private fun checkForUpdate(pill: Button) {
        if (!startChecked) {
            startChecked = true
            Updates.afterStart(requireContext())?.let { notes -> UpdateDialogs.whatsNew(requireContext(), notes) }
        }
        Updates.checkQuietly(requireContext(),
            onReady = { update ->
                if (!isAdded) return@checkQuietly
                pill.text = getString(R.string.update_ready_pill, update.version)
                pill.visibility = View.VISIBLE
                pill.setOnClickListener { UpdateDialogs.ready(requireContext(), update) }
                if (!Updates.wasDismissed(requireContext(), update.version)) UpdateDialogs.ready(requireContext(), update)
            },
            onAvailable = { release ->
                if (!isAdded) return@checkQuietly
                pill.text = getString(R.string.update_pill, release.version)
                pill.visibility = View.VISIBLE
                pill.setOnClickListener { UpdateDialogs.offer(requireContext(), release) }
                if (!Updates.wasDismissed(requireContext(), release.version)) UpdateDialogs.offer(requireContext(), release)
            })
    }

    companion object {
        /** "What's new" and the cleanup after an update run once per process, not on every return to the library. */
        private var startChecked = false
        /** Continue watching is one sideways row, so it can hold more than fits on screen. */
        private const val CONTINUE_MAX = 10
        /** Two cards across in the sideways Continue Watching row. */
        private const val CONTINUE_SPAN = 2
    }
}
