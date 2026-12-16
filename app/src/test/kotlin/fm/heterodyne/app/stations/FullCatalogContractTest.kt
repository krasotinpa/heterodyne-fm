package fm.heterodyne.app.stations

import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Published bytes and shared contract fixtures exercise the same loader as the APK. */
class FullCatalogContractTest {
    @get:Rule val temp = TemporaryFolder()
    private val fixtures = File("src/test/resources/catalog-fixtures/full")
    private val labels = DocumentBuilderFactory.newInstance().newDocumentBuilder()
        .parse(File("src/main/res/values/catalog_area_names.xml")).getElementsByTagName("string").let { strings ->
            (0 until strings.length).associate { index ->
                val element = strings.item(index)
                val key = element.attributes.getNamedItem("name").nodeValue
                key.removePrefix("catalog_area_").replace('_', '-') to element.textContent
            }
        }

    private fun sha256(bytes: ByteArray) =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun reader(example: String) = DirectoryCatalogReader(File(fixtures, example))
    private fun store(example: String) = CatalogStore(temp.newFolder(), reader(example), areaLabel = labels::get)

    @Test fun sharedArchiveNeedsNoPointerButMustPassEveryCityCheckBeforeConfirmation() {
        val store = CatalogStore(temp.newFolder(), catalogFixtureReader("2026-11-28"), areaLabel = labels::get)
        val before = store.active()
        val zip = FullCatalogRelease.download(reader("control")).archive
        val candidate = store.preview(zip)
        assertEquals("2026-11-29", candidate.pointer.revision)
        assertEquals(sha256(zip), candidate.pointer.hash)
        for (case in File(fixtures, "invalid").list()!!) {
            val invalid = FullCatalogRelease.download(reader("invalid/$case")).archive
            assertThrows(Exception::class.java) { store.preview(invalid) }
        }
        assertThrows(Exception::class.java) { store.preview(zip.copyOf(zip.size / 2)) }
        assertEquals(before, store.active())
        store.install(candidate).getOrThrow()
        assertEquals(store("control").active(), store.active())
    }

    @Test fun sameControlZipLoadsFromApkAndManualDownload() {
        val control = DirectoryCatalogReader(File(fixtures, "control"))
        val bundled = CatalogStore(temp.newFolder(), control, areaLabel = labels::get).active()
        val store = CatalogStore(temp.newFolder(), catalogFixtureReader("2026-11-28"), areaLabel = labels::get)
        val installed = store.install(control).getOrThrow()
        assertEquals(bundled.regions, installed.regions)
        assertEquals("Москва", installed.regions.getValue("moskva").areaName)
        assertEquals(52, installed.catalog("moskva")!!.stations.size)
        assertEquals(bundled.catalog("yaroslavl"), installed.catalog("yaroslavl"))
    }

    @Test fun allRegisteredAreasHaveDistinctRussianLabels() {
        // SHA-256 всех areaId из sources/vcfm-areas.tsv в порядке ASCII, по одному ID и LF на строку.
        assertEquals(85, labels.size)
        val keys = labels.keys.sorted().joinToString("\n", postfix = "\n").toByteArray()
        assertEquals("b24aee92c6c163b51540a76b0d42c8165ea73eab98813af0607acdaa0189e279", sha256(keys))
        assertTrue(labels.keys.all { it.matches(Regex("[a-z0-9]+(-[a-z0-9]+)*")) })
        assertTrue(labels.values.all { label -> label.any { it in 'А'..'я' || it == 'ё' || it == 'Ё' } })
        assertEquals(labels.size, labels.values.toSet().size)
        assertEquals("Республика Алтай", labels["altay"])
        assertEquals("Алтайский край", labels["altayskiy"])
        assertEquals("Москва", labels["moskva"])
        assertEquals("Ярославская область", labels["yaroslavskaya"])
    }

