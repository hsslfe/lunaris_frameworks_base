// SPDX-License-Identifier: Apache-2.0
package com.android.systemui.statusbar.pipeline.mobile.domain.interactor

import android.telephony.TelephonyDisplayInfo
import android.telephony.TelephonyManager
import com.android.settingslib.mobile.MobileMappings
import com.android.systemui.Dependency
import com.android.systemui.statusbar.pipeline.mobile.data.model.ResolvedNetworkType
import com.android.systemui.tuner.TunerService
import com.android.systemui.utils.coroutines.flow.conflatedCallbackFlow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn

/** User labels are selected before carrier branding and the optional 4G-as-5G icon override. */
data class NetworkTypeLabels(val fourG: String? = null, val fiveG: String? = null) {
    fun forNetwork(type: ResolvedNetworkType): String? =
        when (type.lookupKey) {
            in lteKeys -> fourG
            in nrKeys -> fiveG
            else -> null
        }

    companion object {
        const val FOUR_G = "status_bar_custom_4g_text"
        const val FIVE_G = "status_bar_custom_5g_text"
        const val MAX_LENGTH = 12

        private val lteKeys = setOf(
            MobileMappings.toIconKey(TelephonyManager.NETWORK_TYPE_LTE),
            MobileMappings.toDisplayIconKey(TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_LTE_CA),
            MobileMappings.toDisplayIconKey(
                TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_LTE_ADVANCED_PRO
            ),
        )
        private val nrKeys = setOf(
            MobileMappings.toIconKey(TelephonyManager.NETWORK_TYPE_NR),
            MobileMappings.toDisplayIconKey(TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_NSA),
            MobileMappings.toDisplayIconKey(TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_ADVANCED),
        )

        @JvmStatic
        fun normalize(value: String?): String? =
            value?.take(MAX_LENGTH)
                ?.dropLastWhile { it.isHighSurrogate() }
                ?.filterNot { it.isISOControl() }
                ?.trim()
                ?.takeIf { it.isNotEmpty() }

        fun observe(): Flow<NetworkTypeLabels> =
            conflatedCallbackFlow<NetworkTypeLabels> {
                    val tuner = Dependency.get(TunerService::class.java)
                    var labels = NetworkTypeLabels()
                    // addTunable delivers both current values synchronously. Publish the pair
                    // together so a 5G subscriber never receives a partial initial snapshot.
                    var listening = false
                    val callback = TunerService.Tunable { key, value ->
                        labels = when (key) {
                            FOUR_G -> labels.copy(fourG = normalize(value))
                            FIVE_G -> labels.copy(fiveG = normalize(value))
                            else -> return@Tunable
                        }
                        if (listening) trySend(labels)
                    }
                    tuner.addTunable(callback, FOUR_G, FIVE_G)
                    listening = true
                    trySend(labels)
                    awaitClose { tuner.removeTunable(callback) }
                }
                .flowOn(Dispatchers.Main.immediate)
    }
}
