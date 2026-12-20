#!/usr/bin/env python3
"""Runs tumble.yaml in a real Home Assistant and checks which alerts it sends.

Needs Docker or Podman, and nothing else:

    python3 home-assistant/test/run.py

Set CONTAINER_ENGINE to choose between them.
"""

import contextlib
import json
import os
import pathlib
import re
import shutil
import signal
import subprocess
import sys
import tempfile
import time
import urllib.request
import uuid
from datetime import datetime, timedelta, timezone

# Dependabot doesn't update this one. Raise it by hand now and then.
# 2026.12.2. The digest makes sure it's always the same image.
IMAGE = ("ghcr.io/home-assistant/home-assistant@sha256:"
         "03c0f60f78b6957be16883a996aca11ba3b8bb9cdde4110e6f926a85cdcb2c6d")
HERE = pathlib.Path(__file__).resolve().parent
CHOSEN = os.environ.get("CONTAINER_ENGINE")
ENGINE = shutil.which(CHOSEN) if CHOSEN else shutil.which("podman") or shutil.which("docker")
# The ones that stop this script. Windows has no SIGHUP.
SIGNALS = [
    getattr(signal, name) for name in ("SIGINT", "SIGTERM", "SIGHUP") if hasattr(signal, name)
]

DONE = ["Dryer", "The dryer is done."]
TEST = ["Tumble", "The test reached Home Assistant."]
LATE = ["Tumble", "The phone has stopped checking in."]
HOT = ["Tumble", "The phone's battery is getting hot. Move it somewhere cooler."]
# Sent by an automation in config/configuration.yaml, not by tumble.yaml.
PROBLEM = ["Test", "The sensor problem is on."]
STARTED = ["Test", "Home Assistant started."]
STOPPED = ["Tumble", "The phone's motion sensor has stopped. If it keeps happening, turn on "
           "\"Keep the screen on\" in the app's settings."]
# What tumble.yaml waits for, and shorter waits for this test.
SHORTER = {
    "60 + [300,": "10 + [0,",
    '"00:10:00"': '"00:00:10"',
    '"00:10:10"': '"00:00:12"',
}
LONGEST_WAIT = 12


def stop_on_signals():
    """Makes Ctrl-C, SIGTERM and a closed terminal run the cleanup, once."""
    signals = [number for number in SIGNALS if signal.getsignal(number) != signal.SIG_IGN]

    def stop(number, _):
        # Another one would interrupt the cleanup. Not SIG_IGN: Python complains if one is due.
        for each in signals:
            signal.signal(each, lambda *_: None)
        raise SystemExit(128 + number)

    for number in signals:
        signal.signal(number, stop)


@contextlib.contextmanager
def signals_held():
    """Makes a signal wait until this is over."""
    if not hasattr(signal, "pthread_sigmask"):  # Windows
        yield
        return
    before = signal.pthread_sigmask(signal.SIG_BLOCK, SIGNALS)
    try:
        yield
    finally:
        signal.pthread_sigmask(signal.SIG_SETMASK, before)


def engine(*arguments, check=True):
    try:
        # In its own session, so Ctrl-C reaches only this script, which then cleans up.
        result = subprocess.run(
            [ENGINE, *arguments], text=True, capture_output=True, start_new_session=True
        )
    except OSError as error:
        raise SystemExit(f"{ENGINE} can't be run: {error}") from None
    if check and result.returncode:
        raise SystemExit(f"{ENGINE} {arguments[0]} failed:\n{result.stderr}")
    return result


class HomeAssistant:
    def __init__(self, container):
        self.container = container
        self.find_port()

    def find_port(self):
        port = engine("port", self.container, "8123").stdout.split()[-1].rsplit(":", 1)[1]
        self.url = f"http://127.0.0.1:{port}"

    def log(self):
        result = engine("logs", self.container)
        return result.stdout + result.stderr

    def wait_until_ready(self):
        """Sends tests until one gets all the way through."""
        for _ in range(60):
            with contextlib.suppress(OSError):
                self.send("test")
            time.sleep(2)
            if TEST in self.alerts():
                time.sleep(2)
                return
        raise SystemExit("Home Assistant didn't start:\n" + self.log())

    def restart(self):
        """Restarts it with its saved states, and returns how many alerts came before."""
        before = self.alerts()
        engine("restart", "--time", "60", self.container)
        self.find_port()
        for _ in range(120):
            if self.alerts().count(STARTED) > before.count(STARTED):
                return len(before)
            time.sleep(1)
        raise SystemExit("Home Assistant didn't start again:\n" + self.log())

    def send(self, event, state="idle", celsius=31, sensor_ok=True, interval=300,
             clock=0):
        # Written by hand: keep it in step with TumbleService.message().
        now = (datetime.now(timezone.utc) + timedelta(seconds=clock)).strftime("%Y-%m-%dT%H:%M:%SZ")
        message = {
            "event": event,
            "time": now,
            "device": "Dryer",
            "state": state,
            "state_since": now,
            "level_mg": 8.4,
            "sensor_ok": sensor_ok,
            "battery": {"percent": 80, "temperature_c": celsius, "plugged_in": True},
        }
        if interval is not None:
            message["check_in_seconds"] = interval
        request = urllib.request.Request(
            f"{self.url}/api/webhook/test-webhook",
            json.dumps(message).encode(),
            {"Content-Type": "application/json"},
        )
        urllib.request.urlopen(request, timeout=10).close()

    def alerts(self):
        return [json.loads(found) for found in re.findall(r"NOTICE (\[.*?\])", self.log())]


