# Heterodyne FM — токены

Читаемая версия `tokens.json`. Размеры в dp, шрифты в sp. Имена токенов совпадают с прототипом: `TOKENS.color.palettes.<палитра>.<тема>.<имя>`, `TOKENS.size.<группа>.<имя>` и т. д.

Размеры Поиска и высота плашек Подборки в таблице соответствуют приложению после [#444](https://github.com/krasotinpa/heterodyne-fm/issues/444).

Палитра по умолчанию — **Коралл**. Тема: Авто (день — светлая, ночь или нет данных — тёмная), Тёмная, Светлая.

## 1. Цвета

Палитра задаёт оттенки фона, стекла, клавиш, рамок и отметок. Текст, цвет ошибки и тень общие для всех Палитр внутри Темы.

| Токен | Назначение | Коралл · тёмная | Коралл · светлая | Янтарь · тёмная | Янтарь · светлая | Слива · тёмная | Слива · светлая | Лайм · тёмная | Лайм · светлая |
|---|---|---|---|---|---|---|---|---|---|
| `bg` | Фон окна приложения | `#27201D` | `#F2E3DB` | `#352F25` | `#E7D8BF` | `#281E2E` | `#ECE0F3` | `#242A1B` | `#E6EDD7` |
| `surface` | Шкала, спектр, панели, карточки | `#2F2320` | `#FFF2EA` | `#1F2017` | `#FFF2CD` | `#241A2A` | `#FCF2FF` | `#1C2414` | `#F6FAE9` |
| `surface2` | Кнопки и плашки Станций | `#3B2A25` | `#FAE2D6` | `#474235` | `#F8EBD2` | `#392944` | `#F1E0F7` | `#324125` | `#E5EDD2` |
| `edge` | Границы, деления шкалы, рамка «Стоп» | `#8F8278` | `#786D63` | `#A39572` | `#796B4F` | `#9785A1` | `#786884` | `#899477` | `#6B7957` |
| `text` | Основной текст и значки | `#F3EFE9` | `#191714` | `#F3EFE9` | `#191714` | `#F3EFE9` | `#191714` | `#F3EFE9` | `#191714` |
| `muted` | Вторичный текст, подписи | `#B5ADA3` | `#57514A` | `#B5ADA3` | `#57514A` | `#B5ADA3` | `#57514A` | `#B5ADA3` | `#57514A` |
| `mark` | Отметка Станции на шкале | `#91837A` | `#7D7066` | `#958764` | `#796B4F` | `#95839F` | `#7A6B85` | `#87966F` | `#687650` |
| `disabledText` | Текст и значок выключенного элемента | `#9D968D` | `#6A635A` | `#BAB0A3` | `#5E564B` | `#A09990` | `#6A635A` | `#B1AB9F` | `#6A635A` |
| `danger` | Ошибка: текст и значок | `#FF7A6B` | `#B3261E` | `#FF7A6B` | `#B3261E` | `#FF7A6B` | `#B3261E` | `#FF7A6B` | `#B3261E` |
| `dangerBg` | Фон баннера ошибки | `#3A1C18` | `#FBE4E1` | `#3A1C18` | `#FBE4E1` | `#3A1C18` | `#FBE4E1` | `#3A1C18` | `#FBE4E1` |
| `accent` | Заливка активного: Старт, играющая Станция, бегунок, отметки Подборки | `#FF8466` | `#B23A1F` | `#FFB13B` | `#8F5200` | `#D69BFF` | `#7B2FB5` | `#C6E84A` | `#4A6600` |
| `onAccent` | Текст и значок на accent | `#200A05` | `#FFFFFF` | `#1C1206` | `#FFFFFF` | `#1B0B26` | `#FFFFFF` | `#141A02` | `#FFFFFF` |
| `accentText` | Акцент как текст и значок на фоне | `#FF8C70` | `#A8361C` | `#FFB13B` | `#8A4E00` | `#D9A3FF` | `#7429AD` | `#C6E84A` | `#476200` |
| `accentSoft` | Подсветка: Переход, слот вставки, пункт меню | `#3D1E17` | `#F9DCD3` | `#3B2A12` | `#F6E3C4` | `#33223F` | `#EEDDF8` | `#2A3212` | `#E3EDC2` |
| `shadow` | Тень поднятых слоёв: Лупа, перетаскиваемая плашка, уведомление | `rgba(0,0,0,0.55)` | `rgba(40,30,20,0.22)` | `rgba(0,0,0,0.55)` | `rgba(40,30,20,0.22)` | `rgba(0,0,0,0.55)` | `rgba(40,30,20,0.22)` | `rgba(0,0,0,0.55)` | `rgba(40,30,20,0.22)` |

## 2. Контраст (WCAG 2.x)

Норма: текст ≥ 4,5 : 1; значки и границы ≥ 3 : 1. Значение ниже нормы помечено ✗. `onAccent·85 %` — onAccent с непрозрачностью 0,85 поверх accent.

### Текст на фоне — норма 4,50 : 1

| Пара | Где | Коралл · тёмная | Коралл · светлая | Янтарь · тёмная | Янтарь · светлая | Слива · тёмная | Слива · светлая | Лайм · тёмная | Лайм · светлая |
|---|---|---|---|---|---|---|---|---|---|
| `text / bg` | Основной текст на фоне окна | 13,99 | 14,30 | 11,57 | 12,75 | 13,94 | 14,07 | 12,89 | 14,87 |
| `text / surface` | Текст на панелях и шкале | 13,27 | 16,30 | 14,35 | 16,04 | 14,59 | 16,43 | 13,98 | 16,84 |
| `text / surface2` | Текст на кнопках и плашках | 11,88 | 14,41 | 8,74 | 15,17 | 11,64 | 14,26 | 9,56 | 14,80 |
| `muted / bg` | Подписи на фоне | 7,23 | 6,26 | 5,98 | 5,58 | 7,20 | 6,16 | 6,66 | 6,51 |
| `muted / surface` | Подписи на панелях | 6,85 | 7,14 | 7,42 | 7,02 | 7,54 | 7,19 | 7,22 | 7,37 |
| `muted / surface2` | Частота на плашке | 6,13 | 6,31 | 4,51 | 6,64 | 6,01 | 6,25 | 4,94 | 6,48 |
| `disabledText / surface` | Выключенная кнопка и плашка | 5,20 | 5,40 | 7,69 | 6,48 | 5,93 | 5,44 | 7,01 | 5,58 |
| `disabledText / surface2` | Выключенная кнопка Поиска в паузе | 4,65 | 4,77 | 4,68 | 6,12 | 4,73 | 4,72 | 4,79 | 4,90 |
| `disabledText / bg` | Выключенная частота, рамка «Стоп» без приёмника | 5,48 | 4,73 | 6,20 | 5,15 | 5,67 | 4,66 | 6,47 | 4,92 |
| `onAccent / accent` | Старт, играющая Станция | 7,90 | 5,97 | 10,19 | 6,22 | 8,90 | 7,20 | 12,77 | 6,58 |
| `onAccent·85 % / accent` | не используется (ADR 0008) | 6,22 | 4,75 | 7,53 | 4,99 | 6,82 | 5,65 | 8,80 | 5,28 |
| `accentText / bg` | Значок «РАЗРАБОТЧИК», «Переход на …» | 7,05 | 5,23 | 7,32 | 4,72 | 8,08 | 6,20 | 10,58 | 5,79 |
| `accentText / surface` | Подпись бегунка на шкале | 6,68 | 5,96 | 9,09 | 5,94 | 8,46 | 7,24 | 11,47 | 6,56 |
| `text / accentSoft` | Плашка в Переходе, пункт меню | 13,13 | 13,80 | 12,02 | 14,23 | 12,72 | 13,91 | 11,73 | 14,62 |
| `text / dangerBg` | Текст баннера ошибки | 13,49 | 14,72 | 13,49 | 14,72 | 13,49 | 14,72 | 13,49 | 14,72 |
| `danger / bg` | Статус «Приёмник не подключён» | 6,29 | 5,22 | 5,20 | 4,66 | 6,27 | 5,14 | 5,80 | 5,43 |
| `bg / text` | Уведомление (инверсия) | 13,99 | 14,30 | 11,57 | 12,75 | 13,94 | 14,07 | 12,89 | 14,87 |

### Значок на фоне — норма 3,00 : 1

| Пара | Где | Коралл · тёмная | Коралл · светлая | Янтарь · тёмная | Янтарь · светлая | Слива · тёмная | Слива · светлая | Лайм · тёмная | Лайм · светлая |
|---|---|---|---|---|---|---|---|---|---|
| `text / surface2` | Значки на кнопках | 11,88 | 14,41 | 8,74 | 15,17 | 11,64 | 14,26 | 9,56 | 14,80 |
| `accent / bg` | Значки акцента на фоне | 6,67 | 4,77 | 7,32 | 4,44 | 7,60 | 5,67 | 10,58 | 5,47 |
| `accent / surface` | Бегунок, полоска подтверждённой Станции, отметки Подборки на шкале | 6,33 | 5,44 | 9,09 | 5,58 | 7,95 | 6,61 | 11,47 | 6,19 |
| `accentText / surface` | Столбики спектра, звезда «в Подборке», контур цели Лупы | 6,68 | 5,96 | 9,09 | 5,94 | 8,46 | 7,24 | 11,47 | 6,56 |
| `mark / surface` | Отметка Станции на шкале | 4,15 | 4,37 | 4,64 | 4,67 | 4,80 | 4,52 | 5,05 | 4,60 |
| `danger / dangerBg` | Значок ошибки на баннере | 6,07 | 5,38 | 6,07 | 5,38 | 6,07 | 5,38 | 6,07 | 5,38 |
| `muted / surface` | Значки меню, ручка перетаскивания | 6,85 | 7,14 | 7,42 | 7,02 | 7,54 | 7,19 | 7,22 | 7,37 |

### Граница на фоне — норма 3,00 : 1

| Пара | Где | Коралл · тёмная | Коралл · светлая | Янтарь · тёмная | Янтарь · светлая | Слива · тёмная | Слива · светлая | Лайм · тёмная | Лайм · светлая |
|---|---|---|---|---|---|---|---|---|---|
| `edge / bg` | Рамка «Стоп», пунктир «+ Новая» | 4,30 | 4,03 | 4,48 | 3,72 | 4,70 | 4,02 | 4,62 | 3,88 |
| `edge / surface` | Деления и базовая линия шкалы, пунктир пустой Подборки | 4,07 | 4,59 | 5,56 | 4,67 | 4,92 | 4,69 | 5,01 | 4,40 |
| `edge / surface2` | Пунктир исходного места и слота в редакторе Подборок, рамка Лупы при отмене | 3,65 | 4,06 | 3,38 | 4,42 | 3,93 | 4,07 | 3,42 | 3,86 |
| `text / dangerBg` | Рамка «Закрыть» на баннере | 13,49 | 14,72 | 13,49 | 14,72 | 13,49 | 14,72 | 13,49 | 14,72 |
| `accent / surface2` | Рамка перетаскиваемой плашки, рамка Лупы | 5,66 | 4,81 | 5,53 | 5,28 | 6,35 | 5,74 | 7,84 | 5,44 |
| `accentText / accentSoft` | Пунктир плашки в Переходе, черта выбранного раздела | 6,61 | 5,05 | 7,60 | 5,27 | 7,38 | 6,13 | 9,62 | 5,69 |

**Итог:** 240 из 240 значений проходят норму. Все пары в норме.

Не нормируются: размытая декоративная полоса спектра в состоянии «Стоп» (столбики `mark` высотой 6 %), тени.

## 3. Шрифты

- UI: **Golos Text** (SIL OFL 1.1), запасной — Roboto, sans-serif.
- Моно: **JetBrains Mono** (SIL OFL 1.1), запасной — monospace.
- Цифры частот и счётчиков — табличные (`tnum`).

| Токен | Размер, sp | Межстрочное, sp | Насыщенность | Семейство | Где |
|---|---|---|---|---|---|
| `font.style.freq` | 60 | 60 | 600 | ui | Частота в Эфире (трекинг -0.02 em) |
| `font.style.efirTitle` | 34 | 40 | 600 | ui | Имя Станции вверху Эфира |
| `font.style.efirStatus` | 22 | 26 | 500 | ui | Город и статус Эфира |
| `font.style.efirReason` | 24 | 28 | 600 | ui | Причина выключения |
| `font.style.efirStation` | 30 | 35 | 600 | ui | Имя на плашке Эфира |
| `font.style.efirFrequency` | 22 | 25 | 600 | ui | Номер и частота на плашке Эфира |
| `font.style.efirLabel` | 20 | 24 | 700 | ui | Поиск и списки Эфира |
| `font.style.edgeLabel` | 19 | 21,28 | 540 | ui | Клавиши Станция и Шаг |
| `font.style.engravedVersion` | 14 | 16,52 | 540 | ui | Имя и версия приложения на лицевой панели |
| `font.style.engravedEdition` | 22 | 25,96 | 630 | ui | Редакция на лицевой панели |
| `font.style.efirSelection` | 19 | 24 | 700 | ui | Переключатель Подборок |
| `font.style.band` | 32 | 32 | 800 | ui | Не используется: кнопки нет (ADR 0008) |
| `font.style.bandBack` | 16 | 16 | 800 | ui | Не используется: кнопки нет (ADR 0008) |
| `font.style.title` | 26 | 32 | 600 | ui | Имя Станции |
| `font.style.heading` | 24 | 30 | 700 | ui | Прежний заголовок Стоянки |
| `font.style.loupeSel` | 22 | 26 | 700 | ui | Выбранная Станция в Лупе |
| `font.style.loupe` | 18 | 22 | 700 | ui | Соседние Станции в Лупе |
| `font.style.cardTitle` | 18 | 24 | 600 | ui | Заголовок карточки |
| `font.style.plate` | 17 | 22 | 600 | ui | Имя на плашке Станции |
| `font.style.settingsGroup` | 28 | 34 | 700 | ui | Заголовки и крупные значения Стоянки |
| `font.style.settingsGroupLarge` | 32 | 40 | 700 | ui | Заголовки и крупные значения Стоянки · экран «Настройки» |
| `font.style.settingsBody` | 24 | 30 | 600 | ui | Названия, поля, кнопки и ошибки Стоянки |
| `font.style.settingsBodyLarge` | 28 | 36 | 600 | ui | Названия, поля, кнопки и ошибки Стоянки · экран «Настройки» |
| `font.style.settingsNote` | 20 | 26 | 500 | ui | Пояснения, состояние, счётчики и частоты Стоянки |
| `font.style.settingsNoteLarge` | 24 | 31 | 500 | ui | Пояснения, состояние, счётчики и частоты Стоянки · экран «Настройки» |
| `font.style.body` | 16 | 22 | 500 | ui | Строки, кнопки, статус |
| `font.style.button` | 15 | 20 | 700 | ui | Подписи Старт/Стоп, кнопок |
| `font.style.label` | 14 | 18 | 600 | ui | Частота на плашке, подписи |
| `font.style.caption` | 13 | 16 | 500 | ui | Минимум; только вторичное |
| `font.style.indicator` | 12 | 16 | 700 | ui | Значок «РАЗРАБОТЧИК» (трекинг 0.04 em) |
| `font.style.mono` | 20 | 26 | 400 | mono | Поток кадров и Журнал |
| `font.style.monoButton` | 14 | 20 | 500 | mono | Прежний стиль команд. Кнопки используют `settingsBody` |

## 4. Размеры, dp

| Токен | Значение |
|---|---|
| `size.window.width` | 1100 |
| `size.window.height` | 580 |
| `size.window.minWidth` | 935 |
| `size.window.maxWidth` | 1265 |
| `size.window.minHeight` | 493 |
| `size.window.maxHeight` | 667 |
| `size.touch.min` | 48 |
| `size.topBar.height` | 88 |
| `size.topBar.heightLarge` | 116 |
| `size.topBar.frequencyMin` | 160 |
| `size.sideColumn.width` | 96 |
| `size.sideColumn.widthLarge` | 120 |
| `size.startStop.width` | 96 |
| `size.startStop.height` | 72 |
| `size.startStop.heightLarge` | 84 |
| `size.bandButton.width` | 96 (место пусто, ADR 0008) |
| `size.bandButton.height` | 72 |
| `size.stationButton.width` | 96 |
| `size.stationButton.minHeight` | 150 |
| `size.stepButton.width` | 96 |
| `size.stepButton.height` | 112 |
| `size.seekButton.width` | 76 |
| `size.seekButton.height` | 76 |
| `size.seekGroup.height` | 76 |
| `size.seekGroup.width` | 272 |
| `size.parkButton.height` | 56 |
| `size.parkButton.iconBox` | 36 |
| `size.parkButton.iconBoxLarge` | 44 |
| `size.spectrum.height` | 56 |
| `size.spectrum.heightCompact` | 32 |
| `size.spectrum.bars` | 56 |
| `size.scale.height` | 84 |
| `size.scale.inset` | 36 |
| `size.scale.tickMinor` | 8 |
| `size.scale.tickMajor` | 14 |
| `size.scale.tickWidth` | 2 |
| `size.scale.markStation` | [3, 24] |
| `size.scale.markPreset` | [5, 36] |
| `size.scale.confirmed` | [8, 48], ширина уменьшается при плотных отметках |
| `size.scale.preview` | [8, 56], контур цели Лупы |
| `size.scale.marker.width` | 68 |
| `size.scale.marker.height` | 60 |
| `size.scale.marker.baselineInset` | 22 |
| `size.scale.marker.outline` | 2 |
| `size.scale.marker.pinStem` | 4 |
| `size.scale.marker.pinStemHeight` | 36 |
| `size.scale.marker.pinHead` | 18 |
| `size.scale.marker.pinHeadCenter` | 39 |
| `size.scale.marker.flagStem` | 3 |
| `size.scale.marker.flagStemHeight` | 34 |
| `size.scale.marker.flagWidth` | 68 |
| `size.scale.marker.flagHeight` | 26 |
| `size.scale.marker.flagBottom` | 32 |
| `size.scale.marker.flagTop` | 2 |
| `size.scale.marker.flagRadius` | 8 |
| `size.scale.marker.flagTip` | 6 |
| `size.scale.marker.needleRing` | 48 |
| `size.scale.marker.needleHead` | 14 |
| `size.scale.marker.needleHeadCenter` | 36 |
| `size.scale.marker.needleStem` | 2 |
| `size.scale.marker.needleStemHeight` | 22 |
| `size.scale.marker.dropWidth` | 34 |
| `size.scale.marker.dropHeight` | 52 |
| `size.scale.marker.dropDot` | 11 |
| `size.scale.slider` | 4 |
| `size.scale.sliderKnob` | 16 |
| `size.plate.height` | 64 |
| `size.plate.presetWidth` | 244 |
| `size.plate.catalogColumns` | 5 |
| `size.plate.heightLarge` | 84 |
| `size.plate.presetWidthLarge` | 316 |
| `size.memoryPlate.height` | 76 |
| `size.memoryPlate.heightLarge` | 88 |
| `size.setSwitcher.width` | 148 |
| `size.setSwitcher.height` | 64 |
| `size.setSwitcher.widthLarge` | 184 |
| `size.loupe.height` | 96 |
| `size.loupe.gapToScale` | 12 |
| `size.loupe.stations` | 7 |
| `size.loupe.stationsNarrow` | 5 |
| `size.loupe.pointer` | 12 |
| `size.loupe.selectedGrow` | 1.6 |
| `size.loupe.neighbourAlpha` | 0.65 (без единиц; text на surface) |
| `size.loupe.selectedShadow` | 6 dp; цвет shadow |
| `size.rds.height` | 22 |
| `size.rds.heightLarge` | 28 |
| `size.editorRow.height` | 56 |
| `size.editorRow.stride` | 64 |
| `size.editorRow.iconButton` | 48 |
| `size.parkMenu.width` | 236 |
| `size.parkMenu.item` | 52 (минимум) |
| `size.parkMenu.back` | 56 |
| `size.settings.target` | 64 (минимальная высота цели нажатия в «Настройках») |
| `size.settings.gap` | 12 |
| `size.settings.groupTop` | 24 (отступ сверху у заголовка группы) |
| `size.settings.seekLimitColumns` | 6 (ряды 6 + 5 для 11 значений) |
| `size.settings.regionRow` | 64 |
| `size.chip.height` | 48 |
| `size.segment.width` | 180 |
| `size.segment.height` | 56 |
| `size.paletteCard.height` | 132 |
| `size.banner.button` | 52 |
| `size.iconButton.size` | 48 |
| `size.icon.s` | 18 |
| `size.icon.m` | 22 |
| `size.icon.l` | 26 |
| `size.icon.xl` | 40 |

## 5. Отступы, радиусы, линии, dp

| Токен | Значение |
|---|---|
| `space.window` | 16 |
| `space.section` | 12 |
| `space.plateGap` | 8 |
| `space.cardPadding` | 18 |
| `space.parkContent` | [20, 24] |
| `space.ribbonFade` | 8 |
| `radius.s` | 8 |
| `radius.m` | 12 |
| `radius.l` | 14 |
| `radius.xl` | 16 |
| `radius.pill` | 999 |
| `line.edge` | 1.5 |
| `line.stroke` | 2 |
| `line.focus` | 3 |
| `line.focusOffset` | 2 |
| `line.pressedRing` | 3 |
| `line.drop` | 4 |
| `line.tick` | 2 |

## 6. Тени

| Токен | Смещение Y, dp | Размытие, dp | Цвет | Где |
|---|---|---|---|---|
| `shadow.raised` | 14 | 30 | `color.*.shadow` (тёмная `rgba(0,0,0,0.55)`, светлая `rgba(40,30,20,0.22)`) | Лупа |
| `shadow.drag` | 16 | 32 | `color.*.shadow` (тёмная `rgba(0,0,0,0.55)`, светлая `rgba(40,30,20,0.22)`) | Перетаскиваемая плашка |
| `shadow.toast` | 10 | 24 | `color.*.shadow` (тёмная `rgba(0,0,0,0.55)`, светлая `rgba(40,30,20,0.22)`) | Уведомление |

## 7. Состояния, движение, точки перестройки

| Токен | Значение |
|---|---|
| `state.pressed` | {"ring": 3, "ringColor": "currentColor", "overlay": "rgba(128,128,128,0.30)", "scale": 0.98, "offsetY": 1, "animationMs": 0} |
| `state.disabled` | {"background": "surface", "foreground": "disabledText"} |
| `state.active` | {"background": "accent", "foreground": "onAccent"} |
| `state.transition` | {"background": "accentSoft", "border": "dashed 2 accentText"} |
| `state.drag` | {"scale": 1.04, "rotateDeg": -1.5, "border": "solid 2 accent", "shadow": "drag"} |
| `motion.ribbonMs` | 300 |
| `motion.scaleCursorMs` | 240 |
| `motion.spectrumPeriodMs` | [2400, 3600] |
| `motion.rdsMarqueeMs` | 18000 |
| `motion.rdsMarqueeRepeat` | 2 |
| `motion.transitionDemoMs` | 650 |
| `breakpoint.compactHeight` | 540 |
| `breakpoint.narrowLoupeWidth` | 1000 |

Новые формы отметки используют `size.scale.marker.*` (#241). Полоска сохраняет прежние размеры.
Контраст текста Лупы проверяется после смешивания соседних слотов с `surface` при alpha 0,65.
Выбранный слот использует `onAccent / accent` без дополнительной прозрачности.
