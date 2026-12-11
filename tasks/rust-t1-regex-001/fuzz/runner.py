#!/usr/bin/env python3
"""One coordinator runs the range in one persistent Rust subprocess.
Each request is independent, with a real deadline. Restart after a crash/timeout.
Only canonical bytes reach SHA-256; diagnostic prose is never hashed.
"""
import hashlib
import json
import os
import selectors
import subprocess
import sys
import tempfile
import time

BINARY = '/tmp/cpbfuzz_drv/target/release/cpb_regex_contract_fuzz'

def main():
    start, end = map(int, sys.argv[1:3])
    limit = max(0.01, float(os.environ.get('CPB_CASE_TIMEOUT_S', '30')))
    proc = None
    diag = None
    sel = None
    pending = bytearray()

    def stop():
        nonlocal proc, diag, sel, pending
        error = b''
        rc = None
        if proc is not None:
            if proc.poll() is None:
                proc.kill()
            proc.wait()
            rc = proc.returncode
            proc.stdin.close()
            proc.stdout.close()
            diag.seek(0)
            error = diag.read()[-16384:]
            diag.close()
            sel.close()
        proc = diag = sel = None
        pending = bytearray()
        return rc, error

    try:
        for i in range(start, end):
            if proc is None:
                diag = tempfile.TemporaryFile()
                proc = subprocess.Popen([BINARY], stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=diag, bufsize=0)
                sel = selectors.DefaultSelector()
                sel.register(proc.stdout, selectors.EVENT_READ)
            deadline = time.monotonic() + limit
            status = 'ok'
            raw = b''
            try:
                proc.stdin.write((str(i) + '\n').encode('ascii'))
                while b'\n' not in pending:
                    left = deadline - time.monotonic()
                    if left <= 0 or not sel.select(left):
                        status = 'timeout'
                        break
                    data = os.read(proc.stdout.fileno(), 65536)
                    if not data:
                        status = 'crash'
                        break
                    pending.extend(data)
                if status == 'ok':
                    line, pending = pending.split(b'\n', 1)
                    st, encoded = line.split(b'\t', 1)
                    status = st.decode('ascii')
                    raw = bytes.fromhex(encoded.decode('ascii'))
            except (BrokenPipeError, ValueError, OSError):
                status = 'crash'
            if status in ('timeout', 'crash'):
                rc, err = stop()
                if status == 'crash' and (b'stack overflow' in err or b'memory allocation' in err or b'out of memory' in err or rc == -9):
                    status = 'resource'
                raw = status.encode('ascii')
            print(json.dumps({'i': i, 'st': status, 'h': hashlib.sha256(raw).hexdigest()[:16]}, separators=(',', ':')), flush=True)
    finally:
        stop()

if __name__ == '__main__':
    main()
