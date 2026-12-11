#!/usr/bin/env python3
"""One supervising process handles start..end-1; each C case has a wall deadline.

A persistent C child emits independent JSON observations (it does not use cJSON to encode
its own trace). Normalize cJSON's print events as JSON data, retaining duplicate
object keys/order. Whitespace, escape spellings and equal numeric lexemes are soft.
"""
import decimal
import hashlib
import json
import math
import os
import resource
import signal
import subprocess
import sys

class ObjectPairs(list):
    pass


def number_text(x):
    # Decimal.normalize() obeys a precision context; use a sufficient local one.
    with decimal.localcontext() as c:
        c.prec = 1000
        return str(x.normalize()) if x else "0"


def printed_value(x):
    if isinstance(x, ObjectPairs):
        return ["object", [[k, printed_value(v)] for k, v in x]]
    if isinstance(x, list):
        return ["array", [printed_value(v) for v in x]]
    if isinstance(x, decimal.Decimal):
        return ["number", number_text(x)]
    if isinstance(x, bool):
        return ["bool", x]
    if x is None:
        return ["null"]
    return ["string", x]


def normalize_trace(x):
    if isinstance(x, list):
        if len(x) == 2 and x[0] == "print":
            if x[1] is None:
                return ["print", None]
            try:
                v = json.loads(x[1], object_pairs_hook=ObjectPairs,
                               parse_int=decimal.Decimal, parse_float=decimal.Decimal)
                return ["print", printed_value(v)]
            except (ValueError, decimal.InvalidOperation):
                # A malformed promised output is observable, not a driver crash.
                return ["print-invalid", x[1]]
        return [normalize_trace(v) for v in x]
    if isinstance(x, decimal.Decimal):
        return ["observed-number", number_text(x)]
    return x


class CaseDeadline(Exception):
    pass


def deadline_handler(signum, frame):
    raise CaseDeadline()


def limits():
    resource.setrlimit(resource.RLIMIT_CORE, (0, 0))
    resource.setrlimit(resource.RLIMIT_AS, (1024 * 1024 * 1024,) * 2)
    resource.setrlimit(resource.RLIMIT_STACK, (16 * 1024 * 1024,) * 2)


class Worker:
    """Keep one library process for the whole case range; restart after failures."""
    def __init__(self, seed):
        self.seed = seed
        self.child = None

    def stop(self):
        if self.child is not None:
            if self.child.poll() is None:
                try:
                    os.killpg(self.child.pid, signal.SIGKILL)
                except ProcessLookupError:
                    pass
            self.child.wait()
            self.child.stdin.close()
            self.child.stdout.close()
            self.child = None

    def run_one(self, i):
        try:
            if self.child is None:
                self.child = subprocess.Popen(
                    ["/tmp/cpbfuzz_drv/driver", str(self.seed), "--stream"],
                    stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
                    start_new_session=True, preexec_fn=limits)
            self.child.stdin.write((str(i) + "\n").encode())
            self.child.stdin.flush()
            raw = self.child.stdout.readline()
            if not raw.endswith(b"\n"):
                rc = self.child.wait()
                self.stop()
                if rc == 70 or rc in (-signal.SIGXCPU, -signal.SIGKILL):
                    return "resource", b"resource-limit"
                return "crash", ("exit:" + str(rc)).encode()
            try:
                obs = json.loads(raw, parse_float=decimal.Decimal)
                canon = json.dumps(normalize_trace(obs), ensure_ascii=True,
                                   separators=(",", ":"), allow_nan=False).encode()
                return "ok", canon
            except (MemoryError, RecursionError) as e:
                self.stop()
                return "resource", type(e).__name__.encode()
            except (ValueError, UnicodeError, decimal.InvalidOperation) as e:
                return "uncaught", type(e).__name__.encode()
        except CaseDeadline:
            self.stop()
            return "timeout", b"case-timeout"
        except (MemoryError, RecursionError) as e:
            self.stop()
            return "resource", type(e).__name__.encode()
        except Exception as e:
            self.stop()
            return "uncaught", type(e).__name__.encode()


def main():
    start, end = map(int, sys.argv[1:3])
    seed = int(os.environ.get("CPB_SEED", "1"))
    timeout = float(os.environ.get("CPB_CASE_TIMEOUT_S", "30"))
    # Bound the parent too, including JSON decoding, normalization and hashing.
    resource.setrlimit(resource.RLIMIT_AS, (2 * 1024 * 1024 * 1024,) * 2)
    signal.signal(signal.SIGALRM, deadline_handler)
    worker = Worker(seed)
    try:
        for i in range(start, end):
            signal.setitimer(signal.ITIMER_REAL, timeout)
            try:
                st, data = worker.run_one(i)
                h = hashlib.sha256(data).hexdigest()[:16]
            except CaseDeadline:
                worker.stop()
                st, h = "timeout", hashlib.sha256(b"case-timeout").hexdigest()[:16]
            finally:
                signal.setitimer(signal.ITIMER_REAL, 0)
            print(json.dumps({"i": i, "st": st, "h": h}, separators=(",", ":")), flush=True)
    finally:
        signal.setitimer(signal.ITIMER_REAL, 0)
        worker.stop()


if __name__ == "__main__":
    main()
