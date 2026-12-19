# Отдельный preflight APK

Назначение — программные проверки [Run 4](../plans/run4-preflight-automation.md), начиная с блока 2.
Package `fm.heterodyne.app.preflight` и имя «Heterodyne FM Preflight» отделяют его данные от обычного приложения.
Это test-only APK; устанавливай его только в собственную копию AVD через `adb install -t`.
`PreflightApplication` проверяет Emulator и доступный USB service без устройств до создания Сессии и Приёмника.
Проверка работает при каждом обычном запуске процесса, включая запуск без instrumentation.

## Состав

```text
Manifest → PreflightApplication → ReceiverFixture
                             ├→ ModuleController (Receiver) → FakeModuleTransport → FakeTransport
                             └→ SyntheticPcmSource → AudioPlayback → настоящий AudioTrack
```

`ReceiverFixture` заменяет транспорт, источник PCM и аудиопорт одним объектом.
Обычная `StationsApplication` возвращает null и использует прежний Android USB backend.
Имитации транспорта и PCM находятся в `src/synthetic/`. Их используют только preflight и [тест блокировки по GPS](../acceptance/gps-lock/CHECK-HU.md). В debug и release они не входят.
Preflight не регистрирует USB broadcasts и не создаёт AndroidUsbTransport/UsbIsoSource.
Его manifest сохраняет launcher и убирает USB attach intent filter обычного APK.

Fake Receiver использует штатный `ModuleController`, который реализует `Receiver`.
Контроллер сохраняет правила очереди, времени, подтверждения и разрешённых команд.
`FakeModuleTransport` принимает только известные формы команд и создаёт синтетические ответы `0x22`.
Это условная модель; она не устанавливает реальную длительность Поиска или поведение firmware.
Журнал использует `receiver=preflight`; каждый процесс пишет маркер FakeReceiver/FakeTransport/synthetic PCM и PID.

PCM: 48 кГц, s16le, два одинаковых канала, синус 1 кГц, амплитуда 2048.
Источник отдаёт до 480 стереокадров за чтение и выдерживает темп по монотонным часам.
Он проходит через штатные AudioPlayback, AudioTrackSink, аудиофокус и PlaybackService.
Он не читает USB, микрофон или записанный звук.

## Сборка и тесты

Используй штатный `python3` (Python 3.14), JDK 17 и закреплённый Android SDK.
Параметры SDK указаны в [инструкции среды](android-emulator.md).
Новые библиотеки и host-программы для этой сборки не нужны.

```bash
./build-support/validate.sh
./gradlew -Pheterodyne.testBuildType=preflight assemblePreflight assemblePreflightAndroidTest
```

