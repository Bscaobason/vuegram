package com.vuegram.presentation.phone

import android.content.Context
import android.content.res.Configuration
import android.os.Bundle
import android.os.SystemClock
import android.widget.Button
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import com.vuegram.R
import com.vuegram.app.BackHandler
import com.vuegram.app.shouldDropSavedState
import com.vuegram.core.AppLanguage
import com.vuegram.data.diagnostics.EventLog
import com.vuegram.data.diagnostics.SessionMarker
import com.vuegram.data.login.Login
import com.vuegram.data.stream.TdStreamServer
import com.vuegram.presentation.player.MpvHost
import com.vuegram.presentation.player.Player
import com.vuegram.presentation.settings.SettingsFragment
import kotlinx.coroutines.launch

/**
 * VueGram on a phone: the same app as the TV, with a touch interface. The TV keeps MainActivity and
 * its remote-driven screens; this activity is the phone's launcher (the only one with a plain
 * LAUNCHER entry), so a phone never opens the TV screens by mistake.
 *
 * Bottom tabs: the library, the downloaded videos, and Settings. Folded, the library is one column;
 * unfolded, it is two panes (the chat list, and the open chat next to it); half-opened, it stacks
 * the panes on the hinge. Folding or unfolding never restarts this activity (configChanges), so a
 * video playing in the player keeps playing; the library only rearranges itself (its view is
 * re-inflated to pick the two-pane layout, the activity and its tabs stay put).
 */
class PhoneMainActivity : FragmentActivity(), MpvHost, PhoneHost {

