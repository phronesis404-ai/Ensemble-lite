package com.music.spotui.data.api

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Downloads a release's APK and installs it over this app with Android's package
 * installer: the system asks the user to confirm, nothing opens in a browser.
 * The APK is signed with the same key as the installed app, or Android refuses it.
 */
object AppUpdater {
    sealed interface State {
        data object Idle : State
        /** [progress] 0..1, or -1 while the size is unknown. */
        data class Downloading(val progress: Float) : State
        /** Handed to the system installer, waiting for the user's confirmation. */
        data object Installing : State
        /** Android needs "Install unknown apps" allowed for Myspoti first. */
        data object NeedsPermission : State
        /**
         * [onlyByHand]: Android refused the APK over the installed app (signed with another key,
         * or another package): retrying cannot help, the release page is the way.
         */
        data class Failed(val message: String, val onlyByHand: Boolean = false) : State
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state

    /** Set when [StatusReceiver] cannot start the system confirmation screen directly (e.g. BAL). */
    private val _pendingConfirm = MutableStateFlow<Intent?>(null)
    val pendingConfirm: StateFlow<Intent?> = _pendingConfirm

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    @Volatile private var activeJob: Job? = null

    private const val ACTION = "app.myspoti.UPDATE_STATUS"
    private val http by lazy {
        OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()
    }

    /** Android lets this app install packages (the "Install unknown apps" switch). */
    fun canInstall(context: Context): Boolean = context.packageManager.canRequestPackageInstalls()

    /** The system page with Myspoti's "Install unknown apps" switch. */
    fun openInstallSettings(context: Context) {
        context.startActivity(
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    /**
     * Starts an update on an application-scoped coroutine so dialog recompositions or dismissals
     * cannot cancel an in-flight download. Duplicate calls while already running are ignored.
     */
    fun start(context: Context, release: UpdateChecker.Release) {
        if (activeJob?.isActive == true) return
        val app = context.applicationContext
        activeJob = scope.launch { update(app, release) }
    }

    /** Downloads [release]'s APK directly into a package-installer session. Updates [state] as it goes. */
    suspend fun update(context: Context, release: UpdateChecker.Release) {
        val app = context.applicationContext
        if (!canInstall(app)) { _state.value = State.NeedsPermission; return }
        _pendingConfirm.value = null
        _state.value = State.Downloading(-1f)
        val result = try {
            streamInstall(app, release)
            null
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            t
        }
        result?.let {
            android.util.Log.w("AppUpdater", "update failed", it)
            _state.value = State.Failed(it.message ?: it.javaClass.simpleName)
        }
    }

    fun clearPendingConfirm() { _pendingConfirm.value = null }

    fun markConfirmFailed(message: String) {
        _pendingConfirm.value = null
        _state.value = State.Failed(message, onlyByHand = true)
    }

    fun reset() {
        _pendingConfirm.value = null
        _state.value = State.Idle
    }

    /** Headroom above the universal APK (~190 MB) so valid future releases aren't rejected. */
    private const val MAX_APK_BYTES = 350L * 1024 * 1024

    /**
     * Streams the APK directly from OkHttp into Android's [PackageInstaller] staging session so we
     * never touch `app.cacheDir` (avoids `ENOENT` if the cache updates folder is missing
     * or evicted mid-update) and halves temporary disk usage.
     */
    private suspend fun streamInstall(context: Context, release: UpdateChecker.Release) = withContext(Dispatchers.IO) {
        val req = Request.Builder().url(release.apkUrl).build()
        http.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw java.io.IOException("HTTP ${r.code}")
            val total = r.body.contentLength()
            if (total > MAX_APK_BYTES) throw java.io.IOException("the download is too big ($total bytes)")
            val installer = context.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setAppPackageName(context.packageName)
                if (total > 0) setSize(total)
                // User action stays required (the default): without the
                // UPDATE_PACKAGES_WITHOUT_USER_ACTION permission a NOT_REQUIRED flag
                // would be ignored anyway; the confirmation is the user's last check.
            }
            val id = installer.createSession(params)
            var committed = false
            try {
                installer.openSession(id).use { session ->
                    val writeSize = if (total > 0) total else -1L
                    session.openWrite("ensemble.apk", 0, writeSize).use { out ->
                        var done = 0L
                        var shown = -1
                        r.body.byteStream().use { input ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val n = input.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n)
                                done += n
                                if (done > MAX_APK_BYTES) {
                                    throw java.io.IOException("the download is too big (over $MAX_APK_BYTES bytes)")
                                }
                                if (total > 0) {
                                    val pct = (done * 100 / total).toInt()
                                    if (pct != shown) { shown = pct; _state.value = State.Downloading(pct / 100f) }
                                }
                            }
                        }
                        if (total > 0 && done != total) {
                            throw java.io.IOException("download cut at $done / $total bytes")
                        }
                        session.fsync(out)
                    }
                    _state.value = State.Installing
                    val callback = PendingIntent.getBroadcast(
                        context, id,
                        Intent(ACTION).setPackage(context.packageName).setClass(context, StatusReceiver::class.java),
                        // Mutable: the installer adds the status extras.
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
                    )
                    session.commit(callback.intentSender)
                    committed = true
                }
            } finally {
                // A session that never reached the commit would stay open, holding a copy of the APK.
                if (!committed) runCatching { installer.abandonSession(id) }
            }
        }
    }

    /** The installer's answer: ask the user to confirm, or report the failure. */
    class StatusReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
                PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                    @Suppress("DEPRECATION")
                    val confirm = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                        else intent.getParcelableExtra(Intent.EXTRA_INTENT)
                    confirm?.let {
                        val launchIntent = it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        runCatching { context.startActivity(launchIntent) }.onFailure { err ->
                            android.util.Log.w("AppUpdater", "direct installer launch blocked; deferring to UI", err)
                            _pendingConfirm.value = launchIntent
                        }
                    }
                }
                // On success this process is replaced by the new version.
                PackageInstaller.STATUS_SUCCESS -> {
                    _pendingConfirm.value = null
                    _state.value = State.Idle
                }
                PackageInstaller.STATUS_FAILURE_ABORTED -> {
                    _pendingConfirm.value = null
                    _state.value = State.Idle
                }
                PackageInstaller.STATUS_FAILURE_CONFLICT, PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> {
                    _pendingConfirm.value = null
                    _state.value = State.Failed(context.getString(app.myspoti.engine.R.string.sys_update_conflict), onlyByHand = true)
                }
                else -> {
                    _pendingConfirm.value = null
                    _state.value = State.Failed(
                        intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "install status $status",
                    )
                }
            }
        }
    }
}