    @Test fun controlArchiveMatchesBothRepositoriesAndTheLegacyRelease() {
        val zip = File(fixtures, "control/catalog-full-2026-11-29.zip").readBytes()
        assertEquals(11_455, zip.size)
        assertEquals("1b63102dd323657dd8a32310b1b83014595217b283b0ad8ac13f9e8bd466ef14", sha256(zip))
        val set = store("control").active()
        val legacy = File(fixtures.parentFile, "legacy-release/index.json").readBytes()
        ZipFile(File(fixtures, "control/catalog-full-2026-11-29.zip")).use { archive ->
            val old = loadCatalogSet(CatalogReader { path ->
                if (path == "index.json") legacy else {
                    val entry = archive.entries().asSequence().single { it.name.endsWith("/$path") }
                    archive.getInputStream(entry).use { it.readBytes() }
                }
            })
            assertEquals(old.catalogs, set.catalogs)
        }
        assertEquals(mapOf("moskva" to 52, "yaroslavl" to 23), set.catalogs.associate { it.region.id to it.stations.size })
        assertEquals(CatalogStation("moskva-radio-moskvy-1503", "Радио Москвы", 105300),
            set.catalogs.first { it.region.id == "moskva" }.stations.single { it.id == "moskva-radio-moskvy-1503" })
    }

    @Test fun pinnedDeliveryMatchesReleaseAndValidatesEveryCity() {
        val assets = File("src/main/assets/catalogs")
        val release = FullCatalogRelease.download(DirectoryCatalogReader(assets))
        assertEquals("v2026-11-29", release.pointer.tag)
        assertEquals(1_419_820, release.archive.size)
        assertEquals("816fa1d3fea4fa8e24f822b73de621ba30208a06154e917bb701e67bba204053", sha256(release.archive))
        val zip = File(assets, release.pointer.file)
        val start = System.nanoTime()
        release.pointer.open(zip, labels::get, verifyCities = true)
        val verified = System.nanoTime()
        val set = release.pointer.open(zip, labels::get, verifyCities = false)
        val indexed = System.nanoTime()
        assertEquals(23, set.catalog("yaroslavl")!!.stations.size)
        val selected = System.nanoTime()
        println("Full release on JVM (ms): verify=${(verified - start) / 1_000_000}, " +
            "directory=${(indexed - verified) / 1_000_000}, selected=${(selected - indexed) / 1_000_000}")
        assertEquals(2506, set.regions.size)
        assertEquals(85, set.regions.values.map { it.areaId }.toSet().size)
        assertEquals("moskva", set.regions.getValue("moskva").areaId)
        assertEquals("yaroslavskaya", set.regions.getValue("yaroslavl").areaId)
    }

    @Test fun namesKeepTheirCityIdsAndOwnStationCounts() {
        val set = store("places").active()
        val names = set.regions.mapValues { (id, region) ->
            "${region.areaName} / ${region.name} · ${set.catalog(id)!!.stations.size}"
        }
        assertEquals(mapOf(
            "krasnogvardeyskoe-1" to "Республика Адыгея / Красногвардейское · 1",
            "krasnogvardeyskoe-29" to "Ставропольский край / Красногвардейское · 3",
            "unid-5" to "Республика Дагестан / Населённый пункт не указан · 1",
            "unid-26" to "Красноярский край / Населённый пункт не указан · 1",
            "pugachev-65" to "Саратовская область / Пугачев · 1",
            "pugachyov-65" to "Саратовская область / Пугачёв · 6",
        ), names)
    }

    @Test fun missingPointerAndSecondTagWithEqualDateKeepTheActiveSnapshot() {
        val store = store("control")
        val installed = store.active()
        val oldRelease = DirectoryCatalogReader(File(fixtures.parentFile, "legacy-release"))
        assertTrue(store.install(oldRelease).exceptionOrNull() is java.io.FileNotFoundException)
        val places = reader("places")
        val tag2 = CatalogReader { name ->
            val raw = places.read(name)
            if (name == FULL_POINTER) JSONObject(String(raw)).put("tag", "v2026-11-29-2").toString().toByteArray() else raw
        }
        assertTrue(store.install(tag2).exceptionOrNull()?.message.orEmpty().contains("must be newer"))
        assertEquals(installed, store.active())
    }

