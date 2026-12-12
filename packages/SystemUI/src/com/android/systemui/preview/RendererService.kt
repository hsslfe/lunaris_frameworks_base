// SPDX-License-Identifier: Apache-2.0
package com.android.systemui.preview

import android.app.Service
import android.content.Intent
import android.hardware.display.DisplayManager
import android.os.*
import android.util.Log
import android.view.*
import android.widget.FrameLayout
import androidx.lifecycle.*
import androidx.savedstate.*

/** A single read-only renderer per Settings surface. Never launch a system dialog. */
abstract class RendererService : Service() {
    protected abstract fun render(root: FrameLayout, args: Bundle)
    private val sessions = mutableMapOf<IBinder, Session>()
    private val main = Handler(Looper.getMainLooper())
    private val messenger = Messenger(Handler(Looper.getMainLooper()) { msg ->
        val target = msg.replyTo ?: return@Handler true
        if (!UserHandle.isSameApp(msg.sendingUid, android.os.Process.SYSTEM_UID)) return@Handler true
        val token = target.binder
        sessions.remove(token)?.close()
        if (msg.what == 1 && sessions.size < 4) {
            try {
                show(msg, target)
            } catch (e: Exception) {
                sessions.remove(token)?.close()
                Log.w("RendererService", "Cannot attach preview", e)
            }
        }
        true
    })

    override fun onBind(intent: Intent): IBinder = messenger.binder

    private fun show(msg: Message, target: Messenger) {
        val args = msg.data
        val w = args.getInt("width")
        val h = args.getInt("height")
        if (w !in 1..4096 || h !in 1..6144 || w * h > 10000000) return
        val display = getSystemService(DisplayManager::class.java)!!
            .getDisplay(args.getInt("display")) ?: return
        val context = ContextThemeWrapper(createWindowContext(display,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null), applicationInfo.theme)
        val host = SurfaceControlViewHost(context, display, args.getBinder("host"))
        val session = Session(host, target.binder)
        sessions[target.binder] = session
        target.binder.linkToDeath(session, 0)
        val root = object : FrameLayout(context) {
            override fun dispatchTouchEvent(ev: MotionEvent) = true
        }
        root.background = android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.BL_TR,
            intArrayOf(context.getColor(android.R.color.system_accent1_800),
                context.getColor(android.R.color.system_neutral1_900), 0xff09090d.toInt()))
        root.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        root.setViewTreeLifecycleOwner(session)
        root.setViewTreeViewModelStoreOwner(session)
        root.setViewTreeSavedStateRegistryOwner(session)
        session.start()
        render(root, args)
        val params = WindowManager.LayoutParams(w, h, WindowManager.LayoutParams.TYPE_APPLICATION,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            android.graphics.PixelFormat.TRANSLUCENT)
        host.setView(root, params)
        val surface = requireNotNull(host.surfacePackage)
        try {
            target.send(Message.obtain(null, 1, msg.arg1, 0).apply {
                data = Bundle().apply { putParcelable("surface", surface) }
            })
        } finally {
            surface.release()
        }
    }

    override fun onUnbind(intent: Intent): Boolean {
        sessions.values.forEach { it.close() }
        sessions.clear()
        return false
    }

    private inner class Session(val host: SurfaceControlViewHost, val token: IBinder) :
        SavedStateRegistryOwner, ViewModelStoreOwner, IBinder.DeathRecipient {
        override val viewModelStore = ViewModelStore()
        private val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry
        private val state = SavedStateRegistryController.create(this)
        override val savedStateRegistry get() = state.savedStateRegistry

        fun start() {
            state.performRestore(null)
            registry.currentState = Lifecycle.State.RESUMED
        }

        override fun binderDied() {
            main.post { if (sessions.remove(token, this)) close() }
        }

        fun close() {
            runCatching { token.unlinkToDeath(this, 0) }
            host.release()
            viewModelStore.clear()
            if (registry.currentState != Lifecycle.State.INITIALIZED) {
                registry.currentState = Lifecycle.State.DESTROYED
            }
        }
    }
}
