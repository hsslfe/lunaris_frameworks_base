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

package com.android.systemui.qs.panels.ui.viewmodel

import android.content.Context
import android.content.res.Configuration
import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.util.fastMap
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListUpdateCallback
import com.android.internal.logging.UiEventLogger
import com.android.systemui.common.ui.domain.interactor.ConfigurationInteractor
import com.android.systemui.common.shared.model.ContentDescription
import com.android.systemui.common.shared.model.Icon
import com.android.systemui.common.shared.model.Text
import com.android.systemui.qs.shared.model.TileCategory
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.dagger.qualifiers.Background
import com.android.systemui.qs.QSEditEvent
import com.android.systemui.qs.panels.domain.interactor.EditTilesListInteractor
import com.android.systemui.qs.panels.domain.interactor.GridLayoutTypeInteractor
import com.android.systemui.qs.panels.domain.interactor.TilesAvailabilityInteractor
import com.android.systemui.qs.panels.domain.model.EditTilesModel
import com.android.systemui.qs.panels.shared.model.GridLayoutType
import com.android.systemui.qs.panels.ui.compose.GridLayout
import com.android.systemui.qs.pipeline.domain.interactor.CurrentTilesInteractor
import com.android.systemui.qs.pipeline.domain.interactor.CurrentTilesInteractor.Companion.POSITION_AT_END
import com.android.systemui.qs.pipeline.domain.interactor.MinimumTilesInteractor
import com.android.systemui.qs.pipeline.shared.TileSpec
import com.android.systemui.qs.pipeline.shared.metricSpec
import com.android.systemui.shade.ShadeDisplayAware
import com.android.systemui.util.kotlin.emitOnStart
import javax.inject.Inject
import javax.inject.Named
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