    @Test fun damagedZipFailsAtTheOuterPointer() {
        val release = temp.newFolder()
        File(fixtures, "control").copyRecursively(release, overwrite = true)
        val zip = File(release, "catalog-full-2026-11-29.zip")
        val original = zip.readBytes()
        val store = CatalogStore(temp.newFolder(), catalogFixtureReader("2026-11-28"), areaLabel = labels::get)
        val active = store.active()
        zip.writeBytes(original.copyOf(original.size - 1))
        assertEquals("ZIP size", store.install(DirectoryCatalogReader(release)).exceptionOrNull()?.message)
        assertEquals(active, store.active())
        original[original.lastIndex] = (original.last().toInt() xor 1).toByte()
        zip.writeBytes(original)
        assertEquals("ZIP SHA-256", store.install(DirectoryCatalogReader(release)).exceptionOrNull()?.message)
        assertEquals(active, store.active())
    }

    @Test fun resetValidatesBundledBytesAndChecksParkingBeforeChangingThePointer() {
        var fail = false
        val builtin = reader("control")
        val store = CatalogStore(temp.newFolder(), CatalogReader { path ->
            if (fail && path.endsWith(".zip")) error("unavailable")
            builtin.read(path)
        }, areaLabel = labels::get)
        val installed = store.install(catalogFixtureReader()).getOrThrow()
        fail = true
        assertThrows(IllegalStateException::class.java) { store.reset() }
        fail = false
        assertEquals(installed, store.active())
        assertThrows(IllegalStateException::class.java) { store.reset { /* lost parking access */ } }
        assertEquals(installed, store.active())
    }

    @Test fun resetReadsTheBundledControlArchiveAgain() {
        val control = reader("control")
        var zipReads = 0
        val store = CatalogStore(temp.newFolder(), CatalogReader {
            if (it.endsWith(".zip")) zipReads++
            control.read(it)
        }, areaLabel = labels::get)
        val bundled = store.active()
        val installed = store.install(catalogFixtureReader()).getOrThrow()
        assertEquals(installed, store.active())
        store.reset()
        assertEquals(bundled.regions, store.active().regions)
        assertEquals(2, zipReads)
        assertEquals("Тест", installed.catalog("test")!!.region.name)
    }

    @Test fun failedUpgradePreservesOldInstallAndRefusesUnusedAreasOrUnsafePaths() {
        val store = store("control")
        val installed = store.install(catalogFixtureReader()).getOrThrow()
        for (change in listOf<(JSONObject) -> Unit>(
            { it.getJSONArray("areas").put("altay") },
            { it.getJSONArray("regions").getJSONObject(0).put("file", "../test.json") },
            { it.getJSONArray("regions").getJSONObject(0).put("revision", "2026-02-31") },
            { it.put("areas", JSONArray((1..257).map(Int::toString))) },
        )) {
            assertTrue(store.install(catalogFixtureReader("2026-12-01", editDirectory = change)).isFailure)
            assertEquals(installed, store.active())
        }
    }

    @Test fun reopeningAfterInterruptedBuiltinCopyReclaimsStagingAndKeepsTheActiveZip() {
        val dir = temp.newFolder()
        val store = CatalogStore(dir, reader("control"), areaLabel = labels::get)
        val old = store.active()
        val orphan = File(dir, "builtin-123.tmp").apply { writeBytes(ByteArray(4096)) }
        assertEquals(old.regions, store.active().regions)
        assertFalse(orphan.exists())
        assertEquals(52, old.catalog("moskva")!!.stations.size)
    }

    @Test fun missingOrCorruptCountsAreRebuiltFromTheVerifiedArchive() {
        val dir = temp.newFolder()
        val store = CatalogStore(dir, reader("places"), areaLabel = labels::get)
        val expected = store.active().catalogs.associate { it.region.id to it.stations.size }
        val cache = File(dir, "counts")
        assertTrue(cache.delete())
        assertEquals(expected, store.active().stationCounts)
        cache.writeText("broken")
        assertEquals(expected, store.active().stationCounts)
    }

    @Test fun heldSnapshotReadsItsVerifiedBytesAfterBackingFileWasTruncated() {
        val dir = temp.newFolder()
        val store = CatalogStore(dir, reader("control"), areaLabel = labels::get)
        val snapshot = store.active()
        dir.listFiles()!!.single { it.extension == "zip" }.writeText("incomplete")
        assertEquals(23, snapshot.catalog("yaroslavl")!!.stations.size)
    }

