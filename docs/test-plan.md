# Проверки и испытания

## Offline tests

| Область | Входы | Ожидаемый результат |
|---|---|---|
| Capture | Empty, raw hash, exact offsets, truncation | Reproducible observations, incomplete остаётся incomplete |
| Parser | Header split в каждой позиции, byte-wise, coalesced | Независимость от read chunks |
| Recovery | Garbage, marker inside payload, oversized length | Bounded buffer, unknown, без ложного state |
| Codec | Unknown type, malformed payload, checksum mismatch | Unknown/error |
| CommandPolicy | Empty whitelist, wrong band/frequency | Zero TX |
| Session | Timeout, duplicate, lost/stale reply, pending detach | No false success, bounded retry/release |
| Seek | No station, boundaries, cancel, max duration | Safe stop, no endless TX |
| R09, R19. Справочник и Подборки | Чистая установка, схемы 1–3, повреждённый файл, смена снимка и перезапуск | Москва и Ярославль получают по десять Станций на закреплённом снимке. Остальные города получают пустой «Основной». Пользовательские копии и порядок сохраняются по городскому ID, включая одноимённые города. |
| R19, R23. Поиск города | Полный снимок без сети, «све орен», «Алтай», «ПУГАЧЁВ», пустая выдача, очистка и движение | Точное название города идёт первым. Саратовские строки содержат одну и шесть Станций. Ввод и возврат сохраняют выбранный ID и частоту. Очистка возвращает список к текущему городу. |
| R19, R21, R23. Первый выбор города | Загрузка, вход на Стоянку, пропуск, «Назад», выход в движение и повторный вход | Предложение появляется один раз за вход до выбора города. Приём по частоте доступен. До выбора действия с Подборками выключены. Выбор и пропуск сохраняют частоту. |
| R17/R18. Показ RDS | Тестовый Приёмник с RDS, название «Маяк», совпадающий и отличающийся PS, отдельный RadioText | Заголовок сохраняет «Маяк». Проверить три режима PS, восстановление настройки и показ одного RadioText. Без новой корректной группы поля доступны до 30 с и отозваны на границе 30 с. |
| RDS RTL-SDR | Контрольная поднесущая, шум, группы 0A/0B и 2A/2B, ошибки, повтор, новая настройка и смена PI | Запись даёт PI 6201 и PS «YLE YKSI». Поля собираются по проверенным позициям. Диагностика показывает долю групп, старый источник не публикует результаты. Включение RDS в Эфире требует приёмки на ГУ (R18). |
| [Ручной стенд SDR6 V4](acceptance/sdr6-bench/README.md) | Выбор с отключением и возвратом, один Android-дескриптор, отсутствие устройства, полный и короткий ответ, ошибка каждого запроса | Один GET_CONFIGURATION, один claim IF 0, пять фиксированных записей и условное выключение. Первая ошибка прекращает записи, освобождение и закрытие проверяются отдельно. APK не запускает цикл автоматически. |
| Экспорт Журнала | Fake DownloadStore: запись, повторный экспорт, ошибка | Путь Download, точный размер в байтах, уникальные имена; ошибка не сообщает успех |
| RTL-SDR, FM-моно | U8 I,Q, 240 000 пар/с, тоны 1 и 10 кГц, слабая несущая, поднесущая 57 кГц, нечётные блоки | Моно 48 кГц, деэмфазис 50 мкс, подавление наложения частот. После остановки и смены Приёмника старые блоки недоступны. На AVD AudioTrack дважды начинает и завершает воспроизведение. |
| Audio | Focus loss, route removed, detach | Stop/release, no unwanted restart |
| Codex launcher | Fixture CLI: MCP names и аргументы | MCP отключены для запуска; аргументы сохранены; неоднозначное имя запрещает делегирование |
| Validation gate | Fixture Python/Gradle: all, python, android, отказ | Выбранные команды выполнены; первый отказ возвращает исходный exit code и останавливает следующие проверки |
| Run 4 Safe Suite | Offline и пять свежих копий AVD | Общий отчёт со ссылками на стадии. Неудача или незапущенная стадия сохраняет отдельный статус |
| Run 4 D/E | Синтетический PCM через настоящий AudioTrack, экран и MediaSession | 30 минут с четырьмя замерами, отдельный результат бюджета пауз и underrun. Проверки команд, сигналов, фокуса и обрыва PCM |
| Run 4 G | adb reboot и штатный cold boot собственного AVD | Новые загрузки, сохранённые Регион, Подборка, Станция, lastPlayed и Журналы. Один автозапуск после ручного открытия |
| Run 4 F | Обычные процессы и синтетические detach/attach, задержка и потеря PCM | Переоткрытие и возвраты соблюдают lastPlayed и лимит. Stale-часть и потеря потока не запускают звук |
| Run 4 Visual | Свой AVD, 3 разрешения × 2 масштаба × 2 темы | PNG каждого экрана и ошибки сверены по размерам и просмотрены. Отчёт указывает дефекты и условия |
| Visual regression | [Матрица экранов, Тем и масштаба](agents/visual-tests.md#матрица-эталонов), API 35 native graphics | Bitmap совпадает с эталоном. Расхождение сохраняет actual и diff. Семантический тест проверяет скрытые действия. |
| Run 4 Android UI | CLI, собственный AVD, обычный restart, Compose UI и MediaStore | Паспорт до ADB; A/B/C/X, сохранение после reinstall/restart; fixtures и HTTPS отдельно |
| Preflight APK | Fake transport, синтетические ответы, PCM, manifest guard | Receiver подтверждает только RX; PCM имеет формат s16le stereo; физическая среда отвергается до Application wiring |

Test-first: ожидаемый отказ проверки → минимальная реализация → успешная проверка.
Real fixtures имеют hash/provenance. Synthetic bytes доказывают negative handling, не hardware protocol.

## Приёмка полей RDS

Владелец принимает эфирное имя (PS) и сообщение Станции (RadioText) отдельно для Модуля и RTL-SDR. В отчёте по каждому полю укажи Приёмник, сборку, частоту, время, ожидаемый текст, наблюдение и ссылку на запись. [Правило выпуска R17/R18](requirements.md#показ-данных-rds-в-эфире) · [Решение владельца](https://github.com/krasotinpa/heterodyne-fm/issues/361)

| Где проверить | Действие | Ожидаемый результат |
|---|---|---|
| Запись эфира | Для RTL-SDR сверь код программы PI и проверяемое поле с независимо прочитанным эфиром. Для Модуля одновременно запиши ту же частоту на независимом RTL-SDR. Сопоставь каждое поле по времени, в том числе при смене текста. | Контрольная запись RTL-SDR даёт PI `6201` и PS `YLE YKSI`. Для проверки RadioText нужна запись с известным сообщением. Для Модуля отметь совпадения и расхождения отдельно для PS и RadioText. [Контрольная запись](../app/src/test/resources/rds/README.md) · [Наблюдения Модуля](research/module-rds-observations.md) · [Синхронная сверка](https://github.com/krasotinpa/heterodyne-fm/issues/366) |
| Тестовый Приёмник | Подай только PS, только RadioText, затем фрагмент нового текста. Проверь частоту из Справочника и частоту вне его. | Заголовок сохраняет имя из Справочника, когда оно есть. Для разрешённого PS действуют три режима. Полный RadioText виден независимо. Для поля без допуска проверь отсутствие текста даже при наличии данных. Если видимых полей нет, строка свёрнута. |
| Тестовый Приёмник | На одной частоте смени сообщение. После полной сборки нового текста прекрати приём корректных групп программы. | На смене сообщения старый RadioText исчезает. Новый появляется после полной сборки. На отметке 30 секунд после последней корректной группы оба поля исчезают. |
| Тестовый Приёмник | Начни каждый опыт с видимым полем. В первом смени частоту и вернись на прежнюю. Во втором смени Приёмник. Подай задержанное сообщение от прежней настройки или Приёмника до появления новых полей. | При каждом переключении прежнее поле исчезает сразу. До подтверждения данных новой настройки строка остаётся пустой, в том числе после запоздалого сообщения. |
| Штатное ГУ, автомобиль стоит | На малой громкости проверь каждый кандидат на выпуск в испытательной сборке. Сверь экран с эфиром на частоте вне Справочника и на Станции с одним полем. Проверь смену сообщения и переключение Станции. Для проверки PS выбери «Всегда». | На экране виден полный текст текущей Станции. Если подтверждено только одно разрешённое поле, Эфир показывает его отдельно. После переключения прежний текст исчезает. Для RTL-SDR приложи долю принятых групп за минуту из Диагностики. [Проверка декодера на ГУ](https://github.com/krasotinpa/heterodyne-fm/issues/161) |

Если происхождение поля ещё неизвестно или проверка на ГУ не пройдена, зафиксируй причину. Поле остаётся скрытым в выпуске. Второе поле этого Приёмника можно выпустить после его собственной приёмки.

## Приёмка UI Contract v1 на этапе T

[Общие сценарии](../ui-contract/src/testFixtures/kotlin/fm/heterodyne/ui/contract/RadioUiContractTest.kt) входят в тестовые сборки `:app` и `:ui-sandbox`.
Оба запуска проверяют один набор ожидаемых снимков и результатов `dispatch`.
Сценарии охватывают подтверждение, тайм-аут, ручной Переход при проверке связи и после неё, предел Поиска, движение и отключение выбранного Приёмника.
После явного выбора второго Приёмника общий тест проверяет изменение статуса Stopped → Playing → Stopped.
Sandbox получает события сценария. Application Adapter получает их через очереди Модуля, главного потока и Хранилища.

| Интеграционный тест этапа T | Наблюдаемая гарантия |
| --- | --- |
| `stepPauseKeepsItsDeadlineAcrossSubscriptionsAndRejectsAnEarlyRepeat` | Новая подписка видит остаток исходной паузы. Ранний Шаг получает RateLimited. В транспорт уходит один Шаг. |
| `oldTuneCompletionCannotStartPlaybackAfterDetach` | Успешная отправка перед detach не запускает звук и не записывает lastPlayed после смены сеанса. |
| `deniedLaunchFocusPublishesR25WithoutProbePlaybackOrRetry` | Android отклоняет запрос фокуса. Adapter публикует AutostartDenied. Число TX и запусков сервиса равно нулю. Ручной Старт доступен. |
| `motionCancelsQueuedWriteAndDownloadedCatalogAfterParkingReopens` | Движение отзывает допуск записи Подборки и установки загруженного Справочника. Повторный вход сохраняет прежние данные и скрывает старый результат. |
| `r26LimitsManualLinkChecksAndNeverRetriesOnTimeout` | Очередь Модуля соблюдает лимит проверки связи 10 с. После тайм-аута в транспорте остаются только запрошенные команды. |

[Тесты Adapter этапа T](../app/src/test/kotlin/fm/heterodyne/app/AdapterContractTest.kt) используют fake transport и управляемые часы.
При отключении Модуля второй синтетический Приёмник остаётся доступен для обнаружения.
[Тесты этапа A](../app/src/test/kotlin/fm/heterodyne/app/ApplicationAdapterTest.kt) продолжают проверять следующие гарантии.

| Интеграционный тест этапа A | Наблюдаемая гарантия |
| --- | --- |
| `contractScreenShowsOnlyObservedTuningAndParkingSendsNoRadioCommand` | Экран показывает наблюдаемую частоту. Навигация по Стоянке оставляет число TX равным нулю. |
| `leavingDeveloperToolsRevokesQueuedDiagnosticWhileParkingStaysOpen` | Выход из Инструментов отменяет диагностическую команду в очереди. |
| `publishedFocusFollowsPlaybackAndIgnoresOldFocusCallbacks` | Политика фокуса публикует текущий эффект и игнорирует старый callback после остановки. |
| `queuedAutostartReadCannotRestartAfterUserStop` | Стоп отменяет автозапуск до завершения чтения Хранилища. |
| `parkingEditAndDiagnosticCannotRunAfterExitAndReentry` | Повторный вход на Стоянку не восстанавливает допуск старых записи и TX. |
| `stopBetweenTuneAndItsCompletionKeepsPlaybackStopped` | Позднее завершение Перехода сохраняет остановку и сброшенный lastPlayed. |
| `workerReportsBusyWhenStepPrecedesTuneInTheQueue` | Шаг опережает Переход. Adapter публикует Busy без лишнего TX и Старта. |
| `diagnosticBandRechecksAmAtTheActualSend` | При FM и неизвестном диапазоне ReturnToFm даёт ноль TX. Очередь повторно проверяет диапазон. |
| `acceptedTargetSurvivesMatchingRxBeforeItsSend` | Совпавший RX до отправки оставляет цель в очереди. Совпадение после разрешённой отправки снимает цель. |
| `screenSeekExpiresButWheelStillOperatesWithoutAnActivity` | Предел завершает экранный Поиск. Руль сохраняет допуск в фоне. |
| `changedBandRejectsDeferredSelectionWithoutSendingBand` | Смена диапазона отменяет отложенную цель и исключает лишний BAND. |
| `parkingAfterSendPreservesPendingConfirmation` | Вход на Стоянку сохраняет ожидаемое подтверждение уже отправленного Перехода. |
| `userCheckSkipsProbeWhenRxRestoresConnectionInQueue` | RX до обработки ручной проверки связи отменяет её TX. |
| `transportErrorIsPublishedWithItsDisconnect` | Ошибка записи появляется вместе с отключением вызвавшего её сеанса. |
| `oldEditResultCannotShowInReopenedParking` | Поздняя ошибка формы не появляется после повторного входа на Стоянку. |
| `lateRxCannotConfirmOrPersistInTheNextSession` | RX от прежнего поколения не меняет подтверждение и сохранённую частоту нового сеанса. |

## Hardware

1. Проверь descriptors и CDC open по trace.
2. Повтори tune три раза; сравни Windows/Android.
3. Проверь known FM станции и границы диапазона.
4. Проверь seek обеих сторон, cancel/timeout и no stations.
5. Выполни 10 unplug/replug, включая pending и audio.
6. Выполни 30 минут приёма, focus/route и sleep/wake.

```text
Descriptors → TX/RX → FM → Seek → Replug
            → Audio/focus → Sleep/wake → Отчёт
```

Каждый порт ГУ проверяется отдельно. Зарядка не доказывает host.
Телефон/эмулятор записываются отдельно от Toyota acceptance.
Actual route проверяют getRoutedDevice при active stream, если API доступен, и слышимым результатом.
getPreferredDevice не подтверждает фактический route.

## Отчёт и gate

Автоматизацию предварительной приёмки Run 4 выполняй по [отдельному плану](plans/run4-preflight-automation.md).
Исторический APK и актуальный preflight APK проверяются отдельно.

Каждая строка R01–R28 имеет passed/failed/blocked/not tested; conditional RDS допускает not applicable с причиной.
Запиши device/API/build/commit, steps, expected/actual, evidence и date.
AM снят ([ADR 0008](adr/0008-fm-only.md)), не проверяется.
Визуальная приёмка отдельна: экран ГУ и действия владельца.

1. Выполни `./build-support/validate.sh`: Python research и build-version tests, отдельный JVM-потребитель UI Contract, самостоятельная сборка Compose UI и Sandbox, Gradle tests/lint/APK и SHA-256.
2. Выполни доступные instrumented tests.
3. Сверь hardware matrix; укажи blocked/not tested.
4. Запиши actual exit codes, версии, SHA и APK hash.

Script выполняет офлайн-часть gate и останавливается при первом отказе.
Android gate сначала компилирует JVM-потребителя UI Contract без `:app` и проверяет зависимости модуля контракта при компиляции и запуске.
Задача `:ui-sandbox:checkSandboxIsolation` проверяет граф runtime, объединённый manifest и отсутствие нативных библиотек в самостоятельном APK.
Сценарии проверяет `SandboxScenariosTest` на отдельном AVD через явный serial по [правилам эмулятора](agents/android-emulator.md).
Затем gate запускает preflight unit tests и собирает отдельный `app-preflight.apk`.
Runner A/B/C/X устанавливает APK, проверяет UI и повторное открытие, обновляет Справочник и читает MediaStore export.
HTTPS запускается отдельно от fixtures; отчёт различает их результаты.
Проверка нового процесса и AudioTrack описана в [инструкции preflight APK](agents/run4-preflight-apk.md).
Режимы `python` и `android` используются теми же job CI; имена обязательных проверок сохраняются.
Офлайн-успех не подтверждает instrumented или аппаратную приёмку.
`EmulatorSmokeTest` предназначен только для собственного AVD без USB устройств; запускай его по [инструкции Emulator](agents/android-emulator.md).
Не запускай общий connectedAndroidTest на произвольных подключённых устройствах: Application начинает USB discovery до Activity.
Обновление технических PNG-эталонов выполняй только по [инструкции визуальных тестов](agents/visual-tests.md), с просмотром diff.

Hardware blocked не превращается в passed.
После полного gate независимый reviewer проверяет всю ветку.
Исполнитель объединяет fixes и выполняет один повторный gate.

Для правок только документации проверь diff и локальные ссылки. Android/Python gate не требуется, если код и сборка не меняются.
Независимое review всей ветки остаётся обязательным.

## Приёмка MVP на ГУ

Пошаговый план, подготовка, повторный прогон и форма результатов лежат в [docs/acceptance/](acceptance/test-plan.md). Итоги первого прогона — [report-run1.md](acceptance/report-run1.md).
Актуальная инструкция: [прогон 4](acceptance/test-plan-run4.md), [бланк](acceptance/report-template-run4.md), [сборка APK](acceptance/build-run4.md).

## Диагностика

1. Проверь экспорт в Download внутренней памяти на API 30 без разрешений на хранилище и без SAF.
2. Проверь путь и размер файла на экране; повторный экспорт создаёт файл с уникальным именем.
3. Проверь ошибку записи и защиту `exportBusy` от повторного нажатия.
4. Проверь, что Модуль и звук продолжают работать во время экспорта.
5. Проверь хэш серийника в файле; исходный серийник отсутствует (`DiagnosticLogTest`).
6. Скопируй файл на SSD файловым менеджером после экспорта.

```text
Журнал → MediaStore → Download → Путь и размер → Файловый менеджер → SSD
```

Проверку звука и фактической папки Download выполняет владелец на ГУ.

Для актуальной сборки используй [план проверки штатного ГУ](acceptance/test-plan-current-head-unit.md).

3 декабря 2026 года сборка `0.1.0+8ece94d` прошла офлайн-проверку на штатном ГУ. После перезапуска сохранились Ярославль и его Активная Подборка. [Сценарий](acceptance/catalog-372/CHECK-HU.md) · [Результаты по шагам](acceptance/catalog-372/result-8ece94d.md)