@OptIn(ExperimentalCoroutinesApi::class)
@SysUISingleton
class EditModeViewModel
@Inject
constructor(
    private val editTilesListInteractor: EditTilesListInteractor,
    private val currentTilesInteractor: CurrentTilesInteractor,
    private val tilesAvailabilityInteractor: TilesAvailabilityInteractor,
    private val minTilesInteractor: MinimumTilesInteractor,
    private val uiEventLogger: UiEventLogger,
    @ShadeDisplayAware private val configurationInteractor: ConfigurationInteractor,
    @ShadeDisplayAware private val context: Context,
    @Named("Default") private val defaultGridLayout: GridLayout,
    @Application private val applicationScope: CoroutineScope,
    @Background private val bgDispatcher: CoroutineDispatcher,
    gridLayoutTypeInteractor: GridLayoutTypeInteractor,
    gridLayoutMap: Map<GridLayoutType, @JvmSuppressWildcards GridLayout>,
) {
    private val _isEditing = MutableStateFlow(false)

    /**
     * Whether we should be editing right now. Use [startEditing] and [stopEditing] to change this.
     */
    val isEditing = _isEditing.asStateFlow()

    private val _isPanelSettingsOpen = MutableStateFlow(false)
    // A direct Panel Settings session does not need the tile catalog. Once the
    // editor has been visited, retain the catalog while switching between pages.
    private val tileEditorRequested = MutableStateFlow(false)

    /**
     * A single editor catalog for the visible, fully expanded Modular QS session.
     * The caller owns collection and cancels it as soon as QS closes. Repeated
     * Edit presses reuse the prepared data; app/user/config changes invalidate it.
     */
    fun modularTiles(
        elapsedRealtime: () -> Long = SystemClock::elapsedRealtime,
    ): Flow<List<EditTileViewModel>?> = flow {
        var lastPreparedAt: Long? = null
        var revision = 0L
        val editorRequested = combine(isEditing, tileEditorRequested) { editing, requested ->
            editing && requested
        }.distinctUntilChanged()
        val request = combine(isEditing, tileEditorRequested) { editing, requested ->
            Pair(editing, requested)
        }.distinctUntilChanged().map { (editing, requested) ->
            if (editing && requested &&
                lastPreparedAt?.let { elapsedRealtime() - it >= 5_000L } == true
            ) {
                revision++
            }
            (!editing || requested) to revision
        }.distinctUntilChanged()
        val identity = combine(
            currentTilesInteractor.userAndTiles
                .map { it.userId to it.installedComponents }
                .distinctUntilChanged(),
            configurationInteractor.onAnyConfigurationChange.emitOnStart()
                .map { Configuration(context.resources.configuration) }
                .distinctUntilChanged(),
        ) { apps, configuration -> apps to configuration }
        emitAll(
            combine(identity, request, currentTilesInteractor.userId) { key, requested, user ->
                Triple(key, requested, user)
            }.distinctUntilChanged().flatMapLatest { (key, requested, user) ->
                flow<List<EditTileViewModel>?> {
                    emit(null)
                    lastPreparedAt = null
                    if (!requested.first || key.first.first != user) return@flow

                    // Start once the QS entrance settles, or immediately on Edit.
                    if (!isEditing.value) {
                        withTimeoutOrNull(150L) { editorRequested.first { it } }
                    }
                    val cache = TilesAvailabilityInteractor.LegacyProbeCache()
                    val prepared = if (isEditing.value && tileEditorRequested.value) {
                        loadCatalog(cache)
                    } else {
                        // A speculative catalog read is bounded. A user request
                        // can finish the remaining work using the completed probes.
                        try {
                            withTimeoutOrNull(1_500L) { loadCatalog(cache) }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: RuntimeException) {
                            Log.w("EditModeViewModel", "QS editor warm-up failed", failure)
                            null
                        }
                    }
                    val catalog = prepared ?: run {
                        editorRequested.first { it }
                        loadCatalog(cache)
                    }
                    lastPreparedAt = elapsedRealtime()
                    emitAll(observeCatalog(catalog))
                }
            },
        )
    }

    /**
     * Immediate, read-only editor preview from the tiles that already exist.
     * Never instantiate a tile or wait for package discovery here. The full
     * catalog is still queried separately, and is required before editing.
     */
    fun currentTilePreview(): List<EditTileViewModel> {
        val stock = editTilesListInteractor.getStockTileData().associateBy { it.tileSpec }
        val current = currentTilesInteractor.currentTiles.value
        return current.map { model ->
            val data = stock[model.spec]
            val state = model.tile.state
            val label = state.label?.toString()?.takeIf { it.isNotBlank() } ?: model.spec.spec
            val description = ContentDescription.Loaded(label)
            val icon = data?.icon ?: run {
                val drawable = try {
                    (state.icon ?: state.iconSupplier?.get())?.getDrawable(context)
                } catch (_: RuntimeException) {
                    null
                }
                if (drawable != null) Icon.Loaded(drawable, description)
                else Icon.Resource(android.R.drawable.star_on, description)
            }
            UnloadedEditTileViewModel(
                tileSpec = model.spec,
                icon = icon,
                label = data?.label ?: Text.Loaded(label),
                appName = null,
                appIcon = null,
                isCurrent = true,
                isDualTarget = state.handlesSecondaryClick,
                availableEditActions = emptySet(),
                category = data?.category ?: TileCategory.UNKNOWN,
            ).load(context)
        }
    }

    /** Retained during the editor's exit animation and reset when a new session starts. */
    val isPanelSettingsOpen = _isPanelSettingsOpen.asStateFlow()

    val gridLayout: StateFlow<GridLayout> =
        gridLayoutTypeInteractor.layout
            .map { gridLayoutMap[it] ?: defaultGridLayout }
            .stateIn(applicationScope, SharingStarted.WhileSubscribed(), defaultGridLayout)

    /**
     * Flow of view models for each tile that should be visible in edit mode (or empty flow when not
     * editing).
     *
     * Guarantees of the data:
     * * The data for the tiles is fetched once whenever [isEditing] goes from `false` to `true`.
     *   This prevents icons/labels changing while in edit mode.
     * * It tracks the current tiles as they are added/removed/moved by the user.
     * * The tiles that are current will be in the same relative order as the user sees them in
     *   Quick Settings.
     * * The tiles that are not current will preserve their relative order even when the current
     *   tiles change.
     * * Tiles that are not available will be filtered out. None of them can be current (as they
     *   cannot be created), and they won't be able to be added.
     */
    val tiles: Flow<List<EditTileViewModel>> =
        combine(isEditing, tileEditorRequested) { editing, requested -> editing && requested }
            .distinctUntilChanged()
            .flatMapLatest { editing ->
                if (editing) observeCatalog(loadCatalog(null)) else emptyFlow()
            }
            .distinctUntilChanged()

    private data class EditorCatalog(
        val data: EditTilesModel,
        val unavailable: Set<TileSpec>,
    )

    private suspend fun loadCatalog(
        cache: TilesAvailabilityInteractor.LegacyProbeCache?,
    ): EditorCatalog {
        val data = editTilesListInteractor.getTilesToEdit()
        val unavailable = tilesAvailabilityInteractor.getUnavailableTiles(
            data.stockTiles.map { it.tileSpec }.minus(currentTilesInteractor.currentTilesSpecs.toSet()),
            cache,
        )
        return EditorCatalog(data, unavailable)
    }

    private fun observeCatalog(catalog: EditorCatalog): Flow<List<EditTileViewModel>> {
        val editTilesData = catalog.data
        val unavailable = catalog.unavailable
        // Tiles already instantiated successfully during this session must remain
        // available to re-add when removed, just like the original current tiles.
        val knownCurrent = mutableSetOf<TileSpec>()
        return currentTilesInteractor.currentTiles
            .map { tiles ->
                val currentSpecs = tiles.map { it.spec }
                knownCurrent.addAll(currentSpecs)
                val dualTargetSpecs =
                    tiles
                        .filter { it.tile.state.handlesSecondaryClick }
                        .map { it.spec }
                        .toSet()
                val canRemoveTiles = currentSpecs.size > minTilesInteractor.minNumberOfTiles
                val allTiles = editTilesData.stockTiles + editTilesData.customTiles
                val allTilesMap = allTiles.associateBy { it.tileSpec }
                val currentTiles = currentSpecs.mapNotNull { allTilesMap[it] }
                val nonCurrentTiles = allTiles.filter { it.tileSpec !in currentSpecs }

                (currentTiles + nonCurrentTiles)
                    .filter { it.tileSpec in knownCurrent || it.tileSpec !in unavailable }
                    .map {
                        val current = it.tileSpec in currentSpecs
                        val isDualTarget = current && it.tileSpec in dualTargetSpecs
                        val availableActions = buildSet {
                            if (current) {
                                add(AvailableEditActions.MOVE)
                                if (canRemoveTiles) {
                                    add(AvailableEditActions.REMOVE)
                                }
                            } else {
                                add(AvailableEditActions.ADD)
                            }
                        }
                        UnloadedEditTileViewModel(
                            it.tileSpec,
                            it.icon,
                            it.label,
                            it.appName,
                            it.appIcon,
                            current,
                            isDualTarget,
                            availableActions,
                            it.category,
                        )
                    }
            }
            .combine(configurationInteractor.onAnyConfigurationChange.emitOnStart()) {
                tiles,
                _ ->
                // Only immutable label/model preparation can run off main.
                withContext(bgDispatcher) { tiles.fastMap { it.load(context) } }
            }
            .distinctUntilChanged()
    }

    /** @see isEditing */
    fun startEditing() {
        startEditing(openPanelSettings = false)
    }

    fun startEditing(openPanelSettings: Boolean) {
        if (!isEditing.value) {
            tileEditorRequested.value = !openPanelSettings
            _isPanelSettingsOpen.value = openPanelSettings
            uiEventLogger.log(QSEditEvent.QS_EDIT_OPEN)
        }
        _isEditing.value = true
    }

    fun setPanelSettingsOpen(open: Boolean) {
        if (isEditing.value) {
            if (!open) tileEditorRequested.value = true
            _isPanelSettingsOpen.value = open
        }
    }

    /** @see isEditing */
    fun stopEditing() {
        if (isEditing.value) {
            uiEventLogger.log(QSEditEvent.QS_EDIT_CLOSED)
        }
        _isEditing.value = false
    }

    /**
     * Immediately adds [tileSpec] to the current tiles at [position]. If the [tileSpec] was already
     * present, it will be moved to the new position.
     */
    fun addTile(tileSpec: TileSpec, position: Int = POSITION_AT_END) {
        val specs = currentTilesInteractor.currentTilesSpecs.toMutableList()
        val currentPosition = specs.indexOf(tileSpec)
        val moved = currentPosition != -1

        if (currentPosition != -1) {
            // No operation needed if the element is already in the list at the right position
            if (currentPosition == position) {
                return
            }
            // Removing tile if it's present at a different position to insert it at the new index.
            specs.removeAt(currentPosition)
        }

        if (position >= 0 && position < specs.size) {
            specs.add(position, tileSpec)
        } else {
            specs.add(tileSpec)
        }
        uiEventLogger.logWithPosition(
            if (moved) QSEditEvent.QS_EDIT_MOVE else QSEditEvent.QS_EDIT_ADD,
            /* uid= */ 0,
            /* packageName= */ tileSpec.metricSpec,
            if (moved && position == POSITION_AT_END) specs.size - 1 else position,
        )

        // Setting the new tiles as one operation to avoid UI jank with tiles disappearing and
        // reappearing
        currentTilesInteractor.setTiles(specs)
    }

    /** Immediately removes [tileSpec] from the current tiles. */
    fun removeTile(tileSpec: TileSpec) {
        uiEventLogger.log(
            QSEditEvent.QS_EDIT_REMOVE,
            /* uid= */ 0,
            /* packageName= */ tileSpec.metricSpec,
        )
        currentTilesInteractor.removeTiles(listOf(tileSpec))
    }

    fun setTiles(tileSpecs: List<TileSpec>) {
        val currentTiles = currentTilesInteractor.currentTilesSpecs
        currentTilesInteractor.setTiles(tileSpecs)
        applicationScope.launch(bgDispatcher) {
            calculateDiffsAndEmitUiEvents(currentTiles, tileSpecs)
        }
    }

    fun addTiles(tileSpecs: List<TileSpec>) {
        setTiles((currentTilesInteractor.currentTilesSpecs + tileSpecs).distinct())
    }

    private fun calculateDiffsAndEmitUiEvents(
        currentTiles: List<TileSpec>,
        newTiles: List<TileSpec>,
    ) {
        val listDiff = DiffUtil.calculateDiff(DiffCallback(currentTiles, newTiles))
        listDiff.dispatchUpdatesTo(
            object : ListUpdateCallback {
                override fun onInserted(position: Int, count: Int) {
                    newTiles.getOrNull(position)?.let {
                        uiEventLogger.logWithPosition(
                            QSEditEvent.QS_EDIT_ADD,
                            /* uid= */ 0,
                            /* packageName= */ it.metricSpec,
                            position,
                        )
                    }
                }

                override fun onRemoved(position: Int, count: Int) {
                    currentTiles.getOrNull(position)?.let {
                        uiEventLogger.log(QSEditEvent.QS_EDIT_REMOVE, 0, it.metricSpec)
                    }
                }

                override fun onMoved(fromPosition: Int, toPosition: Int) {
                    currentTiles.getOrNull(fromPosition)?.let {
                        uiEventLogger.logWithPosition(
                            QSEditEvent.QS_EDIT_MOVE,
                            /* uid= */ 0,
                            /* packageName= */ it.metricSpec,
                            toPosition,
                        )
                    }
                }

                override fun onChanged(position: Int, count: Int, payload: Any?) {}
            }
        )
    }
}

private class DiffCallback(
    private val currentList: List<TileSpec>,
    private val newList: List<TileSpec>,
) : DiffUtil.Callback() {
    override fun getOldListSize(): Int {
        return currentList.size
    }

    override fun getNewListSize(): Int {
        return newList.size
    }

    override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
        return currentList[oldItemPosition] == newList[newItemPosition]
    }

    override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
        return areItemsTheSame(oldItemPosition, newItemPosition)
    }
}
