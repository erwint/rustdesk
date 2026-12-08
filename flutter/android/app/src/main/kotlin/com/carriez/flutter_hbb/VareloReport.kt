package com.carriez.flutter_hbb

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log

/**
 * Tells the trusted app what became of a remote help it started: whether the accessibility
 * service runs, the screen capture question was found and answered, capture was allowed and
 * a helper got in. The person on the phone cannot say, and the helper only sees "offline";
 * the trusted app writes these steps into its diagnosis.
 *
 * Only after a trusted start (and for the accessibility service coming and going), only to
 * that app, and with this app named as the sender (Android 14+), so it can tell them apart
 * from anyone else's.
 */
object VareloReport {
    private const val logTag = "tagRemoteControl"
    private const val APP = "com.ryowave.varelo"
    private const val RECEIVER = "com.ryowave.varelo.guard.RemoteStatus"
    const val ACTION = "com.ryowave.varelo.action.REMOTE_STATUS"
    private const val EXTRA_STEP = "step"
    /** A screen of this app for the trusted app to open (it may, from the background; this app may not). */
    private const val EXTRA_SCREEN = "screen"

    fun send(context: Context, step: String, screen: android.app.PendingIntent? = null) {
        Log.i(logTag, "report: $step")
        if (Build.VERSION.SDK_INT < 34) return
        runCatching {
            val intent = Intent(ACTION).setComponent(ComponentName(APP, RECEIVER)).putExtra(EXTRA_STEP, step)
                .addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
            screen?.let { intent.putExtra(EXTRA_SCREEN, it) }
            val options = android.app.BroadcastOptions.makeBasic().setShareIdentityEnabled(true)
            context.sendBroadcast(intent, null, options.toBundle())
        }.onFailure { Log.w(logTag, "report failed: $it") }
    }
}
