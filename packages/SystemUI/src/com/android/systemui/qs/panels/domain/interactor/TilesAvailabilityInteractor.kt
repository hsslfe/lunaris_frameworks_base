/*
 * Copyright (C) 2024 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.systemui.qs.panels.domain.interactor

import android.os.SystemClock
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Main
import com.android.systemui.plugins.qs.QSFactory
import com.android.systemui.qs.pipeline.shared.QSPipelineFlagsRepository
import com.android.systemui.qs.pipeline.shared.TileSpec
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import javax.inject.Inject

/**
 * Given a list of tiles, it determines which of those are unavailable.
 */
@SysUISingleton
class TilesAvailabilityInteractor
@Inject
constructor(
        private val newTilesAvailabilityInteractor: NewTilesAvailabilityInteractor,
        private val qsFactoryImpl: QSFactory,
        private val qsPipelineFlagsRepository: QSPipelineFlagsRepository,
        @Main private val mainDispatcher: CoroutineDispatcher,
){
    /**
     * Checks a list of tiles and returns which are unavailable. If there's no availability
     * interactor (or the new tiles flag is off), it will construct an instance of the tile to check
     * its availability and destroy it. Because of this it's recommended to call this method
     * sparingly.
     */
    suspend fun getUnavailableTiles(
        platformTilesToCheck: Iterable<TileSpec>,
        probeCache: LegacyProbeCache? = null,
    ): Set<TileSpec> {
        check(platformTilesToCheck.all { it is TileSpec.PlatformTileSpec })
        val newTilesAvailability = if (qsPipelineFlagsRepository.tilesEnabled) {
            newTilesAvailabilityInteractor.newTilesAvailable.first()
        } else {
            emptyMap()
        }
        val legacySpecs = platformTilesToCheck.minus(newTilesAvailability.keys)
        val unavailable = withContext(mainDispatcher) {
            buildSet {
                for (spec in legacySpecs) {
                    val available = probeCache?.get(spec) ?: run {
                        // A legacy tile constructor may register a Lifecycle observer.
                        // Keep creation and destruction on main, but allow frames to
                        // be processed between individual speculative/editor probes.
                        if (probeCache != null) delay(16L)
                        probeCache?.get(spec) ?: probeLegacyTile(spec).also {
                            probeCache?.put(spec, it)
                        }
                    }
                    if (!available) add(spec)
                }
            }
        }
        return unavailable + newTilesAvailability.filterNot { it.value }.keys
    }

    private fun probeLegacyTile(spec: TileSpec): Boolean {
        val tile = qsFactoryImpl.createTile(spec.spec) ?: return false
        return try {
            tile.isAvailable
        } finally {
            tile.destroy()
        }
    }

    /**
     * Short-lived, main-thread-confined availability snapshot. Never retains tile
     * objects or starts a worker. New-pipeline availability is always read live.
     */
    class LegacyProbeCache(private val elapsedRealtime: () -> Long = SystemClock::elapsedRealtime) {
        private data class Result(val available: Boolean, val checkedAt: Long)
        private val results = mutableMapOf<TileSpec, Result>()

        internal fun get(spec: TileSpec): Boolean? =
            results[spec]?.takeIf {
                elapsedRealtime() - it.checkedAt < 5_000L
            }?.available

        internal fun put(spec: TileSpec, available: Boolean) {
            results[spec] = Result(available, elapsedRealtime())
        }
    }
}
