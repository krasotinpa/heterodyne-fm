package fm.heterodyne.app

import android.os.Handler
import android.os.CancellationSignal
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import fm.heterodyne.ui.contract.*
import fm.heterodyne.app.stations.Change
import fm.heterodyne.app.stations.ChangeError
import fm.heterodyne.app.module.Band
import fm.heterodyne.app.module.TuneTarget
import fm.heterodyne.app.stations.AssetsCatalogReader
import fm.heterodyne.app.stations.AtomicStationsFile
import fm.heterodyne.app.stations.Catalog
import fm.heterodyne.app.stations.CatalogSet
import fm.heterodyne.app.stations.CatalogSizeExceeded
import fm.heterodyne.app.stations.IncompatibleCatalogZip
import fm.heterodyne.app.stations.FullCatalogRelease
import fm.heterodyne.app.stations.UnknownCatalogArea
import fm.heterodyne.app.stations.Region
import fm.heterodyne.app.stations.CatalogStore
import fm.heterodyne.app.stations.LoadStatus
import fm.heterodyne.app.stations.SessionStation
import fm.heterodyne.app.stations.StationsFile
import fm.heterodyne.app.stations.StationsRepository
import fm.heterodyne.app.stations.StationsState
import fm.heterodyne.app.stations.initialSelections
import java.io.File
import java.util.concurrent.Executor
import java.util.concurrent.Executors

private class ZipReadFailed(cause: Exception) : Exception(cause)

data class StationsScreenState(
    val state: StationsState? = null,
    val directory: CatalogSet? = null,
    val catalog: Catalog? = null,
    val regionIndex: RegionIndex = RegionIndex(emptyList()),
    val recovered: Boolean = false,
    val error: String? = null,
    val nameError: String? = null,
    val frequencyError: String? = null,
    val editIssue: EditIssue? = null,
    val dataIssue: DataIssue? = null,
    val update: CatalogUpdate = CatalogUpdate.Idle,
    val catalogUpdateBusy: Boolean = false,
    val catalogUpdateResult: String? = null,
    val regionSaveFailedId: String? = null,
) {
    val regions get() = regionIndex.cities
}

internal fun sortedRegions(directory: CatalogSet, state: StationsState): List<RegionView> {
    val obsolete = (state.regions.keys - directory.regions.keys).map { Region(it, state.regionNames[it] ?: it, state.regionAreaNames[it]) }
    val cities = directory.regions.values + obsolete
    val russian = java.text.Collator.getInstance(java.util.Locale.forLanguageTag("ru")) as java.text.RuleBasedCollator
    val order = java.text.RuleBasedCollator(russian.rules + "& е , Е < ё , Ё").apply {
        strength = java.text.Collator.SECONDARY
    }
    val keys = mutableMapOf<String, java.text.CollationKey>()
    fun key(text: String) = keys.getOrPut(text) { order.getCollationKey(text) }
    return cities.sortedWith(compareBy({ key(it.areaName.orEmpty()) }, { key(it.name) }, { it.id })).map { city ->
        val stationCount = directory.stationCounts[city.id]
        RegionView(city.id, city.name, city.id !in directory.regions, city.areaName, stationCount)
    }.readOnly()
}

internal fun androidCatalogStore(context: android.content.Context) = CatalogStore(File(context.filesDir, "catalog"),
    AssetsCatalogReader { context.assets.open("catalogs/$it") }, areaLabel = { id ->
        val key = "catalog_area_" + id.replace('-', '_')
        context.resources.getIdentifier(key, "string", context.packageName).takeIf { it != 0 }?.let(context::getString)
    })

