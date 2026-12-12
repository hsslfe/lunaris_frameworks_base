// SPDX-License-Identifier: Apache-2.0
package com.android.packageinstaller.v2.ui.compose

import android.os.Bundle
import android.view.*
import android.widget.FrameLayout
import android.widget.TextView
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import com.android.packageinstaller.R
import com.android.packageinstaller.v2.ui.UiUtil
import com.android.systemui.preview.RendererService

class InstallerPreviewService : RendererService() {
    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    override fun render(root: FrameLayout, args: Bundle) {
        val style = args.getInt("style")
        val c = ContextThemeWrapper(root.context, R.style.Theme_PackageInstaller_Expressive)
        if (style == 0) {
            val content = LayoutInflater.from(c).inflate(UiUtil.getInstallationLayoutResId(c), null)
            content.requireViewById<TextView>(R.id.custom_message).apply {
                setText(R.string.install_confirm_question)
                visibility = View.VISIBLE
            }
            val dialog = UiUtil.getAlertDialog(c, "Lunaris", content,
                R.string.install, R.string.cancel, null, null)
            // Inflate the standard installer decor without showing a window or opening a session.
            dialog.create()
            root.addView(requireNotNull(dialog.window).decorView,
                FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
            return
        }
        val sheet = style == 2
        root.addView(ComposeView(c).apply {
            setContent {
                MaterialExpressiveTheme(
                    colorScheme = if (isSystemInDarkTheme()) dynamicDarkColorScheme(c)
                        else dynamicLightColorScheme(c),
                    motionScheme = if (sheet) MotionScheme.standard() else MotionScheme.expressive()
                ) {
                    val sample = remember {
                        InstallerDialogState(key = style, title = c.getString(R.string.title_install),
                            appLabel = "Lunaris", appIcon = c.getDrawable(android.R.drawable.sym_def_app_icon),
                            message = c.getString(R.string.install_confirm_question),
                            primary = InstallerAction(c.getString(R.string.install)) {},
                            secondary = InstallerAction(c.getString(R.string.cancel)) {})
                    }
                    Box(Modifier.fillMaxSize().padding(horizontal = if (sheet) 0.dp else 20.dp),
                        contentAlignment = if (sheet) Alignment.BottomCenter else Alignment.Center) {
                        InstallerDialogContent(sample, actionsEnabled = true, isBottomSheet = sheet)
                    }
                }
            }
        })
    }
}
