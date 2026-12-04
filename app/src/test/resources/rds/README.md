# Контрольная запись RDS

Источник — файл `test/resources/mpx-testfile-yksi.flac` в redsea v1.3.1, коммит `4cc27df9939798e800c4ff7cb484be6d9bf68b4d`. Это внешний образец мультиплекса, 192 кГц, один канал, 134 400 отсчётов. Ожидаемый PI в тесте источника — `6201`. Точное время записи и модель приёмника не указаны. [Файл Git LFS](https://github.com/windytan/redsea/blob/4cc27df9939798e800c4ff7cb484be6d9bf68b4d/test/resources/mpx-testfile-yksi.flac) · [Тест источника](https://github.com/windytan/redsea/blob/4cc27df9939798e800c4ff7cb484be6d9bf68b4d/test/components-mpx.cc) · [Лицензия](LICENSE-redsea.txt)

Оригинал содержит 185 985 байт. Его SHA-256 — `c92b9c72f132e37cbe253a19a6ae17c52f17f5318672c391ce7f3b9657320eb1`. Тестовый файл `yksi-rds-s8.gz` содержит выделенную полосу поднесущей RDS. После распаковки это 168 000 знаковых байтов при 240 кГц, SHA-256 — `62bc9f3d1902c39a8cf48df6bc0aaeca5db7adce674e2873d66fd626ec6c7cb4`. В штатный APK образец не входит.

Для воспроизведения использованы Python 3.14, soundfile 0.14.0, NumPy 2.5.5 и SciPy 1.18.1. Сверяйте контрольную сумму распакованных байтов.

```python
import gzip
from pathlib import Path
import numpy as np
import soundfile as sf
from scipy.signal import firwin, lfilter, resample_poly

signal, rate = sf.read("mpx-testfile-yksi.flac")
taps = firwin(701, [54500, 59500], pass_zero=False, fs=rate, window=("kaiser", 10))
subcarrier = resample_poly(lfilter(taps, [1], signal), 5, 4)
data = np.rint(subcarrier / max(abs(subcarrier)) * 120).astype("i1").tobytes()
Path("yksi-rds-s8.gz").write_bytes(gzip.compress(data, mtime=0))
```

`RdsDecoderTest` модулирует синтетическую FM-несущую записанной поднесущей и подаёт байты I,Q в демодулятор приложения. Независимая сверка смещений четырёх блоков в исходной записи дала семь полных групп с PI `6201`. Адреса 0, 1, 2 и 3 групп 0A содержат пары `594C`, `4520`, `594B` и `5349`, вместе — `YLE YKSI`. Отдельные тесты подают повреждённые блоки и полные и неполные сообщения 2A/2B.
