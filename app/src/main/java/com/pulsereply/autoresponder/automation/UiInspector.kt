package com.pulsereply.autoresponder.automation

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo

object UiInspector {

    private const val MAX_DEPTH = 28
    private const val MAX_NODES = 350

    fun captureScreen(service: AccessibilityService): ScreenHierarchySnapshot {
        val state = ScreenStateMonitor.check(service)
        if (!state.canAutomate) {
            return ScreenHierarchySnapshot(
                capturedAtMs = System.currentTimeMillis(),
                activePackage = "",
                screenAwake = state.screenAwake,
                deviceUnlocked = state.deviceUnlocked,
                nodes = emptyList()
            )
        }

        val collected = ArrayList<UiNodeSnapshot>(64)
        var activePkg = ""

        val root = service.rootInActiveWindow
        if (root != null) {
            activePkg = root.packageName?.toString().orEmpty()
            traverse(root, depth = 0, out = collected)
        }

        // Also inspect visible interactive windows (e.g., dialogs/popups) if root yielded few nodes
        val windows = runCatching { service.windows }.getOrNull().orEmpty()
        for (win in windows) {
            if (collected.size >= MAX_NODES) break
            val wRoot = win.root ?: continue
            if (wRoot == root) continue
            if (win.isActive && activePkg.isEmpty()) {
                activePkg = wRoot.packageName?.toString().orEmpty()
            }
            if (win.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION ||
                win.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_SYSTEM
            ) {
                traverse(wRoot, depth = 0, out = collected)
            }
        }

        return ScreenHierarchySnapshot(
            capturedAtMs = System.currentTimeMillis(),
            activePackage = activePkg,
            screenAwake = state.screenAwake,
            deviceUnlocked = state.deviceUnlocked,
            nodes = collected
        )
    }

    private fun traverse(
        node: AccessibilityNodeInfo,
        depth: Int,
        out: MutableList<UiNodeSnapshot>
    ) {
        if (depth > MAX_DEPTH || out.size >= MAX_NODES) return
        if (!node.isVisibleToUser) return

        val rect = Rect()
        node.getBoundsInScreen(rect)

        val cls = node.className?.toString().orEmpty()
        val text = node.text?.toString()?.trim().orEmpty()
        val desc = node.contentDescription?.toString()?.trim().orEmpty()
        val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            node.hintText?.toString()?.trim().orEmpty()
        } else {
            ""
        }
        val viewId = node.viewIdResourceName?.substringAfterLast('/')?.trim().orEmpty()
        val role = inferRole(cls, node)

        val hasMeaningfulInfo = text.isNotEmpty() || desc.isNotEmpty() || hint.isNotEmpty() ||
            node.isClickable || node.isEditable || node.isScrollable || node.isCheckable || viewId.isNotEmpty()

        if (hasMeaningfulInfo && rect.width() > 0 && rect.height() > 0) {
            out.add(
                UiNodeSnapshot(
                    nodeIndex = out.size,
                    depth = depth,
                    packageName = node.packageName?.toString().orEmpty(),
                    className = cls,
                    role = role,
                    viewId = viewId,
                    text = text,
                    contentDescription = desc,
                    hintText = hint,
                    bounds = rect,
                    isClickable = node.isClickable,
                    isLongClickable = node.isLongClickable,
                    isEditable = node.isEditable,
                    isScrollable = node.isScrollable,
                    isCheckable = node.isCheckable,
                    isChecked = node.isChecked,
                    isFocused = node.isFocused,
                    isEnabled = node.isEnabled,
                    isPassword = node.isPassword
                )
            )
        }

