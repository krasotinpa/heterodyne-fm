# Проброс USB в Windows Android Emulator · #393

**6 декабря 2026 года.** В Windows Emulator 37.3.10 приложение Android 11 увидело одно программное USB-устройство `46f4:0001`. Для этого понадобились виртуальный контроллер EHCI и объявленная в образе возможность USB host. На исходном образе Google Play приложение получило пустой список при том же устройстве в ядре. В опыте участвовали только модели QEMU. Участок от физического порта Windows через `usb-host` остался непроверенным. [Измерения и хеши](../../evidence/avd-usb-393/observations.json) · [Задача #393](https://github.com/krasotinpa/heterodyne-fm/issues/393)

```text
Физический USB Windows → usb-host ─┐  участок не испытывался
                                 ├→ виртуальный контроллер → ядро Android → UsbHostManager → приложение
            программный usb-bot ─┘  проверенный вход через EHCI
```

## Измерения на ноутбуке

Использованы Windows 11 x64, Windows Emulator 37.3.10 (build 16970787) и два образа API 30 x86_64 ревизии 10. Для Google Play взята та же системная сборка 7027799, что у пользовательского `Pixel_4`. Для AOSP взята проверенная по SHA-256 копия сборки 10067904 из WSL2 Ubuntu 26.04.1 LTS. Все сеансы использовали временные AVD с новыми пользовательскими данными и отдельный Windows ADB server. [Исходный опыт Pixel_4](https://github.com/krasotinpa/heterodyne-fm/issues/353#issuecomment-7461354755)

| Образ и опыт | Что видел QEMU | Что видело гостевое ядро | USB host / служба | Устройств у приложения |
|---|---|---|---|---:|
| Google Play, `-usb`, без дополнительного устройства | Контрольный запуск | Только корневой концентратор `dummy_hcd` | Нет / нет | 0 |
| Google Play, явный xHCI и `usb-serial` с пустым символьным каналом | QEMU USB Serial, 12 Мбит/с | Только `dummy_hcd`. Драйвер xHCI в этом ядре отключён | Нет / нет | 0 |
| Google Play, явный EHCI, пустая шина | `info usb` пуст | Есть дополнительный корневой концентратор PCI EHCI | Нет / нет | 0 |
| Google Play, тот же EHCI и `usb-bot` | QEMU USB MSD, 480 Мбит/с | Появились дочерний узел `1-1` и интерфейс `1-1:1.0` | Нет / нет | 0 |
| AOSP userdebug, EHCI и `usb-bot`, исходные разрешения | Та же программная модель | Узел `1-1` | Нет / нет | 0 |
| Тот же AOSP и устройство, добавлен XML USB host | Тот же сеанс QEMU | `1-1` с VID/PID `46f4:0001` | Есть / есть | **1** |
| Тот же AOSP и устройство, исходный каталог разрешений возвращён | Тот же сеанс QEMU | `1-1` с тем же VID/PID | Нет / нет | **0** |

`usb-bot` — программное USB-устройство класса хранения. Носитель к модели не подключали. Скорость 480 Мбит/с взята из QEMU Monitor Protocol (QMP), а не из измерения пропускной способности. Конфигурации обоих ядер содержат `CONFIG_USB_EHCI_HCD=y` и `CONFIG_USB_EHCI_PCI=y`. Драйверы xHCI, UHCI и OHCI отключены. Узел PCI EHCI проверен по ссылкам в sysfs гостя. Отсутствие драйвера последовательного порта само по себе не мешает USB-перечислению.

В AOSP-опыте штатный XML `android.hardware.usb.host` помещён в отдельную копию каталога разрешений. Её временно подставили в `/vendor/etc/permissions` собственного userdebug-гостя. Хеши всех исходных XML в копии совпали. После каждого изменения перезапускали zygote, проверяли новый процесс system_server и разблокировку пользователя. Перед запросом приложения adbd возвращали к UID 2000. Один и тот же APK под UID 10130 увидел **0 → 1 → 0**. Для этого хватило чтения списка UsbManager. Физических устройств, запроса разрешения USB, открытия и управляющих передач приложением в опыте не было.

Первая попытка через перезагрузку временного userdebug-образа не дошла до контрольного чтения. При полном перезапуске служб в другом сеансе появился UsbHostManager, но instrumentation не успела вернуть результат. В таблицу принят завершённый обратимый опыт с перезапуском zygote и результатом приложения во всех трёх состояниях.

Локальные оригиналы находятся в `raw/avd-usb-393/20261206T180814Z/`. Журнал действий связывает команды с UTC, монотонным временем и кодами возврата. Ответы QMP поступали через стандартные потоки процесса Windows. Свойства и список SDK получены через ADB из гостя. Целевой APK стенда имел версию `0.1.0+d8de7f2`. Первые три контроля использовали прежний тестовый APK, где `BenchSmokeTest` проверяет пустой список. В повторе Google Play и во всех трёх состояниях AOSP новый тестовый APK вернул VID/PID под UID приложения. В исходных логах есть локальные пути, поэтому в публичную [сводку](../../evidence/avd-usb-393/observations.json) вынесены измеренные значения и SHA-256 исходных файлов.

## Версия и операции моста

Google объявил поддержку `usb-host` для Windows в версии 30.0.26. В примере Google VID/PID выбирают устройство. Местный `emulator/source.properties` и каталог Google связывают 37.3.10 с Windows x64 build 16970787. В справке установленного исполняемого файла подтвердились тип `usb-host` и свойства `guest-reset`, `guest-resets-all`, `hostbus`, `hostaddr`, `hostport`, VID/PID. Явного фильтра по номеру интерфейса в этой справке нет. QMP выводит строку пакета `v2.12.0-19097-g85fa07f04ef`, но в [этом исходном дереве](https://android.googlesource.com/platform/external/qemu/+/85fa07f04ef62b698792169062c3b13e6415469c/source.properties) указана версия 30.3.5. Однозначная ревизия исходников всего установленного SDK-пакета не установлена. [Релиз 30.0.26](https://developer.android.com/studio/releases/emulator#other_new_features_and_enhancements) · [Релиз 37.3.10](https://developer.android.com/studio/releases/emulator#37-3-10) · [Каталог SDK](https://dl.google.com/android/repository/repository2-3.xml)

Следующая таблица описывает исходник Android Emulator **35.6.3** в коммите `ae9d18d2b6261179fbd57fffec720a04f7bfb053`. Вызов функции libusb показывает попытку операции. Физический результат зависит от драйвера, состояния устройства и подключения. [Версия исходника](https://android.googlesource.com/platform/external/qemu/+/ae9d18d2b6261179fbd57fffec720a04f7bfb053/source.properties) · [API libusb](https://libusb.sourceforge.io/api-1.0/group__libusb__dev.html)

| Когда | Что делает мост |
|---|---|
| Выбор устройства | Параметры адреса, порта и VID/PID относятся к устройству. Селектора разрешённых номеров интерфейсов у `usb-host` в этом дереве нет. [Свойства](https://android.googlesource.com/platform/external/qemu/+/ae9d18d2b6261179fbd57fffec720a04f7bfb053/hw/usb/host-libusb.c#1691) |
| Открытие | После `libusb_open` мост проверяет драйверы интерфейсов и пытается отсоединить активные, если backend поддерживает эту операцию. При успешном открытии функция не вызывает reset. Если открытие завершается ошибкой после получения handle, обработчик вызывает `libusb_reset_device`. [Открытие и ошибка](https://android.googlesource.com/platform/external/qemu/+/ae9d18d2b6261179fbd57fffec720a04f7bfb053/hw/usb/host-libusb.c#901) · [Условие отсоединения](https://android.googlesource.com/platform/external/qemu/+/ae9d18d2b6261179fbd57fffec720a04f7bfb053/hw/usb/host-libusb.c#1209) |
| Гость выбирает конфигурацию | Мост освобождает ранее занятые интерфейсы. При нескольких конфигурациях он также запрашивает смену конфигурации. Затем пытается занять интерфейсы активной конфигурации, пропуская ADB с классом/подклассом/протоколом `ff/42/01`. Ошибка захвата может дать гостю `STALL`. Даже если приложение занимает только IF 0, мост может попытаться занять IF 1. [Выбор конфигурации](https://android.googlesource.com/platform/external/qemu/+/ae9d18d2b6261179fbd57fffec720a04f7bfb053/hw/usb/host-libusb.c#1340) · [Цикл захвата](https://android.googlesource.com/platform/external/qemu/+/ae9d18d2b6261179fbd57fffec720a04f7bfb053/hw/usb/host-libusb.c#1255) |
| Гость сбрасывает устройство | По умолчанию `guest-reset=true`, `guest-resets-all=false`. В таком режиме обработчик пропускает сброс, если гостевой адрес равен нулю. При обоих флагах `false` он пропускает все гостевые сбросы. Правило действует только в этом обработчике. [Условия](https://android.googlesource.com/platform/external/qemu/+/ae9d18d2b6261179fbd57fffec720a04f7bfb053/hw/usb/host-libusb.c#1570) · [Значения по умолчанию](https://android.googlesource.com/platform/external/qemu/+/ae9d18d2b6261179fbd57fffec720a04f7bfb053/hw/usb/host-libusb.c#1702) |
| Закрытие, потеря устройства, штатный выход | С открытым handle мост освобождает захваченные интерфейсы и вызывает reset независимо от обоих флагов. При исчезновении устройства обработчик вызывает тот же путь закрытия. После физического отключения вызов не доказывает сброс на шине. [Закрытие, потеря и выход](https://android.googlesource.com/platform/external/qemu/+/ae9d18d2b6261179fbd57fffec720a04f7bfb053/hw/usb/host-libusb.c#1013) |

В Windows стандартная libusb не поддерживает проверку и отсоединение драйвера ядра этими функциями. Драйвер WinUSB также не умеет отправлять физический сброс устройства. Конкретный backend эмулятора и операции на порту в этом исследовании не измерены. [Поддержка функций по платформам](https://libusb.sourceforge.io/api-1.0/group__libusb__dev.html) · [Ограничения WinUSB](https://github.com/libusb/libusb/wiki/Windows#known-restrictions)

## Что получает приложение в Android 11

В AOSP `android-11.0.0_r1` служба `UsbService` создаёт `UsbHostManager` только при системном признаке `android.hardware.usb.host`. Без него служба оставляет ответ пустым, и обычный SDK-вызов `UsbManager.getDeviceList()` возвращает пустую карту. Ядро гостя при этом может видеть устройство. [Создание службы](https://android.googlesource.com/platform/frameworks/base/+/android-11.0.0_r1/services/usb/java/com/android/server/usb/UsbService.java#174) · [Ответ службы](https://android.googlesource.com/platform/frameworks/base/+/android-11.0.0_r1/services/usb/java/com/android/server/usb/UsbService.java#267) · [SDK](https://android.googlesource.com/platform/frameworks/base/+/android-11.0.0_r1/core/java/android/hardware/usb/UsbManager.java#443)

`UsbHostManager` проверяет запрещённые префиксы адреса, класс USB-концентраторов и подкласс **boot HID** (мышь и клавиатура). Для класса устройства 0 проверяются классы интерфейсов. Служба исключает устройство из списка приложения, если все его интерфейсы запрещены. Программный `usb-serial` QEMU имеет интерфейс класса `ff`, поэтому проходит именно фильтр классов. Его появление в SDK также требует рабочего контроллера, системного признака и успешного разбора дескрипторов. [Фильтры](https://android.googlesource.com/platform/frameworks/base/+/android-11.0.0_r1/services/usb/java/com/android/server/usb/UsbHostManager.java#274) · [Регистрация](https://android.googlesource.com/platform/frameworks/base/+/android-11.0.0_r1/services/usb/java/com/android/server/usb/UsbHostManager.java#352) · [Проверка интерфейсов](https://android.googlesource.com/platform/frameworks/base/+/android-11.0.0_r1/services/usb/java/com/android/server/usb/UsbHostManager.java#557) · [Дескриптор usb-serial](https://android.googlesource.com/platform/external/qemu/+/ae9d18d2b6261179fbd57fffec720a04f7bfb053/hw/usb/dev-serial.c#126)

## Отдельный образ для проверки SDK

Для изолированного опыта подходит отдельный AVD из исходников AOSP Android 11, например целевой продукт `sdk_phone_x86_64`. В производной конфигурации продукта можно включить через `PRODUCT_COPY_FILES` штатный `frameworks/native/data/etc/android.hardware.usb.host.xml` в `vendor/etc/permissions/`. Android читает из этого каталога объявления возможностей. Параметр QEMU `-usb` относится к виртуальному оборудованию. XML в образе объявляет возможность для службы Android. Декларация `uses-feature` внутри APK сообщает требование самого приложения. [Продукт Android 11](https://android.googlesource.com/platform/build/+/android-11.0.0_r1/target/product/sdk_phone_x86_64.mk) · [XML](https://android.googlesource.com/platform/frameworks/native/+/android-11.0.0_r1/data/etc/android.hardware.usb.host.xml) · [SystemConfig](https://android.googlesource.com/platform/frameworks/base/+/android-11.0.0_r1/core/java/com/android/server/SystemConfig.java#470) · [uses-feature](https://developer.android.com/guide/topics/manifest/uses-feature-element)

AOSP описывает сборку образа AVD и упаковку Android 12 и старше целями `sdk sdk_repo`. У образов Google Play Store релизная подпись, и `adb root` недоступен. В нашем отдельном AOSP-образе гостевой путь проверен на программном `usb-bot`. В одном сеансе совпали узел в sysfs гостя, системный признак и устройство в `UsbManager.getDeviceList()` приложения. Этот опыт сам по себе не измеряет операции моста на Windows. [Сборка образа AVD](https://source.android.com/docs/setup/test/avd) · [Типы системных образов](https://developer.android.com/studio/run/managing-avds#system-image)


## Как повторить программную проверку

1. Создайте отдельный временный AVD Android 11 x86_64. Используйте отдельный ADB server и serial этого AVD, как в [правилах эмулятора](../agents/android-emulator.md). Для сравнения сохраните исходный образ, версию SDK и список признаков.
2. Запустите пустой EHCI с параметрами `-qemu -usb -device usb-ehci,id=labehci -qmp stdio`. Для второго запуска добавьте `-device usb-bot,bus=labehci.0,id=bot393` после `-qemu`. Оставьте stdin процесса открытым. Обе команды адресуют модели эмулятора. Физический `usb-host` в них отсутствует.
3. Дождитесь приветствия QMP. Отправьте в stdin по одной строке JSON из примера ниже. Ответ на `info usb` придёт в stdout процесса эмулятора. Затем выполните в госте `ls -l /sys/bus/usb/devices`, `pm has-feature android.hardware.usb.host` и `dumpsys usb`. У `pm has-feature` вывод `false` сопровождается кодом 1. Каталог `usb1` сам по себе означает только корневой концентратор.
4. Соберите `:sdr-bench:assembleDebug` и `:sdr-bench:assembleDebugAndroidTest`. Установите оба APK только в выбранный AVD. Запустите [проверку списка приложения](../../research-tools/sdr-bench/src/androidTest/kotlin/fm/heterodyne/bench/AvdUsbInventoryTest.kt). Для пустого списка опустите аргумент `expectedUsbIds`. Для положительного контроля используйте команду ниже. Сверьте строки `usbHostFeature`, `usbCount`, `usbIds`, `OK (1 test)` и код выхода 0. Для пробы ожидаемого устройства на штатном образе зафиксируйте фактические поля и ошибку assertion.
5. Для положительного контроля используйте отдельный AOSP userdebug. В измеренном сеансе временная копия `/vendor/etc/permissions` находилась в `/data/local/tmp/avd393-copy`. После `adb root` скопировали всё содержимое и атрибуты через `cp -a`. Добавили один штатный [XML возможности](https://android.googlesource.com/platform/frameworks/native/+/android-11.0.0_r1/data/etc/android.hardware.usb.host.xml), с правами 0644 и SELinux-меткой соседних XML. Режим каталога-копии — 0755. Через `chcon` установили ему метку исходного каталога из `ls -Zd`, а всем его XML — метку из `ls -Z /vendor/etc/permissions/handheld_core_hardware.xml`. После сверки хешей выполнили `mount -o bind /data/local/tmp/avd393-copy /vendor/etc/permissions`. Команда `ls -Z /proc/$(pidof system_server)/root/vendor/etc/permissions/heterodyne-393-usb-host.xml` в гостевой оболочке подтвердила видимость файла в пространстве монтирования службы. Через `setprop ctl.restart zygote` перезапустили zygote. Перед проверкой дождались нового system_server и состояния пользователя RUNNING_UNLOCKED и выполнили `adb unroot`.
6. Для обратной проверки снова выполните `adb root` в том же временном AVD. В гостевой оболочке выполните `umount /vendor/etc/permissions` и проверьте исчезновение тестового XML. Повторите перезапуск zygote и верните adbd к UID 2000. Ожидается прежний дочерний узел ядра и снова пустой список SDK. Полные команды измеренного опыта находятся в локальном оригинале `procedure/aosp_repeat.py`.

Две команды для QMP:

```jsonl
{"execute":"qmp_capabilities","id":"cap393"}
{"execute":"human-monitor-command","arguments":{"command-line":"info usb"},"id":"usb393"}
```

Команда проверки положительного контроля:

```text
adb -P 5045 -s emulator-5572 shell am instrument -w -r -e class fm.heterodyne.bench.AvdUsbInventoryTest#listUsbDevices -e expectedUsbIds 46f4:0001 fm.heterodyne.bench.sdr6.test/androidx.test.runner.AndroidJUnitRunner
```

Следующий отдельный опыт должен проверить именно вход `usb-host` на стороне Windows: какие интерфейсы захватывает мост, какие запросы делает при открытии и что происходит при закрытии. Программный кандидат — тестовое USB-устройство на стороне хоста через UDE, механизм Windows для эмуляции контроллера и устройства. Его клиентский драйвер и исследуемый QEMU должны видеть один USB-стек Windows. Пригодность такого стенда ещё не проверена. [Архитектура UDE](https://learn.microsoft.com/en-us/windows-hardware/drivers/usbcon/usb-emulated-device--ude--architecture) До такого наблюдения текущий результат не разрешает подключение SDR6 через мост или локальный сброс демодулятора. [Границы допуска](command-catalog.md#ручной-стенд-sdr6-v4)
