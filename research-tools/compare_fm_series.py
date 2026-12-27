#!/usr/bin/env python3
"""Compare local FM wizard ZIPs and emit a report without raw frames, text or notes."""
import argparse
from array import array
from collections import Counter
import datetime as dt
import hashlib
import json
import math
from pathlib import Path
import statistics
import sys
import zipfile


RECEIVERS = ("Super Radio", "SDR6 V4")
STAGES = {"City": "Город", "Outskirts": "Загородная точка"}
ANTENNAS = {
    "Usual": "Обычное", "Windshield": "Ветровое стекло", "SideWindow": "Боковое стекло",
    "Center": "Центр салона", "Footwell": "Ноги пассажира", "Other": "Другое", "Moving": "Перемещение",
}
QUALITIES = {
    "Clear": "Чистый", "MinorNoise": "Незначительные помехи", "Intelligible": "Разборчивая речь",
    "Unintelligible": "Неразборчивая Станция", "NoiseOnly": "Шум", "Unsure": "Не уверен",
}
CONDITIONS = {
    "Strong": "Сильная", "Weak": "Слабая", "Interference": "С помехой", "FreeNear": "Свободная рядом",
    "FreeFar": "Свободная вдали", "Narrowband": "Узкополосная помеха", "Antenna": "Положение антенны",
    "WeakAntenna": "Слабая, перемещение", "Dynamic": "Плавное перемещение",
}
OUTCOMES = (
    "Complete", "Stopped", "UsbFailure", "Retuned", "SequenceGap", "QueueFull", "TimedOut", "Cancelled",
    "StorageFailure", "ProcessInterrupted",
)
WINDOW = 120_000
POWER = array("d", ((float(i) - 127.5) ** 2 for i in range(256)))


def snr_window(window):
    """Same moments, 0.5 s window and rejection rules as the #540 FmQualityMeter."""
    if len(window) != WINDOW * 2 or 0 in window or 255 in window:
        return None
    powers = [POWER[i] + POWER[q] for i, q in zip(window[::2], window[1::2])]
    mean = sum(powers) / WINDOW
    signal_squared = 2 * mean * mean - sum(power * power for power in powers) / WINDOW
    if signal_squared <= 6 * mean * mean / math.sqrt(WINDOW):
        return None
    signal = math.sqrt(signal_squared)
    noise = mean - signal
    return 10 * math.log10(signal / noise) if noise > 0 else None


def number(value, lower=0, upper=10**14):
    return value if type(value) is int and lower <= value <= upper else None


def frequency(value):
    return number(value, 87500, 108000) if type(value) is int and value % 100 == 0 else None


def mhz(value):
    return f"{value / 1000:.1f}".replace(".", ",") if value is not None else "—"


def seconds(value):
    return f"{value / 1000:.1f}".replace(".", ",") + " с" if value is not None else "—"


def when(value):
    try:
        stamp = dt.datetime.fromisoformat(value)
        return stamp.astimezone(dt.timezone.utc) if stamp.tzinfo else None
    except (ValueError, TypeError):
        return None


def difference(left, right):
    return (right - left).total_seconds() * 1000 if left and right else None


def read_checked(archive, attempt, receiver, iq_supported):
    capture = attempt.get("capture") or {}
    name = capture.get("file")
    if not name:
        return [], [], "нет файла"
    extension = "jsonl" if receiver == RECEIVERS[0] else "cu8"
    if name != f"rx/{attempt.get('id')}.{extension}" or ".." in name:
        return [], [], "путь записи"
    expected, checksum = number(capture.get("bytes"), 0, 64_000_000), capture.get("sha256")
    try:
        if expected is None or archive.getinfo(name).file_size != expected:
            return [], [], "целостность"
        digest = hashlib.sha256()
        with archive.open(name) as stream:
            for chunk in iter(lambda: stream.read(65536), b""):
                digest.update(chunk)
        if digest.hexdigest() != checksum:
            return [], [], "целостность"
        rows, estimates, warning = [], [], None
        with archive.open(name) as stream:
            if extension == "jsonl":
                for line in stream:
                    try:
                        frame = json.loads(line)
                        if isinstance(frame, dict):
                            rows.append(frame)
                        else:
                            warning = "неполная строка RX"
                    except (ValueError, UnicodeError):
                        warning = "неполная строка RX"
            elif iq_supported and (attempt.get("rating") or {}).get("presence") == "STATION" and frequency(
                    capture.get("confirmed_khz")) == frequency(attempt.get("requested_khz")) and frequency(
                    capture.get("confirmed_khz")) is not None:
                estimates = [snr_window(window) for window in iter(lambda: stream.read(WINDOW * 2), b"")
                             if len(window) == WINDOW * 2]
        return rows, estimates, warning
    except (KeyError, OSError, zipfile.BadZipFile, RuntimeError, NotImplementedError):
        return [], [], "целостность"