    /** Opens mpv and records where it stopped when it closes. */
    override val playerLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        Player.onResult(result)
        // mpv is done: the stream it was playing is over, so release it here — onResume
        // skipped the release while mpv was open (below).
        Player.clearExternal()
        TdStreamServer.release(this)
    }

    /** Set when [onCreate] dropped the saved screens; the old window's saved focus then goes too. */
    private var startedClean = false
    private var foldingFeature: FoldingFeature? = null
    private var tab = Tab.LIBRARY

    /** When Back on the library last asked "press again to exit" (SystemClock.elapsedRealtime), or 0. */
    private var exitAskedAt = 0L

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLanguage.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Android ended VueGram in the background and is bringing it back: TDLib is starting again, so its saved
        // screens would ask TDLib for chats before it is signed in. Start clean instead; the library shows as soon
        // as TDLib is ready. (Recreated in a running VueGram, after a language change say, TDLib is ready and the
        // screens are kept — including whatever was typed mid-sign-in, so only a cold start drops them.)
        startedClean = savedInstanceState != null && shouldDropSavedState(Login.state.value)
        super.onCreate(if (startedClean) null else savedInstanceState)
        setContentView(R.layout.activity_phone_main)
        // Android 15+ draws edge to edge, so the status bar and the gesture bar would sit on top of
        // the screens: the system bars become padding on the root, for the tabs and every screen in
        // the container alike. Only the system bars — the keyboard is not one here, the window already
        // resizes for it (adjustResize), and padding for it would lift the tabs above the keyboard.
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.phone_root)) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(view.paddingStart, bars.top, view.paddingEnd, bars.bottom)
            insets
        }
        setupTabs()
        setupBackHandler()
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    Login.state.collect { state ->
                        val current = supportFragmentManager.findFragmentById(R.id.main_browse_fragment)
                        when {
                            state == Login.State.Ready -> if (current == null || current is PhoneOnboardingFragment) showTab(tab)
                            state == Login.State.Starting && current !is PhoneOnboardingFragment -> Unit
                            current !is PhoneOnboardingFragment -> {
                                supportFragmentManager.popBackStack(null, FragmentManager.POP_BACK_STACK_INCLUSIVE)
                                supportFragmentManager.beginTransaction()
                                    .replace(R.id.main_browse_fragment, PhoneOnboardingFragment())
                                    .commit()
                            }
                        }
                    }
                }
                launch {
                    WindowInfoTracker.getOrCreate(this@PhoneMainActivity)
                        .windowLayoutInfo(this@PhoneMainActivity)
                        .collect { info ->
                            val feature = info.displayFeatures.filterIsInstance<FoldingFeature>().firstOrNull()
                            if (feature != foldingFeature) {
                                foldingFeature = feature
                                onLayoutModeChanged()
                            }
                        }
                }
            }
        }
    }

    override fun onRestoreInstanceState(savedInstanceState: Bundle) {
        if (!startedClean) super.onRestoreInstanceState(savedInstanceState)
    }

    /** Single, two panes, or stacked on the hinge, from the smallest width and the hinge's state. */
    override fun layoutMode(): PhoneLayoutMode {
        val smallestWidthDp = resources.configuration.smallestScreenWidthDp
        return phoneLayoutMode(smallestWidthDp, hingeState(foldingFeature))
    }

    private fun hingeState(feature: FoldingFeature?): HingeState = when {
        feature == null || feature.state != FoldingFeature.State.HALF_OPENED -> HingeState.FLAT
        feature.orientation == FoldingFeature.Orientation.HORIZONTAL -> HingeState.HALF_OPENED_HORIZONTAL
        else -> HingeState.HALF_OPENED_VERTICAL
    }

    /** The window folded, unfolded, or half-opened: the library rearranges itself, if it is showing. */
    private fun onLayoutModeChanged() {
        val library = supportFragmentManager.findFragmentById(R.id.main_browse_fragment) as? PhoneLibraryFragment
            ?: return
        library.onLayoutModeChanged(layoutMode())
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        onLayoutModeChanged()
    }

    override fun onResume() {
        super.onResume()
        // Back from the player: the stream is over, so its downloaded parts go — unless an
        // external player is still playing it. mpv reports back through playerLauncher, so the
        // release waits for its callback; releasing here would kill the stream mpv is playing
        // (1.4.2: the loopback server answered 404 while the player was still buffering, because
        // this resume had already released it). VLC has no callback, so its return releases here.
        when (Player.externalKind) {
            Player.ExternalKind.Mpv -> EventLog.event("resumed while mpv is playing; stream kept for mpv")
            else -> {
                Player.clearExternal()
                TdStreamServer.release(this)
            }
        }
    }

    private enum class Tab { LIBRARY, DOWNLOADS, SETTINGS }

    private fun setupTabs() {
        findViewById<Button>(R.id.tab_library).setOnClickListener { showTab(Tab.LIBRARY) }
        findViewById<Button>(R.id.tab_downloads).setOnClickListener { showTab(Tab.DOWNLOADS) }
        findViewById<Button>(R.id.tab_settings).setOnClickListener { showTab(Tab.SETTINGS) }
        updateTabButtons()
    }

    /** Shows [next] as the tab. The back stack is cleared first, so a chat open behind a tab never lingers.
     * Private: tabs are this activity's own business — nothing outside it switches them (nor sees [Tab]). */
    private fun showTab(next: Tab) {
        tab = next
        updateTabButtons()
        if (Login.state.value != Login.State.Ready) return
        supportFragmentManager.popBackStack(null, FragmentManager.POP_BACK_STACK_INCLUSIVE)
        val fragment: Fragment = when (next) {
            Tab.LIBRARY -> PhoneLibraryFragment()
            Tab.DOWNLOADS -> PhoneDownloadsFragment()
            Tab.SETTINGS -> SettingsFragment()
        }
        supportFragmentManager.beginTransaction()
            .replace(R.id.main_browse_fragment, fragment)
            .commit()
    }

    private fun updateTabButtons() {
        val selected = ContextCompat.getColor(this, R.color.tv_text)
        val dim = ContextCompat.getColor(this, R.color.tv_text_dim)
        findViewById<Button>(R.id.tab_library).setTextColor(if (tab == Tab.LIBRARY) selected else dim)
        findViewById<Button>(R.id.tab_downloads).setTextColor(if (tab == Tab.DOWNLOADS) selected else dim)
        findViewById<Button>(R.id.tab_settings).setTextColor(if (tab == Tab.SETTINGS) selected else dim)
    }

    /**
     * Back returns to the screen before (from a chat, Settings or search results) and closes VueGram only when pressed
     * twice on the library, so one stray press doesn't quit. A screen can use Back first ([BackHandler]); from the
     * Downloads or Settings tab, Back goes to the library tab instead.
     */
    private fun setupBackHandler() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val fragments = supportFragmentManager
                val shown = fragments.fragments.lastOrNull { it.isVisible }
                when {
                    shown is BackHandler && shown.onBack() -> Unit
                    fragments.backStackEntryCount > 0 -> fragments.popBackStack()
                    shown is PhoneDownloadsFragment || shown is SettingsFragment -> showTab(Tab.LIBRARY)
                    fragments.findFragmentById(R.id.main_browse_fragment) is PhoneLibraryFragment -> exitOnSecondPress()
                    else -> {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                        isEnabled = true
                    }
                }
            }
        })
    }

    private fun exitOnSecondPress() {
        val now = SystemClock.elapsedRealtime()
        if (exitAskedAt != 0L && now - exitAskedAt <= EXIT_WINDOW_MS) {
            finish()
            return
        }
        exitAskedAt = now
        Toast.makeText(this, R.string.press_back_again, Toast.LENGTH_SHORT).show()
    }

    override fun onDestroy() {
        // A clean exit, by Back or by the system finishing this screen: the next start must not
        // read the session marker as a death. A fold recreates without finishing, so the marker
        // stays, as it should.
        if (isFinishing) SessionMarker.clear(this)
        super.onDestroy()
    }

    companion object {
        /** How long after the first Back on the library a second one closes VueGram. */
        private const val EXIT_WINDOW_MS = 2_000L
    }
}
