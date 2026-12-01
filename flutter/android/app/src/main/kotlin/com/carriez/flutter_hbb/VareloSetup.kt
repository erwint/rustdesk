package com.carriez.flutter_hbb

import android.content.Context
import android.content.Intent
import android.util.Log
import ffi.FFI

/**
 * The setup a trusted app ([RemoteControlReceiver.TRUSTED]) sends with each start: ID server,
 * relay, key and permanent password, as the family set them up there. A reinstall that lost
 * this app's settings (new ID, no server, no password) made the phone unreachable, and nobody
 * was at the phone to type them in again; with the next start they are back.
 *
 * Only from a trusted start, never from a link or another app. Kept in memory until the
 * service has its config directory (the Rust side reads its config from there), then applied
 * and forgotten. This device's ID goes back to the trusted app, so the family need not type it.
 */
object VareloSetup {
    private const val logTag = "tagRemoteControl"
    const val EXTRA_HOST = "com.ryowave.varelo.remote.HOST"
    const val EXTRA_RELAY = "com.ryowave.varelo.remote.RELAY"
    const val EXTRA_KEY = "com.ryowave.varelo.remote.KEY"
    const val EXTRA_PASSWORD = "com.ryowave.varelo.remote.PASSWORD"
    /** The family changed the password: set it even though one is set. */
    const val EXTRA_FORCE = "com.ryowave.varelo.remote.FORCE_PASSWORD"

    private data class Setup(val host: String, val relay: String, val key: String, val password: String, val force: Boolean)

    @Volatile private var pending: Setup? = null

    /** From a trusted start's intent; applied now if the service already runs, else once it does. */
    fun take(context: Context, intent: Intent) {
        val s = Setup(
            intent.getStringExtra(EXTRA_HOST).orEmpty(), intent.getStringExtra(EXTRA_RELAY).orEmpty(),
            intent.getStringExtra(EXTRA_KEY).orEmpty(), intent.getStringExtra(EXTRA_PASSWORD).orEmpty(),
            intent.getBooleanExtra(EXTRA_FORCE, false),
        )
        if (s.host.isEmpty() && s.relay.isEmpty() && s.key.isEmpty() && s.password.isEmpty()) return
        pending = s
        if (MainService.isRunning) apply(context)
    }

    /** The service has started the Rust side with its config directory: the setup, if any. */
    fun apply(context: Context) {
        val s = pending ?: return
        pending = null
        val changed = runCatching { FFI.applyVareloSetup(s.host, s.relay, s.key, s.password, s.force) }
            .getOrElse { "failed: ${it.javaClass.simpleName}" }
        Log.i(logTag, "setup: $changed")
        if (changed != "unchanged") VareloReport.send(context, "setup: $changed")
    }

    /** This device's ID, for the trusted app. */
    fun reportId(context: Context) {
        val id = runCatching { FFI.getMyId() }.getOrDefault("")
        if (id.isNotBlank()) VareloReport.send(context, "id $id")
    }
}
