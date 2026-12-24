package com.sagarai.assistant

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Opt-in helper service. Workflow methods are called only from explicit user actions.
 * It never submits a search, publishes a post, or performs checkout/payment.
 */
class SagarAccessibilityService : AccessibilityService() {
    override fun onServiceConnected() {
        super.onServiceConnected()
        activeInstance = this
        getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_CONNECTED, true).apply()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit

    override fun onDestroy() {
        if (activeInstance === this) activeInstance = null
        getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_CONNECTED, false).apply()
        super.onDestroy()
    }

    fun readVisibleScreenText(): List<String> {
        val root = rootInActiveWindow ?: return emptyList()
        val output = mutableListOf<String>()
        collectText(root, output)
        return output.distinct()
    }

    /** Exact-label click helper. Never called automatically by the service. */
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

    fun setTextByViewId(viewId: String, value: String): Boolean {
        if (viewId.isBlank()) return false
        val root = rootInActiveWindow ?: return false
        val node = root.findAccessibilityNodeInfosByViewId(viewId)
            ?.firstOrNull { it.isEditable && it.isEnabled } ?: return false
        return setNodeText(node, value)
    }

    fun setTextByVisibleLabel(label: String, value: String): Boolean {
        if (label.isBlank()) return false
        val root = rootInActiveWindow ?: return false
        val node = findNode(root) { candidate ->
            candidate.isEditable && candidate.isEnabled && (
                candidate.text?.toString()?.contains(label, true) == true ||
                candidate.hintText?.toString()?.contains(label, true) == true ||
                candidate.contentDescription?.toString()?.contains(label, true) == true
            )
        } ?: return false
        return setNodeText(node, value)
    }

    /** Fill a search box only when the foreground app is the expected package. */
    fun fillSearchQuery(expectedPackage: String, query: String): Boolean {
        if (query.isBlank()) return false
        val root = rootInActiveWindow ?: return false
        if (root.packageName?.toString() != expectedPackage) return false
        val labels = listOf("search", "search restaurants", "search for", "what are you looking for")
        val node = findNode(root) { candidate ->
            candidate.isEditable && candidate.isEnabled && labels.any { label ->
                candidate.hintText?.toString()?.contains(label, true) == true ||
                    candidate.text?.toString()?.contains(label, true) == true ||
                    candidate.contentDescription?.toString()?.contains(label, true) == true
            }
        } ?: findSingleEditable(root) ?: return false
        return setNodeText(node, query)
    }

    /** Fill a caption field only; intentionally does not click Share/Post/Publish. */
    fun fillComposerCaption(expectedPackage: String, caption: String): Boolean {
        if (caption.isBlank()) return false
        val root = rootInActiveWindow ?: return false
        if (root.packageName?.toString() != expectedPackage) return false
        val labels = listOf("write a caption", "write something", "what's on your mind", "caption", "say something")
        val node = findNode(root) { candidate ->
            candidate.isEditable && candidate.isEnabled && labels.any { label ->
                candidate.hintText?.toString()?.contains(label, true) == true ||
                    candidate.text?.toString()?.contains(label, true) == true ||
                    candidate.contentDescription?.toString()?.contains(label, true) == true
            }
        } ?: findSingleEditable(root) ?: return false
        return setNodeText(node, caption)
    }

    private fun findSingleEditable(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val matches = mutableListOf<AccessibilityNodeInfo>()
        collectEditable(root, matches)
        return if (matches.size == 1) AccessibilityNodeInfo.obtain(matches.first()).also {
            matches.forEach { node -> node.recycle() }
        } else {
            matches.forEach { node -> node.recycle() }
            null
        }
    }

    private fun collectEditable(node: AccessibilityNodeInfo, output: MutableList<AccessibilityNodeInfo>) {
        if (node.isVisibleToUser && node.isEditable && node.isEnabled) {
            output.add(AccessibilityNodeInfo.obtain(node))
        }
        for (index in 0 until node.childCount) {
            val child = node.getChild(index) ?: continue
            collectEditable(child, output)
            child.recycle()
        }
    }

    private fun setNodeText(node: AccessibilityNodeInfo, value: String): Boolean =
        try {
            node.performAction(
                AccessibilityNodeInfo.ACTION_SET_TEXT,
                Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
                }
            )
        } finally {
            node.recycle()
        }

    private fun collectText(node: AccessibilityNodeInfo, output: MutableList<String>) {
        if (node.isVisibleToUser) {
            node.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let(output::add)
            node.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let(output::add)
        }
        for (index in 0 until node.childCount) {
            val child = node.getChild(index) ?: continue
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

        @Volatile
        private var activeInstance: SagarAccessibilityService? = null

        fun fillSearchInActiveApp(expectedPackage: String, query: String): Boolean =
            activeInstance?.fillSearchQuery(expectedPackage, query) == true

        fun fillCaptionInActiveApp(expectedPackage: String, caption: String): Boolean =
            activeInstance?.fillComposerCaption(expectedPackage, caption) == true
    }
}
