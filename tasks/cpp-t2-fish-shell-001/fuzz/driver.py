#!/usr/bin/env python3
"""Differential CLI completion/globbing cases from CONTRACT.md, no stored oracle.

Each case builds a private seed/index-derived tree and exercises several observations
in one fish process. A real-time alarm bounds generation plus all calls per case.
"""
import hashlib
import json
import os
from pathlib import Path
import random
import resource
import shutil
import signal
import socket
import subprocess
import sys
import tempfile
import time


class CaseTimeout(Exception):
    pass


def on_timeout(_sig, _frame):
    raise CaseTimeout()


def quote(text):
    return "'" + text.replace("\\", "\\\\").replace("'", "\\'") + "'"


def prepare(root, rng):
    size = rng.randrange(100)
    if size < 15:
        nd, nf = rng.randrange(5), rng.randrange(6)
    elif size < 70:
        nd, nf = rng.randrange(5, 45), rng.randrange(5, 60)
    elif size < 91:
        nd, nf = rng.randrange(40, 220), rng.randrange(40, 280)
    elif size < 98:
        nd, nf = rng.randrange(1600, 2401), rng.randrange(1600, 2401)
    else:
        nd, nf = rng.randrange(35, 65), rng.randrange(8000, 10001)
    tag = "".join(rng.choice("abcdefghijkmnpqrstuvwxyz") for _ in range(5))
    stems = ["alpha", "Alpha", "beta", "dir", "Dir", "report", "sp ace", "quote'",
             'double"', "dash-", "under_", "éclair", "中", "br[ack]", "star*", "cash$",
             "paren()", "back\\slash", ".hidden"]
    directories = []
    for j in range(nd):
        name = f"{rng.choice(stems)}{j}_{tag}"
        path = root / name
        path.mkdir()
        directories.append(name)
        if j < 12:
            for k in range(rng.randrange(1, 4)):
                (path / f"child{k}_{tag}").mkdir()
                (path / f"leaf{k}_{tag}.txt").touch()
                if rng.random() < 0.5:
                    (path / f"child{k}_{tag}" / f"deep_{tag}").mkdir()
    for j in range(nf):
        path = root / f"{rng.choice(stems)}{j}_{tag}.txt"
        path.write_bytes(bytes([rng.randrange(256)]) * rng.randrange(0, 40))
        if j % 5 == 0:
            path.chmod(0o755)
    # Dedicated target directories keep chains and logical paths valid even in tiny cases.
    target = root / f"target_{tag}"
    (target / "inner" / "deep").mkdir(parents=True)
    (target / "sibling").mkdir()
    (target / "targetfile").write_bytes(b"content")
    link = f"link_{tag}"
    (root / link).symlink_to(target.name)
    (root / f"abs_{tag}").symlink_to(target)
    (root / f"chain_{tag}").symlink_to(link)
    (root / f"filelink_{tag}").symlink_to(f"{target.name}/targetfile")
    (root / f"dangling_{tag}").symlink_to(f"missing_{tag}")
    (root / f"cycleA_{tag}").symlink_to(f"cycleB_{tag}")
    (root / f"cycleB_{tag}").symlink_to(f"cycleA_{tag}")
    os.mkfifo(root / f"fifo_{tag}")
    sock = socket.socket(socket.AF_UNIX)
    sock.bind(str(root / f"sock_{tag}"))
    sock.close()
    # Distinct candidates avoid the explicitly unspecified choice of description
    # when the same candidate exists under several CDPATH prefixes.
    for branch in ("searchA", "searchB"):
        search = root / branch
        suffix = branch[-1]
        (search / f"project{suffix}_{tag}" / "nested").mkdir(parents=True)
        (search / f"project{suffix}_{tag}" / "linkchild").symlink_to(target)
        (search / f"project{suffix}_{tag}" / "regular").touch()
        (search / f"other{suffix}_{tag}").mkdir()
        (search / f"via{suffix}_{tag}").symlink_to(target)
    return tag, directories