Полный gate запускает общие unit tests также для preflight и собирает оба debug APK.
Preflight APK: `app/build/outputs/apk/preflight/app-preflight.apk`.
Test APK: `app/build/outputs/apk/androidTest/preflight/app-preflight-androidTest.apk`.
Параметр `heterodyne.testBuildType=preflight` выбирает только тестируемую сборку; без него instrumentation предназначена для debug.
Отдельное включение preflight unit tests учитывает [поведение AGP 9](https://developer.android.com/build/releases/agp-9-0-0-release-notes).

Для паспорта чистого APK используй точный полный commit SHA:

```bash
python3 build-support/preflight.py passport --apk app/build/outputs/apk/preflight/app-preflight.apk --source-commit FULL_SHA --purpose preflight > .scratch/preflight-passport.json
python3 build-support/preflight.py check --apk app/build/outputs/apk/preflight/app-preflight.apk --passport .scratch/preflight-passport.json
```

Паспорт `current` принимает только обычный package; паспорт `preflight` — только отдельный package.
Оба требуют текущий чистый commit и x86_64 для допуска runner.
Исторический паспорт Run 4 остаётся отдельным и не меняется.

## Проверка в Emulator

Подготовь отдельную копию AVD и отдельный ADB по [правилам изоляции](../plans/run4-preflight-automation.md#cli-первого-блока).
Перед воздействием проверь её PID, порты, аргументы, диски, AVD name, qemu, API/ABI и boot_completed.
Далее команды содержат точные порты и serial собственного проверенного стенда; здесь показан стенд 5038/5580.

```bash
adb -P 5038 -s emulator-5580 install -r -t app/build/outputs/apk/preflight/app-preflight.apk
adb -P 5038 -s emulator-5580 shell am start -W -n fm.heterodyne.app.preflight/fm.heterodyne.app.MainActivity
adb -P 5038 -s emulator-5580 shell pidof fm.heterodyne.app.preflight
adb -P 5038 -s emulator-5580 shell run-as fm.heterodyne.app.preflight cat files/module-diagnostics/diagnostic.log
adb -P 5038 -s emulator-5580 shell am force-stop fm.heterodyne.app.preflight
adb -P 5038 -s emulator-5580 shell am start -W -n fm.heterodyne.app.preflight/fm.heterodyne.app.MainActivity
```

Оба запуска должны быть COLD, с разными PID, отдельными маркерами PREFLIGHT и синтетическими RX в Журнале.
Это проверка запуска нового процесса; полный сценарий F выполняется в блоке 5.

```bash
adb -P 5038 -s emulator-5580 install -r -t app/build/outputs/apk/androidTest/preflight/app-preflight-androidTest.apk
adb -P 5038 -s emulator-5580 shell am instrument -w -r -e disableAnalytics true -e class fm.heterodyne.app.test.PreflightReceiverSmokeTest fm.heterodyne.app.preflight.test/fm.heterodyne.app.test.EmulatorOnlyRunner
```

Проверь `OK (1 test)` в stream и exit code. Один exit 0 ADB не устанавливает успех.
Новый smoke настраивает 97,7 МГц, ждёт Playing и более 96 000 байт PCM, затем выполняет Stop.
Он использует Application из manifest и не подставляет fixture из теста.
После работы штатно останови только собственный Emulator и его отдельный ADB server.

## Сквозной runner A/B/C/X

`preflight.py run android-ui` управляет собственным стендом и выбирает фазы `Run4UiTest` по одной.
Не запускай все методы этого класса общей командой instrumentation: между фазами нужны обычные запуски нового процесса.
Каждый прогон A/B/C/X требует новую копию AVD; runner сохраняет прежние данные и evidence.
Существующий AVD служит только источником настроек устройства; его диски и snapshots не копируются и не меняются.
Команда `prepare` создаёт новые диски из установленного API 30 x86_64 image при первом cold boot.
Она сохраняет SHA-256 исходного config и проверяет его после чтения.

1. Из чистого worktree собери preflight APK и test APK командами выше.
2. Сохрани паспорт с полным текущим SHA и назначением `preflight`.
3. Подготовь стенд с новым именем и свободными портами.
4. Проверь SHA-256 test APK и передай доверенное значение runner.
5. Запусти `android-ui`; добавь `--https` для отдельной проверки настоящей сети.
6. Прочитай `report.json` и журналы в `fixture-root/runs/<id>/`.

```text
Паспорт → изоляция → cold boot → установка → UI → новый процесс → HTTPS / fixtures → MediaStore → штатная остановка → отчёт
```

```bash
python3 build-support/preflight.py prepare --name run4-ui-01 --template /absolute/source.avd/config.ini --adb-port 5038 --emulator-port 5580
sha256sum app/build/outputs/apk/androidTest/preflight/app-preflight-androidTest.apk
python3 build-support/preflight.py run android-ui \
  --apk app/build/outputs/apk/preflight/app-preflight.apk \
  --passport .scratch/preflight-passport.json \
  --manifest .scratch/preflight-fixtures/run4-ui-01/fixture.json \
  --test-apk app/build/outputs/apk/androidTest/preflight/app-preflight-androidTest.apk \
  --test-sha256 TRUSTED_TEST_APK_SHA256 --https
```

Runner проверяет подпись, package, targetPackage и EmulatorOnlyRunner test APK до запуска ADB.
Явный SHA-256 test APK задаёт доверенный артефакт; одна подпись не устанавливает соответствие исходникам.
Он отвергает занятые порты, чужие процессы, PID reuse, внешние диски и стенд с историей прогона до воздействия.
Отдельный ADB server ограничен `--one-device`; каждая команда устройства содержит `-P` и `-s`.
Перед командами runner повторяет проверку принадлежности процессов, аргументов, портов и дисков.
Штатное завершение использует `adb emu kill`; аварийного fallback нет.
Неуспешная остановка даёт failed и сохраняет сведения для диагностики.

Проверки UI проходят через настоящий MainActivity и общую очередь хранения.
Повторная установка `-r -t` сохраняет настройки и Подборку; обычный запуск подтверждает новый PID и fixture marker в Журнале.
Фазы сверяют тему, автозапуск, сигнал, предел Поиска, Регионы, редактор, неправильную частоту и сохранённую запись.
Экспорт создаёт два уникальных файла MediaStore в Download, без разрешений на хранилище.
Тест читает опубликованные байты, размер, `IS_PENDING=0` и путь; runner копирует файлы через ADB и сверяет SHA-256.

`PreflightCatalog` существует только в preflight source set.
Режим `https` использует штатный HttpsCatalogReader; отсутствие `--https` даёт отдельный `not tested`.
Режим `failure` воспроизводит отказ reader без сети; он не доказывает отключение реальной сети Android.
Режим `fixture` использует встроенные файлы и синтетическую Ревизию `9999-01-01` в index.
Все данные проходят штатную валидацию и атомарную установку; повтор даёт «Нет обновлений».
Следующий процесс подтверждает сохранение установленного набора.
Ревизия fixtures остаётся только в данных отдельного preflight package собственного AVD.
Настоящий HTTPS выполняется раньше fixtures и имеет отдельный журнал `realHttps.log`.

### Диагностика отказа UI

При отказе `Run4UiTest` правило JUnit запускает сбор до закрытия Activity. В успешной фазе оно не делает снимков.
`window.png` содержит кадр поверхности окна приложения. Системная клавиатура находится в другом окне. Её видимость, отступы с четырёх сторон и верхняя граница при нижнем размещении записываются отдельно в `metadata.json`.
Там же сохраняются размеры и границы окна, последнее действие, контрольная точка сценария и доступные значения осей прокрутки. Текущий экран определяется по видимым элементам Compose, когда у него есть известный признак.
`compose.txt` содержит дерево Compose без объединения узлов. Отметки времени связывают действие, обнаружение отказа и захват кадра.

Смотри `ui_failure` в локальном `report.json`. Запись связывает артефакты и причины пропусков с фазой, SHA и журналом instrumentation. Журнал и код завершения остаются в отчёте при отказе сборщика. Runner не снимает рабочий стол после закрытия тестового окна.
При падении процесса до срабатывания правила живой кадр может быть недоступен. Если главный поток или Compose не отвечают, в метаданных остаётся причина истечения тайм-аута. Тесты Robolectric используют собственные [артефакты сравнения](visual-tests.md).

Для UI Sandbox собери APK из текущего чистого коммита и используй [отдельный проверенный AVD и функцию `sandbox_adb`](visual-tests.md#сравнение-эталонов-ui-sandbox). Запускай один метод на каждый идентификатор. Аргументы передают правилу SHA и связывают файлы с отдельным протоколом запуска.

```bash
sha=$(git rev-parse HEAD)
id=$(python3 -c 'import uuid; print(uuid.uuid4().hex)')
phase='fm.heterodyne.ui.sandbox.SandboxScenariosTest#bothThemesRenderTheSameConfirmedStation'
out=".scratch/sandbox-failure-$id"
mkdir -p "$out"
printf 'source_commit=%s\nphase=%s\n' "$sha" "$phase" > "$out/result.txt"
if sandbox_adb shell am instrument -w -r -e disableAnalytics true \
    -e class "$phase" -e uiFailureId "$id" -e uiFailureCommit "$sha" \
    fm.heterodyne.ui.sandbox.test/androidx.test.runner.AndroidJUnitRunner > "$out/instrumentation.log" 2>&1
then
    code=0
else
    code=$?
fi
printf 'adb_exit=%s\n' "$code" >> "$out/result.txt"
if [ "$code" -eq 0 ] && grep -Fxq 'OK (1 test)' "$out/instrumentation.log"; then
    printf 'status=passed\n' >> "$out/result.txt"
else
    printf 'status=failed\n' >> "$out/result.txt"
    for artifact in metadata.json window.png compose.txt; do
        if sandbox_adb shell -T run-as fm.heterodyne.ui.sandbox cat "files/ui-failures/$id/$artifact" > "$out/$artifact.tmp"; then
            mv "$out/$artifact.tmp" "$out/$artifact"
        else
            printf '%s: файл диагностики недоступен\n' "$artifact" >> "$out/result.txt"
        fi
    done
    false
fi
```

Детали отказа захвата окна и дерева смотри в метаданных или в журнале instrumentation, если правило не успело записать метаданные.
Храни сырые PNG, дерево и журналы в `.scratch/`. Перед публикацией проверь текст отчёта на секреты, координаты, имена пользователей и серийные номера. Публикуй только обезличенный результат.

## Проверка F

Подготовь свежий AVD и оба APK по шагам сквозного runner. Замени режим на `run simulated-receiver`.
Используй параметры паспорта, manifest и SHA-256 test APK. Флаг `--https` относится к `android-ui`.
Запусти проверку в терминале без ограничения времени сессии меньше семи минут.

1. Сценарий сохраняет 97,7 МГц и начинает PCM через AudioTrack.
2. Runner обычным запуском получает звук по автозапуску. Он выполняет `am force-stop` при живом процессе и сверяет новый PID, частоту и поток.
3. Runner нажимает «Стоп» в обычном интерфейсе. Он проверяет сохранённый `lastPlayed=false`, выполняет `force-stop` и следит за журналом нового процесса 10 секунд.
4. В тестовом процессе восемь возвратов Приёмника восстанавливают PCM по одному разу. После «Стоп» ещё два возврата оставляют PCM остановленным.
5. Дополнительный быстрый возврат проверяет штатный лимит автозапуска. Отдельная фаза проверяет задержку ответа, обрыв pending-кадра и потерю PCM.

```text
Паспорт → обычные запуски и Stop → 10 возвратов → быстрый возврат → задержка, stale и потеря PCM → отчёт
```

Тест меняет присутствие Fake Receiver на рабочем потоке адаптера. Он переиспользует обработку detach и повторное discovery.
Фаза задержки удерживает синтетический ответ до появления ожидания. Фаза stale разрывает его на две части через detach.
Тестовый транспорт отбрасывает целый ответ от закрытого сеанса. Протокол Модуля не содержит идентификатор, который отличает целый запоздалый кадр после доставки в новый сеанс.
Ошибка синтетического чтения PCM оставляет control-соединение активным. Тест проверяет отсутствие нового запуска после восстановления источника.
Runner сохраняет PID, фазы, десять возвратов и сообщения fault-сценариев в `report.json`. См. [отчёт блока 5](../validation/run4-preflight-block5.md).

## Проверка G

Собери оба APK и подготовь свежий AVD по шагам сквозного runner. Укажи `run emulator-reboot` с manifest, паспортом и SHA-256 тестового APK.
Runner сохраняет Ярославль, Подборку «Проверка G», Станцию 97,7 МГц и `lastPlayed=true`. Он создаёт два экспорта Журнала через MediaStore.

1. Runner проверяет поток на 97,7 МГц в обычном процессе. Он сохраняет исходные данные, Журнал и счётчик загрузок.
2. Частный ADB выполняет `reboot`. Runner ждёт готовность Android и проверяет новую загрузку при том же QEMU.
3. Runner запрашивает штатное завершение собственного Emulator и ждёт exit 0. Затем он запускает тот же AVD с прежними дисками и `-no-snapshot`.
4. Перед ручным открытием после каждого старта runner сверяет отсутствие процесса, данные, Журнал и файлы Download.
5. После ручного открытия runner проверяет Станцию, поток и один автозапуск. Через 35 секунд он проверяет тот же PID, состояние и отсутствие повторов.

```text
Данные и поток → adb reboot → проверка и один запуск → штатная остановка QEMU → cold boot → та же проверка
```

Команда не стирает диски AVD. Режим `emulator-power-loss` остаётся закрытым.
Сведения о процессах, счётчиках, APK, данных и экспортах сохраняются в `report.json`.
См. [отчёт блока 6](../validation/run4-preflight-block6.md).

## Проверка D/E

Подготовь свежий AVD и два APK по инструкции сквозного runner. Укажи `run simulated-receiver --audio` с manifest, паспортом и SHA-256 тестового APK.
При необходимости запускай `--audio continuous` для D или `--audio controls` для E на отдельном свежем AVD.

1. D воспроизводит непрерывный синтетический PCM 30 минут через AudioTrack на 97,7 МГц.
2. Runner сохраняет счётчики на 0-й, 10-й, 20-й и 30-й минутах и Журнал прогона.
3. D сравнивает паузу чтения с 100 мс и прирост underrun с одним за 10 минут. Нарушение записывается как `completed-with-findings`.
4. E проверяет экранные Станция, Шаг и Поиск, четыре режима сигнала и отключённые кнопки.
5. E получает MediaSession через временно разрешённый listener тестового APK. Он проверяет короткие и длинные media events, смену фокуса и потерю PCM.
6. Режим сохраняет измерения, проверки и exit codes в `report.json`. Приёмка фокуса, руля, услышанного звука и пауз на ГУ остаётся отдельной.

```text
AudioTrack → 0/10/20/30 минут → счётчики → экран и сигналы → MediaSession и фокус → обрыв PCM
```

## Общий безопасный прогон

`preflight-all-safe` запускает `validate.sh`, затем A/B/C/X, Visual, F, G и D/E. Для каждой Android-фазы runner готовит свежую копию AVD и штатно останавливает её.
Сохрани APK и test APK вне каталогов Gradle. Для обоих нужен один чистый source commit. Передай паспорт приложения и доверенный SHA-256 test APK.

```bash
python3 build-support/preflight.py run preflight-all-safe \
  --name run4-safe-01 --template /absolute/source.avd/config.ini \
  --apk .scratch/apks/app-preflight.apk --passport .scratch/apks/passport.json \
  --test-apk .scratch/apks/app-preflight-androidTest.apk --test-sha256 TRUSTED_TEST_APK_SHA256
```

1. Для проверки реального HTTPS добавь `--https`. Она выполняется в A/B/C/X до fixtures и сохраняет отдельный журнал.
2. Смотри ход в `.scratch/preflight-suites/<name>/report.json`. Фаза D занимает 30 минут.
3. Runner удерживает общие для worktree замки частных портов. После остановки он проверяет завершение частного ADB и освобождение listener.
4. При проверенной штатной остановке runner продолжает после ошибки отдельного теста. При непроверенной остановке он блокирует оставшиеся фазы.
5. Отказ HTTPS в этой последовательности оставляет fixtures и экспорт заблокированными и записывает их статусы.
6. `failed` означает exit 2. `completed-with-findings` означает завершённые замеры с нарушением бюджета. `awaiting-visual-review` требуется до просмотра PNG.
7. Прочитай исходные отчёты всех фаз и просмотри PNG. Сохрани результаты визуальной проверки и ссылки Issues отдельно от исходных файлов.

См. [сводный отчёт](../validation/run4-preflight-summary.md) и [план проверки автомобиля](../acceptance/test-plan-current-head-unit.md).

## Границы

Доступны `offline`, `android-ui`, [`visual`](visual-tests.md#визуальный-прогон-run-4), `simulated-receiver`, `emulator-reboot` и `preflight-all-safe`. Остальные режимы отказывают до воздействия.
Измерения звука, проверка руля, навигации и Bluetooth-звонка на ГУ остаются отдельными.
Условные C7–C8 с удалённым Регионом и перенос файлов на SSD остаются `not tested`.
Синтетический отказ reader не заменяет проверку сети ГУ; одинаковая настоящая Ревизия не доказывает установку через HTTPS.
RTL-SDR driver/DSP остаются задачами #159/#160.
Результаты: [блок 2](../validation/run4-preflight-block2.md), [блок 3](../validation/run4-preflight-block3.md).
