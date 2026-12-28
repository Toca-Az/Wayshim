package com.wayshim.consumer.hud

import android.content.Context
import android.graphics.RectF
import android.widget.FrameLayout
import com.wayshim.consumer.EditorialUi
import com.wayshim.consumer.R
import java.util.function.Consumer

/**
 * Group container geometry, drag-into-group, and sibling snap-bounds helpers
 * for [HudOverlayView].
 */
internal object HudGroupHelper {
    @JvmStatic
    fun canJoinGroup(model: HudButton?): Boolean =
        model != null && HudButton.WIDGET_STANDARD == model.widgetType

    @JvmStatic
    fun findGroupUnder(
        container: FrameLayout?,
        left: Float,
        top: Float,
        width: Int,
        height: Int
    ): HudGroupView? {
        if (container == null) return null
        val cx = left + width * 0.5f
        val cy = top + height * 0.5f
        for (i in container.childCount - 1 downTo 0) {
            val child = container.getChildAt(i)
            if (child !is HudGroupView) continue
            if (cx >= child.x && cx <= child.x + child.width &&
                cy >= child.y && cy <= child.y + child.height
            ) {
                return child
            }
        }
        return null
    }

    @JvmStatic
    fun ensureGroupFits(group: HudButton?) {
        if (group == null || group.children.isEmpty()) return
        val gap = 4
        val maxSizeDp = 480
        val pad = maxOf(0, group.padDp)
        val maxW = group.children.maxOf { it.widthDp }
        val maxH = group.children.maxOf { it.heightDp }
        if (maxW <= 0 || maxH <= 0) return
        if (maxW + pad * 2 > group.widthDp) {
            group.widthDp = minOf(maxSizeDp, maxW + pad * 2)
        }
        val contentW = maxOf(1, group.widthDp - pad * 2)
        val cols = minOf(maxOf(1, (contentW + gap) / (maxW + gap)), group.children.size)
        val rows = (group.children.size + cols - 1) / cols
        val neededH = pad * 2 + rows * maxH + maxOf(0, rows - 1) * gap
        if (neededH > group.heightDp) {
            group.heightDp = minOf(maxSizeDp, neededH)
        }
    }

    @JvmStatic
    fun getSiblingBounds(container: FrameLayout?, layout: HudLayout?, exclude: HudButton?): List<RectF> {
        val list = ArrayList<RectF>()
        if (container == null || layout == null) return list
        for (i in 0 until container.childCount) {
            val child = container.getChildAt(i)
            if (i < layout.floatingButtons.size && layout.floatingButtons[i] !== exclude) {
                list.add(RectF(child.x, child.y, child.x + child.width, child.y + child.height))
            }
        }
        return list
    }

    @JvmStatic
    fun showMoveIntoGroupChooser(
        ctx: Context,
        activeLayout: HudLayout,
        group: HudButton?,
        onPick: Consumer<HudButton>
    ) {
        if (group == null) return
        val candidates = ArrayList<HudButton>()
        val labels = ArrayList<CharSequence>()
        for (b in activeLayout.floatingButtons) {
            if (b === group || HudButton.WIDGET_STANDARD != b.widgetType) continue
            candidates.add(b)
            labels.add(b.label.ifEmpty { ctx.getString(R.string.hud_widget_button) })
        }
        if (candidates.isEmpty()) {
            EditorialUi.showToast(ctx, R.string.hud_group_no_candidates)
            return
        }
        EditorialUi.showListDialog(ctx, R.string.hud_group_move_in_title, labels.toTypedArray(), -1) { which ->
            onPick.accept(candidates[which])
        }
    }
}
