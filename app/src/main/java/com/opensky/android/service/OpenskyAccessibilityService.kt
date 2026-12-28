package com.opensky.android.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Base64
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.opensky.android.core.LocalCommands
import com.opensky.android.core.NumberedNode
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume

/**
 * Android screen-control driver replacing Opensky's mac/windows/linux desktop drivers.
 * Uses AccessibilityService for:
 * - Touch gestures (tap, double tap, long press, swipe, scroll)
 * - Global navigation actions (back, home, recents, notifications, quick settings, screenshot)
 * - Text injection via ACTION_SET_TEXT
 * - UI tree inspection (for "show numbers" and local "point to X" without AI)
 * - Live screenshots on API 30+ via AccessibilityService.takeScreenshot()
 */
class OpenskyAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Events are observed on demand when the user issues a command.
    }

    override fun onInterrupt() {
        // Nothing persistent to tear down.
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    fun screenWidth(): Int = resources.displayMetrics.widthPixels.coerceAtLeast(1)
    fun screenHeight(): Int = resources.displayMetrics.heightPixels.coerceAtLeast(1)

    private fun normToPxX(xNorm: Int): Float = (xNorm.coerceIn(0, 1000) / 1000f) * screenWidth()
    private fun normToPxY(yNorm: Int): Float = (yNorm.coerceIn(0, 1000) / 1000f) * screenHeight()

    suspend fun tapNorm(xNorm: Int, yNorm: Int, durationMs: Long = 60L): Boolean {
        val path = Path().apply { moveTo(normToPxX(xNorm), normToPxY(yNorm)) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        return dispatchSingleGesture(GestureDescription.Builder().addStroke(stroke).build())
    }

    suspend fun doubleTapNorm(xNorm: Int, yNorm: Int): Boolean {
        val ok1 = tapNorm(xNorm, yNorm, 45L)
        if (!ok1) return false
        kotlinx.coroutines.delay(80L)
        return tapNorm(xNorm, yNorm, 45L)
    }

    suspend fun longPressNorm(xNorm: Int, yNorm: Int): Boolean =
        tapNorm(xNorm, yNorm, 650L)

    suspend fun swipeNorm(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long = 320L): Boolean {
        val path = Path().apply {
            moveTo(normToPxX(x1), normToPxY(y1))
            lineTo(normToPxX(x2), normToPxY(y2))
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        return dispatchSingleGesture(GestureDescription.Builder().addStroke(stroke).build())
    }

    suspend fun scroll(amount: Int): Boolean {
        // Positive amount scrolls content DOWN (finger swipes UP).
        val fraction = (kotlin.math.abs(amount) / 1000f).coerceIn(0.18f, 0.72f)
        val deltaNorm = (fraction * 550f).toInt()
        return if (amount > 0) {
            swipeNorm(500, (500 + deltaNorm / 2).coerceAtMost(860), 500, (500 - deltaNorm / 2).coerceAtLeast(140), 280L)
        } else {
            swipeNorm(500, (500 - deltaNorm / 2).coerceAtLeast(140), 500, (500 + deltaNorm / 2).coerceAtMost(860), 280L)
        }
    }

    fun performPressKey(key: String): Boolean {
        return when (key.lowercase()) {
            "back" -> performGlobalAction(GLOBAL_ACTION_BACK)
            "home" -> performGlobalAction(GLOBAL_ACTION_HOME)
            "recents" -> performGlobalAction(GLOBAL_ACTION_RECENTS)
            "notifications" -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
            "quick_settings" -> performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
            "power_dialog" -> performGlobalAction(GLOBAL_ACTION_POWER_DIALOG)
            "screenshot" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT)
            } else false
            "up" -> {
                val root = rootInActiveWindow ?: return false
                root.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
            }
            "down" -> {
                val root = rootInActiveWindow ?: return false
                root.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
            }
            else -> false
        }
    }

    fun setFocusedText(text: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val target = findEditableNode(root) ?: return false
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    fun openApp(name: String): Boolean {
        val lower = name.trim().lowercase()
        val intent = when (lower) {
            "settings" -> Intent(Settings.ACTION_SETTINGS)
            "camera" -> Intent(android.provider.MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
            "phone" -> Intent(Intent.ACTION_DIAL)
            "browser" -> Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://www.google.com"))
            "downloads" -> Intent(android.app.DownloadManager.ACTION_VIEW_DOWNLOADS)
            else -> {
                val pkg = LocalCommands.packageFor(lower)
                if (pkg != null) packageManager.getLaunchIntentForPackage(pkg)
                else findLauncherIntentByLabel(lower)
            }
        } ?: return false

        return runCatching {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(intent)
            true
        }.getOrDefault(false)
    }

    private fun findLauncherIntentByLabel(query: String): Intent? {
        val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = packageManager.queryIntentActivities(mainIntent, 0)
        val match = apps.firstOrNull {
            it.loadLabel(packageManager).toString().lowercase().contains(query)
        } ?: return null
        return packageManager.getLaunchIntentForPackage(match.activityInfo.packageName)
    }

    /** Returns normalized 0..1000 interactive UI elements for "show numbers" and local button lookup. */
    fun collectVisibleNodes(maxNodes: Int = 45): List<NumberedNode> {
        val root = rootInActiveWindow ?: return emptyList()
        val width = screenWidth().toFloat()
        val height = screenHeight().toFloat()
        val result = mutableListOf<NumberedNode>()
        val rect = Rect()

        fun walk(node: AccessibilityNodeInfo?) {
            if (node == null || result.size >= maxNodes) return
            if (node.isVisibleToUser) {
                val label = (node.text?.toString() ?: node.contentDescription?.toString() ?: "").trim()
                val interactive = node.isClickable || node.isEditable || node.isLongClickable
                if (interactive || (label.isNotEmpty() && label.length <= 48)) {
                    node.getBoundsInScreen(rect)
                    if (rect.width() > 8 && rect.height() > 8) {
                        val l = ((rect.left / width) * 1000f).toInt().coerceIn(0, 1000)
                        val t = ((rect.top / height) * 1000f).toInt().coerceIn(0, 1000)
                        val r = ((rect.right / width) * 1000f).toInt().coerceIn(0, 1000)
                        val b = ((rect.bottom / height) * 1000f).toInt().coerceIn(0, 1000)
                        if (r > l && b > t) {
                            result += NumberedNode(
                                index = result.size + 1,
                                label = label.ifEmpty { if (node.isEditable) "Text field" else "Button" },
                                left = l,
                                top = t,
                                right = r,
                                bottom = b,
                                isClickable = node.isClickable,
                                isEditable = node.isEditable,
                            )
                        }
                    }
                }
            }
            for (i in 0 until node.childCount) {
                walk(node.getChild(i))
            }
        }

        walk(root)
        return result
    }

    fun findBestMatchingNode(query: String): NumberedNode? {
        val q = query.trim().lowercase()
        val nodes = collectVisibleNodes(maxNodes = 60)
        return nodes.firstOrNull { it.label.lowercase() == q }
            ?: nodes.firstOrNull { it.label.lowercase().contains(q) }
    }

    suspend fun captureJpegBase64(maxWidth: Int = 900, quality: Int = 72): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return suspendCancellableCoroutine { cont ->
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                mainExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(screenshot: ScreenshotResult) {
                        val base64 = runCatching {
                            val hwBitmap = Bitmap.wrapHardwareBuffer(
                                screenshot.hardwareBuffer,
                                screenshot.colorSpace,
                            ) ?: return@runCatching null
                            val swBitmap = hwBitmap.copy(Bitmap.Config.ARGB_8888, false)
                            screenshot.hardwareBuffer.close()
                            hwBitmap.recycle()

                            val scale = if (swBitmap.width > maxWidth) {
                                maxWidth.toFloat() / swBitmap.width.toFloat()
                            } else 1f
                            val scaled = if (scale < 1f) {
                                Bitmap.createScaledBitmap(
                                    swBitmap,
                                    (swBitmap.width * scale).toInt(),
                                    (swBitmap.height * scale).toInt(),
                                    true,
                                ).also { swBitmap.recycle() }
                            } else swBitmap

                            val out = ByteArrayOutputStream()
                            scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
                            scaled.recycle()
                            Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
                        }.getOrNull()
                        if (cont.isActive) cont.resume(base64)
                    }

                    override fun onFailure(errorCode: Int) {
                        if (cont.isActive) cont.resume(null)
                    }
                },
            )
        }
    }

    private fun findEditableNode(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.isFocused && node.isEditable) return node
        for (i in 0 until node.childCount) {
            findEditableNode(node.getChild(i))?.let { return it }
        }
        if (node.isEditable && node.isVisibleToUser) return node
        return null
    }

    private suspend fun dispatchSingleGesture(gesture: GestureDescription): Boolean {
        return suspendCancellableCoroutine { cont ->
            val dispatched = dispatchGesture(
                gesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(true)
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(false)
                    }
                },
                null,
            )
            if (!dispatched && cont.isActive) cont.resume(false)
        }
    }

    companion object {
        @Volatile
        var instance: OpenskyAccessibilityService? = null
            private set

        val isConnected: Boolean get() = instance != null
    }
}
