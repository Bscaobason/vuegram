package com.vuegram.presentation.phone

import android.annotation.SuppressLint
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.vuegram.R
import com.vuegram.data.library.ChatKind
import com.vuegram.data.library.GroupChat
import com.vuegram.data.library.HiddenChats
import com.vuegram.data.library.PinnedChats
import com.vuegram.presentation.ui.Images

/** A row in the phone library's chat list: a section heading, one chat, or the hidden-chats toggle. */
sealed interface PhoneChatRow {
    data class Header(val text: String) : PhoneChatRow
    data class Chat(val chat: GroupChat) : PhoneChatRow
    data class HiddenToggle(val count: Int, val expanded: Boolean) : PhoneChatRow
}

/**
 * The phone library's chat list: section headings, then a chat's photo, its name, and what it is
 * (channel, group, person), with "pinned" or "hidden" after the kind when it is. Tap opens it; a
 * long press opens its menu (pin, hide). The selected chat (two panes) stays highlighted, so the
 * eye can follow it across the fold.
 */
class PhoneChatListAdapter(
    private val onChatClick: (GroupChat) -> Unit,
    private val onChatLongClick: (GroupChat) -> Unit,
    private val onToggleHidden: () -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    var rows: List<PhoneChatRow> = emptyList()
        @SuppressLint("NotifyDataSetChanged")
        set(value) {
            field = value
            notifyDataSetChanged()
        }

    /** The chat shown in the detail pane (two panes); its row stays highlighted. */
    var selectedId: Long? = null
        @SuppressLint("NotifyDataSetChanged")
        set(value) {
            field = value
            notifyDataSetChanged()
        }

    private class HeaderHolder(view: View) : RecyclerView.ViewHolder(view) {
        val text: TextView = view.findViewById(R.id.header_text)
    }

    private class ChatHolder(view: View) : RecyclerView.ViewHolder(view) {
        val avatar: ImageView = view.findViewById(R.id.chat_avatar)
        val title: TextView = view.findViewById(R.id.chat_title)
        val sub: TextView = view.findViewById(R.id.chat_sub)
    }

    private class ToggleHolder(view: View) : RecyclerView.ViewHolder(view) {
        val button: TextView = view.findViewById(R.id.toggle_text)
    }

    override fun getItemCount() = rows.size

    override fun getItemViewType(position: Int) = when (rows[position]) {
        is PhoneChatRow.Header -> TYPE_HEADER
        is PhoneChatRow.Chat -> TYPE_CHAT
        is PhoneChatRow.HiddenToggle -> TYPE_TOGGLE
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            TYPE_HEADER -> HeaderHolder(inflater.inflate(R.layout.item_phone_header, parent, false))
            TYPE_TOGGLE -> ToggleHolder(inflater.inflate(R.layout.item_phone_toggle, parent, false))
            else -> ChatHolder(inflater.inflate(R.layout.item_phone_chat, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = rows[position]) {
            is PhoneChatRow.Header -> (holder as HeaderHolder).text.text = row.text
            is PhoneChatRow.HiddenToggle -> {
                val toggle = holder as ToggleHolder
                val context = toggle.itemView.context
                toggle.button.text = if (row.expanded) {
                    context.getString(R.string.hidden_card_hide)
                } else {
                    "${context.getString(R.string.hidden_card_show)}  ·  ${row.count}"
                }
                toggle.button.setOnClickListener { onToggleHidden() }
            }
            is PhoneChatRow.Chat -> bindChat(holder as ChatHolder, row.chat)
        }
    }

    private fun bindChat(holder: ChatHolder, chat: GroupChat) {
        val context = holder.itemView.context
        holder.title.text = chat.title
        val kind = context.getString(
            when (chat.kind) {
                ChatKind.Channel -> R.string.kind_channel
                ChatKind.Group -> R.string.kind_group
                ChatKind.Person -> R.string.kind_person
                ChatKind.Saved -> R.string.kind_saved
            }
        )
        holder.sub.text = when {
            chat.id in HiddenChats.ids() -> context.getString(R.string.hidden_kind, kind)
            PinnedChats.isPinned(chat.id) -> context.getString(R.string.pinned_kind, kind)
            else -> kind
        }
        holder.avatar.clipToOutline = true
        Images.load(holder.avatar, chat.photoFileId, chat.miniPhoto)
        holder.itemView.setBackgroundColor(
            ContextCompat.getColor(
                context,
                if (chat.id == selectedId) R.color.tv_card else android.R.color.transparent
            )
        )
        holder.itemView.setOnClickListener { onChatClick(chat) }
        holder.itemView.setOnLongClickListener {
            onChatLongClick(chat)
            true
        }
    }

    companion object {
        private const val TYPE_HEADER = 0
        private const val TYPE_CHAT = 1
        private const val TYPE_TOGGLE = 2
    }
}
