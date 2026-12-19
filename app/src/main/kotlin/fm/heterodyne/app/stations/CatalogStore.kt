package fm.heterodyne.app.stations

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.format.DateTimeParseException
import java.util.zip.ZipException
import org.json.JSONException

internal class IncompatibleCatalogZip(cause: Exception? = null) : IllegalArgumentException(cause)

/** writer и move позволяют проверить сбои записи и смены указателя. */
class CatalogStore(
    private val dir: File,
    private val builtin: CatalogReader,
    private val areaLabel: ((String) -> String?)? = null,
    private val move: (File, File) -> Unit = { from, to ->
        Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    },
    private val writer: (File, ByteArray) -> Unit = { file, bytes ->
        FileOutputStream(file).use { stream -> stream.write(bytes); stream.fd.sync() }
    },
) {
    fun active(): CatalogSet = synchronized(ioLock) {
        val pointed = pointedDirectory()
        val bundled = areaLabel?.let { bundledFull(it) } ?: loadCatalogSet(builtin)
        if (pointed != null) {
            cleanup(pointed)
            val installed = runCatching {
                val reader = DirectoryCatalogReader(pointed)
                if (areaLabel == null) loadCatalogSet(reader) else {
                    val pointer = FullCatalogPointer.parse(reader.readPointer())
                    pointer.open(File(pointed, pointer.file), areaLabel, verifyCities = false, countsFile = File(pointed, "counts"))
                }
            }.getOrNull()
            if (installed != null && installed.revision > bundled.revision) return@synchronized installed
        }
        bundled
    }

    private fun bundledFull(labels: (String) -> String?, refresh: Boolean = false): CatalogSet {
        val pointer = FullCatalogPointer.parse(builtin.readPointer())
        check(dir.isDirectory || dir.mkdirs())
        val tmp = File(dir, "builtin.tmp")
        dir.listFiles()?.filter { it == tmp || oldBuiltinTemporary.matches(it.name) }?.forEach { it.delete() }
        val cached = File(dir, "builtin-${pointer.hash}.zip")
        if (!refresh && cached.isFile) {
            runCatching { pointer.open(cached, labels, verifyCities = false, countsFile = File(dir, "counts")) }.getOrNull()?.let { return it }
        }
        val raw = builtin.readZip(pointer.tag, pointer.file)
        pointer.verify(raw)
        try {
            writer(tmp, raw)
            pointer.open(tmp, labels, verifyCities = true, countsFile = File(dir, "counts"))
            Files.move(tmp.toPath(), cached.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally { tmp.delete() }
        removeBuiltinCopies(keep = cached)
        return pointer.open(cached, labels, verifyCities = false, countsFile = File(dir, "counts"))
    }

    internal fun preview(archive: ByteArray): FullCatalogRelease = synchronized(ioLock) {
        if (archive.size > ZIP_LIMIT) throw CatalogSizeExceeded(ZIP_LIMIT)
        if (archive.isEmpty()) throw IncompatibleCatalogZip()
        check(dir.isDirectory || dir.mkdirs())
        val labels = checkNotNull(areaLabel)
        val tmp = File(dir, "shared.tmp")
        try {
            writer(tmp, archive)
            try {
                FullCatalogRelease.shared(tmp, archive, labels)
            } catch (failure: Exception) {
                when (failure) {
                    is UnknownCatalogArea -> throw failure
                    is IllegalArgumentException, is DateTimeParseException, is JSONException, is ZipException ->
                        throw IncompatibleCatalogZip(failure)
                    else -> throw failure
                }
            }
        } finally { tmp.delete() }
    }

    // A transient read failure can make active() fall back to the older bundled ZIP.
    internal fun revisionFloor(loaded: CatalogSet?) = maxOf(loaded?.revision.orEmpty(), active().revision)

    internal fun install(release: FullCatalogRelease, loaded: CatalogSet? = null,
        publish: (() -> Unit) -> Unit = { it() }): Result<CatalogSet> =
        installRevision(release.pointer.revision, publish, loaded) { next ->
            val pointer = release.pointer
            writer(File(next, FULL_POINTER), release.rawPointer)
            require(FullCatalogPointer.parse(DirectoryCatalogReader(next).readPointer()) == pointer)
            val archive = File(next, pointer.file)
            writer(archive, release.archive)
            pointer.open(archive, requireNotNull(areaLabel), verifyCities = true, countsFile = File(next, "counts"))
        }

    fun install(reader: CatalogReader, publish: (() -> Unit) -> Unit = { it() }): Result<CatalogSet> = runCatching {
        if (areaLabel != null) {
            val revision = active().revision
            val release = requireNotNull(FullCatalogRelease.downloadIfNewer(reader, revision)) { "Revision must be newer than $revision" }
            return install(release, publish = publish)
        }
        // Keep the exact bytes validated by the schema-1 loader for existing flat-set callers.
        val bytes = linkedMapOf<String, ByteArray>()
        val candidate = loadCatalogSet(CatalogReader { name -> reader.read(name).copyOf().also { bytes[name] = it } })
        installRevision(candidate.revision, publish) { next ->
            for ((name, raw) in bytes) writer(File(next, name), raw)
            require(loadCatalogSet(DirectoryCatalogReader(next)) == candidate) { "Written catalog differs" }
            candidate
        }.getOrThrow()
    }

    /** Only the pointer swap is inside the caller's parking guard. */
    private fun installRevision(revision: String, publish: (() -> Unit) -> Unit, loaded: CatalogSet? = null,
        prepare: (File) -> CatalogSet): Result<CatalogSet> = synchronized(ioLock) {
        runCatching {
            val floor = revisionFloor(loaded)
            require(revision > floor) { "Revision $revision must be newer than $floor" }
            check(dir.isDirectory || dir.mkdirs()) { "Cannot create catalog directory" }
            val next = Files.createTempDirectory(dir.toPath(), "rev-$revision-").toFile()
            val candidate = try {
                prepare(next).also { pointTo(next.name, publish) }
            } catch (failure: Exception) {
                runCatching { next.deleteRecursively() }
                throw failure
            }
            cleanup(next)
            candidate
        }
    }

    fun reset(publish: (() -> Unit) -> Unit = { it() }): CatalogSet = synchronized(ioLock) {
        check(dir.isDirectory || dir.mkdirs()) { "Cannot create catalog directory" }
        val bundled = areaLabel?.let { bundledFull(it, refresh = true) } ?: loadCatalogSet(builtin)
        pointTo("", publish)
        cleanup(null)
        bundled
    }

    private fun removeBuiltinCopies(keep: File) {
        dir.listFiles()?.filter { it != keep && it.name.matches(Regex("builtin-[0-9a-f]{64}\\.zip")) }
            ?.forEach { it.delete() }
    }

    private fun pointTo(name: String, publish: (() -> Unit) -> Unit) {
        val temporary = File(dir, "active.tmp")
        try {
            writer(temporary, name.toByteArray(Charsets.UTF_8))
            check(temporary.readText(Charsets.UTF_8) == name) { "Written catalog pointer differs" }
            var swapped = false
            try {
                publish {
                    move(temporary, File(dir, "active"))
                    swapped = true
                }
            } catch (failure: Exception) {
                if (!swapped) throw failure
            }
            check(swapped) { "Catalog publication cancelled" }
        } finally { temporary.delete() }
    }

    private fun pointedDirectory(): File? = try {
        val pointer = File(dir, "active")
        if (pointer.length() in 1..128) {
            val name = pointer.readText(Charsets.UTF_8)
            if (revisionDirectory.matches(name)) File(dir, name) else null
        } else null
    } catch (_: Exception) { null }

    private fun cleanup(keep: File?) {
        // Ошибка уборки не превращает уже выполненную замену в отказ.
        runCatching {
            File(dir, "active.tmp").delete()
            dir.listFiles()?.filter { revisionDirectory.matches(it.name) && it != keep }?.forEach {
                if (Files.isSymbolicLink(it.toPath())) it.delete() else it.deleteRecursively()
            }
        }
    }

    private companion object {
        val ioLock = Any()
        val oldBuiltinTemporary = Regex("builtin-[0-9]+\\.tmp")
        val revisionDirectory = Regex("rev-[0-9]{4}-[0-9]{2}-[0-9]{2}-[0-9]+")
    }
}
