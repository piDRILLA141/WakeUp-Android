#!/usr/bin/env python3
"""Compare debug APKs on the same disposable Android emulator (Python stdlib + adb)."""

import argparse
from contextlib import closing
import csv
import hashlib
import json
from pathlib import Path
import re
import sqlite3
import statistics
import subprocess
import tempfile
import time
import uuid


PACKAGE = "ru.podyom"
COMPONENT = f"{PACKAGE}/.ui.MainActivity"
RUNTIME = f"/data/user_de/0/{PACKAGE}/databases/runtime.db"
PRIVATE = "databases/private.db"
SETTINGS = "files/datastore/settings.preferences_pb"
HISTORY_ROWS = 1500
PROFILE_ROWS = 250
REPETITIONS = 7
CPU_WINDOW = 20


def adb(*args, data=None, check=True):
    result = subprocess.run(["adb", "-e", *args], input=data, capture_output=True, timeout=90)
    if check and result.returncode:
        raise RuntimeError(f"adb {args}: {result.stderr.decode()} {result.stdout.decode()}")
    return result.stdout


def shell(*args, **kwargs):
    return adb("shell", *args, **kwargs).decode().replace("\r", "").strip()


def stop():
    shell("am", "force-stop", PACKAGE)


def start():
    return shell("am", "start", "-W", "-f", "0x10008000", "-n", COMPONENT)


def pid():
    return shell("pidof", PACKAGE, check=False)


def install(apk):
    adb("uninstall", PACKAGE, check=False)
    adb("install", "-g", str(apk))
    result = shell("cmd", "package", "compile", "-m", "speed", "-f", PACKAGE)
    if "Success" not in result:
        raise RuntimeError(result)


def read_database(name, local):
    for suffix in ("", "-wal"):
        content = adb("exec-out", "run-as", PACKAGE, "cat", name + suffix, check=not suffix)
        if not suffix or content[:4] in (b"\x37\x7f\x06\x82", b"\x37\x7f\x06\x83"):
            Path(str(local) + suffix).write_bytes(content)
    if not local.read_bytes().startswith(b"SQLite format 3\x00"):
        raise RuntimeError(f"Expected a SQLite database at {name}")


def copy_fixture(name, source):
    command = f"mkdir -p {Path(name).parent} && cat > {name}"
    adb("shell", "-T", f"run-as {PACKAGE} sh -c '{command}'", data=source.read_bytes())
    written = adb("exec-out", "run-as", PACKAGE, "cat", name)
    if hashlib.sha256(written).digest() != hashlib.sha256(source.read_bytes()).digest():
        raise RuntimeError(f"Fixture differs after copying {name}")


def prepare_fixture(baseline, directory):
    install(baseline)
    start()  # Create the exact baseline schemas and Room identity before seeding them offline.
    time.sleep(5)
    stop()
    runtime, private, preferences = [directory / Path(name).name for name in (RUNTIME, PRIVATE, SETTINGS)]
    read_database(RUNTIME, runtime)
    read_database(PRIVATE, private)
    # DataStore Preferences protobuf map: first-launch and wake-session onboarding already read.
    entries = [bytes((10, len(key))) + key + b"\x12\x02\x08\x01"
               for key in (b"readySeen", b"wakeSessionsSeen")]
    preferences.write_bytes(b"".join(bytes((10, len(entry))) + entry for entry in entries))
    now = int(shell("date", "+%s")) * 1000
    key = str(uuid.UUID(int=PROFILE_ROWS))
    plan = {"id": "benchmark-alarm", "privateKey": key, "oneShotAt": now + 3_600_000}
    with closing(sqlite3.connect(private)) as database, database:
        database.executemany("INSERT INTO profiles VALUES (?, ?)", [
            (str(uuid.UUID(int=index)), json.dumps({"title": f"Будильник {index}"}))
            for index in range(1, PROFILE_ROWS + 1)
        ])
    with closing(sqlite3.connect(runtime)) as database, database:
        database.execute("INSERT INTO alarms VALUES (?, ?)", (plan["id"], json.dumps(plan)))
        runs = []
        for index in range(HISTORY_ROWS + 2):
            run_id = str(uuid.UUID(int=index + 10_000))
            fired_at = now - (index + 1) * 3_600_000
            profile_key = str(uuid.UUID(int=1 + index % PROFILE_ROWS))
            run_plan = dict(plan, privateKey=profile_key, enabled=False, oneShotAt=fired_at)
            if index < HISTORY_ROWS:
                state, event_at = "COMPLETED", fired_at
            elif index == HISTORY_ROWS:
                state, event_at, run_plan = "SCHEDULED", plan["oneShotAt"], plan
                fired_at = 0
            else:
                state, event_at = "WAITING_WAKE_CHECK", now + 1_800_000
                fired_at = now - 60_000
                run_plan = dict(plan, id="previous-alarm", oneShotAt=fired_at, enabled=False)
            run = {"id": run_id, "plan": run_plan, "scheduledAt": fired_at or event_at,
                   "state": state, "eventAt": event_at, "firedAt": fired_at}
            runs.append((run_id, run_plan["id"], state, event_at, json.dumps(run)))
        database.executemany("INSERT INTO runs (id, alarmId, state, eventAt, json) VALUES (?, ?, ?, ?, ?)", runs)
    # Fold all fixture writes into the DB files and remove any machine-specific WAL state.
    for path in (runtime, private):
        with closing(sqlite3.connect(path)) as database:
            database.execute("PRAGMA journal_mode=DELETE").fetchone()
    return ((RUNTIME, runtime), (PRIVATE, private), (SETTINGS, preferences))