    @Test fun malformedOrOversizePointerCannotStartAnArchiveRequest() {
        val control = reader("control")
        val pointer = control.read(FULL_POINTER)
        val changes = listOf<Pair<String, Any>>("schema" to "2", "revision" to "2026-02-30",
            "tag" to "v2026-11-29-1", "tag" to "v2026-11-30", "file" to "../catalog-full-2026-11-29.zip",
            "size" to 0, "size" to 8_388_609, "size" to 1.5, "sha256" to "F".repeat(64))
        val invalid = changes.map { (key, value) -> JSONObject(String(pointer)).put(key, value).toString().toByteArray() } +
            listOf(ByteArray(4097) { 32 })
        for (raw in invalid) {
            val requested = mutableListOf<String>()
            val failure = runCatching { FullCatalogRelease.download(CatalogReader { requested.add(it); raw }) }
            assertTrue(failure.isFailure)
            assertEquals(listOf(FULL_POINTER), requested)
        }
    }

    @Test fun invalidExpandedSizesCannotReplaceTheActiveZip() {
        val store = store("control")
        val previous = store.active()
        val cases = listOf("directory.json" to 2_097_153, "regions/moskva/test.json" to 65_537)
        for ((path, size) in cases) {
            val output = java.io.ByteArrayOutputStream()
            java.util.zip.ZipOutputStream(output).use { zip ->
                for (member in listOf("directory.json", "regions/moskva/test.json")) {
                    zip.putNextEntry(java.util.zip.ZipEntry(member))
                    zip.write(ByteArray(if (member == path) size else 2))
                    zip.closeEntry()
                }
            }
            val archive = output.toByteArray()
            val next = catalogFixtureReader()
            val pointer = JSONObject(String(next.read(FULL_POINTER))).put("size", archive.size)
                .put("sha256", sha256(archive)).toString().toByteArray()
            val result = store.install(CatalogReader { if (it == FULL_POINTER) pointer else archive })
            assertTrue(result.exceptionOrNull()?.message?.contains("Oversize ZIP member") == true)
            assertEquals(previous, store.active())
        }
    }

    @Test fun migrationFromAnInstalledFlatReleaseOffersTheFullOfflineDirectory() {
        val dir = temp.newFolder()
        val legacy = DirectoryCatalogReader(File(fixtures.parentFile, "legacy-builtin"))
        val previous = CatalogStore(dir, legacy)
        previous.install(CatalogReader { name ->
            val bytes = legacy.read(name)
            if (name == "index.json") JSONObject(String(bytes)).put("revision", "2026-11-18").toString().toByteArray() else bytes
        }).getOrThrow()
        val migrated = CatalogStore(dir, reader("places"), areaLabel = labels::get).active()
        assertEquals(6, migrated.regions.size)
        assertEquals("Ставропольский край", migrated.regions.getValue("krasnogvardeyskoe-29").areaName)
    }

    @Test fun invalidUpdatesKeepTheInstalledSnapshot() {
        val store = CatalogStore(temp.newFolder(), catalogFixtureReader("2026-11-28"), areaLabel = labels::get)
        val installed = store.active()
        val cases = mapOf(
            "bad-city-hash" to "SHA-256", "duplicate-city" to "duplicate region id",
            "unknown-area" to "Unknown area", "missing-file" to "Missing city file",
        )
        assertEquals(cases.keys, File(fixtures, "invalid").list()!!.toSet())
        for ((case, reason) in cases) {
            val failure = store.install(reader("invalid/$case")).exceptionOrNull()
            assertTrue("$case: $failure", failure?.message?.contains(reason) == true)
            assertEquals(installed, store.active())
        }
        val previousApk = CatalogStore(temp.newFolder(), catalogFixtureReader("2026-11-28"), areaLabel = (labels - "saratovskaya")::get)
        val unknown = previousApk.install(reader("places")).exceptionOrNull()
        assertEquals("Для новой территории обновите приложение", unknown?.message)
        assertEquals(installed, store.active())
    }
}
