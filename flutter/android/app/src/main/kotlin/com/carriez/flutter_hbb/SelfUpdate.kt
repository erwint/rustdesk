package com.carriez.flutter_hbb

import android.app.DownloadManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.util.Log
import java.io.File
import java.security.MessageDigest

/**
 * Installs a new build of this app over itself, when the trusted app ([RemoteControlReceiver])
 * says one is out: nobody near the phone can install one, and the helper can only do it
 * during a remote help session that a broken build may not start.
 *
 * The APK comes from one fixed address only, must have the SHA-256 the trusted app passed,
 * and Android itself accepts it only with this app's signature. Android 12 and newer let an
 * app update itself without a question ([PackageInstaller.SessionParams.setRequireUserAction]);
 * it needs "install unknown apps" for this app, granted once. Never while the service runs:
 * the update would end the remote help.
 */
object SelfUpdate {
    private const val logTag = "tagRemoteControl"
    const val ACTION = "com.carriez.flutter_hbb.action.UPDATE"
    const val EXTRA_SHA256 = "sha256"
    /** Started by the helper: a question Android insists on may then come up on the phone. */
    const val EXTRA_INTERACTIVE = "interactive"
    /** Varelo's download of the build: a content URI Varelo granted us read access to. */
    const val EXTRA_APK = "apk"
    private const val SOURCE = "https://ryowave.com/varelo/rustdesk-varelo.apk"
    private const val MAX_BYTES = 200L * 1024 * 1024
    private const val RESULT = "com.carriez.flutter_hbb.action.UPDATE_RESULT"

    private const val PREFS = "self_update"
    private const val FILE = "update.apk"