def measure_start(label, phase, repetition, directory):
    before = pid()
    timing = start()
    after = pid()
    (directory / f"{label}-{phase}-{repetition}.txt").write_text(f"PIDs: {before!r} -> {after!r}\n{timing}\n")
    total = re.search(r"^TotalTime: (\d+)$", timing, re.M)
    state = re.search(r"^LaunchState: (\w+)$", timing, re.M)
    expected_pid = (not before and bool(after)) if phase == "cold" else (bool(after) and before == after)
    if not total or not state or state[1] != phase.upper() or not expected_pid:
        print(f"Discarded {label} {phase} attempt {repetition}: {before!r} -> {after!r}\n{timing}", flush=True)
        return None
    return (label, phase, repetition, int(total[1]), state[1], after)


def cpu_ticks(process):
    # /proc stat fields 14 and 15, after the parenthesized process name.
    stats = shell("run-as", PACKAGE, "cat", f"/proc/{process}/stat").rsplit(")", 1)[-1].split()
    return int(stats[11]) + int(stats[12])


def pending_alarm_count(dumpsys_alarm):
    # AlarmManager lists our exact wakeup broadcasts by their alarm tag.
    return len(re.findall(r"^[ \t]*RTC_WAKEUP #\d+: Alarm\{[^\n]* ru\.podyom\}\n"
                          r"[ \t]*tag=\*walarm\*:ru\.podyom\.EVENT[ \t]*$", dumpsys_alarm, re.M))


def measure_resources(label, phase, directory):
    process = pid()
    if not process:
        raise RuntimeError("The app was killed before resource sampling")
    begin = time.monotonic()
    first = cpu_ticks(process)
    time.sleep(CPU_WINDOW)
    ticks = cpu_ticks(process) - first
    seconds = time.monotonic() - begin
    mem = shell("dumpsys", "meminfo", PACKAGE)
    services = shell("dumpsys", "activity", "services", PACKAGE)
    alarms = shell("dumpsys", "alarm")
    power = shell("dumpsys", "power")
    results = {"meminfo": mem, "services": services, "alarm": alarms, "power": power}
    for kind, value in results.items():
        (directory / f"{label}-{phase}-{kind}.txt").write_text(value + "\n")
    pss = re.search(r"(?:TOTAL PSS:|^\s*TOTAL\s+)\s*(\d+)", mem, re.M)
    if not pss:
        raise RuntimeError(f"No PSS reported in {label}-{phase}-meminfo.txt")
    return {"pss_kib": int(pss[1]), "cpu_ticks": ticks, "sample_seconds": round(seconds, 3),
            "ringing_service": "RingingService" in services, "wake_locks": power.count("'podyom:"),
            "pending_alarm_count": pending_alarm_count(alarms)}


def benchmark(label, apk, fixture, directory, samples):
    install(apk)
    for name, local in fixture:
        copy_fixture(name, local)
    shell("input", "keyevent", "KEYCODE_WAKEUP")
    shell("wm", "dismiss-keyguard")
    starts = {"cold": [], "warm": []}
    accepted = 0
    for repetition in range(REPETITIONS + 1 + 8):
        stop()
        time.sleep(.5)  # Let ActivityManager process the old process obituary and clear its task.
        row = measure_start(label, "cold", repetition, directory)
        if row is None:
            continue
        time.sleep(1)
        shell("input", "keyevent", "KEYCODE_HOME")
        time.sleep(.5)
        warm_row = measure_start(label, "warm", repetition, directory)
        if warm_row is None:
            continue
        if accepted:
            for sample in (row, warm_row):
                samples.writerow(sample)
                starts[sample[1]].append(sample[3])
        accepted += 1
        if accepted == REPETITIONS + 1:
            break
    else:
        raise RuntimeError(f"Only {accepted} valid cold/warm pairs for {label}")
    time.sleep(5)
    foreground = measure_resources(label, "foreground", directory)
    shell("input", "keyevent", "KEYCODE_HOME")
    shell("input", "keyevent", "KEYCODE_SLEEP")
    time.sleep(10)  # Lifecycle subscribers and their stop timeout have elapsed.
    waiting = measure_resources(label, "waiting", directory)
    return {"apk_bytes": apk.stat().st_size, "apk_sha256": hashlib.sha256(apk.read_bytes()).hexdigest(),
            "rejected_pairs": repetition + 1 - accepted,
            "launch_ms": {phase: {"median": statistics.median(values), "min": min(values), "max": max(values)}
                          for phase, values in starts.items()},
            "foreground": foreground, "waiting_screen_off": waiting}


