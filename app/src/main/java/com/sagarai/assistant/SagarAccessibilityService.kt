package com.sagarai.assistant

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.text.TextUtils
import java.util.Locale

/**
 * Opt-in helper service. It reads visible accessibility labels and exposes explicit
 * text-entry/click helpers for user-requested workflows. It does not auto-click,
 * submit forms, or interact with third-party apps in the background.
 */
class SagarAccessibilityService : AccessibilityService() {
    override fun onServiceConnected() {
        super.onServiceConnected()
        getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_CONNECTED, true).apply()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Deliberately passive: no automatic actions are triggered by screen events.
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_CONNECTED, false).apply()
        super.onDestroy()
    }

    fun readVisibleScreenText(): List<String> {
        val root = rootInActiveWindow ?: return emptyList()
        val output = mutableListOf<String>()
        collectText(root, output)
        return output.distinct()
    }

    /** Click a visible, enabled node whose text or content description exactly matches. */
    fun clickVisibleText(label: String): Boolean {
        if (label.isBlank()) return false
        val root = rootInActiveWindow ?: return false
        val node = findNode(root) { candidate ->
            candidate.isEnabled && (
                candidate.text?.toString()?.equals(label, ignoreCase = true) == true ||
                candidate.contentDescription?.toString()?.equals(label, ignoreCase = true) == true
            )
        } ?: return false
        return clickNodeOrParent(node)
    }

    /** Set text in an editable node identified by its resource id (package:id/name). */
    fun setTextByViewId(viewId: String, value: String): Boolean {
        if (viewId.isBlank()) return false
        val root = rootInActiveWindow ?: return false
        val node = root.findAccessibilityNodeInfosByViewId(viewId)
            ?.firstOrNull { it.isEditable && it.isEnabled } ?: return false
        return node.performAction(
            AccessibilityNodeInfo.ACTION_SET_TEXT,
            Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value) }
        )
    }

    /** Find an editable field by visible hint/text and fill it; caller must invoke explicitly. */
    fun setTextByVisibleLabel(label: String, value: String): Boolean {
        if (label.isBlank()) return false
        val root = rootInActiveWindow ?: return false
        val node = findNode(root) { candidate ->
            candidate.isEditable && candidate.isEnabled &&
                (candidate.text?.toString()?.contains(label, true) == true ||
                 candidate.hintText?.toString()?.contains(label, true) == true ||
                 candidate.contentDescription?.toString()?.contains(label, true) == true)
        } ?: return false
        return node.performAction(
            AccessibilityNodeInfo.ACTION_SET_TEXT,
            Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value) }
        )
    }

    private fun collectText(node: AccessibilityNodeInfo, output: MutableList<String>) {
        if (node.isVisibleToUser) {
            node.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let(output::add)
            node.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let(output::add)
        }
        for (index in 0 until node.childCount) node.getChild(index)?.let { child ->
            collectText(child, output)
            child.recycle()
        }
    }

    private fun findNode(
        node: AccessibilityNodeInfo,
        predicate: (AccessibilityNodeInfo) -> Boolean
    ): AccessibilityNodeInfo? {
        if (node.isVisibleToUser && predicate(node)) return AccessibilityNodeInfo.obtain(node)
        for (index in 0 until node.childCount) {
            val child = node.getChild(index) ?: continue
            val found = findNode(child, predicate)
            child.recycle()
            if (found != null) return found
        }
        return null
    }

    private fun clickNodeOrParent(node: AccessibilityNodeInfo): Boolean {
        var current: AccessibilityNodeInfo? = node
        while (current != null) {
            if (current.isClickable && current.isEnabled) {
                val clicked = current.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                current.recycle()
                return clicked
            }
            val parent = current.parent
            current.recycle()
            current = parent
        }
        return false
    }

    companion object {
        const val PREFS = "sagar_ai_accessibility"
        const val KEY_CONNECTED = "service_connected"
    }
}
