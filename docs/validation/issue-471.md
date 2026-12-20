# Kotlin 2.5.0 после UI v2

Проверка по [#471](https://github.com/krasotinpa/heterodyne-fm/issues/471). База `21a8875c44adedee2283933b3fe315f2a5aa5908` использует Kotlin 2.4.21. Кандидат обновляет общий ключ `kotlin` до 2.5.0. Этот ключ задаёт Kotlin Gradle Plugin, Compose Compiler и JVM plugin для отдельного потребителя UI Contract. Приложение использует встроенную поддержку Kotlin в AGP. Исходники приложения и сценарии CI совпадают с базой.

## Совместимость и происхождение

- JetBrains выпустила стабильную 2.5.0 2 декабря 2026 года. Диапазон Kotlin Gradle Plugin 2.5.0 включает Gradle 8.14–9.8.1 и AGP 8.8.2–9.4.1. Проект использует Gradle 9.5.1, AGP 9.1.1 и JDK 17. Версия Kotlin, которую `gradlew --version` показывает для Kotlin DSL самого Gradle, остаётся 2.3.20. [Релиз Kotlin](https://github.com/JetBrains/kotlin/releases/tag/v2.5.0), [совместимость KGP](https://kotlinlang.org/docs/gradle-configure-project.html).
- Руководство Kotlin 2.5 повышает предупреждение о нескольких загрузках KGP до ошибки. Корневая сборка и самостоятельная сборка Compose/Sandbox задают KGP в общем `buildscript` каждой сборки. Изолированный потребитель UI Contract получает Kotlin JVM plugin из того же каталога. Compose Compiler следует версии Kotlin. [Настройка встроенного Kotlin для AGP 9.0–9.5](https://developer.android.com/build/migrate-to-built-in-kotlin#choose-kgp-version), [руководство по Kotlin 2.5](https://kotlinlang.org/docs/compatibility-guide-25.html), [настройка Compose Compiler](https://developer.android.com/develop/ui/compose/setup-compose-dependencies-and-compiler), [плагин Compose 2.5.0](https://plugins.gradle.org/plugin/org.jetbrains.kotlin.plugin.compose/2.5.0).
- Maven Central отдал POM и JAR 2.5.0 для `kotlin-gradle-plugin`, `kotlin-stdlib`, `kotlin-compiler-embeddable`, `compose-compiler-gradle-plugin` и `kotlin-compose-compiler-plugin-embeddable`. Контрольные суммы скачанных JAR совпали с опубликованными SHA-1. POM указывают Apache-2.0, совместимую с GPL-3.0. [Артефакты JetBrains](https://repo.maven.apache.org/maven2/org/jetbrains/kotlin/), [совместимость лицензий](https://www.gnu.org/licenses/quick-guide-gplv3.html#new-compatible-licenses).
- В графе инструментов Kotlin 2.5.0 появились `kotlin-gradle-plugins-bom` и `typescript-export-standalone-embeddable`. Артефакт экспорта TypeScript приходит через `kotlin-build-tools-impl`. Оба новых POM указывают Apache-2.0. [Метаданные BOM](https://repo.maven.apache.org/maven2/org/jetbrains/kotlin/kotlin-gradle-plugins-bom/2.5.0/kotlin-gradle-plugins-bom-2.5.0.pom), [метаданные компилятора](https://repo.maven.apache.org/maven2/org/jetbrains/kotlin/kotlin-build-tools-impl/2.5.0/kotlin-build-tools-impl-2.5.0.pom), [метаданные экспорта](https://repo.maven.apache.org/maven2/org/jetbrains/kotlin/typescript-export-standalone-embeddable/2.5.0/typescript-export-standalone-embeddable-2.5.0.pom).
- `D8 --version` и `R8 --version` в `builder-9.1.1.jar` показали 9.1.31. На момент проверки таблица Android Developers заканчивается Kotlin 2.4. Сборка APK проверяет D8 на исходниках проекта. Для `release` проект использует сборку без минификации, поэтому совместимость с оптимизатором R8 для Kotlin 2.5 остаётся открытой. Это основание передать слияние владельцу. [Требования D8/R8](https://developer.android.com/build/kotlin-support).

## Локальная базовая проверка

На чистом SHA `21a8875c44adedee2283933b3fe315f2a5aa5908` в Ubuntu 26.04.1 LTS под WSL2 использованы Python 3.14.4, Temurin 17.0.21.1, Gradle 9.5.1 и закреплённые версии SDK/NDK проекта.

| Проверка | База |
| --- | --- |
| `./build-support/validate.sh all` | Код 0. Пройдено 123 исследовательских теста Python и 15 тестов версии и инфраструктуры. Успешны изолированные сборки JVM-потребителя UI Contract и Compose/Sandbox, в том числе `checkSandboxIsolation`. |
| Android и JVM | 1208 тестов без падений и пропусков. В их числе 30 сценариев `VisualRegressionTest`, 475 тестов приложения debug, 481 preflight и 22 теста диагностических приложений. |
| Lint и APK | Lint прошёл для приложения, Compose, Sandbox и трёх диагностических приложений. Собраны `app-debug`, `app-preflight`, `ui-sandbox-debug`, `motion-hu-debug`, `sdr-hu-debug` и `sdr-bench-debug`. |
| `:app:assembleDebugAndroidTest :app:assembleRelease` и отдельный `:ui-sandbox:assembleDebugAndroidTest` | Код 0. Оба instrumented теста показали `OK (1 test)` на AVD Android 11 (API 30), x86_64, 1280×720. Smoke приложения проверяет верхнюю панель после пересоздания Activity. Сценарий Sandbox сравнивает PNG обеих тем с эталонами. |
| `:app:dependencyInsight --dependency org.jetbrains.kotlin:kotlin-stdlib --configuration debugRuntimeClasspath` | Код 0. Разрешена `kotlin-stdlib:2.4.21`. |

SHA-256 `app-debug.apk` — `24ac6bfed1755fa29ea13629dc2cc476862e9db9a73b91234984f60a88b9ded1`.
SHA-256 `app-preflight.apk` — `c6b42782743954f9b8b6a5c12f39de2638ecd6c61ad139650d7532ff0a777bbf`.

## Локальная проверка кандидата

`./gradlew :app:dependencyInsight --dependency org.jetbrains.kotlin:kotlin-stdlib --configuration debugRuntimeClasspath` завершился с кодом 0 и показал `kotlin-stdlib:2.5.0`.

Предкоммитный `./build-support/validate.sh changed` выбрал полный набор. Python (123+15 тестов), обе изолированные сборки, 1208 Android/JVM тестов, lint, сборки приложений и SHA-256 APK прошли. Код 3 соответствует явному `DEFER android-ui`. Прогоны `all` и проверки эмулятора на чистом коммите кандидата фиксируются в PR вместе с точным SHA и хешами итоговых APK.

У обеих версий есть предупреждения Python `ResourceWarning`, Gradle об устаревшем `srcDir`, Kotlin/Android об устаревших API и Compose UI test об устаревших функциях тестирования. Kotlin 2.5.0 дополнительно сообщает об игнорируемом результате `runCatching` в коде приложения, об игнорируемых результатах в тестах и о лишнем безопасном вызове в `ApplicationAdapter`. Конфигурация и сценарии проверок остались прежними.

## Сравнение CI

Сравниваем только успешные полные прогоны неизменённого `.github/workflows/ci.yml`. Сверяем типы и версии образов runner, SHA, набор задач и параметры. База использует событие `push`, кандидат — `pull_request` с merge checkout GitHub. Для базы и кандидата используем повтор всего workflow на соответствующем SHA. Конфигурация workflow не восстанавливает и не сохраняет кэш Gradle. Предустановленные инструменты образа и сетевые задержки могут различаться между VM.

Длительность `python`, `android` и шага `Validate Android and build APKs` берём из `started_at` и `completed_at` GitHub Jobs API. Длительность workflow считаем от первого старта задачи до последнего завершения. Параллельное время задач не суммируем. Фиксируем медианы, минимум и максимум, разницу в секундах и процентах. Базовый полный CI на `21a8875c44adedee2283933b3fe315f2a5aa5908` занял 601 с от старта первой задачи, в том числе 37 с `python`, 601 с `android` и 568 с шаг Android-сборки. [Попытка 1](https://github.com/krasotinpa/heterodyne-fm/actions/runs/50686518835/attempts/1).

Время выполнения локального gate зависит от состояния Gradle и служит для проверки функциональной совместимости. Замеры CI и все номера попыток ведутся в Markdown описания PR, чтобы весь ряд измерений кандидата относился к одному SHA.

ГУ, USB и звук требуют отдельных испытаний. Сборка `release` использует неподписанный APK. Откат выполняется обратным PR, который возвращает Kotlin и Compose Compiler к 2.4.21 общим ключом в каталоге и обновляет запись ADR.