def wait_for(predicate, description, timeout=60):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        value = predicate()
        if value:
            return value
        time.sleep(1)
    raise RuntimeError(f"Timed out: {description}")


def verify_recovery(directory):
    """Use the candidate waiting fixture to check process death and Direct Boot rescheduling."""
    process = pid()
    if not process:
        raise RuntimeError("The candidate process was missing before the recovery check")
    shell("run-as", PACKAGE, "kill", "-9", process)
    wait_for(lambda: not pid(), "ordinary process death")
    alarms = shell("dumpsys", "alarm")
    (directory / "after-process-death-alarm.txt").write_text(alarms + "\n")
    after_death = pending_alarm_count(alarms)
    if after_death != 2:
        raise RuntimeError(f"Expected two pending alarms after process death, found {after_death}")

    # The disposable emulator has no pre-existing credential. Keep credential-encrypted storage
    # locked through boot so the Android broadcast must restore from device-protected storage.
    pin = "5381"
    boot = shell("settings", "get", "global", "boot_count")
    if "Pin set" not in shell("locksettings", "set-pin", pin):
        raise RuntimeError("Could not set the disposable emulator PIN")
    try:
        adb("reboot")

        def boot_finished():
            return (shell("getprop", "sys.boot_completed", check=False) == "1" and
                    shell("settings", "get", "global", "boot_count", check=False) not in ("", "null", boot))

        wait_for(boot_finished, "reboot to complete", timeout=150)
        state = shell("am", "get-started-user-state", "0")
        if state != "RUNNING_LOCKED":
            raise RuntimeError(f"Expected Android Direct Boot, got {state!r}")

        def restored():
            alarms = shell("dumpsys", "alarm")
            (directory / "direct-boot-alarm.txt").write_text(alarms + "\n")
            return pending_alarm_count(alarms) if pending_alarm_count(alarms) == 2 else 0

        direct_boot = wait_for(restored, "both alarms restored before user unlock")
        result = {"after_process_death": after_death, "after_reboot_before_unlock": direct_boot, "user_state": state}
        (directory / "recovery.json").write_text(json.dumps(result, indent=2) + "\n")
        print(json.dumps(result, indent=2))
    finally:
        shell("input", "keyevent", "KEYCODE_WAKEUP", check=False)
        shell("input", "keyevent", "82", check=False)
        shell("input", "swipe", "432", "1600", "432", "400", check=False)
        shell("input", "text", pin, check=False)
        shell("input", "keyevent", "KEYCODE_ENTER", check=False)
        wait_for(lambda: shell("am", "get-started-user-state", "0", check=False) == "RUNNING_UNLOCKED", "emulator unlock", timeout=20)
        shell("locksettings", "clear", "--old", pin)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("baseline", type=Path)
    parser.add_argument("candidate", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--verify-recovery", action="store_true", help="Also reboot and verify recovery before unlock")
    args = parser.parse_args()
    if not shell("getprop", "ro.kernel.qemu") == "1":
        raise SystemExit("Use a disposable emulator: this test replaces the installed ru.podyom and its data.")
    if pid() or "package:" in shell("pm", "path", PACKAGE, check=False):
        raise SystemExit("Use a fresh emulator without an existing ru.podyom installation.")
    args.output.mkdir(parents=True, exist_ok=True)
    results = {"device": {key: shell("getprop", key) for key in (
        "ro.build.fingerprint", "ro.build.version.sdk", "ro.product.cpu.abi")},
        "size": shell("wm", "size"), "density": shell("wm", "density"),
        "history_rows": HISTORY_ROWS, "private_profiles": PROFILE_ROWS, "compilation": "speed"}
    try:
        with tempfile.TemporaryDirectory() as temp, (args.output / "launch-samples.csv").open("w") as csv_file:
            writer = csv.writer(csv_file)
            writer.writerow(["apk", "launch", "repetition", "total_ms", "launch_state", "pid"])
            fixture = prepare_fixture(args.baseline, Path(temp))
            for name, apk in (("baseline", args.baseline), ("candidate", args.candidate)):
                results[name] = benchmark(name, apk, fixture, args.output, writer)
        rendered = json.dumps(results, indent=2)
        (args.output / "summary.json").write_text(rendered + "\n")
        print(rendered)
        if args.verify_recovery:
            verify_recovery(args.output)
    except Exception:
        (args.output / "logcat-on-failure.txt").write_bytes(adb("logcat", "-d", "-t", "500", check=False))
        raise
    finally:
        adb("uninstall", PACKAGE, check=False)
        shell("input", "keyevent", "KEYCODE_WAKEUP")
        shell("wm", "dismiss-keyguard")


if __name__ == "__main__":
    main()
