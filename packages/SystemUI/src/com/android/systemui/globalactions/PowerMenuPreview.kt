// SPDX-License-Identifier: Apache-2.0
package com.android.systemui.globalactions

import android.content.Context
import android.os.Bundle
import android.view.*
import android.widget.*
import com.android.internal.R.string
import com.android.systemui.globalactions.GlobalActionsDialogLite.Action
import com.android.systemui.preview.compose
import com.android.systemui.res.R

/** Only the label and icon are supplied. No actions from a live dialog are retained. */
internal class PreviewAction(
    private val icon: Int,
    private val label: Int,
    val grid: Boolean = true,
    val emergency: Boolean = false,
) : Action {
    override fun getLabelForAccessibility(context: Context) = context.getString(label)
    override fun getIcon(context: Context) = context.getDrawable(icon)
    override fun getMessageResId() = label
    override fun getMessage(): CharSequence? = null
    override fun isEnabled() = true
    override fun showBeforeProvisioning() = true
    override fun showDuringKeyguard() = true
    override fun onPress() {}
    override fun create(context: Context, convertView: View?, parent: ViewGroup,
        inflater: LayoutInflater): View =
        inflater.inflate(R.layout.global_actions_grid_item_lite, parent, false).apply {
            requireViewById<ImageView>(android.R.id.icon).setImageDrawable(getIcon(context))
            requireViewById<TextView>(android.R.id.message).setText(label)
        }
}

internal fun showPowerMenu(root: FrameLayout, args: Bundle) {
    val shutdown = PreviewAction(R.drawable.ic_global_actions_power_off, string.global_action_power_off)
    val restart = PreviewAction(R.drawable.ic_global_actions_restart, string.global_action_restart)
    val emergency = if (args.getBoolean("emergency")) PreviewAction(
        R.drawable.ic_global_actions_emergency, string.global_action_emergency, emergency = true) else null
    val actions = buildList {
        if (emergency != null) add(emergency)
        if (args.getBoolean("lockdown")) add(PreviewAction(
            R.drawable.ic_global_actions_lockdown, string.global_action_lockdown))
        add(shutdown)
        add(restart)
        if (args.getBoolean("screenshot")) add(PreviewAction(
            R.drawable.ic_global_actions_screenshot, string.global_action_screenshot, false))
        if (args.getBoolean("airplane")) add(PreviewAction(
            R.drawable.ic_lock_airplane_mode_disabled, string.global_actions_toggle_airplane_mode, false))
        if (args.getBoolean("users")) add(PreviewAction(
            R.drawable.ic_lock_user, R.string.global_action_users, false))
        if (args.getBoolean("devicecontrols")) add(PreviewAction(
            R.drawable.controls_icon, R.string.quick_controls_title, false))
        if (args.getBoolean("onthego")) add(PreviewAction(
            R.drawable.ic_lock_onthego, R.string.global_action_onthego, false))
    }
    when (args.getInt("style")) {
        2 -> root.compose {
            val more: (() -> Unit)? = if (actions.any { !it.grid }) ({}) else null
            SliderPowerMenu(restart, shutdown, null, null, emergency, {}, null, more)
        }
        1 -> root.compose { PowerMenuCard(actions, {}, {}, {}, false) }
        else -> {
            val grid = GridLayout(root.context).apply { columnCount = 2 }
            val inflater = LayoutInflater.from(root.context)
            val size = (138 * root.resources.displayMetrics.density).toInt()
            for (action in actions) {
                grid.addView(action.create(root.context, null, grid, inflater), size, size)
            }
            root.addView(grid, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        }
    }
}
