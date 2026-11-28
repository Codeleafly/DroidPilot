package dev.omnipilot.app.accessibility

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import dev.omnipilot.app.protocol.BoundsDto
import dev.omnipilot.app.protocol.PointDto
import dev.omnipilot.app.protocol.UiElementDto

data class RawUiNode(
    val text: String,
    val contentDesc: String,
    val resourceId: String,
    val className: String,
    val bounds: BoundsDto,
    val clickable: Boolean,
    val longClickable: Boolean,
    val editable: Boolean,
    val scrollable: Boolean,
    val checkable: Boolean,
    val checked: Boolean,
    val focused: Boolean,
    val enabled: Boolean,
    val visibleToUser: Boolean,
)

object UiTreeSerializer {

    fun computeCenter(left: Int, top: Int, right: Int, bottom: Int): PointDto {
        return PointDto(
            x = (left + right) / 2,
            y = (top + bottom) / 2,
        )
    }

    fun shouldKeepNode(node: RawUiNode, includeAll: Boolean): Boolean {
        if (!node.visibleToUser) return false
        val width = node.bounds.right - node.bounds.left
        val height = node.bounds.bottom - node.bounds.top
        if (width <= 0 || height <= 0) return false
        if (includeAll) return true

        val hasLabel = node.text.isNotBlank() || node.contentDesc.isNotBlank()
        val interactive = node.clickable || node.longClickable || node.editable || node.scrollable || node.checkable
        return hasLabel || interactive
    }

    fun rankNodeHitsAt(nodes: List<RawUiNode>, x: Int, y: Int): List<Int> {
        data class Candidate(val idx: Int, val area: Long, val priority: Int)
        val matches = ArrayList<Candidate>()
        for ((idx, node) in nodes.withIndex()) {
            if (!node.visibleToUser) continue
            val width = node.bounds.right - node.bounds.left
            val height = node.bounds.bottom - node.bounds.top
            if (width <= 0 || height <= 0) continue
            if (x in node.bounds.left..node.bounds.right && y in node.bounds.top..node.bounds.bottom) {
                val interactive = node.clickable || node.longClickable || node.editable ||
                    node.checkable || node.text.isNotBlank() || node.contentDesc.isNotBlank()
                matches.add(
                    Candidate(
                        idx = idx,
                        area = width.toLong() * height.toLong(),
                        priority = if (interactive) 0 else 1,
                    ),
                )
            }
        }
        return matches
            .sortedWith(compareBy<Candidate>({ it.area }, { it.priority }, { -it.idx }))
            .map { it.idx }
    }

    fun serialize(root: AccessibilityNodeInfo?, includeAll: Boolean): List<UiElementDto> {
        if (root == null) return emptyList()
        val rawNodes = mutableListOf<RawUiNode>()
        collectNodes(root, rawNodes, depth = 0)

        val out = mutableListOf<UiElementDto>()
        for (raw in rawNodes) {
            if (!shouldKeepNode(raw, includeAll)) continue
            out.add(
                UiElementDto(
                    index = out.size,
                    text = raw.text,
                    contentDesc = raw.contentDesc,
                    resourceId = raw.resourceId,
                    className = raw.className,
                    bounds = raw.bounds,
                    center = computeCenter(raw.bounds.left, raw.bounds.top, raw.bounds.right, raw.bounds.bottom),
                    clickable = raw.clickable,
                    longClickable = raw.longClickable,
                    editable = raw.editable,
                    scrollable = raw.scrollable,
                    checkable = raw.checkable,
                    checked = raw.checked,
                    focused = raw.focused,
                    enabled = raw.enabled,
                ),
            )
        }
        return out
    }

    private fun collectNodes(node: AccessibilityNodeInfo, out: MutableList<RawUiNode>, depth: Int) {
        if (depth > 80 || out.size >= 1500) return

        val rect = Rect()
        node.getBoundsInScreen(rect)
        out.add(
            RawUiNode(
                text = node.text?.toString()?.trim().orEmpty(),
                contentDesc = node.contentDescription?.toString()?.trim().orEmpty(),
                resourceId = node.viewIdResourceName.orEmpty(),
                className = node.className?.toString().orEmpty(),
                bounds = BoundsDto(rect.left, rect.top, rect.right, rect.bottom),
                clickable = node.isClickable,
                longClickable = node.isLongClickable,
                editable = node.isEditable,
                scrollable = node.isScrollable,
                checkable = node.isCheckable,
                checked = node.isChecked,
                focused = node.isFocused,
                enabled = node.isEnabled,
                visibleToUser = node.isVisibleToUser,
            ),
        )

        val count = node.childCount
        for (i in 0 until count) {
            if (out.size >= 1500) break
            val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
            collectNodes(child, out, depth + 1)
        }
    }
}
