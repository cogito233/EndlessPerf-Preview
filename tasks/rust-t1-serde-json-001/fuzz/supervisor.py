#!/usr/bin/env python3
"""One Rust worker for the range, restarted only after an individual failed case.

Private worker protocol: JSON header with length, then canonical bytes. Only this
supervisor's standardized, SHA-256-hashed per-case lines reach harness stdout.
"""
import hashlib
import json
import os
import resource
import selectors
import signal
import subprocess
import sys
import time

binary, start, end = sys.argv[1], int(sys.argv[2]), int(sys.argv[3])
case_timeout = float(os.environ.get('CPB_CASE_TIMEOUT_S', '30'))
# One core makes FUZZ.json's duration independent of host core count.
if hasattr(os, 'sched_getaffinity'):
    os.sched_setaffinity(0, {min(os.sched_getaffinity(0))})


def limits():
    resource.setrlimit(resource.RLIMIT_AS, (1536 * 1024**2, 1536 * 1024**2))
    resource.setrlimit(resource.RLIMIT_CORE, (0, 0))


def emit(i, status, digest):
    print(json.dumps({'i': i, 'st': status, 'h': digest}, separators=(',', ':')), flush=True)


def exceptional(i, status):
    emit(i, status, hashlib.sha256(status.encode('ascii')).hexdigest()[:16])


current = start
while current < end:
    worker = subprocess.Popen([binary, str(current), str(end)], stdout=subprocess.PIPE,
                              stderr=subprocess.PIPE, preexec_fn=limits)
    sel = selectors.DefaultSelector()
    for stream in [worker.stdout, worker.stderr]:
        os.set_blocking(stream.fileno(), False)
        sel.register(stream, selectors.EVENT_READ)
    pending = bytearray()
    err = bytearray()
    header = None
    remaining = 0
    hasher = None
    deadline = time.monotonic() + case_timeout
    failed = None
    try:
        while current < end:
            left = deadline - time.monotonic()
            if left <= 0:
                failed = 'timeout'
                break
            events = sel.select(min(left, 0.2))
            for key, _ in events:
                chunk = os.read(key.fileobj.fileno(), 65536)
                if not chunk:
                    sel.unregister(key.fileobj)
                elif key.fileobj is worker.stderr:
                    err.extend(chunk)
                    if len(err) > 8192:
                        del err[:-8192]
                else:
                    pending.extend(chunk)
            while pending:
                if header is None:
                    pos = pending.find(b'\n')
                    if pos < 0:
                        break
                    header = json.loads(pending[:pos])
                    del pending[:pos+1]
                    if header['i'] != current or header['st'] not in ('ok', 'uncaught'):
                        raise ValueError('invalid worker frame')
                    remaining = header['n']
                    hasher = hashlib.sha256()
                n = min(remaining, len(pending))
                hasher.update(pending[:n])
                del pending[:n]
                remaining -= n
                if remaining:
                    break
                emit(current, header['st'], hasher.hexdigest()[:16])
                current += 1
                header = None
                deadline = time.monotonic() + case_timeout
            if not sel.get_map() and worker.poll() is not None:
                break
        if current < end and failed is None:
            rc = worker.poll()
            # Allocation failure and Rust's stack-overflow abort are resources.
            low = bytes(err).lower()
            failed = ('resource' if rc == -signal.SIGKILL or b'memory allocation' in low
                      or b'stack overflow' in low or b'out of memory' in low else 'crash')
    except Exception as exc:
        print(type(exc).__name__ + ': ' + str(exc), file=sys.stderr)
        failed = 'crash'
    finally:
        if worker.poll() is None:
            worker.kill()
        worker.wait()
        sel.close()
        worker.stdout.close()
        worker.stderr.close()
    if current < end:
        exceptional(current, failed)
        current += 1
