package com.carriez.flutter_hbb

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Remote help that a trusted app ([RemoteControlReceiver.TRUSTED]) has just started, after the
 * person on the phone agreed to it there. Android's "start recording or casting" question
 * would follow, which an older person cannot find their way through and the helper cannot
 * see, because the screen is not shared yet. Shortly after such a start it is answered here.
 *
 * Only within [PROJECTION_MS] and only once, by the accessibility service, which must be on
 * for remote control anyway. Without a trusted start nothing changes. Connections are left
 * alone: the helper's password lets them in without a question, and one without it should
 * still be asked about.
 */
object TrustedStart {
    /** A step of a trusted start, for the trusted app's diagnosis. */
    fun report(context: android.content.Context, step: String) {
        if (active) VareloReport.send(context, step)
    }

    private const val logTag = "tagRemoteControl"
    private const val PROJECTION_MS = 60_000L

    @Volatile private var projectionUntil = 0L
    /** Still waiting for the screen capture question. */
    val waiting get() = SystemClock.elapsedRealtime() < projectionUntil
    @Volatile private var armedAt = 0L
    /** Since a trusted start, until the service stops: the steps go to the trusted app. */
    @Volatile var active = false
    // What the accessibility service saw meanwhile, for the report when nothing was answered.
    @Volatile private var systemUiEvents = 0
    @Volatile private var questionSeen = false
    @Volatile private var lastWindows = ""

    /** The trusted app has just started remote help. */
    fun arm(context: android.content.Context) {
        val now = SystemClock.elapsedRealtime()
        projectionUntil = now + PROJECTION_MS
        armedAt = now
        systemUiEvents = 0
        questionSeen = false
        lastWindows = ""
        active = true
        InputService.ctx?.watchWindows(true)
        Log.i(logTag, "trusted start: answering the screen capture question")
        // Switched on in the settings is not the same as running: after a restart Android
        // may list it as on without binding it, and then nothing answers the question.
        VareloReport.send(context, "start received, accessibility ${if (InputService.ctx != null) "running" else "NOT running"}")
        val app = context.applicationContext
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            if (armedAt != now || projectionUntil == 0L) return@postDelayed
            projectionUntil = 0L
            InputService.ctx?.watchWindows(false)
            VareloReport.send(
                app,
                "capture question not answered in ${PROJECTION_MS / 1000} s: accessibility " +
                    "${if (InputService.ctx != null) "running" else "NOT running"}, $systemUiEvents System UI events, " +
                    "question ${if (questionSeen) "seen, no button" else "not seen"}" +
                    if (lastWindows.isNotEmpty()) ", windows: $lastWindows" else "",
            )
        }, PROJECTION_MS)
    }

    /**
     * Android's screen capture question, if it is up and waiting: taps its start button.
     * The question is System UI's (Samsung's too), names this app, and has the start button
     * on the right, Cancel on the left.
     */
    fun answerProjection(service: AccessibilityService) {
        if (SystemClock.elapsedRealtime() > projectionUntil) return
        systemUiEvents++
        val label = runCatching { service.applicationInfo.loadLabel(service.packageManager).toString() }.getOrDefault("Varelo Remote")
        val seen = mutableListOf<String>()
        for (window in service.windows) {
            val root = window.root ?: continue
            if (root.packageName?.toString() != "com.android.systemui") continue
            seen += (window.title?.toString() ?: "?").take(40)
            if (!mentions(root, label)) continue
            questionSeen = true
            val button = startButton(root)
            Log.d(logTag, "trusted start: capture question found, button ${button?.text ?: button?.viewIdResourceName}")
            if (button == null) continue
            if (click(service, button)) {
                projectionUntil = 0L
                (service as? InputService)?.watchWindows(false)
                Log.i(logTag, "trusted start: agreed to screen capture")
                VareloReport.send(service, "capture question answered (\"${button.text ?: button.viewIdResourceName ?: "button"}\")")
                return
            }
        }
        if (seen.isNotEmpty()) lastWindows = seen.joinToString("; ")
    }

    private fun nodes(root: AccessibilityNodeInfo): Sequence<AccessibilityNodeInfo> = sequence {
        val queue = ArrayDeque(listOf(root))
        while (queue.isNotEmpty()) {
            val n = queue.removeFirst()
            yield(n)
            for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
        }
    }

    private fun mentions(root: AccessibilityNodeInfo, label: String) =
        nodes(root).any { it.text?.contains(label, ignoreCase = true) == true }

    /** By its id where System UI keeps AOSP's, else the rightmost button. */
    private fun startButton(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        for (id in listOf("com.android.systemui:id/button_start", "android:id/button1")) {
            root.findAccessibilityNodeInfosByViewId(id).firstOrNull { it.isEnabled && it.isVisibleToUser }?.let { return it }
        }
        // Samsung draws its own dialog, its buttons not always as Buttons (a clickable layout
        // around a label, say): anything clickable.
        val buttons = nodes(root).filter { it.isClickable && it.isEnabled && it.isVisibleToUser }.toList()
        if (buttons.size < 2) return null
        // Cancel and start share a row; a spinner or other control above them is not one of them.
        val bounds = buttons.associateWith { Rect().also { r -> it.getBoundsInScreen(r) } }
        val row = bounds.values.maxOf { it.centerY() }
        return bounds.filter { kotlin.math.abs(it.value.centerY() - row) < it.value.height() }
            .maxByOrNull { it.value.centerX() }?.key
    }

    private fun click(service: AccessibilityService, node: AccessibilityNodeInfo): Boolean {
        if (node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        // Some dialogs only take touches: a tap in the middle of the button.
        val r = Rect().also { node.getBoundsInScreen(it) }
        val path = Path().apply { moveTo(r.exactCenterX(), r.exactCenterY()) }
        return service.dispatchGesture(
            GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, 50)).build(), null, null,
        )
    }
}
