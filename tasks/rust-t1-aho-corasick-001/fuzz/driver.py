#!/usr/bin/env python3
"""One persistent Rust worker; per-case deadlines and canonical SHA-256 output."""
import hashlib
import json
import os
import resource
import select
import signal
import subprocess
import sys
import time


def limits():
    resource.setrlimit(resource.RLIMIT_AS, (2 * 1024**3, 2 * 1024**3))
    resource.setrlimit(resource.RLIMIT_CORE, (0, 0))


class CaseTimeout(Exception):
    pass


class ChildDied(Exception):
    pass


def read_exact(child, n, deadline):
    result = bytearray()
    while len(result) < n:
        left = deadline - time.monotonic()
        if left <= 0 or not select.select([child.stdout], [], [], left)[0]:
            raise CaseTimeout()
        chunk = os.read(child.stdout.fileno(), min(n - len(result), 65536))
        if not chunk:
            raise ChildDied()
        result.extend(chunk)
    return result


def close(child):
    if child is None:
        return b""
    if child.poll() is None:
        child.kill()
    _, stderr = child.communicate(timeout=5)
    return stderr


def main():
    timeout = float(os.environ.get("CPB_CASE_TIMEOUT_S", "30"))
    child = None
    try:
        for i in range(int(sys.argv[1]), int(sys.argv[2])):
            if child is None:
                child = subprocess.Popen(
                    ["/tmp/cpbfuzz_drv/target/release/cpbfuzz_aho"],
                    stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                    stderr=subprocess.PIPE, preexec_fn=limits, bufsize=0,
                )
            try:
                deadline = time.monotonic() + timeout
                child.stdin.write((str(i) + "\n").encode())
                header = read_exact(child, 9, deadline)
                st = "ok" if header[0] == 0 else "uncaught"
                remaining = int.from_bytes(header[1:], "little")
                digest = hashlib.sha256()
                while remaining:
                    chunk = read_exact(child, min(remaining, 65536), deadline)
                    digest.update(chunk)
                    remaining -= len(chunk)
                h = digest.hexdigest()[:16]
            except CaseTimeout:
                close(child)
                child = None
                st, h = "timeout", hashlib.sha256(b"CaseTimeout").hexdigest()[:16]
            except (ChildDied, BrokenPipeError):
                # Preserve the worker's actual exit status before cleanup.
                try:
                    rc = child.wait(timeout=1)
                except subprocess.TimeoutExpired:
                    rc = 1  # closed output pipe with a still-running worker
                stderr = close(child)
                child = None
                if rc in (-signal.SIGKILL, -signal.SIGXCPU) or b"memory allocation" in stderr or b"stack overflow" in stderr:
                    st, canonical = "resource", b"ResourceLimit"
                else:
                    st, canonical = "crash", ("SignalOrExit:" + str(rc)).encode()
                h = hashlib.sha256(canonical).hexdigest()[:16]
            except MemoryError:
                close(child)
                child = None
                st, h = "resource", hashlib.sha256(b"ResourceLimit").hexdigest()[:16]
            print(json.dumps({"i": i, "st": st, "h": h}, separators=(",", ":")), flush=True)
    finally:
        close(child)


if __name__ == "__main__":
    main()
