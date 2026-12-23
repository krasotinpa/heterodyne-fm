# SDR6 V4 · неблокирующая запись моно PCM в AudioTrack

На штатном монотракте SDR6 `AudioTrackSink` писал готовый PCM блокирующим вызовом `AudioTrack.write`. При почти заполненном выходе один вызов Android задерживал следующее чтение PCM примерно на 500 мс. За это время источник заполнял кольцо на 24 000 кадров, часть готового звука отбрасывалась, а пауза между чтениями превышала 100 мс из ADR 0004. Перенос проверенного на стенде неблокирующего способа записи устранил превышение без изменения тракта Модуля.

[Отчёт стенда #494](issue-494.md) · [ADR 0004](../adr/0004-threads-and-priorities.md) · [задача #496](https://github.com/krasotinpa/heterodyne-fm/issues/496)

## Исправление

В `AudioTrackSink` монотракт SDR6 (`channels == 1`) переведён на `AudioTrack.WRITE_NON_BLOCKING`:

- порция кадров пишется частями, смещение сдвигается только на принятые байты;
- нулевой или частичный возврат сохраняет остаток порции и повторяет запись после ожидания 5 мс;
- общее время записи ограничено 2 с, после чего звук завершается с ошибкой;
- тракт Модуля (стерео, `channels == 2`) не изменён и по-прежнему пишет блокирующим вызовом.

Диагностика дополнена полями `waitUs`, `shortWrites`, `zeroWrites` в `AudioWriteTiming` и строке `audio pause`. Они позволяют на ГУ отличить ожидание места в выходе от отдельного долгого вызова Android. Подробнее — в [бланке замера](../acceptance/sdr6-fm/WRITE-TIMING.md).

## Проверка до и после

База `7e86d053db9182ac53ed4b5683797c303f225501` + исправление записи. Проверка — `SdrWriteTimingTest#compareWrites` на AVD Android 11 API 30, x86_64 (профиль `hu-standard`), тот же синтетический FM-сигнал, буфер AudioTrack 48 000 кадров, кольцо PCM 24 000 кадров, предзаполнение 0,5 с.

| Прогон | Макс. интервал, мс | Превышения >100 мс | Отброс PCM | Недогрузки |
| --- | ---: | ---: | ---: | ---: |
| A · 5 с · до исправления | 526 | 7 | 0 | 0 |
| A · 5 с · после исправления | 46 | 0 | 0 | 0 |
| 1-A · 70 с | 52 | 0 | 0 | 0 |
| 2-A · 70 с | 53 | 0 | 0 | 0 |
| 3-A · 70 с | 69 | 0 | 0 | 0 |

Падающая проверка до правки: `ADR 0004: maxGapMs=526, pauses=7`. После правки `OK (1 test)` при включённом бюджете во всех трёх сериях по 70 с. На одинаковом входе интервал сократился с 526 мс до 46–69 мс, потерь готового звука и недогрузок нет.

## 30 минут непрерывного воспроизведения

<!-- TODO: заполнить по завершении v2-best-A-1800s -->

## Проверка намеренной ошибки

Тест `AudioTrackSinkWriteModeTest#monoWriteUsesNonBlockingCallsAndRetainsPartiallyAcceptedFrames` проверяет, что моно-запись не использует блокирующий вызов Android, сохраняет частично принятые кадры и учитывает время ожидания. В изолированной копии подмена `WRITE_NON_BLOCKING` на `WRITE_BLOCKING` дала падение теста именно на счётчике блокирующих вызовов. Стерео-запись остаётся блокирующей — `stereoWriteKeepsBlockingCallsWithoutTiming`.

## Происхождение данных

Локальные журналы прогонов хранятся в `.scratch/496/` (игнорируется Git). Стенд тот же, что в [отчёте #494](issue-494.md#происхождение-данных): отдельный AVD без USB, KVM, отключённый звук хоста. Доказательства эмулятора не заменяют приёмку на штатном ГУ в [#355](https://github.com/krasotinpa/heterodyne-fm/issues/355).

## Как повторить

```bash
. build-support/android-env.sh
python3 build-support/preflight.py prepare --profile hu-standard --name issue496 --adb-port 5040 --emulator-port 5586
# отдельный adb server и эмулятор, затем
./gradlew -Pheterodyne.testBuildType=preflight assemblePreflight assemblePreflightAndroidTest
adb -P 5040 -s emulator-5586 install -r -t app/build/outputs/apk/preflight/app-preflight.apk
adb -P 5040 -s emulator-5586 install -r -t app/build/outputs/apk/androidTest/preflight/app-preflight-androidTest.apk
adb -P 5040 -s emulator-5586 shell am instrument -w -r \
  -e class 'fm.heterodyne.app.test.SdrWriteTimingTest#compareWrites' -e writeMode A -e seconds 70 \
  -e enforceBudget true -e disableAnalytics true \
  fm.heterodyne.app.preflight.test/fm.heterodyne.app.test.EmulatorOnlyRunner
```
