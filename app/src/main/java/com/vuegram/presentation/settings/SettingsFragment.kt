package com.vuegram.presentation.settings

import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.text.format.DateUtils
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.core.content.FileProvider
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.vuegram.BuildConfig
import com.vuegram.R
import com.vuegram.data.diagnostics.CrashLog
import com.vuegram.data.diagnostics.LogShare
import com.vuegram.data.login.Login
import com.vuegram.data.settings.AppSettings
import com.vuegram.data.update.Updates
import com.vuegram.presentation.ui.StatusText
import com.vuegram.presentation.ui.ToggleSwitch
import com.vuegram.presentation.update.UpdateDialogs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Settings, opened from the library header. Up/down move between rows, OK changes or opens one, Back (or the Library
 * button at the top) returns to the library, which reloads if Show people changed.
 */
class SettingsFragment : Fragment(R.layout.fragment_settings) {

    /** The About row, focused again when About closes. */
    private var aboutRow: View? = null

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val back = view.findViewById<Button>(R.id.back)
        back.setText(R.string.library_title)
        back.setOnClickListener { requireActivity().onBackPressedDispatcher.onBackPressed() }
        build(view.findViewById(R.id.rows))
    }

    override fun onDestroyView() {
        aboutRow = null
        super.onDestroyView()
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (!hidden) aboutRow?.requestFocus()
    }

    private fun build(rows: LinearLayout) {
        rows.removeAllViews()
        toggle(rows, R.string.settings_people, R.string.settings_people_summary, { AppSettings.showPeople }) {
            AppSettings.showPeople = it
        }
        toggle(rows, R.string.settings_messages, R.string.settings_messages_summary, { AppSettings.showMessages }) {
            AppSettings.showMessages = it
        }
        toggle(rows, R.string.settings_play_next, R.string.settings_play_next_summary, { AppSettings.playNext }) {
            AppSettings.playNext = it
        }
        toggle(rows, R.string.settings_fast_streaming, R.string.settings_fast_streaming_summary, { AppSettings.fastStreaming }) {
            AppSettings.fastStreaming = it
        }
        row(rows, getString(R.string.settings_language), getString(R.string.settings_language_summary),
            LanguageDialog.currentName(requireContext())) {
            LanguageDialog.show(requireContext())
        }
        toggle(rows, R.string.settings_auto_update, R.string.settings_auto_update_summary, { Updates.automatic(requireContext()) }) {
            Updates.setAutomatic(requireContext(), it)
        }
        row(rows, getString(R.string.settings_update), getString(R.string.settings_update_summary, BuildConfig.VERSION_NAME), "") {
            checkForUpdate()
        }
        val crash = CrashLog.time()
        if (crash > 0) {
            val whenText = DateUtils.getRelativeTimeSpanString(crash).toString()
            row(rows, getString(R.string.settings_crash), getString(R.string.settings_crash_summary, whenText), "") {
                showCrash(rows)
            }
        }
        row(rows, getString(R.string.settings_send_log), getString(R.string.settings_send_log_summary), "") {
            sendLog()
        }
        row(rows, getString(R.string.settings_logout), getString(R.string.settings_logout_summary), "") { confirmLogout() }
        aboutRow = row(rows, getString(R.string.settings_about), getString(R.string.settings_about_summary, BuildConfig.VERSION_NAME), "") {
            openAbout()
        }
        rows.getChildAt(0)?.requestFocus()
    }

    /** A row that is on or off: a switch at its end, which OK flips. */
    private fun toggle(rows: LinearLayout, @StringRes title: Int, @StringRes summary: Int, get: () -> Boolean, set: (Boolean) -> Unit) {
        lateinit var switch: ToggleSwitch
        val show = { animate: Boolean ->
            switch.setOn(get(), animate)
            switch.contentDescription = getString(if (get()) R.string.settings_on else R.string.settings_off)
        }
        val view = row(rows, getString(title), getString(summary), "") {
            set(!get())
            show(true)
        }
        view.findViewById<View>(R.id.setting_value).visibility = View.GONE
        switch = view.findViewById(R.id.setting_switch)
        switch.visibility = View.VISIBLE
        show(false)
    }

    private fun row(rows: LinearLayout, title: String, summary: String, value: String, onClick: () -> Unit): View {
        val view = LayoutInflater.from(rows.context).inflate(R.layout.item_setting, rows, false)
        view.findViewById<TextView>(R.id.setting_title).text = title
        view.findViewById<TextView>(R.id.setting_summary).text = summary
        view.findViewById<TextView>(R.id.setting_value).text = value
        view.setOnClickListener { onClick() }
        rows.addView(view)
        return view
    }

    private fun openAbout() {
        parentFragmentManager.beginTransaction()
            .setCustomAnimations(android.R.anim.fade_in, android.R.anim.fade_out, android.R.anim.fade_in, android.R.anim.fade_out)
            .hide(this)
            .add(R.id.main_browse_fragment, AboutFragment())
            .addToBackStack(null)
            .commit()
    }

    private fun checkForUpdate() {
        val context = requireContext()
        // Already downloaded in the background: straight to Install now.
        Updates.ready(context)?.let { return UpdateDialogs.ready(context, it) }
        Toast.makeText(context, R.string.settings_update_checking, Toast.LENGTH_SHORT).show()
        Updates.check(context) { release, error ->
            if (!isAdded) return@check
            when {
                release != null -> UpdateDialogs.offer(requireContext(), release)
                error != null -> dialog(getString(R.string.update_failed_title), StatusText.error(requireContext(), error))
                else -> Toast.makeText(
                    requireContext(), getString(R.string.settings_update_latest, BuildConfig.VERSION_NAME), Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun showCrash(rows: LinearLayout) {
        val report = CrashLog.read() ?: return
        AlertDialog.Builder(requireContext(), android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(R.string.settings_crash)
            .setMessage(report)
            .setPositiveButton(android.R.string.ok, null)
            .setNegativeButton(R.string.settings_crash_delete) { _, _ ->
                CrashLog.clear()
                build(rows)
            }
            .show()
    }

    /**
     * Saves the app log (header, saved crash report, this process's logcat) and hands it to Android's share
     * sheet, so the viewer can send it to the developer through Telegram, email or anything else. Nothing
     * leaves the device until they pick a destination. On a TV there is usually nothing to share with, so
     * the file is saved to Downloads/VueGram TV instead and the dialog says exactly where.
     */
    private fun sendLog() {
        viewLifecycleOwner.lifecycleScope.launch {
            val file = try {
                withContext(Dispatchers.IO) { LogShare.saveToCache(requireContext()) }
            } catch (e: Exception) {
                if (isAdded) Toast.makeText(requireContext(), R.string.settings_send_log_failed, Toast.LENGTH_LONG).show()
                return@launch
            }
            if (!isAdded) return@launch
            shareLogFile(file)
        }
    }

    private fun shareLogFile(file: File) {
        val context = requireContext()
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val share = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, file.name)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        if (context.packageManager.queryIntentActivities(share, PackageManager.MATCH_DEFAULT_ONLY).isNotEmpty()) {
            startActivity(Intent.createChooser(share, getString(R.string.settings_send_log)))
            return
        }
        try {
            val saved = LogShare.saveToDownloads(context, file)
            dialog(getString(R.string.settings_send_log_saved_title), getString(R.string.settings_send_log_saved, saved))
        } catch (e: Exception) {
            Toast.makeText(context, R.string.settings_send_log_failed, Toast.LENGTH_LONG).show()
        }
    }

    /** Logs this TV out of Telegram. TDLib deletes the session; VueGram then restarts at the login screen. */
    private fun confirmLogout() {
        AlertDialog.Builder(requireContext(), android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(R.string.settings_logout)
            .setMessage(R.string.settings_logout_confirm)
            .setPositiveButton(R.string.settings_logout) { _, _ ->
                Login.logOut { message ->
                    view?.post {
                        if (isAdded) dialog(getString(R.string.settings_logout), StatusText.error(requireContext(), message))
                    }
                }
            }
            .setNegativeButton(R.string.menu_cancel, null)
            .show()
    }

    private fun dialog(title: String, message: String) {
        AlertDialog.Builder(requireContext(), android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }
}