def remove(container):
    def attempt():
        result = engine("rm", "--force", "--volumes", container, check=False)
        if result.returncode:
            print(f"Couldn't remove {container}:\n{result.stderr}", file=sys.stderr)

    try:
        attempt()
    except SystemExit:
        # Stopped in the middle of removing it.
        attempt()
        raise


@contextlib.contextmanager
def home_assistant(units):
    if engine("image", "inspect", IMAGE, check=False).returncode:
        engine("pull", IMAGE)
    container = f"tumble-test-{uuid.uuid4().hex[:12]}"
    try:
        # Docker finishes creating it even if the command is stopped, so don't stop it.
        with signals_held():
            engine("create", "--name", container, "--publish", "127.0.0.1::8123", IMAGE)
        # Copied in, not mounted: Home Assistant writes files that only root can delete.
        with tempfile.TemporaryDirectory() as folder:
            config = pathlib.Path(folder) / "config"
            shutil.copytree(HERE / "config", config)
            package = (HERE.parent / "tumble.yaml").read_text(encoding="utf-8")
            for wait, shorter in SHORTER.items():
                if wait not in package:
                    raise SystemExit(f"tumble.yaml no longer has {wait}.")
                package = package.replace(wait, shorter)
            (config / "tumble.yaml").write_text(package, encoding="utf-8")
            (config / "secrets.yaml").write_text(
                f"units: {units}\ntumble_webhook_id: test-webhook\n"
            )
            engine("cp", f"{config}/.", f"{container}:/config")
        engine("start", container)
        running = HomeAssistant(container)
        running.wait_until_ready()
        yield running
    finally:
        remove(container)


def check(units):
    failures = 0
    with home_assistant(units) as ha:

        def expect(step, wanted, **message):
            before = len(ha.alerts())
            ha.send(**message)
            deadline = time.monotonic() + 30
            while len(ha.alerts()) - before < len(wanted) and time.monotonic() < deadline:
                time.sleep(0.5)
            # Long enough for an alert that shouldn't come.
            time.sleep(3)
            report(step, wanted, before)

        def report(step, wanted, before):
            nonlocal failures
            got = ha.alerts()[before:]
            # Alerts sent together can arrive in any order.
            ok = sorted(got) == sorted(wanted)
            failures += not ok
            print(f"{'ok  ' if ok else 'FAIL'} {units}: {step}" + ("" if ok else f": {got}"))

        early = [alert for alert in ha.alerts() if alert not in (TEST, STARTED)]
        if early:
            failures += 1
            print(f"FAIL {units}: the first message set off {early}")
        expect("a normal check-in is quiet", [], event="check_in")
        expect("a test sends one alert", [TEST], event="test")
        expect("a test from a phone with a slow clock works", [TEST], event="test", clock=-3600)
        expect("done without running first is quiet", [], event="check_in", state="done")
        expect("starting is quiet", [], event="running", state="running")
        expect("finishing sends one alert", [DONE], event="done", state="done")
        expect("staying done is quiet", [], event="check_in", state="done")
        expect("a warm battery is quiet", [], event="check_in", celsius=44)
        expect("a hot battery sends one alert", [HOT], event="check_in", celsius=46)
        expect("a battery that stays hot is quiet", [], event="check_in", celsius=47)
        expect("a stopped motion sensor is a problem", [PROBLEM], event="check_in", sensor_ok=False)
        expect("a working motion sensor is quiet", [], event="check_in")
        # An interval in the past makes the next check-in late at once, without the wait.
        expect("9 minutes late is quiet", [], event="check_in", interval=-9 * 60)
        expect("11 minutes late sends one alert", [LATE], event="check_in", interval=-11 * 60)
        expect("staying late is quiet", [], event="check_in", interval=-11 * 60)
        expect("a long interval is quiet", [], event="check_in", interval=86400)
        expect("a message without an interval is quiet", [], event="check_in", interval=None)
        expect("starting again is quiet", [], event="running", state="running")
        expect("three alerts at once all arrive", [DONE, HOT, LATE],
               event="done", state="done", celsius=46, interval=-11 * 60)

        def expect_after_restart(step, wanted, **message):
            before = ha.restart()
            if message:
                time.sleep(1)
                ha.send(**message)
            time.sleep(LONGEST_WAIT + 5)
            report(step, [STARTED, *wanted], before)

        expect_after_restart("a phone that's silent at the start sends one alert", [LATE])
        # An interval of 0, so the next start's wait is as short as this one's.
        expect_after_restart("a phone that comes back after the start is quiet", [],
                             event="check_in", interval=0)
        expect_after_restart("a phone that wasn't late at the start is quiet", [])
        expect_after_restart("a phone that goes silent after the start sends one alert", [LATE],
                             event="check_in", interval=-11 * 60)
        expect("a motion sensor that stays stopped sends one alert", [PROBLEM, STOPPED],
               event="check_in", sensor_ok=False)
        expect_after_restart("one that was stopped at the start sends one alert", [STOPPED])
        expect_after_restart("one that works again after the start is quiet", [],
                             event="check_in")
        errors = [line for line in ha.log().splitlines() if " ERROR " in line]
        if errors:
            failures += 1
            print(f"FAIL {units}: Home Assistant logged errors", *errors, sep="\n  ")
    return failures


if __name__ == "__main__":
    stop_on_signals()
    if CHOSEN and not ENGINE:
        raise SystemExit(f"CONTAINER_ENGINE is {CHOSEN}, which can't be run.")
    if not ENGINE:
        raise SystemExit("This needs Docker or Podman.")
    print("Starting Home Assistant. The first run downloads its image, about 2.6 GB on disk.",
          flush=True)
    # Home Assistant converts temperatures, so an alert has to work in both.
    sys.exit(1 if sum(check(units) for units in ("us_customary", "metric")) else 0)