/** Owns the repository and its single storage queue for this process. */
class StationsSession(
    private val context: android.content.Context,
    private val main: Handler,
    private val storage: Executor = Executors.newSingleThreadExecutor(),
    file: StationsFile = AtomicStationsFile(File(context.filesDir, "stations.json")),
    private val network: Executor = Executors.newSingleThreadExecutor(),
    private val onlineCatalog: () -> fm.heterodyne.app.stations.CatalogReader = { fm.heterodyne.app.stations.HttpsCatalogReader() },
    private val catalogStore: CatalogStore = androidCatalogStore(context),
    private val sharedFiles: Executor = Dispatchers.IO.asExecutor(),
) {
    private val repository = StationsRepository(file)
    // Storage writes immutable snapshots. The receiver worker can validate a station reference.
    @Volatile private var current = StationsScreenState()
    private var pendingLastPlayed: Boolean? = null
    internal var changed: () -> Unit = {}
    internal var captureAccess: (Boolean) -> (() -> Boolean) = { { true } }
    private var editIssueAccess: () -> Boolean = { true }
    private fun edit(parkedOnly: Boolean = true, task: (() -> Boolean) -> Unit) {
        val valid = captureAccess(parkedOnly)
        storage.execute { if (valid()) task(valid) }
    }
    var screen = StationsScreenState()
        private set
    val activeEntries get() = screen.state?.let { it.regionSelections(it.selectedRegion).active.entries }.orEmpty()

    internal fun stationAccess(action: RadioAction, frequency: Int): () -> Boolean {
        val region = screen.state?.selectedRegion
        val selection = screen.state?.regionSelections(region.orEmpty())?.active
        return {
            val latest = current
            when (action) {
                is RadioAction.SelectStation -> action.regionId == latest.state?.selectedRegion && when (val ref = action.ref) {
                    is StationRef.Selection -> latest.state.regionSelections(action.regionId).selections
                        .any { it.name == ref.selectionName && it.entries.any { station -> station.frequencyKhz == ref.frequencyKhz } }
                    is StationRef.Catalog -> latest.catalog?.stations
                        ?.any { it.id == ref.stationId && it.frequencyKhz == frequency } == true
                }
                is RadioAction.MoveInSelection -> region != null && latest.state?.selectedRegion == region &&
                    latest.state.regionSelections(region).active == selection
                else -> true
            }
        }
    }

    private val updateLock = Any()
    private var updateAllowed = false
    private var updateGeneration = 0L
    private var storageGeneration = 0L
    @Volatile private var updating = false
    internal val catalogBusy get() = updating
    private var sharedRead: CancellationSignal? = null
    private var pendingCatalog: FullCatalogRelease? = null
    internal val pendingCatalogId get() = synchronized(updateLock) { updateGeneration.takeIf { pendingCatalog != null } }
    private var download: fm.heterodyne.app.stations.CatalogReader? = null

    /** Вызывается при выходе из стоянки, начале движения и уходе Activity в фон. */
    fun allowCatalogUpdate(allowed: Boolean) = synchronized(updateLock) {
        if (updateAllowed == allowed) return@synchronized
        updateAllowed = allowed
        if (!allowed) {
            pendingCatalog = null
            sharedRead?.let { signal -> Dispatchers.IO.asExecutor().execute { signal.cancel() } }
            sharedRead = null
            download?.close()
            download = null
            updating = false
            startCatalogPhase(CatalogUpdate.Idle)
        }
    }

    internal fun dismissCatalogResult() = synchronized(updateLock) {
        if (screen.update is CatalogUpdate.ZipResult && !updating) startCatalogPhase(CatalogUpdate.Idle)
    }

    // Clear the previous offer immediately, even when storage still has old work to publish.
    private fun startCatalogPhase(progress: CatalogUpdate): Long {
        val generation = ++updateGeneration
        fun StationsScreenState.start() = copy(update = progress, catalogUpdateBusy = progress != CatalogUpdate.Idle,
            catalogUpdateResult = null)
        screen = screen.start()
        storage.execute {
            storageGeneration = generation
            current = current.start()
            publish()
        }
        return generation
    }

    fun updateCatalog() {
        val update = beginCatalogUpdate(CatalogUpdate.InProgress) ?: return
        network.execute {
            val result = runCatching {
                val reader = synchronized(updateLock) {
                    update.checkAccess()
                    onlineCatalog().also { download = it }
                }
                reader.use {
                    val revision = current.directory?.revision ?: catalogStore.active().revision
                    FullCatalogRelease.downloadIfNewer(it, revision, update::checkAccess)
                }
            }
            update.apply(result)
        }
    }

    internal fun checkCatalog(read: (CancellationSignal) -> ByteArray) {
        val signal = CancellationSignal()
        val update = synchronized(updateLock) {
            val operation = beginCatalogUpdate(CatalogUpdate.CheckingZip) ?: return
            sharedRead = signal
            operation
        }
        // A provider can ignore cancellation. Keep it off both the HTTPS and storage queues.
        sharedFiles.execute {
            update.apply(runCatching {
                update.checkAccess()
                val bytes = try {
                    read(signal)
                } catch (failure: CatalogSizeExceeded) {
                    throw failure
                } catch (failure: Exception) {
                    throw ZipReadFailed(failure)
                }
                update.checkAccess()
                catalogStore.preview(bytes)
            })
        }
    }

    internal fun confirmCatalog(requestId: Long) {
        val candidate = synchronized(updateLock) {
            if (requestId != updateGeneration) return
            pendingCatalog ?: return
        }
        beginCatalogUpdate(CatalogUpdate.InstallingZip, candidate)?.apply(Result.success(candidate))
    }

    internal fun restoreCatalog() {
        beginCatalogUpdate(CatalogUpdate.InProgress)?.restore()
    }

    private fun beginCatalogUpdate(progress: CatalogUpdate, confirmed: FullCatalogRelease? = null) = synchronized(updateLock) {
        if (!updateAllowed || updating && confirmed == null || confirmed !== pendingCatalog) return@synchronized null
        pendingCatalog = null
        updating = true
        CatalogOperation(progress, startCatalogPhase(progress))
    }

    private inner class CatalogOperation(val progress: CatalogUpdate, val generation: Long) {
        fun checkAccess() = synchronized(updateLock) { check(updateAllowed && generation == updateGeneration) }

        private fun commit(swap: () -> Unit) = synchronized(updateLock) {
            checkAccess()
            swap()
        }

        fun restore() = storage.execute {
            finish(runCatching {
                checkAccess()
                catalogStore.reset(::commit)
            })
        }

        fun apply(result: Result<FullCatalogRelease?>) = storage.execute {
            var preview: FullCatalogRelease? = null
            val outcome = runCatching {
                checkAccess()
                val candidate = result.getOrThrow()
                when {
                    candidate == null || candidate.pointer.revision <= catalogStore.revisionFloor(current.directory) -> null
                    progress == CatalogUpdate.CheckingZip -> {
                        preview = candidate
                        null
                    }
                    else -> catalogStore.install(candidate, current.directory, ::commit).getOrThrow()
                }
            }
            finish(outcome, preview)
        }

        private fun finish(outcome: Result<CatalogSet?>, preview: FullCatalogRelease? = null) {
            // A successful pointer swap commits the catalog even if its UI context just closed.
            val installed = outcome.getOrNull()
            val refresh = installed != null || outcome.isSuccess && (current.state == null || current.dataIssue == DataIssue.LoadFailed)
            if (refresh) {
                try {
                    showDirectory(installed ?: catalogStore.active())
                } catch (_: Exception) {
                    loadFailed()
                }
            }
            synchronized(updateLock) {
                if (!updateAllowed || generation != updateGeneration) {
                    if (refresh) publish()
                    return
                }
                download = null
                sharedRead = null
                if (preview != null) {
                    pendingCatalog = preview
                    current = current.copy(update = CatalogUpdate.ZipReady(generation, preview.pointer.revision))
                } else {
                    val failure = outcome.exceptionOrNull()
                    val result = when {
                        failure is UnknownCatalogArea -> CatalogUpdate.AppUpdateRequired
                        failure is ZipReadFailed -> CatalogUpdate.ZipFailure.Read
                        failure != null && progress == CatalogUpdate.InstallingZip -> CatalogUpdate.ZipFailure.Install
                        progress == CatalogUpdate.CheckingZip && failure is CatalogSizeExceeded -> CatalogUpdate.ZipFailure.TooLarge
                        progress == CatalogUpdate.CheckingZip && failure is IncompatibleCatalogZip -> CatalogUpdate.ZipFailure.Incompatible
                        outcome.isFailure -> CatalogUpdate.Failed
                        installed == null -> CatalogUpdate.NoUpdate
                        else -> CatalogUpdate.Updated(installed.revision)
                    }
                    val message = when (result) {
                        CatalogUpdate.AppUpdateRequired -> "Для новой территории обновите приложение"
                        CatalogUpdate.Failed, is CatalogUpdate.ZipFailure -> "Не удалось обновить Справочник"
                        CatalogUpdate.NoUpdate -> "Нет обновлений"
                        is CatalogUpdate.Updated -> "Справочник обновлён: Ревизия ${result.revision}"
                    }
                    updating = false
                    current = current.copy(catalogUpdateBusy = false, catalogUpdateResult = message,
                        update = if (progress is CatalogUpdate.Shared) CatalogUpdate.ZipResult(result) else result)
                }
                publish()
            }
        }
    }

    fun activateSelection(name: String, regionId: String? = null) {
        edit(parkedOnly = false) {
            val state = current.state ?: return@edit
            if (regionId != null && regionId != state.selectedRegion) return@edit
            // Молчаливый выход при NOT_FOUND: в Режиме движения Подборки не правят, значит случай недостижим.
            // В Режиме стоянки это гонка быстрых нажатий («Удалить», сразу «Сделать активной»); экран уже обновился.
            val id = state.selectedRegion ?: return@edit
            val region = state.regionSelections(id).activate(name).value ?: return@edit
            save(state.copy(regions = state.regions + (id to region)))
        }
    }

    fun clearNameError() {
        edit {
            if (current.editIssue == null && current.nameError == null && current.frequencyError == null) return@edit
            current = current.copy(nameError = null, frequencyError = null, editIssue = null, error = current.error.takeIf { current.dataIssue != null })
            publish()
        }
    }

    fun createSelection(regionId: String, name: String) = changeRegion(regionId) { it.createSelection(name) }
    fun renameSelection(regionId: String, name: String, newName: String) = changeRegion(regionId) { it.rename(name, newName) }

    // A previous queued edit may alter the list after the user confirmed the displayed snapshot.
    private fun publishedSelection(regionId: String, name: String) =
        screen.state?.regionSelections(regionId)?.selections?.firstOrNull { it.name == name }

    fun deleteSelection(regionId: String, name: String) {
        val expected = publishedSelection(regionId, name)
        changeRegion(regionId) { region ->
            if (expected != null && expected in region.selections) region.delete(name)
            else Change(error = ChangeError.NOT_FOUND)
        }
    }

    fun addStation(regionId: String, name: String, entry: fm.heterodyne.app.stations.StationEntry) = changeSelection(regionId, name) {
        val trimmed = entry.name?.trim().orEmpty()
        when {
            entry.catalogId != null && current.catalog?.stations?.none {
                it.id == entry.catalogId && it.frequencyKhz == entry.frequencyKhz
            } != false -> fm.heterodyne.app.stations.Change(error = ChangeError.NOT_FOUND)
            trimmed.isEmpty() || trimmed.length > 32 -> fm.heterodyne.app.stations.Change(error = fm.heterodyne.app.stations.ChangeError.INVALID_NAME)
            !fm.heterodyne.app.module.isSelectableFrequency(Band.FM, entry.frequencyKhz) ->
                fm.heterodyne.app.stations.Change(error = fm.heterodyne.app.stations.ChangeError.INVALID_FREQUENCY)
            else -> it.add(entry.copy(name = trimmed))
        }
    }
    fun editStation(regionId: String, name: String, entry: fm.heterodyne.app.stations.StationEntry, newName: String) =
        changeSelection(regionId, name) { it.editStation(entry, newName) }
    fun removeStation(regionId: String, name: String, entry: fm.heterodyne.app.stations.StationEntry) {
        val expected = publishedSelection(regionId, name)
        changeSelection(regionId, name) { selection ->
            if (selection == expected) selection.remove(entry) else Change(error = ChangeError.NOT_FOUND)
        }
    }

    fun moveStation(regionId: String, name: String, frequencyKhz: Int, neighborFrequencyKhz: Int, afterNeighbor: Boolean) =
        changeSelection(regionId, name) { selection ->
            val from = selection.entries.indexOfFirst { it.frequencyKhz == frequencyKhz }
            val neighbor = selection.entries.indexOfFirst { it.frequencyKhz == neighborFrequencyKhz }
            if (from < 0 || neighbor < 0) return@changeSelection Change(error = ChangeError.NOT_FOUND)
            if (from == neighbor) return@changeSelection Change()

            val neighborAfterRemoval = if (from < neighbor) neighbor - 1 else neighbor
            val to = if (afterNeighbor) neighborAfterRemoval + 1 else neighborAfterRemoval
            if (from == to) Change() else selection.move(from, to)
        }

    private fun changeSelection(regionId: String, name: String, change: (fm.heterodyne.app.stations.StationSelection) -> fm.heterodyne.app.stations.Change<fm.heterodyne.app.stations.StationSelection>) =
        changeRegion(regionId, station = true) { region ->
            val selection = region.selections.firstOrNull { it.name == name }
            val result = selection?.let(change)
            fm.heterodyne.app.stations.Change(result?.value?.let { updated ->
                fm.heterodyne.app.stations.RegionSelections.restore(region.selections.map {
                    if (it.name == name) updated else it
                }, region.activeName)
            }, result?.error ?: if (selection == null) fm.heterodyne.app.stations.ChangeError.NOT_FOUND else null)
        }

    private fun changeRegion(regionId: String, station: Boolean = false, change: (fm.heterodyne.app.stations.RegionSelections) -> fm.heterodyne.app.stations.Change<fm.heterodyne.app.stations.RegionSelections>) {
        edit { valid ->
            // Молчаливые выходы, сообщения пользователю нет:
            // 1. state == null бывает только при загрузке; экран показывает «Загрузка…», кнопок правки нет.
            // 2. Устаревший Регион — гонка двух быстрых нажатий в Режиме стоянки; экран уже показывает новый Регион,
            //    и сообщение лишь запутало бы пользователя.
            val state = current.state ?: return@edit
            if (regionId != state.selectedRegion) return@edit
            val result = change(state.regionSelections(regionId))
            val region = result.value
            if (region != null) save(state.copy(regions = state.regions + (regionId to region)))
            else if (result.error == null) {
                // A successful no-op can clear stale edit feedback without rewriting the file.
                if (current.editIssue != null) {
                    current = current.withoutEditIssue()
                    publish()
                }
            } else {
                editIssueAccess = valid
                val form = current.copy(nameError = null, frequencyError = null,
                    error = current.error.takeIf { current.dataIssue != null })
                current = when (result.error) {
                    ChangeError.INVALID_NAME -> form.copy(editIssue = EditIssue.InvalidName,
                        nameError = if (station) "Введите имя Станции: от 1 до 32 символов" else "Введите имя Подборки")
                    ChangeError.INVALID_FREQUENCY -> form.copy(editIssue = EditIssue.InvalidFrequency,
                        frequencyError = "Введите FM-частоту 87,5–108,0 МГц с шагом 0,1")
                    ChangeError.DUPLICATE_NAME -> form.copy(editIssue = EditIssue.DuplicateName,
                        nameError = "Подборка с таким именем уже есть")
                    ChangeError.DUPLICATE_FREQUENCY -> form.copy(editIssue = EditIssue.DuplicateFrequency,
                        frequencyError = "Частота уже есть в Подборке")
                    ChangeError.LAST_SELECTION -> form.copy(editIssue = EditIssue.LastSelection,
                        error = "Нельзя удалить последнюю Подборку")
                    else -> form.copy(editIssue = EditIssue.NotFound, error = "Подборка или Станция не найдены")
                }
                publish()
            }
        }
    }

    private fun StationsState.withAvailableSelection(directory: CatalogSet): StationsState =
        if (selectedRegion == null || selectedRegion in directory.regions || selectedRegion in regions) this
        else copy(selectedRegion = null)

    private fun showDirectory(directory: CatalogSet) {
        val loaded = repository.load()
        val state = loaded.state.withAvailableSelection(directory)
        current = current.copy(state = state, directory = directory, catalog = directory.catalog(state.selectedRegion),
            regionIndex = RegionIndex(sortedRegions(directory, state)), recovered = loaded.status == LoadStatus.RECOVERED,
            dataIssue = null, regionSaveFailedId = null, error = null)
        if (loaded.status == LoadStatus.MISSING) {
            val seeds = listOfNotNull(directory.catalog("moskva"), directory.catalog("yaroslavl"))
            save(initialSelections(loaded.copy(state = state), seeds), force = true)
        } else if (loaded.status == LoadStatus.LOADED) save(state, force = state != loaded.state)
    }

    private fun loadFailed() {
        current = current.copy(dataIssue = DataIssue.LoadFailed, regionSaveFailedId = null, error = "Не удалось прочитать Справочники")
    }

    fun load(loaded: (TuneTarget?) -> Unit) {
        storage.execute {
            try {
                showDirectory(catalogStore.active())
            } catch (_: Exception) {
                loadFailed()
            }
            publish()
            val station = current.state?.lastStation
            loaded(station?.let { TuneTarget(Band.FM, it.frequencyKhz) })
        }
    }

    internal fun lastFmKhz(): Int? = current.state?.lastStation?.frequencyKhz

    /** Serialize with Stop and station saves; reopening must not use the process's original flag. */
    fun readLaunchStation(ready: (TuneTarget?) -> Unit) {
        storage.execute {
            val saved = repository.load()
            val station = saved.state.lastStation?.takeIf {
                current.state != null && pendingLastPlayed == null &&
                    saved.status == LoadStatus.LOADED && saved.state.lastPlayed
            }
            ready(station?.let { TuneTarget(Band.FM, it.frequencyKhz) })
        }
    }

    fun rememberStation(band: Band, frequency: Int, valid: () -> Boolean = { true }, saved: () -> Unit) {
        storage.execute {
            val state = current.state ?: return@execute
            if (!valid() || !fm.heterodyne.app.module.isSelectableFrequency(band, frequency)) return@execute
            val station = SessionStation(frequency)
            if (save(state.copy(lastStation = station))) saved()
        }
    }

    fun setLastPlayed(value: Boolean) {
        storage.execute {
            val state = current.state ?: return@execute
            pendingLastPlayed = value
            save(state)
        }
    }

    fun selectRegion(id: String) {
        val revision = screen.directory?.revision
        edit { valid ->
            if (revision != null && revision != current.directory?.revision) return@edit
            val state = current.state ?: return@edit
            if (current.directory?.regions?.containsKey(id) != true && id !in state.regions) return@edit // устаревшее действие UI отбрасывается молча, как в changeRegion
            save(state.selectCity(id), regionIdAttempted = id, valid = valid)
        }
    }

    fun deleteObsoleteRegion(id: String) {
        edit { valid ->
            val state = current.state ?: return@edit
            if (id !in state.regions || current.directory?.regions?.containsKey(id) == true) return@edit
            val selected = state.selectedRegion?.takeUnless { it == id }
            save(state.copy(selectedRegion = selected, regions = state.regions - id, regionNames = state.regionNames - id,
                regionAreaNames = state.regionAreaNames - id, cityVisits = state.cityVisits.filterNot { it.id == id }), valid = valid)
        }
    }

    private fun save(state: StationsState, force: Boolean = false, regionIdAttempted: String? = null,
                     valid: () -> Boolean = { true }): Boolean {
        val directory = current.directory ?: return false
        val known = state.regions.keys.mapNotNull(directory.regions::get)
        val named = state.copy(regionNames = state.regionNames + known.associate { it.id to it.name },
            regionAreaNames = state.regionAreaNames + known.mapNotNull { city -> city.areaName?.let { city.id to it } })
        val next = pendingLastPlayed?.let { named.copy(lastPlayed = it) } ?: named
        if (!force && pendingLastPlayed == null && next == current.state && !current.recovered && current.error == null && current.nameError == null && current.frequencyError == null) return true
        val selected = try {
            if (next.selectedRegion == current.state?.selectedRegion) current.catalog else directory.catalog(next.selectedRegion)
        } catch (_: Exception) {
            if (!valid()) return false
            loadFailed()
            publish()
            return false
        }
        val obsolete = next.regions.keys - directory.regions.keys
        val index = if (obsolete == current.state?.regions.orEmpty().keys - directory.regions.keys) current.regionIndex
            else RegionIndex(sortedRegions(directory, next))
        if (!valid()) return false
        val saved = repository.save(next)
        if (saved) pendingLastPlayed = null
        current = if (saved) current.copy(state = next, catalog = selected, regionIndex = index, dataIssue = null, regionSaveFailedId = null, editIssue = null, error = null, nameError = null, frequencyError = null)
        else current.copy(dataIssue = DataIssue.SaveFailed, regionSaveFailedId = regionIdAttempted, error = "Не удалось сохранить состояние")
        publish()
        return saved
    }

    private fun StationsScreenState.withoutEditIssue() = if (editIssue == null) this else
        copy(nameError = null, frequencyError = null, editIssue = null, error = error.takeIf { dataIssue != null })

    internal fun clearPublishedEditIssue() { screen = screen.withoutEditIssue() }

    private fun publish() {
        val snapshot = current
        val generation = storageGeneration
        val valid = editIssueAccess
        main.post {
            val next = if (valid()) snapshot else snapshot.withoutEditIssue()
            synchronized(updateLock) {
                screen = if (generation == updateGeneration) next else next.copy(update = screen.update,
                    catalogUpdateBusy = screen.catalogUpdateBusy, catalogUpdateResult = screen.catalogUpdateResult)
            }
            changed()
        }
    }
}
