package fm.heterodyne.app.stations

import java.io.File
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipFile

internal const val FULL_POINTER = "catalog-full.json"
internal const val POINTER_LIMIT = 4 * 1024
private const val DIRECTORY = "directory.json"
private const val DIRECTORY_LIMIT = 2 * 1024 * 1024
private const val TOTAL_LIMIT = 16 * 1024 * 1024
private const val MAX_CITIES = 8192

internal class UnknownCatalogArea : IllegalArgumentException("Для новой территории обновите приложение")

internal data class FullCatalogPointer(val revision: String, val tag: String, val file: String, val size: Int, val hash: String) {
    companion object {
        fun parse(bytes: ByteArray): FullCatalogPointer {
            val root = json(bytes, POINTER_LIMIT)
            require(integer(root.get("schema")) == 2) { "Unknown pointer schema" }
            val revision = date(root.get("revision"))
            val tag = root.strictString("tag")
            require(tag.matches(Regex("v$revision(?:-(?:[2-9]|[1-9][0-9]+))?"))) { "Invalid release tag" }
            val file = root.strictString("file")
            require(file == "catalog-full-$revision.zip") { "Invalid ZIP name" }
            val size = integer(root.get("size"))
            require(size in 1..ZIP_LIMIT) { "ZIP size" }
            val hash = root.strictString("sha256")
            require(hashPattern.matches(hash)) { "Invalid ZIP SHA-256" }
            return FullCatalogPointer(revision, tag, file, size, hash)
        }
    }

    fun verify(bytes: ByteArray) {
        require(bytes.size == size) { "ZIP size" }
        require(sha256(bytes) == hash) { "ZIP SHA-256" }
    }
}

internal class FullCatalogRelease private constructor(val pointer: FullCatalogPointer, val rawPointer: ByteArray, val archive: ByteArray) {
    companion object {
        // A shared ZIP carries no release pointer. Bind the local pointer to the bytes we checked.
        fun shared(file: File, archive: ByteArray, labels: (String) -> String?): FullCatalogRelease {
            val revision = ZipFile(file).use { zip ->
                date(json(zip.bytes(DIRECTORY, DIRECTORY_LIMIT), DIRECTORY_LIMIT).get("revision"))
            }
            val raw = org.json.JSONObject().put("schema", 2).put("revision", revision)
                .put("tag", "v$revision").put("file", "catalog-full-$revision.zip")
                .put("size", archive.size).put("sha256", sha256(archive)).toString().toByteArray()
            val pointer = FullCatalogPointer.parse(raw)
            pointer.open(file, labels, verifyCities = true)
            return FullCatalogRelease(pointer, raw, archive)
        }

        fun download(reader: CatalogReader) = requireNotNull(downloadIfNewer(reader, null))

        fun downloadIfNewer(reader: CatalogReader, activeRevision: String?,
            beforeArchive: () -> Unit = {}): FullCatalogRelease? {
            val raw = reader.readPointer()
            val pointer = FullCatalogPointer.parse(raw)
            if (activeRevision != null && pointer.revision <= activeRevision) return null
            beforeArchive()
            val archive = reader.readZip(pointer.tag, pointer.file)
            pointer.verify(archive)
            return FullCatalogRelease(pointer, raw, archive)
        }
    }
}

private data class CityFile(val region: Region, val path: String, val revision: String, val hash: String) {
    fun read(zip: ZipFile): Catalog {
        val raw = zip.bytes(path, REGION_LIMIT)
        return parseCity(raw, region.id, region.name, revision, hash)
    }
}

private fun ZipFile.bytes(path: String, limit: Int): ByteArray {
    val entry = requireNotNull(getEntry(path)) { "Missing city file: $path" }
    require(entry.size in 0L..limit.toLong())
    val raw = getInputStream(entry).use { it.boundedBytes(entry.size.toInt()) }
    require(entry.size == raw.size.toLong() && CRC32().apply { update(raw) }.value == entry.crc) { "Invalid ZIP member" }
    return raw
}

