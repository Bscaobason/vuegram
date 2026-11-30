package com.vuegram.presentation.library

import android.app.AlertDialog
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.format.DateUtils
import android.text.format.Formatter
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import com.vuegram.R
import com.vuegram.data.download.VideoDownload
import com.vuegram.presentation.phone.DownloadedFile
import com.vuegram.presentation.phone.DownloadedFiles
import com.vuegram.presentation.player.PlayerActivity

/**
 * The videos downloaded for offline viewing, newest first — the TV's Downloads, opened from the
 * button next to Settings on the library's top bar. OK on one plays it in VueGram's own player;
 * hold OK to delete the exported file. A download still running is not listed yet — its title and
 * progress show in the note above the list, and it appears here when it finishes.
 */
class TvDownloadsFragment : Fragment(R.layout.fragment_tv_downloads) {

    /** The poller refreshing the running download's progress; it goes with the view. */
    private var downloadPoll: Runnable? = null
    private val downloadHandler = Handler(Looper.getMainLooper())
    private var wasDownloading = false
    /** The file names the rows on screen show; a reload that changes nothing leaves focus alone. */
    private var shownNames: List<String> = emptyList()

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val back = view.findViewById<Button>(R.id.back)
        back.setText(R.string.library_title)
        back.setOnClickListener { requireActivity().onBackPressedDispatcher.onBackPressed() }
        load(focusFirst = true)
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
        // A download may have finished while this screen was out of sight.
        if (isAdded) load()
    }

    override fun onDestroyView() {
        downloadPoll?.let { downloadHandler.removeCallbacks(it) }
        downloadPoll = null
        super.onDestroyView()
    }

    private fun load(focusFirst: Boolean = false) {
        val root = view ?: return
        val files = DownloadedFiles.list(requireContext())
        wasDownloading = VideoDownload.isDownloading
        updateRunningNote()
        root.findViewById<TextView>(R.id.empty).visibility =
            if (files.isEmpty()) View.VISIBLE else View.GONE
        // The list is unchanged: rebuilding the rows would drop focus for nothing.
        if (files.map { it.name } == shownNames) return
        val rows = root.findViewById<LinearLayout>(R.id.rows)
        // The row focus was on, so the rebuild puts focus back on the same file instead of the top.
        val focusedName = rows.findFocus()?.tag as? String
        shownNames = files.map { it.name }
        rows.removeAllViews()
        val inflater = LayoutInflater.from(requireContext())
        for (file in files) {
            val row = inflater.inflate(R.layout.item_tv_download, rows, false)
            row.tag = file.name
            row.findViewById<TextView>(R.id.download_name).text = file.name
            val size = Formatter.formatShortFileSize(requireContext(), file.sizeBytes)
            val date = DateUtils.formatDateTime(
                requireContext(), file.dateAddedMs,
                DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH
            )
            row.findViewById<TextView>(R.id.download_meta).text = "$size  ·  $date"
            row.setOnClickListener { openFile(file) }
            row.setOnLongClickListener {
                confirmDelete(file)
                true
            }
            rows.addView(row)
        }
        val target = focusedName?.let { name -> rows.findViewWithTag<View>(name) }
            ?: rows.getChildAt(0)
        if (focusFirst || focusedName != null) {
            rows.post { target?.requestFocus() }
        }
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

    /** Plays the downloaded file in VueGram's own player: no other app to resolve, no permission to grant. */
    private fun openFile(file: DownloadedFile) {
        startActivity(PlayerActivity.intentForLocal(requireContext(), file.uri, file.name))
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
}
