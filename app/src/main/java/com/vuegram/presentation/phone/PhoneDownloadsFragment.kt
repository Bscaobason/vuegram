package com.vuegram.presentation.phone

import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.annotation.SuppressLint
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.format.DateUtils
import android.text.format.Formatter
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.vuegram.R
import com.vuegram.data.download.VideoDownload

/**
 * The videos downloaded for offline viewing, newest first. Tap one to play it with the phone's
 * video player; a long press deletes the exported file. A download still running is not listed
 * yet — its title and progress show in the note above the list, and it appears here when it finishes.
 */
class PhoneDownloadsFragment : Fragment(R.layout.fragment_phone_downloads) {

    private var adapter: DownloadsAdapter? = null
    /** The poller refreshing the running download's progress; it goes with the view. */
    private var downloadPoll: Runnable? = null
    private val downloadHandler = Handler(Looper.getMainLooper())
    private var wasDownloading = false

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        view.findViewById<TextView>(R.id.phone_title).setText(R.string.phone_tab_downloads)
        val list = view.findViewById<RecyclerView>(R.id.download_list)
        list.layoutManager = LinearLayoutManager(requireContext())
        list.itemAnimator = null
        adapter = DownloadsAdapter(::openFile, ::confirmDelete).also { list.adapter = it }
        load()
        val poll = object : Runnable {
            override fun run() {
                if (!isAdded) return
                val current = VideoDownload.current
                if (current == null) {
                    if (wasDownloading) load()
                } else {
                    updateRunningNote()
                }
                downloadHandler.postDelayed(this, 500)
            }
        }
        downloadPoll = poll
        downloadHandler.postDelayed(poll, 500)
    }

    override fun onResume() {
        super.onResume()
        // A download may have finished while this tab was out of sight.
        if (isAdded) load()
    }

    override fun onDestroyView() {
        downloadPoll?.let { downloadHandler.removeCallbacks(it) }
        downloadPoll = null
        adapter = null
        super.onDestroyView()
    }

    private fun load() {
        val root = view ?: return
        val files = DownloadedFiles.list(requireContext())
        wasDownloading = VideoDownload.isDownloading
        updateRunningNote()
        root.findViewById<TextView>(R.id.empty).visibility =
            if (files.isEmpty()) View.VISIBLE else View.GONE
        adapter?.submit(files)
    }

    /** The note above the list: the running download's title and progress, or nothing when idle. */
    private fun updateRunningNote() {
        val root = view ?: return
        val note = root.findViewById<TextView>(R.id.downloads_running)
        val current = VideoDownload.current
        if (current == null) {
            val running = VideoDownload.isDownloading
            note.visibility = if (running) View.VISIBLE else View.GONE
            if (running) note.setText(R.string.downloads_running)
            return
        }
        note.visibility = View.VISIBLE
        val context = requireContext()
        val progress = if (current.totalBytes > 0) getString(
            R.string.download_progress,
            Formatter.formatShortFileSize(context, current.downloadedBytes),
            Formatter.formatShortFileSize(context, current.totalBytes)
        ) else getString(R.string.download_unknown_size)
        note.text = "${current.title}\n$progress"
    }

    private fun openFile(file: DownloadedFile) {
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(file.uri, "video/*")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(requireContext(), R.string.downloads_open_failed, Toast.LENGTH_LONG).show()
        }
    }

    private fun confirmDelete(file: DownloadedFile) {
        AlertDialog.Builder(requireContext(), android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(R.string.downloads_delete_title)
            .setMessage(getString(R.string.downloads_delete_confirm, file.name))
            .setPositiveButton(R.string.downloads_delete) { _, _ ->
                if (DownloadedFiles.delete(requireContext(), file)) {
                    Toast.makeText(requireContext(), R.string.downloads_deleted, Toast.LENGTH_SHORT).show()
                    load()
                }
            }
            .setNegativeButton(R.string.menu_cancel, null)
            .show()
    }

    private class DownloadsAdapter(
        private val onClick: (DownloadedFile) -> Unit,
        private val onLongClick: (DownloadedFile) -> Unit
    ) : RecyclerView.Adapter<DownloadsAdapter.Holder>() {

        private var files: List<DownloadedFile> = emptyList()

        @SuppressLint("NotifyDataSetChanged")
        fun submit(value: List<DownloadedFile>) {
            files = value
            notifyDataSetChanged()
        }

        class Holder(view: View) : RecyclerView.ViewHolder(view) {
            val play: ImageView = view.findViewById(R.id.download_play)
            val name: TextView = view.findViewById(R.id.download_name)
            val meta: TextView = view.findViewById(R.id.download_meta)
        }

        override fun getItemCount() = files.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val view = LayoutInflater.from(parent.context).inflate(R.layout.item_phone_download, parent, false)
            return Holder(view)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val file = files[position]
            val context = holder.itemView.context
            holder.name.text = file.name
            val size = Formatter.formatShortFileSize(context, file.sizeBytes)
            val date = DateUtils.formatDateTime(
                context, file.dateAddedMs,
                DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH
            )
            holder.meta.text = "$size  ·  $date"
            holder.itemView.setOnClickListener { onClick(file) }
            holder.itemView.setOnLongClickListener {
                onLongClick(file)
                true
            }
        }
    }
}
