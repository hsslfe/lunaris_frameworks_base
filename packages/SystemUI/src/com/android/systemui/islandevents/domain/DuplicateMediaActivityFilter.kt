package com.android.systemui.islandevents.domain

import android.app.Notification
import com.android.systemui.islandevents.model.IslandEvent

/** Shared policy for generic ongoing activities, independent of the media player lifecycle. */
object DuplicateMediaActivityFilter {
    const val SETTING_KEY = "ax_dynamic_bar_hide_duplicate_media_activities"

    fun filter(
        events: List<IslandEvent.PromotedOngoing>,
        enabled: Boolean,
    ): List<IslandEvent.PromotedOngoing> =
        if (enabled) events.filterNot { isMediaNotification(it.sbn.notification) } else events

    private fun isMediaNotification(notification: Notification): Boolean {
        val extras = notification.extras
        val template = extras?.getString(Notification.EXTRA_TEMPLATE)
        return notification.category == Notification.CATEGORY_TRANSPORT ||
            extras?.containsKey(Notification.EXTRA_MEDIA_SESSION) == true ||
            template == Notification.MediaStyle::class.java.name ||
            template == Notification.DecoratedMediaCustomViewStyle::class.java.name
    }
}
