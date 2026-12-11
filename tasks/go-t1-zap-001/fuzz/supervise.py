#!/usr/bin/env python3
"""One Go process per batch; bound each case and classify fatal runtime failures."""
import hashlib
import json
import os
import selectors
import signal
import subprocess
import sys
import time


def emit(i, status):
    digest = hashlib.sha256(status.encode("ascii")).hexdigest()[:16]
    print(json.dumps({"i": i, "st": status, "h": digest}, separators=(",", ":")), flush=True)


def main():
    start, end = map(int, sys.argv[1:3])
    if start >= end:
        return
    limit = float(os.environ.get("CPB_CASE_TIMEOUT_S", "30"))
    proc = subprocess.Popen(
        ["/tmp/cpbfuzz_drv/zap_fuzz", str(start), str(end)],
        stdout=subprocess.PIPE, stderr=subprocess.PIPE, start_new_session=True,
        env={**os.environ, "GOMAXPROCS": "1"},
    )
    poll = selectors.DefaultSelector()
    poll.register(proc.stdout, selectors.EVENT_READ, "out")
    poll.register(proc.stderr, selectors.EVENT_READ, "err")
    pending = b""
    errors = b""
    current = start
    deadline = time.monotonic() + limit
    timed_out = False
    resource_failure = False
    while poll.get_map():
        remaining = deadline - time.monotonic()
        if remaining <= 0:
            timed_out = True
            try:
                os.killpg(proc.pid, signal.SIGKILL)
            except ProcessLookupError:
                pass
            break
        for key, _ in poll.select(max(0.001, remaining)):
            data = os.read(key.fileobj.fileno(), 65536)
            if not data:
                poll.unregister(key.fileobj)
                continue
            if key.data == "err":
                errors = (errors + data)[-65536:]
                resource_failure |= b"out of memory" in errors or b"stack overflow" in errors
                continue
            pending += data
            while b"\n" in pending:
                line, pending = pending.split(b"\n", 1)
                record = json.loads(line)
                if record["i"] != current:
                    raise RuntimeError("driver emitted an unexpected case index")
                sys.stdout.buffer.write(line + b"\n")
                sys.stdout.buffer.flush()
                current += 1
                deadline = time.monotonic() + limit
    # Closed output pipes do not imply the child has exited. Keep the same
    # deadline while reaping, including after the final completed case.
    try:
        rc = proc.wait(timeout=max(0.001, deadline - time.monotonic()))
    except subprocess.TimeoutExpired:
        timed_out = True
        try:
            os.killpg(proc.pid, signal.SIGKILL)
        except ProcessLookupError:
            pass
        rc = proc.wait()
    if current < end:
        if timed_out:
            status = "timeout"
        elif resource_failure or rc == -signal.SIGKILL:
            status = "resource"
        else:
            status = "crash"
        emit(current, status)
    # On a fatal case, the harness resumes from the last emitted index.


if __name__ == "__main__":
    main()
