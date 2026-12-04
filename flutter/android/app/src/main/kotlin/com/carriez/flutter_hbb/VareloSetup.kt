package com.carriez.flutter_hbb

import android.content.Context
import android.content.Intent
import android.util.Log
import ffi.FFI

/**
 * The setup a trusted app ([RemoteControlReceiver.TRUSTED]) sends: ID server and relay with
 * each start, so a reinstall that lost them does not leave the phone unreachable, and the
 * server key and permanent password once, when the family sets them ([ACTION], which starts
 * nothing). The trusted app does not keep key or password: this app is where they live.
 *
 * Only from a trusted sender, never from a link or another app. Kept in this app's private
 * storage until the service has its config directory (the Rust side reads its config from
 * there), then applied and deleted. This device's ID and whether key and password are set
 * go back to the trusted app, so the family need not type the ID and can see what is missing.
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
    private const val PREFS = "varelo_setup"

    /**
     * From a trusted start or [ACTION]: merged into what is waiting (a later start brings only
     * the server, which must not drop a key still waiting), applied now if the service runs.
     */
    fun take(context: Context, intent: Intent) {
        val got = listOf(EXTRA_HOST, EXTRA_RELAY, EXTRA_KEY, EXTRA_PASSWORD)
            .mapNotNull { k -> intent.getStringExtra(k)?.takeIf { it.isNotEmpty() }?.let { k to it } }
        if (got.isEmpty()) return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.edit().apply {
            got.forEach { (k, v) -> putString(k, v) }
            if (intent.hasExtra(EXTRA_PASSWORD)) putBoolean(EXTRA_FORCE, intent.getBooleanExtra(EXTRA_FORCE, false))
        }.commit()
        if (intent.action == ACTION) {
            val what = got.map { it.first }.filter { it == EXTRA_KEY || it == EXTRA_PASSWORD }
                .joinToString(", ") { if (it == EXTRA_KEY) "key" else "password" }
            VareloReport.send(context, "setup received: $what${if (MainService.isRunning) "" else ", for the next start"}")
        }
        if (MainService.isRunning) apply(context)
    }

    /** The service has started the Rust side with its config directory: the setup, if any. */
    fun apply(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        fun get(k: String) = prefs.getString(k, "").orEmpty()
        if (prefs.all.isEmpty()) return
        val changed = runCatching {
            FFI.applyVareloSetup(get(EXTRA_HOST), get(EXTRA_RELAY), get(EXTRA_KEY), get(EXTRA_PASSWORD), prefs.getBoolean(EXTRA_FORCE, false))
        }.getOrElse { "failed: ${it.javaClass.simpleName}" }
        // Applied (or refused): nothing secret stays outside RustDesk's own config.
        prefs.edit().clear().commit()
        Log.i(logTag, "setup: $changed")
        if (changed != "unchanged") VareloReport.send(context, "setup: $changed")
    }

    /** This device's ID, and whether key and password are set, for the trusted app. */
    fun reportId(context: Context) {
        val id = runCatching { FFI.getMyId() }.getOrDefault("")
        if (id.isNotBlank()) VareloReport.send(context, "id $id")
        runCatching { FFI.vareloSetupState() }.getOrNull()?.let { VareloReport.send(context, "setup state: $it") }
    }
}