        val count = node.childCount
        for (i in 0 until count) {
            if (out.size >= MAX_NODES) break
            val child = node.getChild(i) ?: continue
            traverse(child, depth + 1, out)
        }
    }

    fun inferRole(className: String, node: AccessibilityNodeInfo): String {
        val simple = className.substringAfterLast('.').lowercase()
        return when {
            node.isEditable || simple.contains("edittext") || simple.contains("autocomplete") -> "text_field"
            simple.contains("switch") || simple.contains("toggle") -> "switch"
            simple.contains("checkbox") -> "checkbox"
            simple.contains("radiobutton") -> "radio"
            simple.contains("spinner") || simple.contains("dropdown") -> "dropdown"
            simple.contains("button") || (node.isClickable && !node.isScrollable) -> "button"
            node.isScrollable || simple.contains("recyclerview") || simple.contains("scrollview") || simple.contains("listview") -> "list"
            simple.contains("textview") -> "text"
            else -> simple.ifEmpty { "view" }
        }
    }

    fun findMatchingLiveNode(
        service: AccessibilityService,
        target: ActionTarget
    ): AccessibilityNodeInfo? {
        val roots = collectRoots(service)
        if (roots.isEmpty()) return null

        val allNodes = ArrayList<AccessibilityNodeInfo>(128)
        roots.forEach { collectLiveNodes(it, 0, allNodes) }

        val typeFilter = target.type?.trim()?.lowercase()
        val typedPool = if (typeFilter.isNullOrEmpty()) {
            allNodes
        } else {
            allNodes.filter { n ->
                val role = inferRole(n.className?.toString().orEmpty(), n)
                when (typeFilter) {
                    "button" -> role == "button" || n.isClickable
                    "text_field", "input", "field" -> n.isEditable || role == "text_field"
                    "switch" -> role == "switch" || (n.isCheckable && n.className?.toString()?.contains("Switch", true) == true)
                    "checkbox" -> role == "checkbox" || n.isCheckable
                    "dropdown" -> role == "dropdown"
                    "scrollable", "list" -> n.isScrollable
                    else -> role == typeFilter
                }
            }
        }

        // 1. Exact viewId match
        if (!target.viewId.isNullOrBlank()) {
            val idMatch = typedPool.firstOrNull {
                it.viewIdResourceName?.endsWith(target.viewId, ignoreCase = true) == true
            }
            if (idMatch != null) return idMatch
        }

        // 2. Text / ContentDescription / Hint match (exact first, then contains)
        val needle = target.text?.trim().takeIf { !it.isNullOrEmpty() }
            ?: target.contentDescription?.trim().takeIf { !it.isNullOrEmpty() }
            ?: target.hint?.trim().takeIf { !it.isNullOrEmpty() }

        if (needle != null) {
            val exact = typedPool.firstOrNull { node ->
                matchesTextFields(node, needle, exact = true)
            }
            if (exact != null) return exact

            val partial = typedPool.firstOrNull { node ->
                matchesTextFields(node, needle, exact = false)
            }
            if (partial != null) return partial
        }

        // 3. Positional index match (e.g., "first editable field")
        if (target.index != null && target.index >= 0) {
            return typedPool.getOrNull(target.index)
        }

        return null
    }

    fun findAllEditableNodes(service: AccessibilityService): List<AccessibilityNodeInfo> {
        val all = ArrayList<AccessibilityNodeInfo>()
        collectRoots(service).forEach { collectLiveNodes(it, 0, all) }
        return all.filter { it.isEditable && it.isVisibleToUser && it.isEnabled }
    }

    fun findScrollableNode(service: AccessibilityService): AccessibilityNodeInfo? {
        val all = ArrayList<AccessibilityNodeInfo>()
        collectRoots(service).forEach { collectLiveNodes(it, 0, all) }
        return all.firstOrNull { it.isScrollable && it.isVisibleToUser }
    }

    private fun collectRoots(service: AccessibilityService): List<AccessibilityNodeInfo> {
        val list = ArrayList<AccessibilityNodeInfo>(4)
        service.rootInActiveWindow?.let { list.add(it) }
        val windows = runCatching { service.windows }.getOrNull().orEmpty()
        for (w in windows) {
            val r = w.root ?: continue
            if (!list.contains(r)) list.add(r)
        }
        return list
    }

    private fun collectLiveNodes(
        node: AccessibilityNodeInfo,
        depth: Int,
        out: MutableList<AccessibilityNodeInfo>
    ) {
        if (depth > MAX_DEPTH || out.size >= MAX_NODES) return
        if (!node.isVisibleToUser) return
        out.add(node)
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            collectLiveNodes(child, depth + 1, out)
        }
    }

    private fun matchesTextFields(node: AccessibilityNodeInfo, needle: String, exact: Boolean): Boolean {
        val t = node.text?.toString()?.trim().orEmpty()
        val d = node.contentDescription?.toString()?.trim().orEmpty()
        val h = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            node.hintText?.toString()?.trim().orEmpty()
        } else {
            ""
        }
        return if (exact) {
            t.equals(needle, ignoreCase = true) ||
                d.equals(needle, ignoreCase = true) ||
                h.equals(needle, ignoreCase = true)
        } else {
            t.contains(needle, ignoreCase = true) ||
                d.contains(needle, ignoreCase = true) ||
                h.contains(needle, ignoreCase = true)
        }
    }
}
