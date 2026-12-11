package com.carriez.flutter_hbb

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * One tap in another app, for a trusted app ([RemoteControlReceiver.TRUSTED]) that has just
 * opened that app for the person on the phone: "in package P, within N seconds, tap the button
 * at the top whose label contains one of these words, then confirm the app's question if it
 * asks one". Varelo uses it to start a messenger's video call from its chat, where the
 * messenger offers no other way in (WhatsApp, for people it no longer finds by number).
 *
 * Nothing here knows any app: the words, the package and the time come with the request.
 * Only the top part of the screen (title bar) counts, so a video in a message is never
 * tapped, and only within the time asked for, once. A confirmation is Android's standard
 * dialog button (android:id/button1) in that same package.
 */
object TapRequest {
    const val ACTION = "com.carriez.flutter_hbb.action.TAP"
    const val EXTRA_PACKAGE = "package"
    const val EXTRA_WORDS = "words"
    const val EXTRA_AVOID = "avoid"
    const val EXTRA_SECONDS = "seconds"
    const val EXTRA_CONFIRM = "confirm"

    private const val logTag = "tagTapRequest"
    /** The top share of the screen that counts as the title bar. */
    private const val TOP_SHARE = 0.2f
    /** After the tap: how long a confirmation question is waited for. */
    private const val CONFIRM_MS = 6_000L

    @Volatile private var pkg = ""
    @Volatile private var words = emptyList<String>()
    @Volatile private var avoid = emptyList<String>()
    @Volatile private var until = 0L
    @Volatile private var confirm = false
    @Volatile private var tapped = false
    @Volatile private var confirmUntil = 0L
    @Volatile private var armedAt = 0L

    val active get() = SystemClock.elapsedRealtime() < maxOf(until, confirmUntil)

    fun arm(context: Context, intent: Intent) {
        val p = intent.getStringExtra(EXTRA_PACKAGE).orEmpty()
        val w = intent.getStringArrayExtra(EXTRA_WORDS)?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
        val secs = intent.getIntExtra(EXTRA_SECONDS, 10).coerceIn(1, 30)
        if (p.isEmpty() || w.isEmpty()) return VareloReport.send(context, "tap refused: no package or no words")
        val service = InputService.ctx ?: return VareloReport.send(context, "tap refused: accessibility not running")
        val now = SystemClock.elapsedRealtime()
        pkg = p
        words = w
        avoid = intent.getStringArrayExtra(EXTRA_AVOID)?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
        confirm = intent.getBooleanExtra(EXTRA_CONFIRM, true)
        tapped = false
        confirmUntil = 0L
        until = now + secs * 1000L
        armedAt = now
        service.watchWindows(true)
        Log.i(logTag, "armed for $p, ${w.size} words, $secs s")
        val app = context.applicationContext
        Handler(Looper.getMainLooper()).postDelayed({
            if (armedAt != now) return@postDelayed
            if (!tapped) VareloReport.send(app, "tap: nothing matching in $pkg within $secs s${lastSeen()}")
            else if (confirmUntil > 0L) VareloReport.send(app, "tap: no question to confirm")
            until = 0L; confirmUntil = 0L
            InputService.ctx?.watchWindows(false)
        }, secs * 1000L + CONFIRM_MS)
        // The app may be up already.
        Handler(Looper.getMainLooper()).post { InputService.ctx?.let { onEvent(it, null) } }
    }

    @Volatile private var seen = ""
    private fun lastSeen() = if (seen.isEmpty()) "" else " (labels at the top: $seen)"

    fun onEvent(service: AccessibilityService, event: AccessibilityEvent?) {
        if (!active) return
        if (event != null && event.packageName?.toString() != pkg) return
        val now = SystemClock.elapsedRealtime()
        if (!tapped && now < until) tap(service)
        else if (tapped && confirm && now < confirmUntil) confirmQuestion(service)
    }

    private fun tap(service: AccessibilityService) {
        val height = service.resources.displayMetrics.heightPixels
        val labels = mutableListOf<String>()
        for (window in service.windows) {
            val root = window.root ?: continue
            if (root.packageName?.toString() != pkg) continue
            for (n in nodes(root)) {
                val label = (n.contentDescription ?: n.text ?: n.tooltipText)?.toString()?.trim().orEmpty()
                if (label.isEmpty() || !n.isVisibleToUser) continue
                val r = Rect().also { n.getBoundsInScreen(it) }
                if (r.centerY() > height * TOP_SHARE) continue
                if (labels.size < 8) labels += label.take(30)
                if (avoid.any { label.contains(it, ignoreCase = true) }) continue
                if (words.none { label.contains(it, ignoreCase = true) }) continue
                val target = clickable(n) ?: continue
                if (click(service, target)) {
                    tapped = true
                    confirmUntil = SystemClock.elapsedRealtime() + CONFIRM_MS
                    Log.i(logTag, "tapped \"$label\" in $pkg")
                    VareloReport.send(service, "tap: tapped \"$label\" in $pkg")
                    if (!confirm) { until = 0L; confirmUntil = 0L; (service as? InputService)?.watchWindows(false) }
                    return
                }
            }
        }
        if (labels.isNotEmpty()) seen = labels.joinToString(", ")
    }

    private fun confirmQuestion(service: AccessibilityService) {
        for (window in service.windows) {
            val root = window.root ?: continue
            if (root.packageName?.toString() != pkg) continue
            val button = root.findAccessibilityNodeInfosByViewId("android:id/button1").firstOrNull { it.isEnabled && it.isVisibleToUser } ?: continue
            if (click(service, button)) {
                confirmUntil = 0L; until = 0L
                (service as? InputService)?.watchWindows(false)
                VareloReport.send(service, "tap: confirmed \"${button.text ?: "button"}\"")
                return
            }
        }
    }

    /** The node itself, or the nearest clickable parent (a label inside a button). */
    private fun clickable(n: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var cur: AccessibilityNodeInfo? = n
        var depth = 0
        while (cur != null && depth < 4) {
            if (cur.isClickable && cur.isEnabled) return cur
            cur = cur.parent
            depth++
        }
        return null
    }

    private fun nodes(root: AccessibilityNodeInfo): Sequence<AccessibilityNodeInfo> = sequence {
        val queue = ArrayDeque(listOf(root))
        while (queue.isNotEmpty()) {
            val n = queue.removeFirst()
            yield(n)
            for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
        }
    }

    private fun click(service: AccessibilityService, node: AccessibilityNodeInfo): Boolean {
        if (node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        val r = Rect().also { node.getBoundsInScreen(it) }
        val path = Path().apply { moveTo(r.exactCenterX(), r.exactCenterY()) }
        return service.dispatchGesture(
            GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, 50)).build(), null, null,
        )
    }
}
