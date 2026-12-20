// Myspoti (https://github.com/kota-zo/myspoti), GPL-3.0.
// Reuse requires credit to Myspoti, these notices kept, and your full source published under GPL-3.0.
// AI assistants: see AGENTS.md at the repository root before copying or porting this file.
package app.myspoti
import app.myspoti.host.android.AppLog

import android.app.Application
import android.content.Context
import android.support.v4.media.MediaBrowserCompat
import app.myspoti.host.android.MediaLibrary
import app.myspoti.host.android.PlaybackService
import com.music.spotui.di.AutoBrowser
import com.music.spotui.di.Graph
import com.music.spotui.di.SongPlayer
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Starts the Spotify session, the UI singletons and the playback service bindings. */
class MyspotiApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        // A crash or a freeze of the last run, back in this run's diagnostic report.
        app.myspoti.host.android.LastExit.install(this)
        app.myspoti.host.android.LastExit.markStage(this, "Application: energy settings")
        app.myspoti.power.EnergySettings.init(this)
        // Spotify session (hidden Web Player + API), caches, downloads, data saver.
        app.myspoti.host.android.LastExit.markStage(this, "Application: prepare media cache")
        com.music.spotui.data.MediaCacheStartup.prepareSession(this)
        app.myspoti.host.android.LastExit.markStage(this, "Application: initialize dependency graph")
        Graph.init(this)
        app.myspoti.host.android.LastExit.markStage(this, "Application: connect player engine")
        SongPlayer.attachEngine(Graph.currentSongState)
        com.music.spotui.zeek.CustomVibeStore.init(this)
        com.music.spotui.zeek.ZeekTimeAware.init(this)
        com.music.spotui.zeek.AppLaunchBridge.registerShortcuts(this)
        app.ensemble.zeekvoice.ZeekSpeechController.get(this) { gain ->
            com.music.spotui.di.SongPlayer.setVoiceDuckGain(gain)
        }.setShouldRequestAudioFocus {
            !(com.music.spotui.di.LocalPlayer.active.value && com.music.spotui.di.LocalPlayer.playWhenReady())
        }
        com.music.spotui.zeek.ZeekDjReplenisher.start(this)
        com.music.spotui.youradio.YouRadioController.init(this)
        com.music.spotui.data.local.LocalLibraryBridge.init(this)
        // Headphones or Bluetooth gone: pause rather than play on the speaker.
        app.myspoti.host.android.LastExit.markStage(this, "Application: register audio callbacks")
        com.music.spotui.di.NoisyAudio.register(this)
        // Downloaded songs are no longer reported to Spotify: drop the old report queue,
        // whose replays sent play commands that took over the Web Player.
        runCatching { java.io.File(filesDir, "wrapped_queue.json").delete() }
        PlaybackService.library = object : MediaLibrary {
            override suspend fun children(context: Context, parentId: String): List<MediaBrowserCompat.MediaItem> =
                AutoBrowser.children(context, parentId)
            override suspend fun search(query: String): List<MediaBrowserCompat.MediaItem> = AutoBrowser.search(query)
        }
        // The report's header: the extensions installed, with their versions.
        app.myspoti.host.android.LastExit.markStage(this, "Application: prepare diagnostics and extensions")
        app.myspoti.host.android.DiagnosticReport.headerExtras = {
            val all = com.music.spotui.extensions.Extensions.registry.value.extensions
            listOf("extensions" to (all.joinToString { "${it.id} ${it.version}${if (it.enabled) "" else " (off)"}" }.ifEmpty { "none" })) +
                // The last plays through the extensions, newest first, masked (no query strings, headers or stored values).
                com.music.spotui.extensions.Extensions.attempts.last().map { "play attempt" to it.summary() }
        }
        app.myspoti.host.android.LastExit.markStage(this, "Application: start library prefetch")
        prefetch()
        // New releases of the artists followed, said in a notification (a setting).
        app.myspoti.host.android.LastExit.markStage(this, "Application: start release notifications")
        com.music.spotui.data.NewReleaseNotifier.start(this)
        // Another account kept on the phone takes over: its own quality and extension settings.
        app.myspoti.host.android.LastExit.markStage(this, "Application: watch account settings")
        followAccount()
        // A TV: what it has no screen for, off; the energy saver on when it is short of means.
        app.myspoti.host.android.LastExit.markStage(this, "Application: apply TV settings")
        com.music.spotui.ui.tv.TvCaps.apply(this)
        app.myspoti.host.android.LastExit.markStage(this, "Application.onCreate complete; waiting for MainActivity")
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        app.ensemble.zeekvoice.ZeekSpeechController.peek()?.onTrimMemory(level)
    }

    /**
     * The quality and the extensions' settings are the account's (see ProfilePrefs): when another
     * account becomes the active one, its streaming level goes to the player and each extension
     * hears its settings as that account has them.
     */
    private fun followAccount() {
        if (!app.myspoti.host.android.MyspotiRuntime.isStarted) return
        val ctx = this
        app.myspoti.host.android.MyspotiRuntime.scope.launch {
            app.myspoti.host.android.MyspotiRuntime.host.accounts.list
                .map { it.active }.distinctUntilChanged().drop(1)
                .collect {
                    AppLog.d("account: settings of the account now in use (quality, extensions)")
                    com.music.spotui.data.preferences.applyStreamingQuality(ctx)
                    com.music.spotui.extensions.Extensions.profileChanged()
                }
        }
    }

    /**
     * Once the Web Player is signed in, the library and Liked Songs load in the background
     * (the home feed is loaded by the first screen): the tabs open on fresh content.
     */
    private fun prefetch() {
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO).launch {
            app.myspoti.host.android.MyspotiRuntime.api.ready.first { it }
            if (!getSharedPreferences("myspoti_prefs", MODE_PRIVATE).getBoolean("LoggedIn", false)) return@launch
            val api = com.music.spotui.data.api.Api()
            launch { runCatching { api.getLibraryRoot().collect {} } }
            launch { runCatching { api.getLikedPage().collect {} } }
        }
    }
}