def load(path):
    with zipfile.ZipFile(path) as archive:
        manifest = archive.getinfo("session.json")
        if manifest.file_size > 32_000_000:
            raise ValueError("слишком большой session.json")
        data = json.loads(archive.read(manifest))
        if data.get("format_version") != 1 or data.get("receiver") not in RECEIVERS:
            raise ValueError("неизвестный формат или приёмник")
        if data.get("stage") not in STAGES or not isinstance(data.get("session_id"), str):
            raise ValueError("не задан вид точки или идентификатор серии")
        for attempt in data.get("attempts", []):
            attempt["analysis"] = read_checked(
                archive, attempt, data["receiver"], data.get("sample_rate_pairs_per_second") == 240_000
                and data.get("iq_format", "CU8") == "CU8")
        return data


def measurements(attempt):
    capture = attempt.get("capture") or {}
    start = number(capture.get("tune_confirmed_elapsed_ms"))
    end = number(capture.get("ended_elapsed_ms"))
    timing = end - start if start is not None and end is not None and end >= start else None
    return start, timing


def text_samples(attempt, receiver, field):
    capture = attempt.get("capture") or {}
    start, _ = measurements(attempt)
    end = number(capture.get("ended_elapsed_ms"))
    raw = attempt["analysis"][0]
    target = frequency(attempt.get("requested_khz"))
    if receiver == RECEIVERS[0]:
        rows = [row for row in raw if f"{field}_state" in row]
        observed = [(number(row.get("elapsed_ms")), row.get(field), row.get(f"{field}_state")) for row in rows
                    if target is not None and (row.get("attributed_khz") == target and row.get(f"{field}_state") in
                    {"Observed", "Empty", "Carryover"} or row.get("phase") == "Confirmation" and row.get("confirmed_khz") == target)]
        carryover = sum(row.get(f"{field}_state") == "Carryover" for row in rows)
        fragments = sum(bool(row.get(field)) and row.get(f"{field}_state") == "Observed"
                        and not row.get(f"{field}_cr") for row in rows) if field == "message" else 0
    else:
        key = "ps" if field == "name" else "radio_text"
        observed = [(number(row.get("observed_elapsed_ms")), row.get(key), "Observed")
                    for row in (attempt.get("telemetry") or {}).get("rds", [])]
        carryover, fragments = 0, 0
    times = [(stamp - start, value if isinstance(value, str) else "", state) for stamp, value, state in observed
             if stamp is not None and start is not None and end is not None and start <= stamp <= end]
    return times, carryover, fragments


def text_summary(series, receiver):
    samples, carryover, fragments = series
    latest, first, repeats, changes, missing, present, losses = "", None, 0, 0, 0, 0, []
    values = set()
    for elapsed, text, state in samples:
        if state in {"Transition", "Carryover"}:
            if text:
                latest = text
            continue
        if not text:
            missing += 1
            if latest:
                losses.append(elapsed)
        else:
            present += 1
            values.add(text)
            first = elapsed if first is None else first
            if latest == text:
                repeats += 1
            elif latest:
                changes += 1
                losses.append(elapsed)
        latest = text
    parts = [f"наличие {present}/{present + missing}", f"первое непустое {seconds(first)}",
             f"изменений {changes}", f"повторов {repeats}", f"исчезновение/замена {seconds(losses[0] if losses else None)}"]
    if receiver == RECEIVERS[0]:
        parts += [f"повтор прежнего поля {carryover}", f"фрагментов {fragments}"]
    return ", ".join(parts), values


