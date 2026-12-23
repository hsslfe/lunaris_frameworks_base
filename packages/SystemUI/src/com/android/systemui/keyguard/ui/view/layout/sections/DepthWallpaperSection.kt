package com.android.systemui.keyguard.ui.view.layout.sections

import android.view.View
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.constraintlayout.widget.ConstraintSet
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.keyguard.shared.model.KeyguardSection
import com.android.systemui.res.R
import com.android.systemui.tuner.TunerService
import com.android.systemui.util.WallpaperDepthUtils
import javax.inject.Inject
import org.lunaris.extrainfowidgets.ExtraInfoLayout

@SysUISingleton
class DepthWallpaperSection @Inject constructor() : KeyguardSection() {

    override fun addViews(constraintLayout: ConstraintLayout) {}

    override fun bindData(constraintLayout: ConstraintLayout) {}

    override fun applyConstraints(constraintSet: ConstraintSet) {
        val id = R.id.keyguard_depth_wallpaper_layer
        constraintSet.apply {
            connect(id, ConstraintSet.START, ConstraintSet.PARENT_ID, ConstraintSet.START)
            connect(id, ConstraintSet.END, ConstraintSet.PARENT_ID, ConstraintSet.END)
            connect(id, ConstraintSet.TOP, ConstraintSet.PARENT_ID, ConstraintSet.TOP)
            connect(id, ConstraintSet.BOTTOM, ConstraintSet.PARENT_ID, ConstraintSet.BOTTOM)
            constrainWidth(id, ConstraintSet.MATCH_CONSTRAINT)
            constrainHeight(id, ConstraintSet.MATCH_CONSTRAINT)
            setElevation(id, WallpaperDepthUtils.DEPTH_SUBJECT_Z)
        }
    }

    override fun removeViews(constraintLayout: ConstraintLayout) {}
}

/** Keep live changes and subsequent blueprint constraint passes in the same order. */
internal class WidgetDepth(
    private val tuner: TunerService,
    private val key: String,
    private val base: Float,
    private val twoRowKey: String? = null,
) : View.OnAttachStateChangeListener, TunerService.Tunable {
    private var active: View? = null
    private var depthEnabled = false
    private var behind = true
    private var twoRowBehind = true
    private var useTwoRows = false
    var elevation = base
        private set

    fun bind(view: View) {
        view.addOnAttachStateChangeListener(this)
        if (view.isAttachedToWindow) onViewAttachedToWindow(view)
    }

    override fun onViewAttachedToWindow(view: View) {
        active = view
        tuner.addTunable(this, key, "system:depth_wallpaper_enabled")
        // Device info and the two-row grid share a host. Freeform has its own view.
        if (twoRowKey != null) {
            tuner.addTunable(this, twoRowKey, "system:" + ExtraInfoLayout.ENABLED)
        }
    }

    override fun onViewDetachedFromWindow(view: View) {
        if (active !== view) return
        tuner.removeTunable(this)
        active = null
    }

    override fun onTuningChanged(key: String, newValue: String?) {
        when (key) {
            this.key -> behind = TunerService.parseIntegerSwitch(newValue, true)
            twoRowKey -> twoRowBehind = TunerService.parseIntegerSwitch(newValue, true)
            "system:" + ExtraInfoLayout.ENABLED -> useTwoRows = TunerService.parseIntegerSwitch(newValue, false)
            "system:depth_wallpaper_enabled" -> depthEnabled = TunerService.parseIntegerSwitch(newValue, false)
            else -> return
        }
        val showBehind = if (useTwoRows) twoRowBehind else behind
        elevation = if (depthEnabled && !showBehind) WallpaperDepthUtils.ABOVE_DEPTH_SUBJECT_Z + base else base
        active?.elevation = elevation
    }
}