// Bind the compact counts in directory order to the exact archive. Cache damage only costs a rescan.
private fun FullCatalogPointer.stationCounts(cities: Map<String, CityFile>, zip: ZipFile,
    cache: File?, verifyCities: Boolean): Map<String, Int> {
    fun checksum(data: String) = sha256((hash + data).toByteArray())
    if (!verifyCities && cache != null) {
        runCatching {
            val text = cache.inputStream().use { it.boundedBytes(64 + MAX_CITIES * 4) }.decodeToString()
            val data = text.drop(64)
            require(text.take(64) == checksum(data))
            val counts = data.split(',').map(String::toInt)
            require(counts.size == cities.size && counts.all { it in 1..500 })
            return cities.keys.zip(counts).toMap()
        }
    }
    val counts = cities.mapValues { it.value.read(zip).stations.size }
    if (cache != null) runCatching {
        val data = counts.values.joinToString(",")
        cache.writeText(checksum(data) + data)
    }
    return counts
}

/** Installation checks every city. A verified, byte-identical ZIP needs only its directory and counts on restart. */
internal fun FullCatalogPointer.open(fileOnDisk: File, areaLabel: (String) -> String?, verifyCities: Boolean,
    countsFile: File? = null): CatalogSet {
    require(fileOnDisk.length() == size.toLong()) { "ZIP size" }
    val original = fileOnDisk.inputStream().use { it.boundedBytes(size) }
    verify(original)
    return ZipFile(fileOnDisk).use { zip ->
        require(zip.size() in 2..MAX_CITIES + 1) { "Invalid number of ZIP members" }
        val paths = mutableSetOf<String>()
        var total = 0L
        for (entry in zip.entries()) {
            require(paths.add(entry.name) && !entry.isDirectory) { "Duplicate or directory ZIP entry" }
            require(entry.method == ZipEntry.STORED || entry.method == ZipEntry.DEFLATED)
            val limit = if (entry.name == DIRECTORY) DIRECTORY_LIMIT else REGION_LIMIT
            require(entry.size in 0L..limit.toLong()) { "Oversize ZIP member" }
            total += entry.size
            require(total <= TOTAL_LIMIT) { "Unpacked ZIP exceeds limit" }
        }
        val directory = json(zip.bytes(DIRECTORY, DIRECTORY_LIMIT), DIRECTORY_LIMIT)
        require(integer(directory.get("schema")) == 2 && date(directory.get("revision")) == revision) { "Invalid directory revision or schema" }
        val areas = directory.getJSONArray("areas")
        require(areas.length() in 1..256) { "Invalid area count" }
        val labels = mutableMapOf<String, String>()
        for (i in 0 until areas.length()) {
            val id = areas.get(i)
            require(id is String && identifier.matches(id) && id !in labels) { "Invalid or duplicate area" }
            labels[id] = areaLabel(id)?.takeIf { it.isNotBlank() } ?: throw UnknownCatalogArea()
        }
        val cities = linkedMapOf<String, CityFile>()
        val rows = directory.getJSONArray("regions")
        require(rows.length() in 1..MAX_CITIES) { "Invalid region count" }
        for (i in 0 until rows.length()) {
            val row = rows.getJSONObject(i)
            val id = row.strictString("id")
            require(identifier.matches(id) && id !in cities) { "Invalid or duplicate region id" }
            val area = row.strictString("areaId")
            val label = requireNotNull(labels[area]) { "Unknown area" }
            val path = row.strictString("file")
            require(path == "regions/$area/$id.json" && paths.remove(path)) { "Missing city file or invalid path" }
            val hash = row.strictString("sha256")
            require(hashPattern.matches(hash)) { "Invalid city SHA-256" }
            val region = Region(id, name(row.get("name")), label, area)
            cities[id] = CityFile(region, path, date(row.get("revision")), hash)
        }
        require(cities.values.map { it.region.areaId }.toSet() == labels.keys) { "Unreferenced area" }
        require(paths == setOf(DIRECTORY)) { "Unexpected ZIP member" }
        val counts = stationCounts(cities, zip, countsFile, verifyCities)
        CatalogSet(revision, cities.mapValues { it.value.region }, counts) { id ->
            cities[id]?.let { city ->
                try {
                    ZipFile(fileOnDisk).use(city::read)
                } catch (_: Exception) {
                    // Keep serving the verified snapshot if its disk copy was damaged or retired.
                    ZipInputStream(original.inputStream()).use { stream ->
                        while (checkNotNull(stream.nextEntry).name != city.path) stream.closeEntry()
                        parseCity(stream.boundedBytes(REGION_LIMIT), city.region.id, city.region.name, city.revision, city.hash)
                    }
                }
            }
        }
    }
}