def group_summary(attempt):
    samples = (attempt.get("telemetry") or {}).get("rds", [])
    for row in reversed(samples):
        accepted = number(row.get("groups_accepted"))
        possible = number(row.get("groups_possible"), 1)
        if accepted is None or possible is None or accepted > possible:
            continue
        start = number(row.get("groups_start_elapsed_ms"))
        end = number(row.get("groups_end_elapsed_ms"))
        interval = seconds(end - start) if start is not None and end is not None and end >= start else "интервал #553 не уточнён"
        return f"{100 * accepted / possible:.1f}% ({accepted}/{possible}, {interval})"
    return "нет данных"


def audio_summary(attempt):
    rating = (attempt.get("rating") or {}).get("quality")
    quality = QUALITIES.get(rating, "без оценки")
    start, interval = measurements(attempt)
    telemetry = attempt.get("telemetry") or {}
    before = telemetry.get("audio_before") or {}
    after = telemetry.get("audio_last_sample") or {}
    audio = []
    counts = []
    for key, label in (("underruns", "исчерпания буфера"), ("long_pauses", "паузы чтения")):
        a, b = number(before.get(key)), number(after.get(key))
        if a is not None and b is not None and b >= a:
            counts.append(f"{label} {b - a}")
    if counts:
        a = number(before.get("elapsed_ms"))
        b = number(after.get("elapsed_ms"))
        if start is not None and a is not None and b is not None and b >= a:
            offsets = f"{seconds(a - start)[:-2]}…{seconds(b - start)}".replace("-", "−")
            audio.append(f"счётчики звука {offsets} от подтверждения ({', '.join(counts)})")
        else:
            audio.append(f"счётчики звука, границы относительно подтверждения недоступны ({', '.join(counts)})")
    for mark in telemetry.get("markers", []):
        stamp = number(mark.get("elapsed_ms"))
        if start is not None and stamp is not None and interval is not None and 0 <= stamp - start <= interval:
            label = {"degraded": "ухудшение", "recovered": "восстановление"}.get(mark.get("event"))
            if label:
                audio.append(f"{label} {seconds(stamp - start)}")
    tail = ", " + ", ".join(audio) if audio else ""
    return f"{quality}, окно {seconds(interval)}{tail}"


def detail(attempt, receiver):
    if attempt is None:
        return []
    raw, estimates, issue = attempt["analysis"]
    rows = []
    if issue:
        rows.append(f"{receiver}: {issue}.")
    if receiver == RECEIVERS[0]:
        target = frequency(attempt.get("requested_khz"))
        metrics = Counter((row.get("length"), row.get("byte6"), row.get("byte7")) for row in raw
                          if target is not None and row.get("attributed_khz") == target and row.get("phase") == "Stable"
                          and row.get("type") == 0x24 and number(row.get("length"), 9, 4096) is not None
                          and number(row.get("byte6"), 0, 255) is not None and number(row.get("byte7"), 0, 255) is not None)
        groups = {}
        for (length, byte6, byte7), count in metrics.items():
            groups.setdefault((length, byte6), Counter())[byte7] += count
        status = (attempt.get("telemetry") or {}).get("module_readout", {}).get("status")
        statuses = {"Present": "доступно в конце", "Stale": "устарело к концу", "Missing": "нет показания в конце"}
        phases = Counter(row.get("phase") for row in raw)
        rows.append(f"Super Radio RX: до подтверждения {phases['Transition']}, подтверждение {phases['Confirmation']}, "
                    f"после подтверждения {phases['Stable']}, при разрыве настройки {phases['Retuned']}.")
        values = "; ".join(f"{length} байт, +6={byte6}, +7={min(counts)}…{max(counts)}, n={sum(counts.values())}"
                           for (length, byte6), counts in sorted(groups.items()))
        rows.append(f"Super Radio +7 (без единиц): {values or 'нет сопоставимых кадров'}; "
                    f"{statuses.get(status, 'срок показания не определён')}.")
    else:
        rows.append(f"SDR6 RDS, декодер на выходе FM-дискриминатора, группы: {group_summary(attempt)}.")
        valid = [item for item in estimates if item is not None]
        if valid:
            rows.append(f"SDR6 оценка SNR M₂M₄: {statistics.median(valid):.1f} дБ (медиана), "
                        f"{min(valid):.1f}…{max(valid):.1f} дБ, {len(valid)}/{len(estimates)} окон по 0,5 с, "
                        f"запись CU8 0…{len(estimates) * 0.5:.1f} с.")
        else:
            rows.append("SDR6 оценка SNR M₂M₄: нет доступных окон с подтверждённой Станцией.")
    return rows


