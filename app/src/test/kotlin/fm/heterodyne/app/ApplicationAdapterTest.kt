package fm.heterodyne.app

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import fm.heterodyne.ui.compose.RadioContent
import fm.heterodyne.app.module.signalFrame
import android.app.Application
import fm.heterodyne.ui.contract.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ApplicationAdapterTest : AdapterFixture() {
    @org.junit.After fun tearDown() = close()

    @Test fun moduleSignalWaitsForCurrentFrequencyAcrossStepsAndSeekTimeout() {
        connect()
        fun report(raw: Int) {
            transport.enqueueReceived(signalFrame(raw))
            poll(); idleMain()
        }
        receive(28)
        report(6)
        assertEquals(8, radio.state.value.tuning.reception?.level)
        assertEquals(Admission.Accepted, send(RadioAction.Step(Direction.Up)))
        drainWorker(); idleMain()
        assertNull(radio.state.value.tuning.reception)
        receive(29)
        report(3)
        assertEquals(5, radio.state.value.tuning.reception?.level)
        assertEquals(Admission.Accepted, send(RadioAction.Seek(Direction.Up)))
        drainWorker(); idleMain()
        assertNull(radio.state.value.tuning.reception)
        report(1)
        assertNull(radio.state.value.tuning.reception)
        shadowOf(main.looper).idleFor(java.time.Duration.ofSeconds(20))
        receive(30)
        report(0)
        assertEquals(TuningPhase.SeekIncomplete, radio.state.value.tuning.phase)
        assertEquals(90500, radio.state.value.tuning.confirmed?.frequencyKhz)
        assertEquals(0, radio.state.value.tuning.reception?.level)
        assertEquals(2, transport.sendCount)
        assertEquals(0, starts)
    }

    @Test fun moduleSignalIsIndependentOfAudioAndExpiresWithoutAnotherUsbRead() {
        connect()
        receive(28)
        idleMain()
        assertTrue(radio.state.value.settings.showReception)
        assertNull(radio.state.value.tuning.reception)
        transport.enqueueReceived(signalFrame(6) + signalFrame(6) + signalFrame(0))
        poll(); idleMain()
        assertTrue(Feature.SignalLevel in radio.state.value.receiver.features)
        assertEquals(8, radio.state.value.tuning.reception?.level)
        assertEquals(0, radio.state.value.tuning.reception?.rawByte7)
        assertNull(radio.state.value.tuning.reception?.snrDb)
        shadowOf(main.looper).idleFor(java.time.Duration.ofSeconds(5))
        assertEquals(5, radio.state.value.tuning.reception?.ageSeconds)
        shadowOf(main.looper).idleFor(java.time.Duration.ofMillis(1))
        assertNull(radio.state.value.tuning.reception)
        assertEquals(0, starts)
        assertEquals(0, transport.sendCount)
    }

    private fun sharedZip(revision: String = "2026-11-30") =
        fm.heterodyne.app.stations.catalogFixtureReader(revision).read("catalog-full-$revision.zip")

    @Config(qualifiers = "w1280dp-h720dp-land")
    @OptIn(ExperimentalTestApi::class)
    @Test fun editorPreservesBothRecipientsAndCancelledRemovalAcrossStorageReload() {
        connect(selectMoscow = false)
        receive(28)
        idleMain()
        send(RadioAction.EnterParking)
        send(RadioAction.SelectRegion("svetlyy-58"))
        drainStorage()
        runAndroidComposeUiTest<ComponentActivity> {
            setContent { RadioContent(radio) }
            onNodeWithText("Подборки").performClick()
            onNodeWithText("Создать").performClick()
            onNodeWithTag("selection-name").performTextReplacement("Дорога")
            onNodeWithText("Создать подборку").performClick()
            runOnIdle { drainStorage() }
            onNodeWithText("Дорога").assertIsSelected()
            onNodeWithText("Добавить Станцию").performClick()
            onNodeWithTag("station-name").performTextReplacement("Ручная")
            onNodeWithTag("station-frequency").performTextReplacement("101,2")
            onNodeWithText("Сохранить Станцию").performClick()
            runOnIdle { drainStorage() }
            onNodeWithContentDescription("Удалить Станцию Ручная").performClick()
            onNodeWithText("Отменить удаление").performClick()
            onNodeWithText("Удалить Подборку").performClick()
            onNodeWithText("Удалить подборку «Дорога»? Станций: 1").assertIsDisplayed()
            onNodeWithText("Отмена").performClick()
            onNodeWithText("Сохранить текущую частоту").performClick()
            onNodeWithText("Сохранить в «Основной»").assertIsDisplayed()
            onNodeWithTag("station-name").performTextReplacement("Текущая")
            onNodeWithText("Сохранить Станцию").performClick()
            runOnIdle { drainStorage() }
            onNodeWithText("Основной").assertIsSelected()
            onNodeWithText("← Эфир").performClick()
            onNodeWithTag("efir-frequency").assertTextEquals("90,3")
        }
        drainStorage()
        val reopened = StationsSession(context, main, storage = { it.run() })
        reopened.load {}
        idleMain()
        val region = requireNotNull(reopened.screen.state).regionSelections("svetlyy-58")
        assertEquals("Основной", region.activeName)
        assertEquals(mapOf("Основной" to listOf(90300 to "Текущая"), "Дорога" to listOf(101200 to "Ручная")),
            region.selections.associate { it.name to it.entries.map { entry -> entry.frequencyKhz to entry.name } })
        drainWorker()
        assertEquals(0, transport.sendCount)
    }

    @Config(qualifiers = "w1280dp-h720dp-land")
    @OptIn(ExperimentalTestApi::class)
    @Test fun queuedMoveReportsEitherMissingStationAndKeepsTheEarlierRemoval() {
        connect()
        send(RadioAction.EnterParking)
        val moving = StationView(90300, "Первая")
        val neighbor = StationView(92000, "Вторая")
        val last = StationView(93000, "Третья")
        val expected = linkedMapOf<String, List<StationView>>()
        for (missing in listOf(moving, neighbor)) {
            val ref = SelectionRef("moskva", "Подборка ${missing.frequencyKhz}")
            assertEquals(Admission.Accepted, send(RadioAction.Edit(SelectionEdit.Create(ref))))
            drainStorage()
            val original = listOf(moving, neighbor, last)
            for (entry in original) send(RadioAction.Edit(SelectionEdit.Add(ref, entry)))
            drainStorage()

            assertEquals(Admission.Accepted, send(RadioAction.Edit(SelectionEdit.Remove(ref, missing.frequencyKhz))))
            assertTrue(Control.Edit in radio.state.value.enabled)
            assertEquals(Admission.Accepted, send(RadioAction.Edit(
                SelectionEdit.Move(ref, moving.frequencyKhz, neighbor.frequencyKhz, InsertionSide.After)
            )))
            assertEquals(2, storage.size)
            drainStorage()
            val published = radio.state.value.stations
            assertEquals(EditIssue.NotFound, published.editIssue)
            expected[ref.name] = original - missing
            assertEquals(expected[ref.name], published.selections.single { it.name == ref.name }.entries)
        }
        runAndroidComposeUiTest<ComponentActivity> {
            setContent { RadioContent(radio) }
            onNodeWithText("Данные изменились. Проверьте Подборку и Станцию").assertIsDisplayed()
            onNodeWithText("Подборки").performClick()
            onNodeWithText(expected.keys.last()).performClick()
            onNodeWithTag("station:93000").assertIsDisplayed()
        }

        val reopened = StationsSession(context, main, storage = { it.run() })
        reopened.load {}
        idleMain()
        val region = requireNotNull(reopened.screen.state).regionSelections("moskva")
        for ((name, entries) in expected) {
            assertEquals(entries.map { it.frequencyKhz to it.name },
                region.selections.single { it.name == name }.entries.map { it.frequencyKhz to it.name })
        }
    }

    @Config(qualifiers = "w1024dp-h600dp-land")
    @OptIn(ExperimentalTestApi::class)
    @Test fun cityWriteFailureKeepsPreviousSelectionAndRetriesTheNamedCity() {
        connect()
        send(RadioAction.EnterParking)
        val file = context.filesDir.resolve("stations.json")
        val stored = file.readBytes()
        assertTrue(file.delete())
        assertTrue(file.mkdir())
        runAndroidComposeUiTest<ComponentActivity> {
            setContent { RadioContent(radio) }
            onNodeWithText("Выбрать город").performScrollTo().performClick()
            onNodeWithTag("city-query").performTextInput("Ярославль")
            onNodeWithTag("city:yaroslavl").performClick()
            runOnUiThread { drainStorage() }
            assertEquals("moskva", radio.state.value.stations.activeRegionId)
            onNodeWithText("Не удалось сохранить выбор города «Ярославль» · Ярославская область").assertIsDisplayed()
            runOnUiThread {
                assertTrue(file.delete())
                file.writeBytes(stored)
            }
            onNodeWithText("Повторить").performClick()
            runOnUiThread { drainStorage() }
            onNodeWithTag("city:yaroslavl").assertIsSelected()
            onNodeWithText("Повторить").assertDoesNotExist()
        }
        drainWorker()
        assertEquals(0, transport.sendCount)
    }

    @Config(qualifiers = "w1024dp-h600dp-land")
    @OptIn(ExperimentalTestApi::class)
    @Test fun sharedZipNamesTheFailedStageAndCanBeSharedAgain() {
        connect()
        val previous = radio.state.value.stations.catalogRevision
        fun share(read: () -> ByteArray) {
            assertTrue(adapter.importCatalog { read() })
            network.removeFirst().run()
            drainStorage()
        }
        val selections = context.filesDir.resolve("stations.json")
        val savedSelections = selections.readBytes()
        val previousCatalog = androidCatalogStore(context).active().revision
        val uri = android.net.Uri.parse("content://zip-test.example/fixture.zip")
        val intent = android.content.Intent(android.content.Intent.ACTION_SEND).setType("application/zip")
            .putExtra(android.content.Intent.EXTRA_STREAM, uri).addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val provider = org.robolectric.Robolectric.setupContentProvider(SharedCatalogTest.LocalZip::class.java, uri.authority!!)
        val diagnostic = mutableListOf<String>()
        fun shareFromProvider() = share {
            intent.readSharedCatalog(context.contentResolver, android.os.CancellationSignal(), diagnostic::add)
        }

        provider.file = context.cacheDir.resolve("fixture.zip")
        shareFromProvider()
        assertEquals(listOf("open-unavailable"), diagnostic)
        val pointerTemporary = context.filesDir.resolve("catalog/active.tmp")
        runAndroidComposeUiTest<ComponentActivity> {
            setContent { RadioContent(radio) }
            onNodeWithText("Не удалось открыть ZIP. Выберите доступный файл и снова поделитесь им.").assertIsDisplayed()
            runOnUiThread {
                provider.file.writeBytes(ByteArray(fm.heterodyne.app.stations.ZIP_LIMIT + 1))
                shareFromProvider()
            }
            onNodeWithText("Файл ZIP слишком большой. Скачайте ZIP меньшего размера и снова поделитесь им.").assertIsDisplayed()
            runOnUiThread {
                provider.file.writeBytes(sharedZip().copyOf(100))
                shareFromProvider()
            }
            onNodeWithText("ZIP не прошёл проверку. Скачайте совместимый ZIP и снова поделитесь им.").assertIsDisplayed()
            runOnUiThread {
                assertEquals(listOf("open-unavailable", "too-large", "read-ok"), diagnostic)
                assertEquals(previousCatalog, androidCatalogStore(context).active().revision)
                assertArrayEquals(savedSelections, selections.readBytes())
            }
            runOnUiThread { share { sharedZip("2026-11-29") } }
            onNodeWithText("Ревизия ZIP не новее текущей. Поделитесь более свежим ZIP.").assertIsDisplayed()
            runOnUiThread { share { sharedZip() } }
            onNodeWithText("Установить Справочник от 2026-11-30?").assertIsDisplayed()
            onNodeWithText("Подборки сохранятся. Устанавливайте ZIP только из доверенного источника.").assertIsDisplayed()
            assertTrue(pointerTemporary.mkdirs())
            onNodeWithText("Установить").performClick()
            runOnUiThread { drainStorage() }
            onNodeWithText("Не удалось установить Справочник. Снова поделитесь ZIP и повторите установку.").assertIsDisplayed()
            assertEquals(previous, androidCatalogStore(context).active().revision)
            assertEquals(previous, radio.state.value.stations.catalogRevision)
            runOnUiThread { share { sharedZip() } }
            onNodeWithText("Установить").performClick()
            runOnUiThread { drainStorage() }
            onNodeWithText("Справочник обновлён: Ревизия 2026-11-30").assertIsDisplayed()
        }
    }

    @Test fun sharedZipCancelsQueuedAutostartBeforeFocusOrPlayback() {
        connect()
        receive(28)
        idleMain()
        session.setLastPlayed(true)
        drainStorage()
        val manager = shadowOf(context.getSystemService(android.media.AudioManager::class.java))
        module.openApplication()
        assertTrue(adapter.importCatalog { sharedZip() })
        drainStorage()
        repeat(3) {
            drainWorker()
            idleMain()
        }
        assertNull(manager.lastAudioFocusRequest)
        assertNull(shadowOf(context).nextStartedService)
        assertEquals(0, starts)
        assertEquals(0, transport.sendCount)
    }

    @Test fun sharedZipHidesPreviousConfirmationAndResultBeforeStorageCatchesUp() {
        connect()
        assertTrue(adapter.importCatalog { sharedZip() })
        network.removeFirst().run()
        drainStorage()
        fun update() = radio.state.value.stations.catalogUpdate
        assertTrue(update() is CatalogUpdate.ZipReady)
        send(RadioAction.ExitParking)
        send(RadioAction.EnterParking)
        assertEquals(CatalogUpdate.Idle, update())
        assertTrue(adapter.importCatalog { sharedZip("2026-11-29") })
        network.removeFirst().run()
        drainStorage()
        assertTrue(update() is CatalogUpdate.ZipResult)
        assertTrue(adapter.importCatalog { sharedZip() })
        assertEquals(CatalogUpdate.CheckingZip, update())
        send(RadioAction.ExitParking)
        send(RadioAction.EnterParking)
        assertEquals(CatalogUpdate.Idle, update())
    }

    @Test fun sharedZipCancellationStopsProviderOffMainAndDiscardsLateBytes() {
        connect()
        val entered = java.util.concurrent.CountDownLatch(1)
        val released = java.util.concurrent.CountDownLatch(1)
        val cancelled = java.util.concurrent.CountDownLatch(1)
        var cancelledOn: Thread? = null
        assertTrue(adapter.importCatalog { signal ->
            signal.setOnCancelListener {
                cancelledOn = Thread.currentThread()
                cancelled.countDown()
                released.await(5, java.util.concurrent.TimeUnit.SECONDS)
            }
            entered.countDown()
            released.await(5, java.util.concurrent.TimeUnit.SECONDS)
            sharedZip()
        })
        val reading = Thread(network.removeFirst()).apply { start() }
        try {
            assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS))
            adapter.foreground(false)
            assertTrue(cancelled.await(5, java.util.concurrent.TimeUnit.SECONDS))
            assertNotSame(Thread.currentThread(), cancelledOn)
        } finally {
            released.countDown()
            reading.join(5000)
        }
        drainStorage()
        assertFalse(reading.isAlive)
        assertEquals(CatalogUpdate.Idle, radio.state.value.stations.catalogUpdate)
        assertEquals("2026-11-29", radio.state.value.stations.catalogRevision)
    }

    @Test fun sharedZipSurvivesFirstReceiverConnectionAndRefusesDowngradeOnDiskReadFailure() {
        adapter.foreground(true)
        session.load {}
        drainStorage()
        assertTrue(adapter.importCatalog { sharedZip("2026-12-01") })
        module.usb.start()
        drainWorker()
        idleMain()
        assertEquals(Connection.Observing, radio.state.value.receiver.connection)
        network.removeFirst().run()
        drainStorage()
        val ready = radio.state.value.stations.catalogUpdate as CatalogUpdate.ZipReady
        assertEquals(Admission.Accepted, send(RadioAction.ConfirmCatalog(ready.requestId)))
        drainStorage()
        val pointer = context.filesDir.resolve("catalog/active")
        val previous = pointer.readText()
        val archive = pointer.parentFile!!.resolve("$previous/catalog-full-2026-12-01.zip")
        val bytes = archive.readBytes()
        try {
            archive.writeBytes(byteArrayOf())
            assertTrue(adapter.importCatalog { sharedZip() })
            network.removeFirst().run()
            drainStorage()
            assertEquals(CatalogUpdate.ZipResult(CatalogUpdate.NoUpdate), radio.state.value.stations.catalogUpdate)
            assertEquals("2026-12-01", radio.state.value.stations.catalogRevision)
            val store = androidCatalogStore(context)
            assertTrue(store.install(store.preview(sharedZip()), session.screen.directory).isFailure)
            assertEquals(previous, pointer.readText())
        } finally { archive.writeBytes(bytes) }
        assertEquals("2026-12-01", androidCatalogStore(context).active().revision)
    }

    @Test fun sharedZipWaitsForConfirmationAndKeepsUserSelectionsAcrossInstallRestoreAndRestart() {
        connect()
        send(RadioAction.EnterParking)
        send(RadioAction.Edit(SelectionEdit.Create(SelectionRef("moskva", "Поездка"))))
        drainStorage()
        val before = session.screen.state
        assertTrue(radio.state.value.stations.selections.any { it.name == "Поездка" })
        send(RadioAction.ExitParking)
        assertTrue(adapter.importCatalog { sharedZip() })
        assertEquals(ScreenMode.Parking, radio.state.value.mode)
        network.removeFirst().run()
        drainStorage()
        val ready = radio.state.value.stations.catalogUpdate as CatalogUpdate.ZipReady
        assertEquals("2026-11-30", ready.revision)
        assertEquals("2026-11-29", androidCatalogStore(context).active().revision)
        assertEquals(Admission.Rejected(RejectReason.Busy), send(RadioAction.UpdateCatalog))
        assertEquals(Admission.Accepted, send(RadioAction.ConfirmCatalog(ready.requestId)))
        drainStorage()
        fun restart(revision: String) {
            val next = StationsSession(context, main, storage = { it.run() })
            next.load {}
            idleMain()
            assertEquals(revision, next.screen.directory!!.revision)
            assertEquals(before, next.screen.state)
            assertEquals(before, session.screen.state)
        }
        restart("2026-11-30")
        assertEquals(Admission.Accepted, send(RadioAction.RestoreCatalog))
        drainStorage()
        restart("2026-11-29")
        assertEquals(0, catalogOpens)
        assertEquals(0, transport.sendCount)
    }

    @Test fun sharedZipRespectsGpsLockWithoutCountingAsAParkingTap() {
        connect()
        module.updateDriving(true)
        assertTrue(adapter.importCatalog { sharedZip() }) // GPS lock is off after installation.
        network.removeFirst().run()
        drainStorage()
        assertTrue(radio.state.value.stations.catalogUpdate is CatalogUpdate.ZipReady)
        send(RadioAction.ChangeSetting(SettingChange.GpsLock(true)))
        drainStorage()
        assertEquals(ScreenMode.Efir, radio.state.value.mode)
        repeat(6) { send(RadioAction.EnterParking) }
        assertFalse(adapter.importCatalog { error("must not read") })
        assertTrue(network.isEmpty())
        repeat(6) { send(RadioAction.EnterParking) }
        assertEquals(ScreenMode.Efir, radio.state.value.mode)
        send(RadioAction.EnterParking)
        assertEquals(ScreenMode.Parking, radio.state.value.mode)
        assertTrue(adapter.importCatalog { sharedZip() })
        network.removeFirst().run()
        drainStorage()
        assertTrue(radio.state.value.stations.catalogUpdate is CatalogUpdate.ZipReady)
    }

    @Test fun sharedZipRejectsErrorsOlderDatesStaleConfirmationAndQueuedCommitAfterMovement() {
        connect()
        send(RadioAction.EnterParking)
        send(RadioAction.ChangeSetting(SettingChange.GpsLock(true)))
        val before = session.screen
        fun checkZip(read: () -> ByteArray): CatalogUpdate {
            assertTrue(adapter.importCatalog { read() })
            network.removeFirst().run()
            drainStorage()
            return radio.state.value.stations.catalogUpdate
        }
        assertEquals(CatalogUpdate.ZipResult(CatalogUpdate.ZipFailure.Read), checkZip { throw SecurityException() })
        assertEquals(CatalogUpdate.ZipResult(CatalogUpdate.ZipFailure.Incompatible), checkZip { sharedZip().copyOf(100) })
        val invalidRevision = java.io.ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(invalidRevision).use {
            it.putNextEntry(java.util.zip.ZipEntry("directory.json"))
            it.write("""{"revision":"2026-02-30"}""".toByteArray())
        }
        assertEquals(CatalogUpdate.ZipResult(CatalogUpdate.ZipFailure.Incompatible),
            checkZip { invalidRevision.toByteArray() })
        for (date in listOf("2026-11-28", "2026-11-29")) {
            assertEquals(CatalogUpdate.ZipResult(CatalogUpdate.NoUpdate), checkZip { sharedZip(date) })
        }
        val old = checkZip { sharedZip() } as CatalogUpdate.ZipReady
        adapter.foreground(false)
        adapter.foreground(true)
        val ready = checkZip { sharedZip() } as CatalogUpdate.ZipReady
        assertEquals(Admission.Rejected(RejectReason.StaleContext), send(RadioAction.ConfirmCatalog(old.requestId)))
        assertEquals(Admission.Accepted, send(RadioAction.ConfirmCatalog(ready.requestId)))
        module.updateDriving(true)
        assertFalse(adapter.importCatalog { error("must not read") })
        module.updateDriving(false)
        send(RadioAction.EnterParking)
        drainStorage()
        assertEquals(CatalogUpdate.Idle, radio.state.value.stations.catalogUpdate)
        assertEquals(before.directory!!.revision, androidCatalogStore(context).active().revision)
        assertEquals(before.state, session.screen.state)
    }

    @Config(qualifiers = "w1024dp-h600dp-land")
    @OptIn(ExperimentalTestApi::class)
    @Test fun sharedZipOffersOnlyCheckedBytesAndReturnsToParkingWithoutCityPrompt() {
        connect(selectMoscow = false)
        fun checkZip() {
            assertTrue(adapter.importCatalog { sharedZip() })
            network.removeFirst().run()
            drainStorage()
        }
        checkZip()
        runAndroidComposeUiTest<ComponentActivity> {
            setContent { RadioContent(radio) }
            onNodeWithText("Установить Справочник от 2026-11-30?").assertIsDisplayed()
            onNodeWithText("Отмена").performClick()
            runOnIdle { assertEquals(ScreenMode.Efir, radio.state.value.mode) }
            runOnUiThread {
                drainStorage()
                assertEquals("2026-11-29", session.screen.directory!!.revision)
                checkZip()
            }
            onNodeWithText("Установить").performClick()
            runOnUiThread { drainStorage() }
            onNodeWithText("Справочник обновлён: Ревизия 2026-11-30").assertIsDisplayed()
            onNodeWithText("Закрыть").performClick()
            onNodeWithTag("settings-regions").assertDoesNotExist()
            onNodeWithText("Выбрать город").assertIsDisplayed()
            runOnUiThread { drainStorage() }
            onNodeWithText("Пропустить").assertDoesNotExist()
            onNodeWithText("Справочник").performClick()
            onNodeWithText("Ревизия 2026-11-30").performScrollTo().assertIsDisplayed()
            onNodeWithText("Вернуть встроенный Справочник").performScrollTo().performClick()
            runOnUiThread { drainStorage() }
            onNodeWithText("Ревизия 2026-11-29").performScrollTo().assertIsDisplayed()
        }
    }

    @Config(qualifiers = "w1600dp-h800dp-land")
    @OptIn(ExperimentalTestApi::class)
    @Test fun openingSelectionsInterruptsBlockedParkingTaps() {
        connect()
        receive(28)
        idleMain()
        send(RadioAction.EnterParking)
        send(RadioAction.ChangeSetting(SettingChange.GpsLock(true)))
        module.updateDriving(true)
        runAndroidComposeUiTest<ComponentActivity> {
            setContent { RadioContent(radio) }
            val parking = onNodeWithContentDescription("Стоянка")
            repeat(6) { parking.performClick() }
            onNodeWithText("Подборка: Основной").performClick()
            parking.performClick()
            runOnIdle { assertEquals(ScreenMode.Efir, radio.state.value.mode) }
        }
    }

    @Config(qualifiers = "w1600dp-h800dp-land")
    @OptIn(ExperimentalTestApi::class)
    @Test fun unsetCityKeepsFrequencyControlsAndChoicePreservesTuning() {
        connect(selectMoscow = false)
        assertEquals(DisabledReason.Connecting, radio.state.value.disabledReason)
        assertNull(radio.state.value.tuning.confirmed)
        receive(28)
        idleMain()
        val enabled = radio.state.value.enabled
        assertTrue(enabled.containsAll(listOf(Control.Start, Control.Stop, Control.Step, Control.Seek)))
        for (control in listOf(Control.ActivateSelection, Control.MoveInSelection, Control.SelectStation)) {
            assertFalse(control.name, control in enabled)
        }
        runAndroidComposeUiTest<ComponentActivity> {
            setContent { RadioContent(radio) }
            onNodeWithTag("efir-status").assertTextEquals("Город не выбран")
            onNodeWithText("Подборка пуста — добавьте станции в режиме стоянки").assertDoesNotExist()
            onNodeWithText("Выберите город на Стоянке").assertIsDisplayed()
            onNodeWithContentDescription("Стоянка").performClick()
            onNodeWithTag("settings-regions").assertDoesNotExist()
            onNodeWithText("Выбрать город").performClick()
            onNodeWithTag("city-query").assertIsDisplayed()
            runOnUiThread { activity!!.onBackPressedDispatcher.onBackPressed() }
            onNodeWithTag("settings-regions").assertDoesNotExist()
            assertEquals(ScreenMode.Parking, radio.state.value.mode)
            onNodeWithText("← Эфир").performClick()
            onNodeWithContentDescription("Стоянка").performClick()
            onNodeWithTag("settings-regions").assertDoesNotExist()
            onNodeWithText("Выбрать город").performClick()
            onNodeWithTag("city-query").assertIsDisplayed()
            runOnUiThread { adapter.submit(RadioAction.ChangeSetting(SettingChange.GpsLock(true))) }
            runOnUiThread { module.updateDriving(true) }
            onNodeWithTag("settings-regions").assertDoesNotExist()
            repeat(7) { onNodeWithContentDescription("Стоянка").performClick() }
            onNodeWithTag("settings-regions").assertDoesNotExist()
            onNodeWithText("Выбрать город").assertIsDisplayed()
            onNodeWithText("← Эфир").performClick()
            runOnUiThread { module.updateDriving(false) }
            onNodeWithContentDescription("Стоянка").performClick()
            onNodeWithText("Выбрать город").performClick()
            onNodeWithTag("city-query").performTextReplacement("све орен")
            onNodeWithTag("city:svetlyy-58").performClick()
            runOnUiThread { drainStorage() }
            assertEquals("svetlyy-58", radio.state.value.stations.activeRegionId)
            onNodeWithTag("city-query").assertTextEquals("све орен")
            runOnUiThread { activity!!.onBackPressedDispatcher.onBackPressed() }
            onNodeWithText("Оренбургская область / Светлый").assertIsDisplayed()
            onNodeWithText("← Эфир").performClick()
            onNodeWithTag("efir-frequency").assertTextEquals("90,3")
        }
        drainWorker()
        assertEquals(0, transport.sendCount)
    }

    @Config(qualifiers = "w1600dp-h800dp-land")
    @OptIn(ExperimentalTestApi::class)
    @Test fun contractScreenShowsOnlyObservedTuningAndParkingSendsNoRadioCommand() {
        connect()
        receive(28)
        shadowOf(main.looper).idle()
        runAndroidComposeUiTest<ComponentActivity> {
            setContent { RadioContent(radio) }
            onNodeWithTag("efir-frequency").assertTextEquals("90,3")
            onNodeWithContentDescription("Стоянка").assertIsDisplayed().assertIsEnabled().performClick()
            runOnIdle { assertEquals(ScreenMode.Parking, radio.state.value.mode) }
            onNodeWithText("Подборки").performClick()
            onNodeWithText("Добавить Станцию").performClick()
            onNodeWithText("Отмена").performClick()
            onNodeWithText("← Эфир").performClick()
            onNodeWithTag("efir-frequency").assertTextEquals("90,3")
        }
        drainWorker()
        assertEquals(0, transport.sendCount)
    }

    @Config(qualifiers = "w1600dp-h800dp-land")
    @OptIn(ExperimentalTestApi::class)
    @Test fun leavingDeveloperToolsRevokesQueuedDiagnosticWhileParkingStaysOpen() {
        connect()
        receive(28)
        shadowOf(main.looper).idle()
        send(RadioAction.EnterParking)
        send(RadioAction.SetDeveloper(true))
        runAndroidComposeUiTest<ComponentActivity> {
            setContent { RadioContent(radio, onToolsClosed = adapter::closeTools) }
            onNodeWithText("Сервис").performClick()
            onNodeWithText("Режим разработчика").performClick()
            runOnIdle {
                assertEquals(Admission.Accepted, send(RadioAction.RunDiagnostic(DiagnosticAction.StepFrequencyUp)))
            }
            onNodeWithText("Приём и звук").performClick()
            runOnIdle {
                drainWorker()
                assertEquals(ScreenMode.Parking, radio.state.value.mode)
                assertNull(radio.state.value.diagnostics.detail)
                assertEquals(0, transport.sendCount)
            }
        }
    }

    @Test fun publishedFocusFollowsPlaybackAndIgnoresOldFocusCallbacks() {
        val manager = object : fm.heterodyne.app.audio.AudioFocusManager {
            lateinit var listener: (fm.heterodyne.app.audio.AudioFocusChange) -> Unit
            override fun request(listener: (fm.heterodyne.app.audio.AudioFocusChange) -> Unit): Boolean {
                this.listener = listener
                return true
            }
            override fun abandon() = Unit
        }
        val effects = mutableListOf<FocusEffect>()
        val focus = fm.heterodyne.app.audio.AudioFocusController(manager,
            fm.heterodyne.app.audio.AudioTrackSink(), DiagnosticLog(context.cacheDir.resolve("focus")),
            effectChanged = effects::add)
        focus.start()
        val callback = manager.listener
        for (effect in listOf(fm.heterodyne.app.audio.AudioFocusChange.Duck, fm.heterodyne.app.audio.AudioFocusChange.Transient,
            fm.heterodyne.app.audio.AudioFocusChange.Loss, fm.heterodyne.app.audio.AudioFocusChange.Gain)) callback(effect)
        focus.stop()
        callback(fm.heterodyne.app.audio.AudioFocusChange.Duck)
        assertEquals(listOf(FocusEffect.Normal, FocusEffect.Ducking, FocusEffect.Muted,
            FocusEffect.PermanentLossContinuing, FocusEffect.Normal, FocusEffect.None), effects)
    }

    @Test fun queuedAutostartReadCannotRestartAfterUserStop() {
        connect()
        receive(28)
        shadowOf(main.looper).idle()
        session.setLastPlayed(true)
        drainStorage()
        module.openApplication()
        assertEquals(Admission.Accepted, send(RadioAction.Stop))
        drainStorage()
        drainWorker()
        shadowOf(main.looper).idle()
        assertEquals(0, starts)
        assertEquals(0, transport.sendCount)
        assertFalse(session.screen.state!!.lastPlayed)
    }

    @Test fun parkingEditAndDiagnosticCannotRunAfterExitAndReentry() {
        connect()
        receive(28)
        shadowOf(main.looper).idle()
        assertEquals(Admission.Accepted, send(RadioAction.EnterParking))
        assertEquals(Admission.Accepted, send(RadioAction.SetDeveloper(true)))
        val ref = SelectionRef(checkNotNull(radio.state.value.stations.activeRegionId), "Отложенная")
        assertEquals(Admission.Accepted, send(RadioAction.Edit(SelectionEdit.Create(ref))))
        assertEquals(Admission.Accepted, send(RadioAction.RunDiagnostic(DiagnosticAction.StepFrequencyUp)))
        send(RadioAction.ExitParking)
        send(RadioAction.EnterParking)
        drainWorker()
        drainStorage()
        assertEquals(0, transport.sendCount)
        assertFalse(radio.state.value.stations.selections.any { it.name == ref.name })
        assertNull(radio.state.value.actionIssue)
    }

    @Test fun stopBetweenTuneAndItsCompletionKeepsPlaybackStopped() {
        connect()
        receive(28)
        shadowOf(main.looper).idle()
        send(RadioAction.TuneFrequency(97700))
        drainWorker()
        send(RadioAction.Stop)
        shadowOf(main.looper).idle()
        drainStorage()
        assertEquals(0, starts)
        assertFalse(session.screen.state!!.lastPlayed)
    }

    @Test fun workerReportsBusyWhenStepPrecedesTuneInTheQueue() {
        connect()
        receive(28)
        shadowOf(main.looper).idle()
        assertEquals(Admission.Accepted, send(RadioAction.Step(Direction.Up)))
        assertEquals(Admission.Accepted, send(RadioAction.TuneFrequency(97700)))
        drainWorker()
        shadowOf(main.looper).idle()
        assertEquals(1, transport.sendCount)
        val snapshot = radio.state.value
        assertEquals(ActionIssue(Control.TuneFrequency, RejectReason.Busy), snapshot.actionIssue)
        assertNull(snapshot.tuning.targetKhz)
        assertEquals(90300, snapshot.tuning.confirmed?.frequencyKhz)
        assertEquals(500L, snapshot.tuning.pause?.totalMillis)
        assertEquals(0, starts)
    }

    @Test fun diagnosticBandRechecksAmAtTheActualSend() {
        connect()
        send(RadioAction.EnterParking)
        send(RadioAction.SetDeveloper(true))
        val command = RadioAction.RunDiagnostic(DiagnosticAction.ReturnToFm)
        assertEquals(Admission.Rejected(RejectReason.IncompatibleState), send(command))
        receive(28, fm = false)
        shadowOf(main.looper).idle()
        assertEquals(Admission.Accepted, send(command))
        receive(28) // FM arrives before the diagnostic worker runs.
        drainWorker()
        shadowOf(main.looper).idle()
        assertEquals(ActionIssue(Control.RunDiagnostic, RejectReason.IncompatibleState), radio.state.value.actionIssue)
        assertEquals(Admission.Rejected(RejectReason.IncompatibleState), send(command))
        assertEquals(0, transport.sendCount)
    }

    @Test fun acceptedTargetSurvivesMatchingRxBeforeItsSend() {
        connect()
        receive(28)
        shadowOf(main.looper).idle()
        drainStorage()
        assertEquals(Admission.Accepted, send(RadioAction.TuneFrequency(87500)))
        assertEquals(0, transport.sendCount)
        drainWorker()
        shadowOf(main.looper).idle()
        assertEquals(1, transport.sendCount)
        assertEquals(90300, radio.state.value.tuning.confirmed?.frequencyKhz)
        assertEquals(90300, radio.state.value.tuning.saved?.frequencyKhz)
        assertEquals(87500, radio.state.value.tuning.targetKhz)
        assertEquals(Admission.Accepted, send(RadioAction.TuneFrequency(108000)))
        drainWorker()
        receive(205)
        shadowOf(main.looper).idle()
        assertEquals(1, transport.sendCount)
        assertNull(radio.state.value.actionIssue)
        assertEquals(108000, radio.state.value.tuning.targetKhz)
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(1))
        receive(10)
        assertEquals(2, transport.sendCount)
        receive(205)
        shadowOf(main.looper).idle()
        assertNull(radio.state.value.tuning.targetKhz)
        assertEquals(108000, radio.state.value.tuning.confirmed?.frequencyKhz)
    }

    @Test fun emptyMoscowSelectionKeepsCatalogTargetAndWheelSeekPause() {
        connect()
        receive(28)
        idleMain()
        assertEquals(Admission.Accepted, send(RadioAction.EnterParking))
        assertEquals(Admission.Accepted, send(RadioAction.Edit(SelectionEdit.Create(SelectionRef("moskva", "Пустая")))))
        drainStorage()
        assertEquals(Admission.Accepted, send(RadioAction.ActivateSelection("moskva", "Пустая")))
        drainStorage()
        assertEquals(Admission.Accepted, send(RadioAction.ExitParking))
        val stations = radio.state.value.stations
        assertEquals("moskva", stations.activeRegionId)
        assertTrue(stations.selections.first { it.name == stations.activeSelectionName }.entries.isEmpty())
        val station = stations.catalog.first { it.frequencyKhz != 90300 }
        assertEquals(Admission.Accepted, send(RadioAction.SelectStation("moskva", StationRef.Catalog(station.id))))
        drainWorker()
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(301))
        transport.enqueueReceived(byteArrayOf())
        poll()
        idleMain()
        assertEquals(TuningPhase.Waiting, radio.state.value.tuning.phase)
        assertEquals(station.frequencyKhz, radio.state.value.tuning.targetKhz)
        assertNull(radio.state.value.disabledReason)
        receive((station.frequencyKhz - 87500) / 100)
        idleMain()

        module.updateDriving(true)
        module.seekStation(fm.heterodyne.app.module.Direction.Up)
        drainWorker()
        receive(29)
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(2))
        transport.enqueueReceived(byteArrayOf())
        poll()
        idleMain()
        assertEquals(TuningPhase.Idle, radio.state.value.tuning.phase)
        module.seekStation(fm.heterodyne.app.module.Direction.Down)
        drainWorker()
        idleMain()
        assertTrue(requireNotNull(radio.state.value.tuning.wheelSeekHintSeconds) > 0)
        assertNull(radio.state.value.disabledReason)
        assertEquals(2, transport.sendCount)
    }

    @Test fun stepIsUnavailableUntilModuleSearchEnds() {
        connect()
        receive(28)
        shadowOf(main.looper).idle()
        assertTrue(Control.Step in radio.state.value.enabled)
        assertEquals(Admission.Accepted, send(RadioAction.Seek(Direction.Up)))
        drainWorker()
        shadowOf(main.looper).idle()
        assertEquals(TuningPhase.Seeking, radio.state.value.tuning.phase)
        assertFalse(Control.Step in radio.state.value.enabled)
        assertEquals(Admission.Rejected(RejectReason.Busy), send(RadioAction.Step(Direction.Down)))
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(20))
        receive(29)
        shadowOf(main.looper).idle()
        assertEquals(TuningPhase.SeekIncomplete, radio.state.value.tuning.phase)
        assertTrue(Control.Step in radio.state.value.enabled)
        assertEquals(1, transport.sendCount)
    }

    @Test fun screenSeekExpiresButWheelStillOperatesWithoutAnActivity() {
        connect()
        receive(28)
        shadowOf(main.looper).idle()
        assertEquals(Admission.Accepted, send(RadioAction.Seek(Direction.Up)))
        drainWorker()
        shadowOf(main.looper).idle()
        assertEquals(TuningPhase.Seeking, radio.state.value.tuning.phase)
        module.updateDriving(true)
        adapter.foreground(false)
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(20))
        receive(29)
        shadowOf(main.looper).idle()
        assertEquals(TuningPhase.SeekIncomplete, radio.state.value.tuning.phase)
        assertEquals(Admission.Rejected(RejectReason.NotForeground), send(RadioAction.Seek(Direction.Down)))
        module.seekStation(fm.heterodyne.app.module.Direction.Down)
        drainWorker()
        assertEquals(listOf(0x87, 0x86), transport.sentFrames.map { it[6].toInt() and 255 })
    }

    @Test fun changedBandRejectsDeferredSelectionWithoutSendingBand() {
        connect()
        receive(28)
        shadowOf(main.looper).idle()
        send(RadioAction.TuneFrequency(87500))
        drainWorker()
        receive(0)
        shadowOf(main.looper).idle()
        send(RadioAction.TuneFrequency(97700))
        drainWorker()
        receive(0, mode = 0x40)
        shadowOf(main.looper).idle()
        assertEquals(1, transport.sendCount)
        assertNull(radio.state.value.tuning.targetKhz)
        assertEquals(ActionIssue(Control.TuneFrequency, RejectReason.IncompatibleState), radio.state.value.actionIssue)
    }

    @Test fun parkingAfterSendPreservesPendingConfirmation() {
        connect()
        receive(28)
        shadowOf(main.looper).idle()
        send(RadioAction.TuneFrequency(97700))
        drainWorker()
        send(RadioAction.EnterParking)
        receive(30)
        shadowOf(main.looper).idle()
        assertEquals(97700, radio.state.value.tuning.targetKhz)
        receive(102)
        shadowOf(main.looper).idle()
        assertNull(radio.state.value.tuning.targetKhz)
        assertEquals(97700, radio.state.value.tuning.confirmed?.frequencyKhz)
    }

    @Test fun userCheckSkipsProbeWhenRxRestoresConnectionInQueue() {
        connect()
        receive(28)
        shadowOf(main.looper).idle()
        send(RadioAction.TuneFrequency(97700))
        drainWorker()
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(3))
        transport.enqueueReceived(byteArrayOf())
        poll()
        shadowOf(main.looper).idle()
        assertEquals(TuningPhase.Unconfirmed, radio.state.value.tuning.phase)
        assertEquals(Admission.Accepted, send(RadioAction.CheckConnection))
        receive(28)
        drainWorker()
        shadowOf(main.looper).idle()
        assertEquals(1, transport.sendCount)
        assertEquals(ActionIssue(Control.CheckConnection, RejectReason.IncompatibleState), radio.state.value.actionIssue)
    }

    @Test fun transportErrorIsPublishedWithItsDisconnect() {
        connect()
        receive(28)
        shadowOf(main.looper).idle()
        transport.close()
        assertEquals(Admission.Accepted, send(RadioAction.Step(Direction.Up)))
        drainWorker()
        shadowOf(main.looper).idle()
        assertEquals(Connection.Disconnected, radio.state.value.receiver.connection)
        assertEquals(ActionIssue(Control.Step, RejectReason.TransportError), radio.state.value.actionIssue)
    }

    @Test fun oldEditResultCannotShowInReopenedParking() {
        connect()
        send(RadioAction.EnterParking)
        val list = radio.state.value.stations
        val ref = SelectionRef(checkNotNull(list.activeRegionId), checkNotNull(list.activeSelectionName))
        send(RadioAction.Edit(SelectionEdit.Create(ref)))
        while (storage.isNotEmpty()) storage.removeFirst().run()
        send(RadioAction.ExitParking)
        send(RadioAction.EnterParking)
        drainStorage()
        assertNull(radio.state.value.stations.editIssue)
        assertNull(session.screen.nameError)
    }

    @Test fun lateRxCannotConfirmOrPersistInTheNextSession() {
        connect()
        receive(28)
        shadowOf(main.looper).idle()
        drainStorage()
        assertEquals(90300, radio.state.value.tuning.saved?.frequencyKhz)
        receive(40) // Leave the observation in the main queue.
        module.usb.setFixtureConnected(false)
        module.usb.setFixtureConnected(true)
        drainWorker()
        shadowOf(main.looper).idle()
        drainStorage()
        val next = radio.state.value
        assertEquals(Connection.Observing, next.receiver.connection)
        assertNull(next.tuning.confirmed)
        assertNull(next.tuning.targetKhz)
        assertEquals(90300, next.tuning.saved?.frequencyKhz)
    }
}
