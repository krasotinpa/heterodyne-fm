package fm.heterodyne.bench

internal interface BenchPort : AutoCloseable {
    fun control(type: Int, request: Int, value: Int, index: Int, data: ByteArray, timeoutMs: Int): Int
    fun claimZero(): Int
    fun releaseZero(): Int
}

private class Write(val value: Int, val index: Int, vararg val bytes: Byte)

private val setup = listOf(
    Write(0x2000, 0x0110, 0x09),
    Write(0x2158, 0x0110, 0x00, 0x02),
    Write(0x2148, 0x0110, 0x10, 0x02),
    Write(0x300b, 0x0210, 0x22),
    Write(0x3000, 0x0210, 0xe8.toByte()),
)
private val shutdown = Write(0x3000, 0x0210, 0x20)

private class Stopped(message: String) : Exception(message)

internal fun runBench(ticket: BenchTicket, open: () -> BenchPort?, current: () -> Boolean, log: (String) -> Unit): Boolean {
    var port: BenchPort? = null
    var claimed = false
    var passed = false
    fun <T> admitted(operation: () -> T): T {
        if (!ticket.admit(current)) throw Stopped("Выбранный сеанс недоступен")
        return try { operation() } finally { ticket.returned() }
    }
    fun bestEffortLog(message: String) {
        try {
            log(message)
        } catch (_: Exception) {
            passed = false
        }
    }

    try {
        log("Проверка допуска перед OPEN")
        val link = admitted(open) ?: throw Stopped("Android не открыл устройство")
        port = link
        log("OPEN выполнен")
        val config = ByteArray(1)
        log("IN 80/08/0000/0000 len=1 timeout=1000")
        val count = admitted { link.control(0x80, 8, 0, 0, config, 1000) }
        log("GET_CONFIGURATION rc=$count data=" + if (count == 1) "%02x".format(config[0]) else "—")
        if (count != 1 || config[0] != 1.toByte()) throw Stopped("Нет подтверждения конфигурации 01")
        log("CLAIM IF 0, без принудительного захвата")
        val claim = admitted(link::claimZero)
        claimed = claim == 0
        log("CLAIM rc=$claim")
        if (!claimed) throw Stopped("Интерфейс 0 недоступен")

        // No tuner operations exist in this APK. The last write is reachable only
        // after five full-length successes on the same live connection.
        for (write in setup + shutdown) {
            val bytes = write.bytes.copyOf()
            val payload = bytes.joinToString(" ") { "%02x".format(it) }
            log("OUT 40/00/%04x/%04x len=%d data=%s timeout=300".format(write.value, write.index, bytes.size, payload))
            val actual = admitted { link.control(0x40, 0, write.value, write.index, bytes, 300) }
            log("OUT rc=$actual")
            if (actual != bytes.size) throw Stopped("Запись не подтверждена")
        }
        passed = true
    } catch (e: Exception) {
        bestEffortLog("ОСТАНОВКА: " + if (e is Stopped) e.message else e.javaClass.simpleName)
    } catch (e: LinkageError) {
        bestEffortLog("ОСТАНОВКА: ${e.javaClass.simpleName}")
    } finally {
        val link = port
        if (link != null) {
            try {
                if (claimed) {
                    val rc = link.releaseZero()
                    if (rc != 0) passed = false
                    bestEffortLog("RELEASE IF 0 rc=$rc")
                }
            } catch (e: Exception) {
                passed = false
                bestEffortLog("RELEASE: ${e.javaClass.simpleName}")
            } finally {
                try {
                    link.close()
                    bestEffortLog("CLOSE выполнен")
                } catch (e: Exception) {
                    passed = false
                    bestEffortLog("CLOSE: ${e.javaClass.simpleName}")
                }
            }
        }
    }
    bestEffortLog(if (passed) "ИТОГ: PASSED" else "ИТОГ: FAILED")
    return passed
}
