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

    fun focusSearchBox(expectedPackage: String): Boolean {
        val root = rootInActiveWindow ?: return false
        if (root.packageName?.toString() != expectedPackage) return false
        val node = findNode(root) { candidate ->
            candidate.isEditable && candidate.isEnabled && (
                candidate.hintText?.toString()?.contains("search", true) == true ||
                candidate.contentDescription?.toString()?.contains("search", true) == true ||
                candidate.text?.toString()?.contains("search", true) == true
            )
        } ?: findSingleEditable(root) ?: return false
        return try {
            node.performAction(AccessibilityNodeInfo.ACTION_FOCUS) || node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        } finally { node.recycle() }
    }

    fun scrollForeground(direction: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val action = if (direction.equals("up", true)) AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            else AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        return root.performAction(action)
    }

    fun clickMiddleResult(expectedPackage: String): Boolean {
        val root = rootInActiveWindow ?: return false
        if (root.packageName?.toString() != expectedPackage) return false
        val results = mutableListOf<Pair<Int, AccessibilityNodeInfo>>()
        collectResultNodes(root, results)
        val ordered = results.sortedBy { it.first }
        val selected = ordered.getOrNull(ordered.size / 2)
        val clicked = selected?.let { clickNodeOrParent(it.second) } ?: false
        ordered.filter { it !== selected }.forEach { it.second.recycle() }
        return clicked
    }

    private fun collectResultNodes(node: AccessibilityNodeInfo, output: MutableList<Pair<Int, AccessibilityNodeInfo>>) {
        if (node.isVisibleToUser && node.isEnabled && node.isClickable) {
            val label = listOfNotNull(node.text?.toString(), node.contentDescription?.toString()).joinToString(" ").trim()
            val lower = label.lowercase()
            val ad = listOf("sponsored", "advertisement", "install", "promoted", "reels", "shorts").any { lower.contains(it) } ||
                lower == "ad" || lower.startsWith("ad ·")
            if (label.length >= 8 && !ad) {
                val bounds = android.graphics.Rect()
                node.getBoundsInScreen(bounds)
                output.add(bounds.top to AccessibilityNodeInfo.obtain(node))
            }
        }
        for (index in 0 until node.childCount) {
            val child = node.getChild(index) ?: continue
            collectResultNodes(child, output)
            child.recycle()
        }
    }

    fun playPauseForegroundMedia(): Boolean {
        val root = rootInActiveWindow ?: return false
        val node = findNode(root) { candidate ->
            val label = listOfNotNull(candidate.text?.toString(), candidate.contentDescription?.toString())
                .joinToString(" ").lowercase()
            candidate.isEnabled && candidate.isClickable &&
                (label.contains("play") || label.contains("pause") || label.contains("play/pause"))
        } ?: return false
        return clickNodeOrParent(node)
    }

    fun expandQuickSettings(): Boolean = performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
    fun expandNotifications(): Boolean = performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)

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

    private fun clickFirstYouTubeVideoResult(query: String): Boolean {
        val root = rootInActiveWindow ?: return false
        if (root.packageName?.toString() != "com.google.android.youtube") return false
        val candidates = mutableListOf<Pair<Int, AccessibilityNodeInfo>>()
        collectVideoCandidates(root, query, candidates)
        val sorted = candidates.sortedWith(
            compareByDescending<Pair<Int, AccessibilityNodeInfo>> { it.first }
                .thenBy { candidate -> android.graphics.Rect().also { candidate.second.getBoundsInScreen(it) }.top }
        )
        for (candidate in sorted) {
            if (clickNodeOrParent(candidate.second)) {
                sorted.filter { it !== candidate }.forEach { it.second.recycle() }
                return true
            }
        }
        return false
    }

    private fun collectVideoCandidates(
        node: AccessibilityNodeInfo,
        query: String,
        output: MutableList<Pair<Int, AccessibilityNodeInfo>>
    ) {
        if (node.isVisibleToUser && node.isEnabled && node.isClickable) {
            val label = listOfNotNull(node.contentDescription?.toString(), node.text?.toString())
                .joinToString(" ").trim()
            val lower = label.lowercase()
            val blocked = listOf("sponsored", "sponsor", "advertisement", "install", "reels", "shorts")
                .any { Regex("(^|[^a-z])" + Regex.escape(it) + "([^a-z]|$)").containsMatchIn(lower) } ||
                lower == "ad" || lower.startsWith("ad ·") || lower.startsWith("ad,") ||
                lower == "watch" || lower.startsWith("watch ") || lower.contains("watch now") || lower.contains("watch on")
            val blockedAncestor = hasBlockedVideoAncestor(node) || hasBlockedVideoDescendant(node)
            val tokens = query.lowercase().split(Regex("[^\\p{L}\\p{N}]+"))
                .filter { it.length >= 2 }.distinct()
            val matchedTokens = tokens.count { lower.contains(it) }
            val queryMatch = tokens.isNotEmpty() && matchedTokens >= minOf(2, tokens.size)
            val songLike = listOf("song", "music", "audio", "official video", "lyrical", "lyrics", "गाना", "गीत")
                .any { lower.contains(it) }
            val videoEvidence = lower.contains("views") || lower.contains("view") ||
                lower.contains("ago") || Regex("\\d{1,2}:\\d{2}").containsMatchIn(label) || songLike
            if (label.length >= 8 && !blocked && !blockedAncestor && queryMatch) {
                // Never auto-tap a merely "song-like" result when it does not match the spoken title.
                val score = 1000 + matchedTokens * 100 +
                    (if (songLike) 80 else 0) +
                    (if (Regex("\\d{1,2}:\\d{2}").containsMatchIn(label)) 35 else 0) +
                    (if (lower.contains("views") || lower.contains("view")) 20 else 0) +
                    label.length.coerceAtMost(60)
                output.add(score to AccessibilityNodeInfo.obtain(node))
            }
        }
        for (index in 0 until node.childCount) {
            val child = node.getChild(index) ?: continue
            collectVideoCandidates(child, query, output)
            child.recycle()
        }
    }

    private fun hasBlockedVideoDescendant(node: AccessibilityNodeInfo): Boolean {
        for (index in 0 until node.childCount) {
            val child = node.getChild(index) ?: continue
            val label = listOfNotNull(child.text?.toString(), child.contentDescription?.toString())
                .joinToString(" ").lowercase()
            val blocked = listOf("sponsored", "advertisement", "install", "reels", "shorts", "watch now")
                .any { label.contains(it) } || label.trim() == "watch" ||
                Regex("(^|[^a-z])ad([^a-z]|$)").containsMatchIn(label)
            val nestedBlocked = !blocked && hasBlockedVideoDescendant(child)
            child.recycle()
            if (blocked || nestedBlocked) return true
        }
        return false
    }

    private fun hasBlockedVideoAncestor(node: AccessibilityNodeInfo): Boolean {
        var parent = node.parent
        var depth = 0
        try {
            while (parent != null && depth++ < 7) {
                val text = listOfNotNull(parent.text?.toString(), parent.contentDescription?.toString())
                    .joinToString(" ").lowercase()
                val blocked = listOf("sponsored", "advertisement", "install", "reels", "shorts", "watch now")
                    .any { text.contains(it) } || text.trim() == "watch" ||
                    Regex("(^|[^a-z])ad([^a-z]|$)").containsMatchIn(text)
                if (blocked) return true
                val next = parent.parent
                parent.recycle()
                parent = next
            }
            return false
        } finally {
            parent?.recycle()
        }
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

        fun clickFirstYouTubeVideoResult(query: String): Boolean =
            activeInstance?.clickFirstYouTubeVideoResult(query) == true

        fun fillSearchInActiveApp(expectedPackage: String, query: String): Boolean =
            activeInstance?.fillSearchQuery(expectedPackage, query) == true

        fun fillCaptionInActiveApp(expectedPackage: String, caption: String): Boolean =
            activeInstance?.fillComposerCaption(expectedPackage, caption) == true

        fun focusSearchInActiveApp(expectedPackage: String): Boolean = activeInstance?.focusSearchBox(expectedPackage) == true
        fun scrollActiveApp(direction: String): Boolean = activeInstance?.scrollForeground(direction) == true
        fun clickMiddleActiveResult(expectedPackage: String): Boolean = activeInstance?.clickMiddleResult(expectedPackage) == true
        fun playPauseActiveMedia(): Boolean = activeInstance?.playPauseForegroundMedia() == true
        fun expandQuickSettingsPanel(): Boolean = activeInstance?.expandQuickSettings() == true
        fun expandNotificationPanel(): Boolean = activeInstance?.expandNotifications() == true
    }
}
