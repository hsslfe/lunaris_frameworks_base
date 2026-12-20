package com.android.systemui.axdynamicbar.ui.compose

import android.media.AudioManager
import androidx.compose.animation.animateColorAsState
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.BluetoothDisabled
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.filled.Vibration
import androidx.compose.material.icons.filled.VpnKey
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.android.systemui.axdynamicbar.shared.IslandActions
import com.android.systemui.islandevents.model.IslandEvent
import com.android.systemui.axdynamicbar.shared.*
import com.android.systemui.res.R

/** A peripheral battery level: alert role when low, positive otherwise. */
@Composable
private fun batteryLevelColor(level: Int): Color =
    if (level > 20) GreenAccent else RedAccent

@Composable
internal fun ClassicChargingExpanded(event: IslandEvent.Charging, interactor: IslandActions) {
    val tint = GreenAccent
    ClassicExpandedCardLayout(
        accentColor = tint,
        icon = {
            Icon(Icons.Filled.BatteryChargingFull, null, tint = tint, modifier = Modifier.size(30.dp))
        },
        title = {
            Text(
                if (event.isWireless) stringResource(R.string.ax_dynamic_bar_wireless_charging)
                else stringResource(R.string.ax_dynamic_bar_charging),
                color = OnCardText,
                style = MaterialTheme.typography.titleMedium,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(SpaceMd),
            ) {
                ClassicStatusChip("${event.level}%", tint)
                if (event.isPowerSave) {
                    ClassicStatusChip(stringResource(R.string.ax_dynamic_bar_battery_saver), OrangeAccent)
                }
                // Time-to-full joins the caption line instead of a trailing column of its own.
                if (!event.timeRemaining.isNullOrEmpty()) {
                    Text(
                        "${event.timeRemaining} ${stringResource(R.string.ax_dynamic_bar_until_full)}",
                        color = SubtleGray,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        },
        actions = { ChargingStats(interactor, tint) },
    )
}

@Composable
private fun ChargingStats(interactor: IslandActions, tint: Color) {
    val readings by interactor.chargerReadings.collectAsStateWithLifecycle()
    val sample = readings ?: return
    val locale = LocalConfiguration.current.locales[0]
    val stats = listOfNotNull(
        sample.currentMa?.let {
            R.string.dynamic_island_charging_current to
                if (it >= 1000f) String.format(locale, "%.2f A", it / 1000f)
                else String.format(locale, "%.0f mA", it)
        },
        sample.powerW?.let {
            R.string.dynamic_island_charging_power to String.format(locale, "%.1f W", it)
        },
        sample.voltageV?.let {
            R.string.dynamic_island_charging_voltage to String.format(locale, "%.2f V", it)
        },
        sample.temperatureC?.let {
            R.string.dynamic_island_charging_temperature to String.format(locale, "%.1f °C", it)
        },
    )
    stats.chunked(2).forEach { row ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(SpaceSm)) {
            row.forEach { (label, value) ->
                Column(
                    modifier = Modifier.weight(1f)
                        .background(tint.copy(alpha = AlphaIconBg), ShapeCompact)
                        .semantics(mergeDescendants = true) {}
                        .padding(SpaceMd),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        stringResource(label),
                        color = SubtleGray,
                        style = MaterialTheme.typography.labelSmall,
                    )
                    Text(value, color = OnCardText, style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}

@Composable
internal fun ClassicBluetoothExpanded(event: IslandEvent.Bluetooth, interactor: IslandActions) {
    val artwork = event.deviceImage
    val earbuds =
        listOfNotNull(
            event.leftBatteryLevel?.let {
                ClassicBudBattery(R.string.ax_dynamic_bar_left_earbud, it, mirror = false)
            },
            event.rightBatteryLevel?.let {
                ClassicBudBattery(R.string.ax_dynamic_bar_right_earbud, it, mirror = true)
            },
        )
    val showSingleBattery = earbuds.isEmpty() && event.caseBatteryLevel == null
    ClassicExpandedCardLayout(
        accentColor = BlueAccent,
        iconSize = if (artwork != null) 56.dp else 44.dp,
        iconBackground = artwork == null,
        icon = {
            val image = artwork ?: event.deviceIcon
            if (image != null) {
                val size = if (artwork != null) 56.dp else 30.dp
                Image(
                    bitmap = image.toScaledBitmap(size),
                    contentDescription = event.deviceTypeLabel.ifEmpty {
                        stringResource(R.string.ax_dynamic_bar_bluetooth_device)
                    },
                    modifier = Modifier.size(size),
                )
            } else {
                Icon(Icons.Filled.Bluetooth, null, tint = BlueAccent, modifier = Modifier.size(28.dp))
            }
        },
        title = {
            Text(event.deviceName, color = OnCardText, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(SpaceMd),
            ) {
                ClassicStatusChip(
                    event.deviceTypeLabel.ifEmpty { stringResource(R.string.ax_dynamic_bar_connected) },
                    BlueAccent,
                )
                if (showSingleBattery && event.batteryLevel >= 0) {
                    ClassicStatusChip("${event.batteryLevel}%", batteryLevelColor(event.batteryLevel))
                }
            }
            event.caseBatteryLevel?.let { level ->
                Row(
                    modifier = Modifier.semantics(mergeDescendants = true) {},
                    horizontalArrangement = Arrangement.spacedBy(SpaceXs),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        painter = painterResource(R.drawable.dynamic_island_earbuds_case),
                        contentDescription = null,
                        tint = SubtleGray,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        stringResource(R.string.ax_dynamic_bar_earbuds_case),
                        color = SubtleGray,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                    )
                    Text(
                        "$level%",
                        color = batteryLevelColor(level),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        },
        trailing = { PulsingDot(color = BlueAccent, size = SpaceMd) },
        actions = {
            if (earbuds.isNotEmpty()) BluetoothEarbudBatteries(earbuds)
            ClassicActionChip(
                label = stringResource(R.string.ax_dynamic_bar_disconnect),
                icon = Icons.Filled.BluetoothDisabled,
                color = OnDestructiveText,
                bg = DestructiveBg,
                modifier = Modifier.fillMaxWidth(),
                onClick = { interactor.disconnectBluetooth(event.address) },
            )
        },
    )
}

private data class ClassicBudBattery(val labelRes: Int, val level: Int, val mirror: Boolean)

@Composable
private fun BluetoothEarbudBatteries(batteries: List<ClassicBudBattery>) {
    Row(
        modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
        horizontalArrangement = Arrangement.spacedBy(SpaceMd),
    ) {
        batteries.forEach { battery ->
            Row(
                modifier =
                    Modifier.weight(1f)
                        .heightIn(min = 56.dp)
                        .fillMaxHeight()
                        .clip(ShapeCompact)
                        .background(BlueAccent.copy(alpha = AlphaIconBg))
                        .semantics(mergeDescendants = true) {}
                        .padding(SpaceMd),
                horizontalArrangement = Arrangement.spacedBy(SpaceSm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    painter = painterResource(R.drawable.dynamic_island_earbud),
                    contentDescription = null,
                    tint = OnCardText,
                    modifier =
                        Modifier.size(24.dp).graphicsLayer { scaleX = if (battery.mirror) -1f else 1f },
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(battery.labelRes),
                        style = MaterialTheme.typography.labelSmall,
                        color = SubtleGray,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "${battery.level}%",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = batteryLevelColor(battery.level),
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
internal fun ClassicHotspotExpanded(event: IslandEvent.Hotspot) {
    ClassicExpandedCardLayout(
        accentColor = OrangeAccent,
        icon = { Icon(Icons.Filled.Wifi, null, tint = OrangeAccent, modifier = Modifier.size(SizeIconMd)) },
        title = {
            Text(stringResource(R.string.ax_dynamic_bar_hotspot_active), color = OnCardText, style = MaterialTheme.typography.titleMedium)
            ClassicStatusChip(
                when (event.numDevices) {
                    0 -> stringResource(R.string.ax_dynamic_bar_no_devices)
                    1 -> stringResource(R.string.ax_dynamic_bar_one_device_connected)
                    else -> stringResource(R.string.ax_dynamic_bar_devices_connected, event.numDevices)
                },
                OrangeAccent,
            )
        },
        trailing = { PulsingDot(color = OrangeAccent, size = SpaceMd) },
    )
}

@Composable
internal fun ClassicRingerModeExpanded(event: IslandEvent.RingerMode, interactor: IslandActions) {
    val style = eventStyleFor(event)
    ClassicExpandedCardLayout(
        accentColor = style.accent,
        icon = { style.icon?.let { Icon(it, null, tint = style.accent, modifier = Modifier.size(22.dp)) } },
        title = {
            Text(stringResource(R.string.ax_dynamic_bar_sound_mode), color = OnCardText, style = MaterialTheme.typography.titleMedium)
            ClassicStatusChip(stringResource(style.labelRes), style.accent)
        },
        actions = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(SpaceLg),
            ) {
                RingerCard(
                    isSelected = event.mode == AudioManager.RINGER_MODE_NORMAL,
                    icon = Icons.Filled.VolumeUp,
                    label = stringResource(R.string.ax_dynamic_bar_ring),
                    accent = BlueAccent,
                    onClick = { interactor.setRingerMode(AudioManager.RINGER_MODE_NORMAL) },
                    modifier = Modifier.weight(1f),
                )
                RingerCard(
                    isSelected = event.mode == AudioManager.RINGER_MODE_VIBRATE,
                    icon = Icons.Filled.Vibration,
                    label = stringResource(R.string.ax_dynamic_bar_vibrate),
                    accent = OrangeAccent,
                    onClick = { interactor.setRingerMode(AudioManager.RINGER_MODE_VIBRATE) },
                    modifier = Modifier.weight(1f),
                )
                RingerCard(
                    isSelected = event.mode == AudioManager.RINGER_MODE_SILENT,
                    icon = Icons.Filled.VolumeOff,
                    label = stringResource(R.string.ax_dynamic_bar_silent),
                    accent = RedAccent,
                    onClick = { interactor.setRingerMode(AudioManager.RINGER_MODE_SILENT) },
                    modifier = Modifier.weight(1f),
                )
            }
        },
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun RingerCard(
    isSelected: Boolean,
    icon: ImageVector,
    label: String,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val bg by
        animateColorAsState(
            targetValue = if (isSelected) accent.copy(alpha = AlphaIconBg) else OnCardText.copy(alpha = AlphaFaint),
            animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
            label = "ringer_bg",
        )
    val tint by
        animateColorAsState(
            targetValue = if (isSelected) accent else SubtleGray,
            animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
            label = "ringer_tint",
        )

    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = ShapeLg,
        color = bg,
    ) {
        Column(
            modifier = Modifier.padding(vertical = SpaceSection),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(SpaceMd),
        ) {
            Icon(icon, null, tint = tint, modifier = Modifier.size(28.dp))
            Text(label, color = tint, style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
internal fun ClassicVpnExpanded(event: IslandEvent.Vpn) {
    val style = eventStyleFor(event)
    ClassicExpandedCardLayout(
        accentColor = style.accent,
        icon = { style.icon?.let { Icon(it, null, tint = style.accent, modifier = Modifier.size(28.dp)) } },
        title = {
            Text(
                stringResource(style.labelRes),
                color = OnCardText,
                style = MaterialTheme.typography.titleMedium,
            )
            ClassicStatusChip(
                if (event.isValidated) stringResource(R.string.ax_dynamic_bar_secured)
                else stringResource(R.string.ax_dynamic_bar_connecting),
                if (event.isValidated) GreenAccent else OrangeAccent,
            )
        },
        trailing = {
            PulsingDot(color = if (event.isValidated) GreenAccent else OrangeAccent, size = SpaceMd)
        },
    )
}

@Composable
internal fun RowScope.ClassicCompactBluetoothRow(event: IslandEvent.Bluetooth) {
    Box(
        modifier =
            Modifier.size(SizeCompactIcon).clip(ShapeCompact).background(BlueAccent.copy(alpha = AlphaIconBg)),
        contentAlignment = Alignment.Center,
    ) {
        event.deviceIcon?.let {
            Image(bitmap = it.toScaledBitmap(SizeIconSm), null, modifier = Modifier.size(SizeIconSm))
        } ?: Icon(Icons.Filled.Bluetooth, null, tint = BlueAccent, modifier = Modifier.size(18.dp))
    }
    Spacer(Modifier.width(SpaceLg))
    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(SpaceXxs)) {
        Text(
            event.deviceName,
            color = OnCardText,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            event.deviceTypeLabel.ifEmpty { stringResource(R.string.ax_dynamic_bar_connected) },
            color = SubtleGray,
            style = MaterialTheme.typography.labelSmall,
        )
    }
    if (event.batteryLevel >= 0) {
        Spacer(Modifier.width(SpaceMd))
        Text(
            "${event.batteryLevel}%",
            color = if (event.batteryLevel > 20) GreenAccent else RedAccent,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
internal fun RowScope.ClassicCompactHotspotRow(event: IslandEvent.Hotspot) {
    Box(
        modifier =
            Modifier.size(SizeCompactIcon).clip(ShapeCompact).background(OrangeAccent.copy(alpha = AlphaIconBg)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Filled.Wifi, null, tint = OrangeAccent, modifier = Modifier.size(18.dp))
    }
    Spacer(Modifier.width(SpaceLg))
    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(SpaceXxs)) {
        Text(stringResource(R.string.ax_dynamic_bar_hotspot), color = OnCardText, style = MaterialTheme.typography.bodySmall)
        Text(
            when (event.numDevices) {
                0 -> stringResource(R.string.ax_dynamic_bar_no_devices)
                1 -> stringResource(R.string.ax_dynamic_bar_one_device)
                else -> stringResource(R.string.ax_dynamic_bar_hotspot_devices, event.numDevices)
            },
            color = SubtleGray,
            style = MaterialTheme.typography.labelSmall,
        )
    }
    PulsingDot(color = OrangeAccent, size = 7.dp)
}

@Composable
internal fun RowScope.ClassicCompactChargingRow(event: IslandEvent.Charging) {
    Box(
        modifier =
            Modifier.size(SizeCompactIcon).clip(ShapeCompact).background(GreenAccent.copy(alpha = AlphaIconBg)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            Icons.Filled.BatteryChargingFull,
            null,
            tint = GreenAccent,
            modifier = Modifier.size(18.dp),
        )
    }
    Spacer(Modifier.width(SpaceLg))
    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(SpaceXxs)) {
        Text(
            if (event.isWireless) stringResource(R.string.ax_dynamic_bar_wireless_charging)
            else stringResource(R.string.ax_dynamic_bar_charging),
            color = OnCardText,
            style = MaterialTheme.typography.bodySmall,
        )
        val saverLabel = if (event.isPowerSave) stringResource(R.string.ax_dynamic_bar_saver) else null
        Text(
            buildString {
                append("${event.level}%")
                saverLabel?.let { append(" · $it") }
            },
            color = if (event.isPowerSave) OrangeAccent else GreenAccent,
            style = MaterialTheme.typography.labelSmall,
        )
    }
}

@Composable
internal fun RowScope.ClassicCompactRingerRow(event: IslandEvent.RingerMode) {
    val style = eventStyleFor(event)
    Box(
        modifier = Modifier.size(SizeCompactIcon).clip(ShapeCompact).background(style.accent.copy(alpha = AlphaStatusChip)),
        contentAlignment = Alignment.Center,
    ) {
        style.icon?.let { Icon(it, null, tint = style.accent, modifier = Modifier.size(18.dp)) }
    }
    Spacer(Modifier.width(SpaceLg))
    Text(event.label, color = OnCardText, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
}

@Composable
internal fun RowScope.ClassicCompactVpnRow() {
    Box(
        modifier =
            Modifier.size(SizeCompactIcon).clip(ShapeCompact).background(IndigoAccent.copy(alpha = AlphaIconBg)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Filled.VpnKey, null, tint = IndigoAccent, modifier = Modifier.size(18.dp))
    }
    Spacer(Modifier.width(SpaceLg))
    Text(stringResource(R.string.ax_dynamic_bar_vpn_active), color = OnCardText, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
    PulsingDot(color = GreenAccent, size = 7.dp)
}
