package fm.heterodyne.bench

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

class BenchActivity : Activity() {
    private val usb by lazy { getSystemService(UsbManager::class.java) }
    private val binding = BenchBinding()
    private var journal: BenchJournal? = null
    private var saving: File? = null
    private val permissionAction get() = "$packageName.USB_PERMISSION"
    private val completeAction get() = "$packageName.CYCLE_FINISHED"
    private val supported get() = isBenchEnvironment()

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = action("Событие USB") {
            when (intent.action) {
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    @Suppress("DEPRECATION")
                    val device = intent.getParcelableExtra<UsbDevice>(UsbManager.EXTRA_DEVICE) ?: return@action
                    val wasSelected = binding.selected == device.deviceName
                    binding.detached(device.deviceName)
                    if (wasSelected) show("Выбранный SDR6 отключён. Начните привязку заново.")
                }
                permissionAction -> {
                    val chosen = chosen() ?: return@action
                    show(if (usb.hasPermission(chosen)) "Разрешение получено. Для опыта нажмите «Запустить один цикл»."
                         else "BLOCKED. Разрешение USB отсутствует. Управляющие запросы не отправлены.")
                }
            }
        }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        setContentView(R.layout.bench)
        findViewById<Button>(R.id.arm).setOnClickListener { action("Привязка") { arm() } }
        findViewById<Button>(R.id.select).setOnClickListener { action("Выбор и разрешение Android") { select() } }
        findViewById<Button>(R.id.run).setOnClickListener { action("Проверка допуска") { startCycle() } }
        findViewById<Button>(R.id.save).setOnClickListener { action("Экспорт", recordFailure = false) { save() } }
        saving = state?.getString("export")?.let { File(filesDir.resolve("reports"), it) }
        val filter = IntentFilter(permissionAction).apply {
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            addAction(completeAction)
        }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, filter, RECEIVER_NOT_EXPORTED)
        else @Suppress("UnspecifiedRegisterReceiverFlag") registerReceiver(receiver, filter)
        status(getString(if (supported) R.string.initial else R.string.unsupported))
        buttons()
    }

    private fun status(message: String) { findViewById<TextView>(R.id.status).text = message }

    private fun show(message: String) {
        journal?.event(message)
        status(message)
    }

    private fun action(step: String, recordFailure: Boolean = true, block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            binding.clear()
            val reason = "BLOCKED. $step: ${e.javaClass.simpleName}"
            try {
                if (recordFailure) journal?.event(reason)
                status(reason)
            } catch (journalError: Exception) {
                status("$reason. Журнал недоступен: ${journalError.javaClass.simpleName}")
            }
        }
        buttons()
    }

    private fun buttons() {
        findViewById<Button>(R.id.arm).isEnabled = supported && !busy.get()
        findViewById<Button>(R.id.select).isEnabled = supported && !busy.get() && binding.armed
        findViewById<Button>(R.id.run).isEnabled = supported && !busy.get() && binding.selected != null && chosen()?.let(usb::hasPermission) == true
        findViewById<Button>(R.id.save).isEnabled = !busy.get() && BenchJournal.latest(filesDir) != null
    }

    private fun chosen(): UsbDevice? = usb.family().singleOrNull()?.takeIf { it.deviceName == binding.selected }

    private fun arm() {
        if (!supported || busy.get()) return
        journal = BenchJournal.start(filesDir)
        val devices = usb.family()
        if (binding.arm(devices.map { it.deviceName })) {
            show("Android видит 0 устройств 0bda:2838. Подключите именно ваш SDR6 V4. Если другие программы не запускали Тюнер после подключения, нажмите «Выбрать подключённый SDR6».")
        } else {
            show("BLOCKED. Сначала отключите SDR6. Устройств 0bda:2838 в Android: ${devices.size}.")
        }
    }

    private fun select() {
        if (!supported || busy.get() || !binding.armed) return
        val devices = usb.family()
        val device = devices.singleOrNull()
        if (!binding.select(devices.map { it.deviceName }, device?.matchesMap() == true) || device == null) {
            show("BLOCKED. Выбор не выполнен. Устройств 0bda:2838: ${devices.size}. Нужен один SDR6 с проверенной картой интерфейсов.")
            return
        }
        show("Оператор выбрал подключённый экземпляр и подтвердил, что Тюнер не запускался: 0bda:2838, IF 0, вход 81. Требуется разрешение Android.")
        if (usb.hasPermission(device)) {
            show("Разрешение получено. Для опыта нажмите «Запустить один цикл».")
        } else {
            val result = PendingIntent.getBroadcast(this, 0, Intent(permissionAction).setPackage(packageName),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            usb.requestPermission(device, result)
        }
    }

    private fun startCycle() {
        if (!supported || busy.get()) return
        val log = journal ?: return
        val family = usb.family()
        val device = family.singleOrNull()
        val allowed = device != null && usb.hasPermission(device) && device.matchesMap() &&
            device.manufacturerName == "Realtek" && device.productName == "RTL2838UHIDIR"
        val ticket = binding.take(family.map { it.deviceName }, allowed)
        if (ticket == null || device == null) {
            show("BLOCKED. Сеанс прекращён до открытия. Проверьте выбор, разрешение и строки Realtek / RTL2838UHIDIR.")
            return
        }
        if (!busy.compareAndSet(false, true)) return
        status("Короткий цикл выполняется…")
        Thread({
            try {
                runBench(ticket, { usb.openBench(device) }, {
                    usb.family().singleOrNull()?.deviceName == ticket.key && usb.hasPermission(device)
                }, log::event).also { passed ->
                    runOnUiThread {
                        if (!isDestroyed) status(if (passed) "Цикл завершён. Сохраните отчёт." else "Цикл остановлен. Сохраните отчёт.")
                    }
                }
            } finally {
                busy.set(false)
                sendBroadcast(Intent(completeAction).setPackage(packageName))
                runOnUiThread { if (!isDestroyed) buttons() }
            }
        }, "SDR6-bench").start()
    }

    private fun save() {
        val file = BenchJournal.latest(filesDir) ?: return
        saving = file
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType("text/plain").putExtra(Intent.EXTRA_TITLE, file.name)
        startActivityForResult(intent, EXPORT)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != EXPORT) return
        val file = saving
        saving = null
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null || file == null) return
        action("Запись файла отчёта", recordFailure = false) {
            checkNotNull(contentResolver.openOutputStream(uri)).use { output -> file.inputStream().use { it.copyTo(output) } }
            status("Отчёт сохранён.")
        }
    }

    override fun onSaveInstanceState(state: Bundle) {
        state.putString("export", saving?.name)
        super.onSaveInstanceState(state)
    }

    override fun onResume() { super.onResume(); buttons() }

    override fun onStop() {
        if (busy.get()) binding.clear()
        super.onStop()
    }

    override fun onDestroy() {
        binding.clear()
        unregisterReceiver(receiver)
        super.onDestroy()
    }

    companion object {
        private val busy = AtomicBoolean()
        private const val EXPORT = 1
    }
}