def step_label(step):
    condition, _, repeat_and_antenna = step.partition("-")
    repeat, _, _ = repeat_and_antenna.partition("-")
    safe_repeat = int(repeat) if repeat in {"1", "2", "3", "4", "5"} else None
    return f"{CONDITIONS.get(condition, 'Шаг')} {safe_repeat or ''}".strip()


def selected(data):
    attempts = {}
    if data:
        for attempt in data.get("attempts", []):
            attempts.setdefault(attempt["step_id"], []).append(attempt)
    return attempts


def usable(attempt):
    if attempt is None:
        return False
    capture = attempt.get("capture") or {}
    requested = frequency(attempt.get("requested_khz"))
    return (attempt.get("decision") == "Next" and capture.get("end_reason") == "Complete"
            and requested is not None and frequency(capture.get("confirmed_khz")) == requested
            and attempt.get("antenna") in ANTENNAS)


def difference_reason(left, right, antenna_confirmed):
    if left is None or right is None:
        return "Недоступно · отсутствует одна из попыток"
    # Report setting mismatches independently of archive damage.
    if left.get("antenna") != right.get("antenna"):
        return "Несопоставимо · разное положение антенны"
    if left.get("requested_khz") != right.get("requested_khz"):
        return "Несопоставимо · разная частота"
    if not usable(left) or not usable(right) or left["analysis"][2] or right["analysis"][2]:
        return "Недоступно · пропуск, незавершённая запись или целостность"
    if not antenna_confirmed:
        return "Несопоставимо · совместимость антенны не подтверждена"
    if left.get("antenna") in {"Other", "Moving"}:
        return "Условно сопоставимо · сверить фактическое движение или положение"
    if measurements(left)[1] is None or measurements(right)[1] is None:
        return "Несопоставимо · отсутствует интервал"
    return "Сопоставимо по сценарию"


