#!/usr/bin/env python3
"""One range supervisor, one persistent Rust worker; restart only after failure.

Rust emits complete, length-delimited canonical observations, never hashes of
private representation. Python supplies SHA-256 and an external per-case timer,
including when a library call hangs. Nothing from previous runs is needed.
"""
import hashlib
import json
import os
import resource
import select
import signal
import subprocess
import sys
import tempfile
import time

BINARY = '/tmp/cpbfuzz_drv/target/release/cpbfuzz_csv'

def limits():
    resource.setrlimit(resource.RLIMIT_AS, (1024**3, 1024**3))
    resource.setrlimit(resource.RLIMIT_CORE, (0, 0))

def main():
    # Benchmark calibration and case execution use one available CPU.
    if hasattr(os, 'sched_setaffinity'):
        os.sched_setaffinity(0, {min(os.sched_getaffinity(0))})
    start, end = map(int, sys.argv[1:3])
    timeout = float(os.environ.get('CPB_CASE_TIMEOUT_S', '30'))
    worker = None
    stderr = None
    buf = bytearray()
    def read(n, deadline):
        while len(buf) < n:
            left = deadline - time.monotonic()
            if left <= 0 or not select.select([worker.stdout], [], [], left)[0]:
                raise TimeoutError
            chunk = os.read(worker.stdout.fileno(), max(65536, min(n - len(buf), 1048576)))
            if not chunk:
                raise EOFError
            buf.extend(chunk)
        out = bytes(buf[:n])
        del buf[:n]
        return out
    try:
        for i in range(start, end):
            if worker is None:
                stderr = tempfile.TemporaryFile()
                worker = subprocess.Popen([BINARY, str(i), str(end)], stdout=subprocess.PIPE,
                                          stderr=stderr, preexec_fn=limits, start_new_session=True)
                buf.clear()
            deadline = time.monotonic() + timeout
            try:
                header = bytearray()
                while not header.endswith(b'\n'):
                    header += read(1, deadline)
                    if len(header) > 100:
                        raise ValueError('invalid worker frame')
                index, st, size = header.decode('ascii').split()
                if int(index) != i or st not in ('ok', 'uncaught'):
                    raise ValueError('invalid worker case')
                size = int(size)
                if not 0 <= size <= 512 * 1024**2:
                    raise ValueError('invalid frame length')
                h = hashlib.sha256()
                remaining = size
                while remaining:
                    part = read(min(remaining, 65536), deadline)
                    h.update(part)
                    remaining -= len(part)
                digest = h.hexdigest()[:16]
            except (TimeoutError, EOFError, ValueError) as error:
                if isinstance(error, TimeoutError):
                    st = 'timeout'
                else:
                    if isinstance(error, EOFError):
                        try:
                            worker.wait(timeout=0.2)
                        except subprocess.TimeoutExpired:
                            pass
                    stderr.seek(0)
                    why = stderr.read(65536).lower()
                    st = 'resource' if (worker.returncode == -signal.SIGKILL or
                          b'stack overflow' in why or b'memory allocation' in why or
                          b'out of memory' in why) else 'crash'
                digest = hashlib.sha256(st.encode()).hexdigest()[:16]
                if worker.poll() is None:
                    os.killpg(worker.pid, signal.SIGKILL)
                worker.wait()
                worker.stdout.close()
                stderr.close()
                worker = None
            print(json.dumps({'i': i, 'st': st, 'h': digest}, separators=(',', ':')), flush=True)
    finally:
        if worker is not None:
            if worker.poll() is None:
                os.killpg(worker.pid, signal.SIGKILL)
            worker.wait()
            worker.stdout.close()
            stderr.close()

if __name__ == '__main__':
    main()
