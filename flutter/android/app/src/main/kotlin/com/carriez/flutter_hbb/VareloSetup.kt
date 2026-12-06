package com.carriez.flutter_hbb

import android.content.Context
import android.content.Intent
import android.util.Log
import ffi.FFI

/**
 * The setup a trusted app ([RemoteControlReceiver.TRUSTED]) sends: ID server and relay with
 * each start, so a reinstall that lost them does not leave the phone unreachable, and the
 * server key and permanent password once, when the family sets them ([ACTION], which starts
 * nothing). The trusted app does not keep key or password: they go straight into this app's
 * own RustDesk config, whether the service runs or not, and live only there.
 *
 * Only from a trusted sender, never from a link or another app. This device's ID and whether
 * key and password are set go back to the trusted app, so the family need not type the ID and
 * can see what is missing.
 */
object VareloSetup {
    private const val logTag = "tagRemoteControl"
    /** Key and/or password, without a start. */
    const val ACTION = "com.carriez.flutter_hbb.action.SETUP"
    const val EXTRA_HOST = "com.ryowave.varelo.remote.HOST"
    const val EXTRA_RELAY = "com.ryowave.varelo.remote.RELAY"
    const val EXTRA_KEY = "com.ryowave.varelo.remote.KEY"
    const val EXTRA_PASSWORD = "com.ryowave.varelo.remote.PASSWORD"
    /** The family changed the password: set it even though one is set. */
    const val EXTRA_FORCE = "com.ryowave.varelo.remote.FORCE_PASSWORD"

    /** Where the UI said its config lives; empty until the UI has run once. */
    fun storedConfigDir(context: Context): String =
        context.applicationContext.getSharedPreferences(KEY_SHARED_PREFERENCES, Context.MODE_PRIVATE)
            .getString(KEY_APP_DIR_CONFIG_PATH, "").orEmpty()

    /**
     * The config directory. Started by Varelo before the UI ever ran (or with that entry gone),
     * the Rust side got "" and kept its config in memory only: a new ID at every start, server
     * and password gone. The UI's directory is Flutter's data directory, known without it.
     */
    fun configDir(context: Context): String =
        storedConfigDir(context).ifEmpty { context.applicationContext.getDir("flutter", Context.MODE_PRIVATE).absolutePath }

    /** From a trusted start or [ACTION]: written to the config at once. */
    fun take(context: Context, intent: Intent) {
        fun get(k: String) = intent.getStringExtra(k).orEmpty()
        if (listOf(EXTRA_HOST, EXTRA_RELAY, EXTRA_KEY, EXTRA_PASSWORD).all { get(it).isEmpty() }) return
        val changed = runCatching {
            FFI.applyVareloSetup(
                configDir(context), MainService.isRunning,
                get(EXTRA_HOST), get(EXTRA_RELAY), get(EXTRA_KEY), get(EXTRA_PASSWORD), intent.getBooleanExtra(EXTRA_FORCE, false),
            )
        }.getOrElse { "failed: ${it.javaClass.simpleName}" }
        Log.i(logTag, "setup: $changed")
        if (changed != "unchanged") VareloReport.send(context, "setup: $changed")
        // Asked for directly: say what it has now, as a start would.
        if (intent.action == ACTION) reportState(context)
    }

    /** This device's ID, and whether key and password are set, for the trusted app. */
    fun reportId(context: Context) {
        val id = runCatching { FFI.getMyId() }.getOrDefault("")
        if (id.isNotBlank()) VareloReport.send(context, "id $id")
        reportState(context)
        // Whether the server accepted this device comes a few seconds after going online.
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ reportState(context) }, 15_000)
    }

    private fun reportState(context: Context) {
        runCatching { FFI.vareloSetupState() }.getOrNull()?.let { VareloReport.send(context, "setup state: $it") }
    }
}
