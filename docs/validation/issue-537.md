# Проверки редакции APK · #537

По [решению владельца](https://github.com/krasotinpa/heterodyne-fm/issues/520) официальный APK получает надпись `FREE`, когда при сборке задано `-Pheterodyne.edition=FREE`. Редакция не участвует в выборе Возможностей и не сохраняется в настройках. [Команды сборки](../../README.ru.md#редакция-apk) · [Критерии #537](https://github.com/krasotinpa/heterodyne-fm/issues/537).

## Сборка и тест до реализации

- `./gradlew -Pheterodyne.edition=FREE :app:assembleDebug :app:assembleDebugAndroidTest` завершился с кодом 0 до и после реализации. Тест `EmulatorSmokeTest#installedEditionAppearsUnderStepUp` с явным `-e expectFree true` сначала сообщил `Tests run: 1, Failures: 1`: узел FREE отсутствовал. После правки тот же сценарий сообщил `OK (1 test)`. На Android 11 команда `am instrument` вернула код 0 в обоих случаях. Результат определялся по итоговой строке JUnit.
- `./gradlew :app:assembleDebug`, а также та же команда с `-Pheterodyne.edition=` и `-Pheterodyne.edition=PRO` завершились с кодом 0. Все три APK оставили правую область пустой.
- `./gradlew -Pheterodyne.edition=FREE :app:assembleRelease` завершился с кодом 0. Сборка создала `app-release-unsigned.apk`, а сгенерированный release `BuildConfig` содержал `FREE_EDITION = true`. Команды `aapt dump badging` и `zipalign -c -P 16 4` завершились с кодом 0. APK имеет пакет `fm.heterodyne.app` и ABI `arm64-v8a`. Один и тот же APK подходит для подготовки сборок RuStore и прямой установки. Подписание и публикация не выполнялись.

## Эфир на Android 11

Отдельный AVD API 30, x86_64, 1280×720 при 160 dpi. USB forwarding выключен. Airplane mode включён, Wi-Fi выключен. Android сообщил `Active default network: none`.

- `adb install -r -t` и `am start -W` завершились с кодом 0. Для каждой сборки `am start -W` сообщил `Status: ok` и `LaunchState: COLD`. Повторный запуск после `am force-stop` сохранил FREE.
- Установка APK без редакции поверх FREE сохранила пакет, `versionName`, `versionCode` и `firstInstallTime`. При холодном запуске правое поле стало пустым. Очистка данных и удаление пакета между сборками не выполнялись.
- На обоих APK проверены светлая и тёмная темы с масштабами 1,0 и 1,3. Тему задавал `cmd uimode night`, масштаб — `settings put system font_scale`. На снимках обе подписи читаемы и не пересекают клавиши. `uiautomator dump` подтвердил доступный текст названия и установленной версии под «Шаг −». У FREE под «Шаг +» нет действия по нажатию или фокуса. При отсутствии подписи координаты четырёх боковых клавиш совпали с FREE для каждой пары темы и масштаба. Программа проверки завершилась с кодом 0.

Штатный запуск `EmulatorSmokeTest` на FREE без тестового аргумента завершился `OK (2 tests)`. После установки APK без редакции проверка с `-e expectFree false` завершилась `OK (1 test)`. `TravellerEdgeTest` в окне Sandbox 1024×528 на обоих масштабах завершился `OK (3 tests)` в каждом прогоне. Он проверил FREE, PRO и пустое поле, симметрию и действия клавиш. Первый запуск на дисплее 1024×600 дал высоту «Станции» 158 dp вместо ожидаемых 204 dp. Повтор использовал дисплей 1024×648 с учётом панели Sandbox по [методике #517](issue-517.md).

## Границы проверки

Физические сценарии для #537 на штатном ГУ не запускались. На ГУ владелец может сверить читаемость со своего места и работу с подключённым Приёмником по [TR-19 и TR-20](../test-plan.md#проверка-traveller-edition-r2). Эмулятор использовал обычный APK для маркировки и отдельный UI Sandbox для синтетических сценариев. Режим рекламы в задачу не входит. Действует [#519](https://github.com/krasotinpa/heterodyne-fm/issues/519).
