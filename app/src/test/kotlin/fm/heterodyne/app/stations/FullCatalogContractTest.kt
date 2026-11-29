package fm.heterodyne.app.stations

import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Только малые примеры контракта. Городские байты проверяет действующий читатель schema 1. */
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

    // В тесте плоское представление соединяет городской файл с настоящими loadCatalogSet и CatalogStore.
    private fun reader(folder: File, dictionary: Map<String, String> = labels): CatalogReader {
        val files by lazy { flatFiles(folder, dictionary) }
        return CatalogReader { name -> files.getValue(name) }
    }

    private fun flatFiles(folder: File, dictionary: Map<String, String>): Map<String, ByteArray> {
        val pointer = JSONObject(File(folder, "catalog-full.json").readText())
        val revision = pointer.getString("revision")
        require(pointer.getString("tag").matches(Regex("v$revision(?:-(?:[2-9]|[1-9][0-9]+))?")))
        require(pointer.getInt("schema") == 2 && pointer.getString("file") == "catalog-full-$revision.zip")
        val file = File(folder, pointer.getString("file"))
        require(file.length() == pointer.getLong("size")) { "ZIP size" }
        require(sha256(file.readBytes()) == pointer.getString("sha256")) { "ZIP SHA-256" }
        val files = mutableMapOf<String, ByteArray>()
        ZipFile(file).use { zip ->
            val directory = JSONObject(zip.getInputStream(zip.getEntry("directory.json")).reader(Charsets.UTF_8).readText())
            require(directory.getInt("schema") == 2 && directory.getString("revision") == revision)
            val areas = directory.getJSONArray("areas")
            val areaIds = (0 until areas.length()).map { areas.getString(it) }
            require(areaIds.distinct() == areaIds && areaIds.all { it.matches(Regex("[a-z0-9]+(-[a-z0-9]+)*")) })
            val rows = directory.getJSONArray("regions")
            for (i in 0 until rows.length()) {
                val row = rows.getJSONObject(i)
                val area = row.getString("areaId")
                val id = row.getString("id")
                require(area in areaIds) { "Unknown area" }
                val path = "regions/$area/$id.json"
                require(row.getString("file") == path)
                val entry = requireNotNull(zip.getEntry(path)) { "Missing city file" }
                files["$id.json"] = zip.getInputStream(entry).readBytes()
                row.put("file", "$id.json")
            }
            val names = areaIds.map { dictionary[it] }
            require(names.all { !it.isNullOrBlank() } && names.distinct() == names) {
                "Для новой территории обновите приложение"
            }
            directory.put("schema", 1)
            files["index.json"] = directory.toString().toByteArray()
        }
        return files
    }

    private fun reader(example: String, dictionary: Map<String, String> = labels) =
        reader(File(fixtures, example), dictionary)

    private fun withRevision(source: CatalogReader, revision: String) = CatalogReader { name ->
        val bytes = source.read(name)
        if (name == "index.json") {
            JSONObject(bytes.toString(Charsets.UTF_8)).put("revision", revision).toString().toByteArray()
        } else bytes
    }

    private fun olderStore() = CatalogStore(temp.newFolder(), withRevision(reader("places"), "2026-11-28"))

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
        val full = reader("control")
        val legacy = File(fixtures.parentFile, "legacy-release/index.json").readBytes()
        val oldSet = loadCatalogSet(CatalogReader { if (it == "index.json") legacy else full.read(it) })
        val set = loadCatalogSet(full)
        assertEquals(oldSet, set)
        assertEquals(mapOf("moskva" to 52, "yaroslavl" to 23), set.catalogs.associate { it.region.id to it.stations.size })
        assertEquals(CatalogStation("moskva-radio-moskvy-1503", "Радио Москвы", 105300),
            set.catalogs.first { it.region.id == "moskva" }.stations.single { it.id == "moskva-radio-moskvy-1503" })
    }

    @Test fun namesKeepTheirCityIdsAndOwnStationCounts() {
        val full = reader("places")
        val rows = JSONObject(full.read("index.json").toString(Charsets.UTF_8)).getJSONArray("regions")
        val areas = (0 until rows.length()).map { rows.getJSONObject(it) }.associate { it.getString("id") to it.getString("areaId") }
        val names = loadCatalogSet(full).catalogs.associate {
            it.region.id to "${labels.getValue(areas.getValue(it.region.id))} / ${it.region.name} · ${it.stations.size}"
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
        val store = olderStore()
        val installed = store.install(reader("control")).getOrThrow()
        val oldRelease = File(fixtures.parentFile, "legacy-release")
        assertTrue(store.install(reader(oldRelease)).exceptionOrNull() is java.io.FileNotFoundException)
        assertEquals(installed, store.active())

        val secondTag = temp.newFolder()
        File(fixtures, "places").copyRecursively(secondTag, overwrite = true)
        val file = File(secondTag, "catalog-full.json")
        val pointer = JSONObject(file.readText())
        file.writeText(pointer.put("tag", "v2026-11-29-2").toString())
        val sameDate = store.install(reader(secondTag))
        assertTrue(sameDate.exceptionOrNull()?.message.orEmpty().contains("must be newer"))
        assertEquals(installed, store.active())
        val fresh = olderStore()
        assertEquals(loadCatalogSet(reader("places")), fresh.install(reader(secondTag)).getOrThrow())
    }

    @Test fun damagedZipFailsAtTheOuterPointer() {
        val release = temp.newFolder()
        File(fixtures, "control").copyRecursively(release, overwrite = true)
        val zip = File(release, "catalog-full-2026-11-29.zip")
        val original = zip.readBytes()
        val store = olderStore()
        val active = store.install(reader("control")).getOrThrow()
        zip.writeBytes(original.copyOf(original.size - 1))
        assertEquals("ZIP size", store.install(reader(release)).exceptionOrNull()?.message)
        assertEquals(active, store.active())
        original[original.lastIndex] = (original.last().toInt() xor 1).toByte()
        zip.writeBytes(original)
        assertEquals("ZIP SHA-256", store.install(reader(release)).exceptionOrNull()?.message)
        assertEquals(active, store.active())
    }

    @Test fun resetReadsTheBundledControlArchiveAgain() {
        val store = CatalogStore(temp.newFolder(), CatalogReader { name -> reader("control").read(name) })
        val next = withRevision(reader("places"), "2026-11-30")
        val installed = store.install(next).getOrThrow()
        assertEquals(installed, store.active())
        assertNotEquals(loadCatalogSet(reader("control")), installed)
        store.reset()
        assertEquals(loadCatalogSet(reader("control")), store.active())
    }

    @Test fun invalidUpdatesKeepTheInstalledSnapshot() {
        val store = olderStore()
        val installed = store.install(reader("control")).getOrThrow()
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
        val unknown = store.install(reader("places", labels - "saratovskaya")).exceptionOrNull()
        assertEquals("Для новой территории обновите приложение", unknown?.message)
        assertEquals(installed, store.active())
    }
}
