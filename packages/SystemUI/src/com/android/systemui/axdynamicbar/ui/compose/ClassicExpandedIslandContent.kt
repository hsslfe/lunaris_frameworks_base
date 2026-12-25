package com.android.systemui.axdynamicbar.ui.compose

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.android.systemui.axdynamicbar.shared.IslandActions
import com.android.systemui.haptics.slider.compose.ui.SliderHapticsViewModel
import kotlinx.coroutines.delay
import com.android.systemui.islandevents.model.IslandEvent
import com.android.systemui.islandevents.shared.CallNotificationInfo
import com.android.systemui.axdynamicbar.shared.*
import com.android.systemui.res.R

private val EXPANDED_BOTTOM_PAD = 50.dp

@Composable
fun ClassicExpandedIslandContent(
    events: List<IslandEvent>,
    interactor: IslandActions,
    onCollapse: () -> Unit,
    expandedFilter: String? = null,
    pinnedEventId: String? = null,
    hapticsViewModelFactory: SliderHapticsViewModel.Factory,
) {
    if (events.isEmpty()) return

    val filteredEvents =
        remember(events, expandedFilter, pinnedEventId) {
            if (expandedFilter != null) {
                events.filter {
                    EVENT_TYPE_IDS[it::class.java] == expandedFilter
                }
            } else {

                val base = events.filter { it !is IslandEvent.Notification }
                val pinned = base.find { it.id == pinnedEventId }
                if (pinned != null) {
                    listOf(pinned) + base.filter { it.id != pinned.id }
                } else {
                    base
                }
            }
        }

    val heldIds = remember(filteredEvents) {
        filteredEvents
            .filter { it is IslandEvent.Notification || it is IslandEvent.Charging }
            .map { it.id }
            .distinct()
    }
    DisposableEffect(interactor, heldIds) {
        heldIds.forEach(interactor::onNotificationInteraction)
        onDispose { heldIds.forEach(interactor::onNotificationInteractionEnd) }
    }

    val shouldCollapse = filteredEvents.isEmpty()
    LaunchedEffect(shouldCollapse) {
        if (shouldCollapse) {
            delay(200)
            onCollapse()
        }
    }

    if (filteredEvents.isEmpty()) return

    val isNotificationFilter = expandedFilter == "notification"
    val notifGroups =
        remember(filteredEvents, isNotificationFilter) {
            if (!isNotificationFilter) return@remember emptyList()
            filteredEvents
                .filterIsInstance<IslandEvent.Notification>()
                .groupBy { it.sbn.packageName }
                .values
                .toList()
        }

    val expandedGroups = remember(expandedFilter) { mutableStateMapOf<String, Boolean>() }

    LazyColumn(
        modifier =
            Modifier.widthIn(max = ExpandedMaxWidth)
                .wrapContentHeight(),
        verticalArrangement = Arrangement.spacedBy(SpaceMd),
        contentPadding =
            PaddingValues(start = SpaceLg, end = SpaceLg, top = SpaceXxs, bottom = EXPANDED_BOTTOM_PAD),
    ) {
        if (isNotificationFilter && notifGroups.isNotEmpty()) {
            notifGroups.forEach { group ->
                if (group.size == 1) {
                    val event = group.first()
                    item(key = event.id) {
                        MagneticSwipeToDismiss(
                            onDismiss = { interactor.dismissEvent(event) },
                            modifier = Modifier.animateItem(),
                        ) {
                            ClassicPrimaryCard { ClassicNotificationExpanded(event, interactor) }
                        }
                    }
                } else {
                    val pkg = group.first().sbn.packageName
                    val isExpanded = expandedGroups[pkg] == true
                    item(key = "group_$pkg") {
                        MagneticSwipeToDismiss(
                            onDismiss = { group.forEach { interactor.dismissEvent(it) } },
                            modifier = Modifier.animateItem(),
                        ) {
                            ClassicPrimaryCard {
                                ClassicNotificationGroupCard(
                                    notifications = group,
                                    isExpanded = isExpanded,
                                    onToggleExpand = { expandedGroups[pkg] = !isExpanded },
                                    interactor = interactor,
                                )
                            }
                        }
                    }
                }
            }
        } else {
            items(filteredEvents, key = { it.id }) { event ->
                MagneticSwipeToDismiss(
                    onDismiss = { interactor.dismissEvent(event) },
                    modifier = Modifier.animateItem(),
                ) {
                    if (event is IslandEvent.Media) {
                        MediaCard(event, interactor)
                    } else {
                        ClassicPrimaryCard {
                            AnimatedContent(
                                targetState = event,
                                transitionSpec = {
                                    ((fadeIn(tween(180)) +
                                        scaleIn(
                                            initialScale = 0.95f,
                                            animationSpec = tween(250),
                                        )) togetherWith
                                        (fadeOut(tween(120)) +
                                            scaleOut(
                                                targetScale = 0.95f,
                                                animationSpec = tween(200),
                                            ))).using(sizeTransform = null)
                                },
                                contentKey = { it::class.simpleName + it.id },
                                label = "expanded_card",
                            ) { animatedEvent ->
                                ClassicExpandedEventContent(animatedEvent, interactor, hapticsViewModelFactory)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun ClassicExpandedEventContent(
    event: IslandEvent,
    interactor: IslandActions,
    hapticsViewModelFactory: SliderHapticsViewModel.Factory,
) {
    when (event) {
        is IslandEvent.AudioRecording -> ClassicAudioRecordingExpanded(event, interactor)
        is IslandEvent.PromotedOngoing -> ClassicPromotedOngoingExpanded(event, interactor)
        is IslandEvent.Sports -> ClassicSportsExpanded(event, interactor)
        is IslandEvent.NowPlaying -> ClassicNowPlayingExpanded(event, interactor)
        is IslandEvent.Media -> MediaExpanded(event, interactor)
        is IslandEvent.Bluetooth -> ClassicBluetoothExpanded(event, interactor)
        is IslandEvent.Hotspot -> ClassicHotspotExpanded(event)
        is IslandEvent.Charging -> ClassicChargingExpanded(event, interactor)
        is IslandEvent.Alarm -> ClassicAlarmExpanded(event, interactor)
        is IslandEvent.Timer -> ClassicTimerExpanded(event, interactor)
        is IslandEvent.Stopwatch -> ClassicStopwatchExpanded(event, interactor)
        is IslandEvent.RingerMode -> ClassicRingerModeExpanded(event, interactor)
        is IslandEvent.DoNotDisturb -> {}
        is IslandEvent.Vpn -> ClassicVpnExpanded(event)
        is IslandEvent.Clipboard -> ClassicClipboardExpanded(event, interactor)
        is IslandEvent.Call -> ClassicCallExpanded(event, interactor)
        is IslandEvent.Notification -> ClassicNotificationExpanded(event, interactor)
        is IslandEvent.AppSwitch -> ClassicAppHistoryExpanded(event, interactor)
        is IslandEvent.Torch -> ClassicTorchExpanded(event, interactor, hapticsViewModelFactory)
        is IslandEvent.BiometricUnlock -> ClassicBiometricUnlockExpanded(event)
        is IslandEvent.KeyguardIndication -> {}
        is IslandEvent.AospChip -> {}
    }
}

@Composable
internal fun ClassicBiometricUnlockExpanded(event: IslandEvent.BiometricUnlock) {
    ClassicExpandedCardLayout(
        accentColor = GreenAccent,
        icon = { Icon(Icons.Filled.Check, null, tint = GreenAccent, modifier = Modifier.size(26.dp)) },
        title = {
            Text(stringResource(R.string.ax_dynamic_bar_device_unlocked), color = OnCardText, style = MaterialTheme.typography.titleMedium)
            Text(event.sourceName, color = SubtleGray, style = MaterialTheme.typography.labelMedium)
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ClassicCallExpanded(event: IslandEvent.Call, interactor: IslandActions) {
    val context = LocalContext.current
    val callInfo = CallNotificationInfo.from(event.sbn)
    val isIncoming = event.callType.contains("incoming", ignoreCase = true)
    val accent = if (isIncoming) GreenAccent else BlueAccent

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable {
                try { event.sbn.notification?.contentIntent?.sendWithBal(context) }
                catch (_: Exception) {}
                interactor.collapseIsland()
            },
        verticalArrangement = Arrangement.spacedBy(SpaceLg),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(ShapeLg)
                .background(accent.copy(alpha = AlphaFaint))
                .padding(SpaceLg),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(SpaceLg),
        ) {
            val photo = event.callerPhoto ?: event.appIcon
            if (photo != null) {
                Image(
                    bitmap = photo.toScaledBitmap(SizeCompactIcon),
                    contentDescription = null,
                    modifier = Modifier
                        .size(SizeCompactIcon)
                        .clip(CircleShape),
                )
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(SpaceXxs),
            ) {
                Text(
                    if (isIncoming) stringResource(R.string.ax_dynamic_bar_incoming_call)
                    else stringResource(R.string.ax_dynamic_bar_call),
                    color = SubtleGray,
                    style = MaterialTheme.typography.labelSmall,
                )
                Text(
                    event.callerName ?: event.number ?: "",
                    color = OnCardText,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (!isIncoming && event.callStartTimeMs > 0L) {
                CallElapsedTimer(event.callStartTimeMs, accent)
            }
        }

        if (event.callerName != null && event.number != null) {
            Text(
                event.number,
                color = SubtleGray,
                style = MaterialTheme.typography.bodySmall,
            )
        }

        if (event.actions.isNotEmpty()) {
            // Let long localized labels take their natural width and move to
            // another row if needed, instead of compressing all actions equally.
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(SpaceMd),
                verticalArrangement = Arrangement.spacedBy(SpaceMd),
            ) {
                event.actions.forEach { action ->
                    val intent = action.action.actionIntent
                    val isDestructive =
                        (intent != null &&
                            (intent == callInfo?.declineIntent || intent == callInfo?.hangUpIntent)) ||
                            action.label.toString().lowercase().let {
                                it.contains("decline") || it.contains("reject") || it.contains("hang up")
                            }
                    val isAnswer =
                        (intent != null && intent == callInfo?.answerIntent) ||
                            action.label.toString().lowercase().let {
                                it.contains("answer") || it.contains("accept")
                            }
                    ExpressivePillButton(
                        label = action.label.toString(),
                        contentColor = if (isDestructive) RedAccent
                            else if (isAnswer) GreenAccent
                            else accent,
                        backgroundColor = if (isDestructive) RedAccent.copy(alpha = AlphaFaint)
                            else if (isAnswer) GreenAccent.copy(alpha = AlphaFaint)
                            else accent.copy(alpha = AlphaFaint),
                        onClick = {
                            try { action.action.actionIntent?.sendWithBal(context) }
                            catch (_: Exception) {}
                            interactor.collapseIsland()
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun CallElapsedTimer(startTimeMs: Long, color: Color) {
    var elapsedMs by remember(startTimeMs) {
        mutableLongStateOf((System.currentTimeMillis() - startTimeMs).coerceAtLeast(0L))
    }
    LaunchedEffect(startTimeMs) {
        while (true) {
            delay(1000)
            elapsedMs = (System.currentTimeMillis() - startTimeMs).coerceAtLeast(0L)
        }
    }
    Text(
        formatElapsedTime(elapsedMs),
        color = color,
        style = MaterialTheme.typography.labelMedium,
    )
}

@Composable
internal fun ClassicPrimaryCard(content: @Composable () -> Unit) {
    Box(
        modifier =
            Modifier.fillMaxWidth()
                .clip(ShapeCard)
                .background(CardBg)
                .border(1.dp, CardBorderBrush, ShapeCard)
                .padding(SpaceXxl)
    ) {
        content()
    }
}