def make_script(root, rng, tag, dirs):
    commands = ["set -e CDPATH"]
    operations = []

    def observe(command, label, glob=False):
        index = len(operations)
        operations.append(label)
        commands.append(f"printf '\\x1eO:{index}\\n'")
        if glob:
            commands.extend([f"set -l matches {command}", "set -l result $status",
                             "for item in $matches; printf '%s\\n' \"$item\"; end"])
        else:
            commands.extend([command, "set -l result $status"])
        commands.append("printf '\\x1eS:%d\\n' $result")

    def complete(line, label=None):
        escaped = rng.choice([False, True])
        observe("complete " + ("--escape " if escaped else "") + "-C " + quote(line),
                label or ("complete-escaped" if escaped else "complete"))

    base_paths = ["", "./", str(root) + "/", "../" + root.name + "/",
                  f"{tag[:2]}/", ".h", "dir", "Dir", "alpha", "ar",
                  f"link_{tag}/", f"chain_{tag}/", f"abs_{tag}/",
                  f"link_{tag}/inner/", f"link_{tag}/inner/../", "././", "//"]
    # Avoid querying the host root: repeated slashes remain inside the private tree.
    base_paths[-1] = "./" + f"target_{tag}//"
    if dirs:
        chosen = rng.choice(dirs)
        base_paths += [quote(chosen) + "/", quote(chosen[:max(1, len(chosen)//2)]),
                       '"' + chosen.replace('\\', '\\\\').replace('"', '\\"').replace('$', '\\$') + '/"']
    rng.shuffle(base_paths)
    # Always cover the main target path plus varied relative/prefix/quoted forms.
    complete("cd ./")
    for path in base_paths[:rng.randrange(8, 15)]:
        complete("cd " + path)
    for name in ("cat", "ls", "pushd", "rmdir"):
        complete(name + " " + rng.choice(["./", "./l", "./.h", f"link_{tag}/", "./sp"]))

    # All CDPATH spellings and current-directory state derive from the case RNG.
    paths = rng.choice([
        [], ["."], [str(root / "searchA"), str(root / "searchB"), "."],
        ["searchA", "searchB"], ["", "searchB", "searchA"],
        [str(root / "searchB"), str(root / "searchA")],
    ])
    commands.append("set -g CDPATH " + " ".join(quote(p) for p in paths))
    branch_suffix = rng.choice(["A", "B"])
    for path in ["proj", f"project{branch_suffix}_{tag}/",
                 f"project{branch_suffix}_{tag}/l", "via", "./"]:
        complete("cd " + path, "cdpath")
    commands.append("set -e CDPATH")
    commands.append("builtin cd " + quote(f"link_{tag}/inner"))
    complete("cd ../", "cwd-logical-parent")
    complete("cd ../s", "cwd-logical-prefix")
    commands.append("builtin cd " + quote(str(root)))

    patterns = ["*", "*/", "./*/", ".*/", "l*/", "*/*/", "**/", "**/deep*",
                "no_such_match_*", "./.hidden*", "./*txt"]
    for pattern in rng.sample(patterns, rng.randrange(4, 8)):
        observe(pattern, "glob:" + pattern, glob=True)

    # Observe identical queries before and after ordinary mutations in one process.
    changed = "mutable_" + tag
    commands.append("command mkdir -- " + quote(changed))
    complete("cd ./mut", "state-directory")
    commands.append("command rmdir -- " + quote(changed))
    commands.append("printf 'x' > " + quote(changed))
    complete("cd ./mut", "state-file")
    commands.append("command rm -- " + quote(changed))
    commands.append("command ln -s -- " + quote(f"target_{tag}") + " " + quote(changed))
    complete("cd ./mut", "state-dirlink")
    commands.append("command rm -- " + quote(changed))
    commands.append("command ln -s -- " + quote(f"target_{tag}/targetfile") + " " + quote(changed))
    complete("cd ./mut", "state-filelink")
    commands.append("exit 0")
    return "\n".join(commands), operations


def canonicalize(output, errors, root, operations, returncode):
    observations = []
    active = None
    records = []
    for line in output.split(b"\n"):
        if line.startswith(b"\x1eO:"):
            if active is not None:
                raise RuntimeError("missing status frame")
            active = int(line[3:])
            records = []
        elif line.startswith(b"\x1eS:"):
            if active is None:
                raise RuntimeError("unexpected status frame")
            normalized = [r.replace(os.fsencode(root), b"<TREE>") for r in records]
            if not operations[active].startswith("glob:"):
                normalized.sort()
            observations.append([operations[active], int(line[3:]),
                                 [r.hex() for r in normalized]])
            active = None
        elif active is not None:
            records.append(line)
        elif line:
            raise RuntimeError("unframed stdout")
    if active is not None or len(observations) != len(operations):
        raise RuntimeError("incomplete observation sequence")
    return [returncode, observations, bool(errors)]


def run_case(seed, index, dump=False):
    rng = random.Random(f"fish-contract-v1:{seed}:{index}")
    root = None
    child = None
    limit = float(os.environ.get("CPB_CASE_TIMEOUT_S", "30"))
    started = time.monotonic()
    signal.setitimer(signal.ITIMER_REAL, limit)
    try:
        # Deterministic basename keeps ../ paths deterministic; randomized parent isolates runs.
        parent = Path(tempfile.mkdtemp(prefix="cpbfuzz-fish-"))
        root = parent / ("case_" + hashlib.sha256(f"{seed}:{index}".encode()).hexdigest()[:12])
        root.mkdir()
        tag, dirs = prepare(root, rng)
        script, operations = make_script(root, rng, tag, dirs)
        env = dict(os.environ, LC_ALL="C.UTF-8", XDG_CONFIG_HOME=str(parent / "config"),
                   XDG_DATA_HOME=str(parent / "data"), XDG_CACHE_HOME=str(parent / "cache"))

        def child_limits():
            resource.setrlimit(resource.RLIMIT_AS, (1024**3, 1024**3))
            resource.setrlimit(resource.RLIMIT_STACK, (64 * 1024**2, 64 * 1024**2))

        child = subprocess.Popen([os.environ.get("FISH", "/work/repo/build/fish"),
                                  "--no-config", "-c", script], cwd=root, env=env,
                                 stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                                 start_new_session=True, preexec_fn=child_limits)
        output, errors = child.communicate(timeout=max(0.001, limit - (time.monotonic() - started)))
        if child.returncode < 0:
            st = "resource" if child.returncode == -signal.SIGKILL else "crash"
            value = ["signal", -child.returncode]
        elif b"bad_alloc" in errors or b"Out of memory" in errors:
            st, value = "resource", ["memory"]
        else:
            st = "ok"
            value = canonicalize(output, errors, root, operations, child.returncode)
    except (CaseTimeout, subprocess.TimeoutExpired):
        st, value = "timeout", ["timeout"]
    except (MemoryError, RecursionError) as err:
        st, value = "resource", [type(err).__name__]
    except Exception as err:
        st, value = "uncaught", [type(err).__name__]
    finally:
        signal.setitimer(signal.ITIMER_REAL, 0)
        if child is not None and child.poll() is None:
            os.killpg(child.pid, signal.SIGKILL)
            child.wait()
        if root is not None:
            shutil.rmtree(root.parent, ignore_errors=True)
    canonical = json.dumps(value, separators=(",", ":"), ensure_ascii=True).encode()
    result = {"i": index, "st": st, "h": hashlib.sha256(canonical).hexdigest()[:16]}
    if dump:
        result["observations"] = value
        if 'script' in locals():
            result["script"] = script.replace(str(root), "<TREE>")
    return result


if __name__ == "__main__":
    signal.signal(signal.SIGALRM, on_timeout)
    seed = int(os.environ.get("CPB_SEED", "1"))
    for index in range(int(sys.argv[1]), int(sys.argv[2])):
        print(json.dumps(run_case(seed, index, "--dump" in sys.argv[3:]),
                         separators=(",", ":")), flush=True)
