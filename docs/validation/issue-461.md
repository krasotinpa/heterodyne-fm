# Проверка краткой выдачи Graphify для #461

WSL2 Ubuntu 26.04.1 LTS. Graphify 0.9.131. Оба запроса выполнены в одном дереве на `5c68357af149c403c0146671e20c007dd0d98e53`. Запросы к `ParkingScreen` и `StationsSession` повторены по именам из задачи. Точные прежние аргументы и журналы #440 и #441 не обнаружены. Исторические 153 и 173 КБ не участвуют в сравнении.

После `graphify update .` (exit 0, 7 266 узлов, 16 186 связей) для каждого символа выполнен `graphify query <символ> --context call`. Для полной исходной выдачи добавлен `--budget 12000` или `--budget 7000` соответственно. Для новой выдачи использованы `--depth 1 --budget 600`. Отдельные прогоны на глубине 1 с бюджетами 6 000 и 3 000 сохранили все узлы и позволили извлечь контрольные связи. Запросы сохранены локально в `.scratch/`. Запросы к обоим символам завершились с кодом 0.

| Символ | Полная исходная, байт | Исходная с бюджетом по умолчанию, байт | Полная на глубине 1, байт | Краткая на глубине 1, байт | Переданный фрагмент, байт |
|---|---:|---:|---:|---:|---:|
| ParkingScreen | 129 616 | 6 407 | 38 364 | 2 224 | 1 196 |
| StationsSession | 80 505 | 6 450 | 10 896 | 2 136 | 1 236 |

Краткая выдача показала 14 из 90 и 11 из 29 узлов. Она сохранила признак усечения и пропустила все четыре контрольные связи. Из полной выдачи на глубине 1 в рабочий контекст переданы 2 из 148 связей для ParkingScreen и 2 из 30 для StationsSession. Это доля отобранных связей для данного вопроса, без оценки остальных связей. Переданный фрагмент включает строки узлов, две связи, признак усечения краткого прогона и предупреждение из обновления графа.

- В [ParkingScreen.kt](../../ui-compose/src/main/kotlin/fm/heterodyne/ui/compose/ParkingScreen.kt) проверены вызовы `ParkingHome` (169) и `SelectionNameForm` (286).
- В [LaunchSessionTest.kt](../../app/src/test/kotlin/fm/heterodyne/app/stations/LaunchSessionTest.kt) строка 65 создаёт `StationsSession`. В [StationsSession.kt](../../app/src/main/kotlin/fm/heterodyne/app/StationsSession.kt) строка 85 создаёт `StationsRepository`.
- `Frames` дал три совпадения. Запрос с квалификацией пути дал десять стартовых узлов. Добавление `--seed app_src_main_java_fm_heterodyne_app_audio_frames_frames` к одноимённому запросу выбрало один узел из [Frames.java](../../app/src/main/java/fm/heterodyne/app/audio/Frames.java), строка 4.
- Обновление сообщило о частичном разборе 12 файлов, включая `AndroidEnvironmentProbe.kt`, для которого извлечено 0 символов. Запрос нашёл лишь узел файла. В [AndroidEnvironmentProbe.kt](../../app/src/main/kotlin/fm/heterodyne/app/host/AndroidEnvironmentProbe.kt) класс объявлен на строке 20.

## Режим чтения

Внешняя оболочка сохранила снимки списка файлов и SHA-256 всего `graphify-out/` до и после опыта, включая `cache/`.
Из корня worktree запущена команда с файловой системой только для чтения:

```bash
bwrap --ro-bind / / --dev /dev --proc /proc -- /bin/sh -c \
  'test ! -w graphify-out/cache && test ! -w .scratch && graphify query ParkingScreen --context call --depth 1 --budget 600'
```

Запрос вернул код 0 и то же усечение. `cmp` вернул код 0. Обновление графа внутри режима чтения не запускалось. Снимки и журнал опыта записаны внешней оболочкой в разрешённую для записи `.scratch/`.
