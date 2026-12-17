# Короткий цикл SDR6 V4 на подставном WinUSB

Отдельный [стенд однократного чтения](READ.md) использует только начальную часть сеанса. Для выбора экземпляра подготовлена [диагностика Windows](INVENTORY.md). Физическое чтение требует отдельного решения владельца.

Проверка воспроизводит семь запросов из [каталога](../../docs/research/command-catalog.md#ручной-стенд-sdr6-v4) на Windows x64. Она предназначена для разбора [#391](https://github.com/krasotinpa/heterodyne-fm/issues/391). EXE работает без приёмника и прав администратора. Достаточно запустить `.\sdr6-winusb-check.exe --self-test` из папки комплекта в PowerShell или cmd. При успехе последняя строка содержит `PASS 95 model cycles`, код выхода 0. Неизвестный аргумент возвращает 2.

## Что удалось проверить

На Windows 11 Pro x64 системная `winusb.dll` предоставила шесть нужных точек входа. На приватном объекте события Windows вызов `WinUsb_Initialize` вернул отказ с кодом 6 (`ERROR_INVALID_HANDLE`). В положительных сценариях функции WinUSB заменены подставными функциями с теми же сигнатурами. Структуры запросов и соглашение вызовов взяты из заголовка `winusb.h`. Путь к устройству программе не передаётся.

| Этап | Результат подставного опыта |
|---|---|
| Открытие | Проверяется допуск выбранного сеанса. После успешного Initialize проверяются описание IF 0, alt 0, класс/подкласс/протокол ff/ff/ff и единственный канал bulk IN 81 с пакетом 512 байт. Ошибка открытия или карты останавливает цикл до первого запроса EP0. |
| Конфигурация | Один IN `80 08 00 00 00 00 01 00`. Для продолжения требуются успех, длина 1 и байт `01`. Лимит ожидания 1000 мс. |
| Подготовка | Ровно пять EP0 OUT в порядке каталога. Адреса `2000, 2158, 2148, 300b, 3000`, данные `09`, `00 02`, `10 02`, `22`, `e8`. Поле wIndex на первых трёх равно 0110, на последних двух — 0210. Лимит каждой передачи 300 мс. |
| Завершение | Только после полной пятёрки, на том же допущенном сеансе с незапущенным Тюнером, один OUT `3000 ← 20`, wIndex 0210, до 300 мс. Затем Free и закрытие файлового handle. |
| Ошибка | Отказ и короткий ответ проверены на каждой из семи позиций. При первом сбое прекращаются все следующие запросы, включая запись выключения. Повторной отправки и сброса нет. |
| Асинхронный ответ | Проверены полный результат, короткий результат, ошибка завершения и тайм-аут на каждой позиции. При тайм-ауте отменяется только текущий OVERLAPPED. Поздний успех сохраняет итог «тайм-аут». Ошибки отмены и освобождения учитываются отдельно. |

Строки `FAKE` показывают setup из восьми байтов в порядке передачи, направление и данные номинального примера. Временные пределы относятся к ожиданию результата приложением. Для каждой из семи позиций проверены ответы за 1 мкс до срока, на границе и через 1 мкс после неё. При подаче длительностью 17,001 мс ожидание события получает оставшийся бюджет с округлением вверх до миллисекунды, а решение после пробуждения принимается по монотонному времени в микросекундах. В одном дополнительном опыте просрочено чтение с реальными QueryPerformanceCounter и WaitForSingleObject на Windows. [Измерение интервалов в Windows](https://learn.microsoft.com/en-us/windows/win32/sysinfo/acquiring-high-resolution-time-stamps) После истечения срока программа сохраняет буфер и дескрипторы до завершения ожидающего запроса. Очистка может длиться дольше срока. Начавшаяся запись могла дойти до устройства даже при позднем ответе. [WinUsb_ControlTransfer](https://learn.microsoft.com/en-us/windows/win32/api/winusb/nf-winusb-winusb_controltransfer) · [WinUsb_GetOverlappedResult](https://learn.microsoft.com/en-us/windows/win32/api/winusb/nf-winusb-winusb_getoverlappedresult) · [Отмена Windows I/O](https://learn.microsoft.com/en-us/windows/win32/fileio/cancelioex-func)

## Граница между моделью и Windows-драйвером

```text
ручное сопоставление → открытый файловый handle MI_00 → WinUsb_Initialize
  → проверка карты → GET_CONFIGURATION → пять OUT → условное выключение → Free → CloseHandle
```

1. Для физического Windows-пути нужен экземпляр интерфейса MI_00 с совместимым драйвером и зарегистрированным интерфейсом устройства. Приёмник требуется заново сопоставить после изменения привязки. Открытие такого пути через CreateFile с FILE_FLAG_OVERLAPPED и проверка эксклюзивного владения — отдельные, пока непроверенные действия. Подставной стенд получает собственный handle события. На пути Windows handle интерфейса нужен **до** GET_CONFIGURATION. Отдельного Android-вызова claim после чтения здесь нет. [Открытие WinUSB](https://learn.microsoft.com/en-us/windows-hardware/drivers/usbcon/using-winusb-api-to-communicate-with-a-usb-device) · [Привязка WinUSB](https://learn.microsoft.com/en-us/windows-hardware/drivers/usbcon/winusb-installation)
2. По документации Microsoft, WinUsb_Initialize запрашивает дескрипторы у USB-стека, сохраняет их и возвращает политики каналов к значениям по умолчанию. Запрос описания конфигурации отличается от GET_CONFIGURATION, который возвращает её активный номер. QueryInterfaceSettings и QueryPipe проверяют метаданные. Их успех не подтверждает физический обмен или уникальность модели SDR6. Проверка не открывает MI_01 и не выбирает альтернативу через SET_INTERFACE. [Initialize](https://learn.microsoft.com/en-us/windows/win32/api/winusb/nf-winusb-winusb_initialize) · [QueryInterfaceSettings](https://learn.microsoft.com/en-us/windows/win32/api/winusb/nf-winusb-winusb_queryinterfacesettings) · [QueryPipe](https://learn.microsoft.com/en-us/windows/win32/api/winusb/nf-winusb-winusb_querypipe)
3. У запросов 80/40 получатель — устройство. Используется handle по умолчанию, а wIndex сохраняет значения из каталога. Для OUT нужен полный фактический размер. Политика канала по умолчанию не доказывает требуемые 1000/300 мс на EP0. Кандидат использует OVERLAPPED с отдельным событием и контролирует срок каждого вызова. WinUsb_Free освобождает ресурсы интерфейса. Какие операции стек Windows выполняет на шине при открытии и закрытии, предстоит измерить. [Адресат control transfer](https://learn.microsoft.com/en-us/windows/win32/api/winusb/nf-winusb-winusb_controltransfer#remarks) · [Политики каналов](https://learn.microsoft.com/en-us/windows-hardware/drivers/usbcon/winusb-functions-for-pipe-policy-modification) · [Free](https://learn.microsoft.com/en-us/windows/win32/api/winusb/nf-winusb-winusb_free)
4. Принятый Android-путь использует выданный Android-дескриптор. Запуск программы чтения, открытие Приёмника через WinUSB и `GET_CONFIGURATION` требуют отдельного решения владельца после проверки привязки. До любых vendor OUT нужно сверить на шине открытие, единственный фактический GET_CONFIGURATION с байтом 01 и закрытие в отдельном опыте только чтения. Неизмеренные действия хост-драйвера, отсутствие безопасной привязки или закэшированный ответ оставляют физический цикл заблокированным. Локальный сброс демодулятора остаётся отложенным. [Текущий статус опыта](https://github.com/krasotinpa/heterodyne-fm/issues/353)

На проверенном ноутбуке Windows PnP показывал у родительского узла `usbccgp` и код 0. Для MI_00 и MI_01 код 28, служба и INF отсутствовали. Совпадающий ID другого приёмника остаётся возможным. На этапе самотеста привязку драйвера не меняли. [Установка WinUSB по документации Microsoft](https://learn.microsoft.com/en-us/windows-hardware/drivers/usbcon/winusb-installation) · [Наблюдения экземпляра](../../evidence/rtl-sdr-usbview-20261129/summary.md)

Проверка 6 декабря охватила Windows на ноутбуке, каталог Microsoft и комплекты HTOOL, RTL-SDR Blog и Osmocom. Готовой привязки WinUSB к `MI_00` с подтверждённой подписью среди них не найдено. Исходные назначения всех трёх узлов записали для сравнения. [Пакеты и проверка подписи](../../docs/research/sdr6-winusb-package.md)

[17.12.2026 владелец согласовал](https://github.com/krasotinpa/heterodyne-fm/issues/353#issuecomment-7815589167) на том же ноутбуке [ручную привязку системного WinUSB Microsoft только к MI_00](../../docs/research/sdr6-winusb-manual.md).
До назначения и повторно перед регистрацией одного GUID владелец сверяет три узла и три исходных значения реестра.
`inventory.ps1` не проверяет эти значения и подразделы. Родитель и `MI_01` остаются без изменений.
При любом отклонении владелец останавливается и сохраняет состояние и журналы до разбора.
При любом исходе он оставляет назначенный драйвер и созданный параметр. Импорт копии исключён. Откат требует отдельного решения.

## Связь с Android AVD

Google документирует USB passthrough на Windows через модель QEMU `usb-host`. В текущем опыте Windows AVD Pixel_4 не объявил функцию Android USB host, а в его команде запуска не было проброса. В исследованной ревизии моста есть захват интерфейсов и сброс устройства со стороны хоста. Журнал гостевого APK этих действий не видит. Самотест WinUSB выполняется отдельной программой на ноутбуке. [Документация эмулятора](https://developer.android.com/studio/releases/emulator?hl=en) · [Результат Pixel_4](https://github.com/krasotinpa/heterodyne-fm/issues/353#issuecomment-7461354755) · [Закрытие USB-моста QEMU](https://android.googlesource.com/platform/external/qemu/+/ae9d18d2b6261179fbd57fffec720a04f7bfb053/hw/usb/host-libusb.c#1031)

## Воспроизведение

В командной строке разработчика Visual Studio x64 из каталога этого файла:

```bat
cl /nologo /std:c11 /O2 /W4 /WX /MT cycle.c selftest.c /Fe:sdr6-winusb-check.exe && sdr6-winusb-check.exe --self-test
```

В WSL2 Ubuntu с компилятором MinGW-w64 сборка для того же Windows ABI:

```sh
x86_64-w64-mingw32-gcc -std=c11 -O2 -Wall -Wextra -Werror -static-libgcc -s -Wl,--no-insert-timestamp cycle.c selftest.c -o sdr6-winusb-check.exe &&
  ./sdr6-winusb-check.exe --self-test
```

Локальная сборка выполнена в WSL2 Ubuntu 26.04.1 LTS компилятором MinGW-w64 GCC 13.2. EXE запущен на Windows 11 Pro x64. Положительные передачи прошли через [подставные функции](selftest.c), проверка карты и чтение находятся в [session.h](session.h), подставные записи — в [cycle.c](cycle.c). Системная WinUSB вызывается только для отрицательной проверки открытия объекта события. Измерений USB, смены драйвера и работы с эфиром на этом этапе нет.
