// SPDX-License-Identifier: Apache-2.0
package com.android.systemui.statusbar.pipeline.mobile.domain.interactor

import android.telephony.TelephonyDisplayInfo
import android.telephony.TelephonyManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.settingslib.mobile.MobileMappings
import com.android.systemui.SysuiTestCase
import com.android.systemui.statusbar.pipeline.mobile.data.model.ResolvedNetworkType
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith

@SmallTest
@RunWith(AndroidJUnit4::class)
class NetworkTypeLabelsTest : SysuiTestCase() {
    private val labels = NetworkTypeLabels(fourG = "4G Ultra", fiveG = "6G")

    private fun network(type: Int) =
        ResolvedNetworkType.DefaultNetworkType(MobileMappings.toIconKey(type))

    private fun displayOverride(type: Int) =
        ResolvedNetworkType.OverrideNetworkType(MobileMappings.toDisplayIconKey(type))

    @Test
    fun lteAndCarrierAggregationUseFourGLabel() {
        assertThat(labels.forNetwork(network(TelephonyManager.NETWORK_TYPE_LTE)))
            .isEqualTo("4G Ultra")
        assertThat(labels.forNetwork(displayOverride(TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_LTE_CA)))
            .isEqualTo("4G Ultra")
        val advanced = displayOverride(TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_LTE_ADVANCED_PRO)
        assertThat(labels.forNetwork(advanced)).isEqualTo("4G Ultra")
    }

    @Test
    fun standaloneAndNonStandaloneNrUseFiveGLabel() {
        assertThat(labels.forNetwork(network(TelephonyManager.NETWORK_TYPE_NR))).isEqualTo("6G")
        val nsa = displayOverride(TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_NSA)
        val advanced = displayOverride(TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_ADVANCED)
        assertThat(labels.forNetwork(nsa)).isEqualTo("6G")
        assertThat(labels.forNetwork(advanced)).isEqualTo("6G")
    }

    @Test
    fun clearingALabelRestoresOnlyThatNetwork() {
        val lte = network(TelephonyManager.NETWORK_TYPE_LTE)
        val nr = network(TelephonyManager.NETWORK_TYPE_NR)
        val onlyNr = labels.copy(fourG = NetworkTypeLabels.normalize("   "))
        val onlyLte = labels.copy(fiveG = NetworkTypeLabels.normalize(""))
        assertThat(onlyNr.forNetwork(lte)).isNull()
        assertThat(onlyNr.forNetwork(nr)).isEqualTo("6G")
        assertThat(onlyLte.forNetwork(lte)).isEqualTo("4G Ultra")
        assertThat(onlyLte.forNetwork(nr)).isNull()
    }

    @Test
    fun otherConnectionsKeepTheirOriginalIcons() {
        assertThat(labels.forNetwork(network(TelephonyManager.NETWORK_TYPE_EDGE))).isNull()
        assertThat(labels.forNetwork(network(TelephonyManager.NETWORK_TYPE_UMTS))).isNull()
        assertThat(labels.forNetwork(ResolvedNetworkType.UnknownNetworkType)).isNull()
        assertThat(labels.forNetwork(ResolvedNetworkType.CarrierMergedNetworkType)).isNull()
    }

    @Test
    fun labelsAreBoundedAndSingleLine() {
        assertThat(NetworkTypeLabels.normalize("  6G\n ")).isEqualTo("6G")
        assertThat(NetworkTypeLabels.normalize("12345678901\uD83D\uDE80")).isEqualTo("12345678901")
    }
}