    /**
     * Hands the download to Android's download manager and returns: started from a broadcast,
     * this app is in the background, where Android (15+, and Samsung's sleeping apps) soon
     * cuts its network ("SocketException Software caused connection abort"). The download
     * manager is not bound by that; [Done] checks and installs once it has the file.
     */
    fun run(context: Context, sha256: String, interactive: Boolean, apk: Uri? = null, receiver: BroadcastReceiver? = null) {
        val app = context.applicationContext
        val want = sha256.trim().lowercase()
        if (!Regex("[0-9a-f]{64}").matches(want)) return VareloReport.send(app, "update refused: no valid SHA-256")
        if (MainService.isRunning) return VareloReport.send(app, "update postponed: remote help is running")
        if (Build.VERSION.SDK_INT >= 26 && !app.packageManager.canRequestPackageInstalls()) {
            return VareloReport.send(app, "update needs \"install unknown apps\" allowed for this app")
        }
        val dm = app.getSystemService(DownloadManager::class.java)
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        // What became of the last attempt, if Android never answered it (the diagnosis showed
        // "installing" and nothing after).
        reportSessions(app)
        if (apk != null && receiver != null) return fromVarelo(receiver, app, want, interactive, apk)
        // The same build already on its way: let that download finish rather than start over.
        val (running, reason, done) = prefs.getLong("id", -1L).takeIf { it >= 0 && prefs.getString("sha", null) == want }?.let { id ->
            runCatching {
                dm.query(DownloadManager.Query().setFilterById(id)).use { c ->
                    if (!c.moveToFirst()) Triple(-1, 0, 0L)
                    else Triple(
                        c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)),
                        c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON)),
                        c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)),
                    )
                }
            }.getOrDefault(Triple(-1, 0, 0L))
        } ?: Triple(-1, 0, 0L)
        if (running == DownloadManager.STATUS_PENDING || running == DownloadManager.STATUS_RUNNING || running == DownloadManager.STATUS_PAUSED) {
            if (interactive) prefs.edit().putBoolean("interactive", true).apply()
            val state = when (running) {
                DownloadManager.STATUS_PENDING -> "waiting to start"
                DownloadManager.STATUS_RUNNING -> "running"
                else -> "paused, " + when (reason) {
                    DownloadManager.PAUSED_WAITING_TO_RETRY -> "retrying after an error"
                    DownloadManager.PAUSED_WAITING_FOR_NETWORK -> "waiting for the network"
                    DownloadManager.PAUSED_QUEUED_FOR_WIFI -> "waiting for Wi-Fi"
                    else -> "reason $reason"
                }
            }
            return VareloReport.send(app, "update already downloading: $state, ${done / (1024 * 1024)} MB so far")
        }
        // The same build already downloaded and checked: install it again, without downloading.
        val have = file(app)
        if (have != null && have.exists() && prefs.getString("ready", null) == want) {
            Thread {
                try {
                    if (sha(have) == want) {
                        VareloReport.send(app, "update already downloaded, installing ${want.take(8)} again")
                        install(app, have, interactive)
                    } else {
                        prefs.edit().remove("ready").apply()
                        have.delete()
                        run(app, want, interactive)
                    }
                } catch (e: Exception) {
                    VareloReport.send(app, "update failed: ${e.javaClass.simpleName} ${e.message.orEmpty().take(120)}")
                }
            }.start()
            return
        }
        // An earlier one goes first, file and all, so the new one gets the same name.
        prefs.getLong("id", -1L).takeIf { it >= 0 }?.let { runCatching { dm.remove(it) } }
        file(app)?.delete()
        val id = runCatching {
            dm.enqueue(
                DownloadManager.Request(Uri.parse(SOURCE))
                    .setDestinationInExternalFilesDir(app, null, FILE)
                    .setNotificationVisibility(DownloadManager.Request.VISIBILITY_HIDDEN),
            )
        }.getOrElse {
            Log.w(logTag, "update download not started: $it")
            return VareloReport.send(app, "update failed: download not started, ${it.javaClass.simpleName} ${it.message.orEmpty().take(120)}")
        }
        prefs.edit().putLong("id", id).putString("sha", want).putBoolean("interactive", interactive).remove("ready").apply()
        VareloReport.send(app, "update downloading")
    }

    private fun file(context: Context): File? = context.getExternalFilesDir(null)?.let { File(it, FILE) }

    /** Install sessions of this app Android still holds: one that was committed and never answered. */
    private fun reportSessions(context: Context) {
        val sessions = runCatching { context.packageManager.packageInstaller.mySessions }.getOrDefault(emptyList())
        if (sessions.isEmpty()) return
        VareloReport.send(context, "update: earlier install not finished: " + sessions.joinToString("; ") {
            val committed = if (Build.VERSION.SDK_INT >= 29) (if (it.isCommitted) "committed" else "not committed") else "?"
            "session ${it.sessionId} $committed, ${if (it.isActive) "active" else "idle"}, ${(it.progress * 100).toInt()} %"
        })
    }

    /** The download manager is done (also when it failed): check the file, then install it. */
    class Done : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != DownloadManager.ACTION_DOWNLOAD_COMPLETE) return
            val app = context.applicationContext
            val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L)
            if (id < 0 || id != prefs.getLong("id", -2L)) return
            val want = prefs.getString("sha", null) ?: return
            val interactive = prefs.getBoolean("interactive", false)
            prefs.edit().remove("id").apply()
            // Up to a minute before Android may freeze this process: enough to check and hand over.
            val pending = goAsync()
            Thread {
                try {
                    val dm = app.getSystemService(DownloadManager::class.java)
                    val (status, reason) = dm.query(DownloadManager.Query().setFilterById(id)).use { c ->
                        if (!c.moveToFirst()) -1 to 0
                        else c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)) to c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON))
                    }
                    val file = file(app)
                    if (status != DownloadManager.STATUS_SUCCESSFUL || file == null || !file.exists()) {
                        VareloReport.send(app, "update failed: download status $status, reason $reason")
                        return@Thread
                    }
                    checkAndInstall(app, file, want, interactive, "downloaded")
                } catch (e: Exception) {
                    Log.w(logTag, "update failed: $e")
                    VareloReport.send(app, "update failed: ${e.javaClass.simpleName} ${e.message.orEmpty().take(120)}")
                } finally {
                    pending.finish()
                }
            }.start()
        }
    }

    /** The file has the build that was asked for, and is not the one running: install it. */
    private fun checkAndInstall(app: Context, file: File, want: String, interactive: Boolean, how: String) {
        if (file.length() > MAX_BYTES) error("file too large")
        if (sha(File(app.applicationInfo.sourceDir)) == want) {
            file.delete()
            VareloReport.send(app, "update: already this build")
            return
        }
        val got = sha(file)
        if (got != want) {
            file.delete()
            VareloReport.send(app, "update refused: file is ${got.take(8)}, not ${want.take(8)}")
            return
        }
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("ready", want).apply()
        VareloReport.send(app, "update $how (${file.length() / (1024 * 1024)} MB), installing ${want.take(8)}")
        install(app, file, interactive)
    }

    /**
     * Varelo downloaded the build and passes it as a content URI it granted us read access to:
     * no network needed here, so a locked, dozing phone installs it as well (our own download,
     * a job of a rarely used app, waited for hours there). Copied while the broadcast lasts,
     * then checked and installed like our own download.
     */
    private fun fromVarelo(receiver: BroadcastReceiver, app: Context, want: String, interactive: Boolean, apk: Uri) {
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        // Our own download of an earlier request is not needed any more.
        prefs.getLong("id", -1L).takeIf { it >= 0 }?.let { id ->
            runCatching { app.getSystemService(DownloadManager::class.java).remove(id) }
        }
        prefs.edit().remove("id").remove("ready").apply()
        val pending = receiver.goAsync()
        Thread {
            var copied: File? = null
            try {
                val file = file(app) ?: File(app.filesDir, FILE)
                file.delete()
                app.contentResolver.openInputStream(apk)!!.use { input ->
                    file.outputStream().use { out ->
                        val buf = ByteArray(1 shl 16)
                        var total = 0L
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            total += n
                            if (total > MAX_BYTES) error("file from Varelo too large")
                            out.write(buf, 0, n)
                        }
                    }
                }
                copied = file
            } catch (e: Exception) {
                Log.w(logTag, "update from Varelo failed: $e")
                VareloReport.send(app, "update failed: Varelo's file unreadable, ${e.javaClass.simpleName} ${e.message.orEmpty().take(120)}")
            } finally {
                pending.finish()
            }
            val file = copied ?: return@Thread
            try {
                checkAndInstall(app, file, want, interactive, "received from Varelo")
            } catch (e: Exception) {
                Log.w(logTag, "update failed: $e")
                VareloReport.send(app, "update failed: ${e.javaClass.simpleName} ${e.message.orEmpty().take(120)}")
            }
        }.start()
    }

    private fun sha(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input ->
            val buf = ByteArray(1 shl 16)
            while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n) }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun install(context: Context, file: File, interactive: Boolean) {
        val installer = context.packageManager.packageInstaller
        // A session left from an attempt Android never finished would only stand in the way.
        installer.mySessions.forEach { runCatching { installer.abandonSession(it.sessionId) } }
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(file.length())
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            file.inputStream().use { input ->
                session.openWrite("base.apk", 0, file.length()).use { out ->
                    input.copyTo(out, 1 shl 16)
                    session.fsync(out)
                }
            }
            // Addressed to the receiver itself: it declares no action, so a broadcast naming only
            // the package and action reached nobody, and Android's answer (a tap needed, failed)
            // was lost; the install then hung with nothing in the diagnosis.
            val result = Intent(context, Result::class.java).setAction(RESULT).putExtra(EXTRA_INTERACTIVE, interactive)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            session.commit(PendingIntent.getBroadcast(context, id, result, flags).intentSender)
        }
        // The file stays until the new build runs ([Replaced]): asked again, it installs at once.
        VareloReport.send(context, "update handed to Android (session $id)")
    }

    /** The installer's answer. On success this process ends; [Replaced] reports the new build. */
    class Result : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
            val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty().take(160)
            when (status) {
                PackageInstaller.STATUS_SUCCESS -> VareloReport.send(context, "update installed")
                PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                    // Android wants a tap after all (Play Protect, or no unattended update here).
                    // Only shown when the helper asked for the update, not out of the blue.
                    val interactive = intent.getBooleanExtra(EXTRA_INTERACTIVE, false)
                    // Android's own reason, if it gives one, says why the silent update was not allowed.
                    val step = "update needs a tap on the phone${if (message.isNotEmpty()) " ($message)" else ""}${if (interactive) ", asking" else ", not asked (automatic update)"}"
                    @Suppress("DEPRECATION")
                    val confirm = if (interactive) intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) else null
                    if (confirm == null) {
                        VareloReport.send(context, step)
                    } else if (Build.VERSION.SDK_INT >= 34) {
                        // From the background this app may not open Android's question; the trusted
                        // app may. It gets it as a pending intent of this app, so the installer still
                        // sees the session's owner asking.
                        val screen = PendingIntent.getActivity(
                            context, 0, confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                        )
                        VareloReport.send(context, step, screen)
                    } else {
                        VareloReport.send(context, step)
                        runCatching { context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    }
                }
                else -> VareloReport.send(context, "update failed: status $status $message")
            }
        }
    }

    /** This app was just replaced by a new build: said once it runs again. */
    class Replaced : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
            val sha = runCatching { sha(File(context.applicationInfo.sourceDir)).take(8) }.getOrDefault("?")
            file(context)?.delete()
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove("ready").apply()
            VareloReport.send(context, "updated, apk $sha")
        }
    }
}