def report_group(out, module, sdr, point, antenna_confirmed):
    one = module or sdr
    out.extend([f"## Точка {point} · {STAGES[one['stage']]}", ""])
    if module and sdr:
        left_stamp, right_stamp = when(module.get("created_utc")), when(sdr.get("created_utc"))
        starts = " → ".join(stamp.strftime("%Y-%m-%d %H:%M UTC") if stamp else "неизвестно"
                            for stamp in (left_stamp, right_stamp))
        gap = difference(left_stamp, right_stamp)
        out.extend([f"Начало серий {starts}. Интервал {seconds(gap)}.", ""])
        completed = [stamp for attempt in module.get("attempts", [])
                     if (stamp := when(attempt.get("decision_utc") or attempt.get("ended_utc"))) is not None]
        handover = difference(max(completed, default=None), right_stamp)
        out.extend([f"Интервал от последнего завершённого действия Super Radio до начала серии SDR6 {seconds(handover)}.", ""])
    else:
        handover = None
        out.extend([f"Непарная серия · {one['receiver']}.", ""])
    left_rows, right_rows = selected(module), selected(sdr)
    steps = dict.fromkeys(step["id"] for series in (module, sdr) if series for step in series.get("scenario", []))
    steps.update(dict.fromkeys(left_rows))
    steps.update(dict.fromkeys(right_rows))
    positions = [[], []]
    for step in steps:
        attempts = [left_rows.get(step, []), right_rows.get(step, [])]
        latest = [next((row for row in reversed(rows) if row.get("decision") == "Next"),
                       rows[-1] if rows else None) for rows in attempts]
        left, right = latest
        label = step_label(step)
        out.append(f"### {label}")
        out.append("")
        if handover is not None and handover < 0:
            status = "Несопоставимо · серии пересекаются по времени"
        else:
            status = difference_reason(left, right, antenna_confirmed)
        out.append(status)
        if left and right:
            offset = difference(when(left.get("created_utc")), when(right.get("created_utc")))
            out.append(f"Разница времени начала попыток {seconds(offset)}.")
        for index, (rows, receiver) in enumerate(zip(attempts, RECEIVERS)):
            for row in rows:
                f = mhz(frequency(row.get("requested_khz")))
                position = ANTENNAS.get(row.get("antenna"), "неизвестно")
                decision = row.get("decision")
                outcome = (row.get("capture") or {}).get("end_reason")
                record = decision if decision in {"Next", "Skip", "Repeat"} else "в работе"
                reason = outcome if outcome in OUTCOMES else "без записи"
                out.append(f"- {receiver} · {f} МГц · {position} · {record} ({reason}) · {audio_summary(row)}.")
                out.extend(f"  - {paragraph}" for paragraph in detail(row, receiver))
                if row is latest[index] and usable(row) and step.startswith("Antenna-"):
                    positions[index].append(row)
        for field, term in (("name", "Имя"), ("message", "Сообщение")):
            seen = []
            for row, receiver in zip(latest, RECEIVERS):
                if row:
                    summary, values = text_summary(text_samples(row, receiver, field), receiver)
                    out.append(f"- {term}, {receiver}: {summary}.")
                    seen.append(values)
            if len(seen) == 2 and all(seen) and status.startswith(("Сопоставимо", "Условно сопоставимо")):
                out.append(f"- {term}, совпавших разных строк {len(seen[0] & seen[1])} в последовательных наблюдениях.")
        out.append("")
    for rows, receiver in zip(positions, RECEIVERS):
        for row in rows:
            if row["antenna"] == "Usual":
                same_frequency = [other for other in rows if other is not row and other["requested_khz"] == row["requested_khz"]]
                if same_frequency:
                    results = "; ".join(f"{ANTENNAS[other['antenna']]} — {audio_summary(other)}" for other in same_frequency)
                    out.extend([f"- {receiver}, влияние положения на {mhz(row['requested_khz'])} МГц. "
                                f"Обычное — {audio_summary(row)}; {results}.", ""])


def report(series, antenna_confirmed):
    out = ["# Последовательные измерения FM", "",
           "Совместимость общей антенны подтверждена владельцем." if antenna_confirmed
           else "Совместимость антенны не подтверждена. Парное сравнение остаётся открытым.", "",
           "Точки обозначены порядковыми номерами. RX-кадры, строки эфира и частные заметки остаются в исходных ZIP.", "",
           "Имя и сообщение Модуля выводятся как наблюдения без подтверждения происхождения. "
           "Совпадение строк в разное время служит наблюдением. SNR SDR6 — оценка по IQ с ограничениями метода M₂M₄. "
           "Доля групп относится к времени работы декодера на данной настройке. "
           "В выгрузке #553 сведения о свежести текста и точном интервале групп могут отсутствовать.", ""]
    modules = {item["session_id"]: item for item in series if item["receiver"] == RECEIVERS[0]}
    linked = set()
    point = 0
    for sdr in (item for item in series if item["receiver"] == RECEIVERS[1]):
        module = modules.get(sdr.get("paired_session_id"))
        if module and module["stage"] != sdr["stage"]:
            module = None
        if module:
            linked.add(module["session_id"])
        point += 1
        report_group(out, module, sdr, point, antenna_confirmed)
    for ident, module in modules.items():
        if ident not in linked:
            point += 1
            report_group(out, module, None, point, antenna_confirmed)
    return "\n".join(out)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("archives", type=Path, nargs="+")
    parser.add_argument("--antenna-confirmed", action="store_true", help="владелец подтвердил одну совместимую антенну")
    args = parser.parse_args()
    try:
        series = [load(path) for path in args.archives]
        if len({item["session_id"] for item in series}) != len(series):
            raise ValueError("повторён один сеанс. Оставьте его последнюю выгрузку")
        print(report(series, args.antenna_confirmed))
    except (OSError, ValueError, TypeError, KeyError, AttributeError, zipfile.BadZipFile) as error:
        print(f"Отчёт не построен: {error}", file=sys.stderr)
        return 2
    return 0


if __name__ == "__main__":
    sys.exit(main())
