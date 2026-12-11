#!/usr/bin/env python3
"""Public CLI/string-serialization contract fuzz; no expected outputs or oracle.

Each case is independent of chunk boundaries, earlier cases and process state.
Python generates only valid JSON/UTF-8 and finite, modest numeric values.
"""
import hashlib
import json
import os
import random
import signal
import struct
import subprocess
import sys
import time

JQ = '/work/repo/jq'
SEED = int(os.environ.get('CPB_SEED', '1'))
LIMIT = float(os.environ.get('CPB_CASE_TIMEOUT_S', '30'))
CONTROLS = ''.join(map(chr, range(32))) + chr(127)
EDGES = [0x7f, 0x80, 0x7ff, 0x800, 0xd7ff, 0xe000, 0xffff,
         0x10000, 0x10ffff, 0x2028, 0x2029, 0xfeff, 0xfffd]
ALPHABETS = ['abcdefghijklmnopqrstuvwxyz ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789.,:/_-',
             '日本語ひらがなカタカナéèüñß€—😀🚀',
             '"\\/' + CONTROLS,
             ''.join(chr(x) for x in EDGES)]


class CaseTimeout(Exception):
    pass


class ProcessCrash(Exception):
    pass


class ProcessResource(Exception):
    pass


class UnexpectedJqExit(Exception):
    pass


def alarm(_signum, _frame):
    raise CaseTimeout()


def scalar(r):
    # Uniform valid Unicode scalars, excluding surrogate code points.
    n = r.randrange(0x110000 - 0x800)
    return chr(n if n < 0xd800 else n + 0x800)


def text(r, n=None, profile=None):
    if n is None:
        n = r.choice([0, 1, 2, 3, 7, 15, 16, 17, 31, 32, 33,
                      63, 64, 65, 127, 255, 256, 1023, r.randrange(4097)])
    if profile is None:
        profile = r.randrange(6)
    if n == 0:
        return ''
    alphabet = ALPHABETS[min(profile, 3)]
    if profile == 4:
        # Mostly ordinary text with sporadic escapes/multi-byte characters.
        alphabet = ALPHABETS[0] * 16 + ''.join(ALPHABETS[1:])
    if profile == 5:
        chunk = ''.join(scalar(r) for _ in range(min(n, 2048)))
    else:
        chunk = ''.join(r.choices(alphabet, k=min(n, 4096)))
    # Large strings retain independently seeded prefixes, suffixes and content.
    return (chunk * ((n + len(chunk) - 1) // len(chunk)))[:n]


def value(r, depth=0):
    kind = r.randrange(6 if depth >= 4 else 9)
    if kind == 0:
        return None
    if kind == 1:
        return bool(r.randrange(2))
    if kind == 2:
        return r.choice([0, -1, 1, -(2**53)+1, 2**53-1,
                         r.randrange(-10**12, 10**12)])
    if kind == 3:
        return r.choice([-0.0, 0.125, 1e-20, -1e20, r.uniform(-1e8, 1e8)])
    if kind < 6:
        return text(r)
    if kind == 6:
        return [value(r, depth + 1) for _ in range(r.randrange(7))]
    obj = {}
    for k in range(r.randrange(7)):
        obj[str(k) + text(r, r.randrange(25))] = value(r, depth + 1)
    return obj


def encode(v, r):
    # Equivalent JSON lexical spellings, including literal UTF-8 vs escapes.
    return json.dumps(v, ensure_ascii=bool(r.randrange(2)), allow_nan=False,
                      separators=r.choice([(',', ':'), (', ', ': ')] )).encode('utf-8')


def make_values(r, i):
    if i % 64 == 0:
        # Approximately 18-22 MB JSON, including many distinct long fields.
        target = r.randrange(18000000, 22000001)
        profile = r.choice([0, 1, 4, 5])
        example = text(r, 4096, profile)
        width = len(json.dumps(example, ensure_ascii=False).encode('utf-8')) - 2
        n = max(1, int(target * 4096 / width / 48))
        records = [{'id': k, text(r, 12, 4): text(r, n, profile),
                    'tags': [text(r, 9), value(r, 4)]} for k in range(48)]
        return [records], True
    if i % 16 == 1:
        return [[{'id': k, 'body': text(r, r.randrange(2000, 8001), 4),
                  'name': text(r, 15)} for k in range(r.randrange(32, 97))]], False
    vals = [value(r) for _ in range(r.randrange(1, 9))]
    if i % 8 == 2:
        # Complete ASCII/control alphabet and Unicode boundaries, perturbed in
        # order, runs and surrounding data; not precomputed expected text.
        points = list(range(128)) + EDGES + [ord(scalar(r)) for _ in range(32)]
        r.shuffle(points)
        vals.append([text(r, r.randrange(20), 0) + chr(p)
                     + text(r, r.randrange(20), 0) for p in points])
    return vals, False


def formatting(r):
    out = []
    if r.randrange(2):
        out.append(r.choice(['-c', '--compact-output']))
    if r.randrange(2):
        out.append(r.choice(['-a', '--ascii-output']))
    if r.randrange(2):
        out.append(r.choice(['-S', '--sort-keys']))
    if r.randrange(3) == 0:
        out.append(r.choice(['-C', '--color-output', '-M', '--monochrome-output']))
    indent = r.randrange(11)
    if indent < 8:
        out += ['--indent', str(indent)]
    elif indent == 8:
        out.append('--tab')
    if r.randrange(4) == 0:
        out.append('--unbuffered')
    if r.randrange(4) == 0:
        out.append('--binary')
    return out


def run_case(i):
    r = random.Random(int.from_bytes(hashlib.sha256(
        (str(SEED) + ':' + str(i)).encode('ascii')).digest(), 'big'))
    deadline = time.monotonic() + LIMIT
    vals, large = make_values(r, i)
    env = dict(os.environ, LC_ALL='C')
    env.pop('JQ_COLORS', None)
    env.pop('NO_COLOR', None)
    if r.randrange(2):
        env['NO_COLOR'] = '1'
    if r.randrange(3) == 0:
        env['JQ_COLORS'] = ':'.join('%d;%d' % (r.choice([1, 2, 4, 5, 7, 8]), r.randrange(30, 38)) for _ in range(8))
    digest = hashlib.sha256()

    def frame(b):
        digest.update(struct.pack('>Q', len(b)))
        digest.update(b)

    def call(args, data, raw0=False, allowed=(0,)):
        remaining = deadline - time.monotonic()
        if remaining <= 0:
            raise CaseTimeout()
        p = subprocess.run([JQ] + args, input=data, stdout=subprocess.PIPE,
                           stderr=subprocess.PIPE, env=env, timeout=remaining)
        if p.returncode and any(marker in p.stderr.lower() for marker in
                                (b'out of memory', b'cannot allocate memory',
                                 b'stack overflow', b'stack exhausted')):
            raise ProcessResource()
        if p.returncode < 0:
            if p.returncode == -signal.SIGKILL:
                raise ProcessResource()
            raise ProcessCrash()
        if not raw0 and p.returncode not in allowed:
            raise UnexpectedJqExit()
        # --raw-output0 documents a nonzero status for embedded NUL, but not
        # its particular number or the diagnostic's spelling.
        status = ('nonzero' if p.returncode else 'zero') if raw0 else str(p.returncode)
        frame(status.encode('ascii'))
        frame(p.stdout)

    # The same stream exercises different value types and changing strings
    # within a jq process. All lexical forms are valid JSON.
    raw = b'\n'.join(encode(v, r) for v in vals) + b'\n'
    call(formatting(r) + ['.'], raw)
    # Force the other string sink, then materialize strings through raw output.
    filt = r.choice(['tojson', 'tostring', '@json', 'tojson|fromjson|tojson',
                     '"prefix=\\(.)/suffix"'])
    call(formatting(r) + [r.choice(['-r', '-j']), filt], raw)
    if large:
        return digest.hexdigest()[:16]

    mode = i % 12
    if mode == 0:
        call(formatting(r) + ['--seq', '.'],
             b''.join(b'\x1e' + encode(v, r) + b'\n' for v in vals))
    elif mode == 1:
        call(formatting(r) + [r.choice(['--stream', '--stream-errors']), '.'], raw)
    elif mode == 2:
        call(formatting(r) + ['--slurp', '.'], raw)
    elif mode == 3:
        data = ('\n'.join(text(r, r.randrange(2048)) for _ in range(5))).encode('utf-8')
        call(formatting(r) + ['-R', '.'], data)
        call(formatting(r) + ['-R', '-s', 'tojson'], data)
    elif mode == 4:
        # JSON argument values are small enough for the OS argument vector.
        v = json.dumps(value(r, 4), ensure_ascii=True)
        call(formatting(r) + ['-n', '--arg', 'text', text(r, 32).replace('\0', ''),
                              '--argjson', 'value', v, '[$text,$value]'], b'')
    elif mode == 5:
        call(formatting(r) + ['--raw-output0', '.'], raw, raw0=True)
        # Dedicated documented rejection; no diagnostic text in the digest.
        call(['--raw-output0', '.'], encode(text(r, 5) + '\0' + text(r, 5), r), raw0=True)
    elif mode == 6:
        call(formatting(r) + ['-e', '.'], raw, allowed=(0, 1, 4))
        call(['-e', 'empty'], raw, allowed=(4,))
    elif mode == 7:
        call(formatting(r) + ['-r', '.[]|tojson'], encode(vals, r))
    elif mode == 8:
        call(formatting(r) + ['-j', '.[]|tostring'], encode(vals, r))
    elif mode == 9:
        call(formatting(r) + ['-r', '.[]|@json'], encode(vals, r))
    elif mode == 10:
        call(formatting(r) + ['-c', 'tojson|fromjson'], raw)
    else:
        call(['-n', '-c', '--args', '$ARGS.positional', '--',
              text(r, 32).replace('\0', ''), text(r, 32).replace('\0', '')], b'')
    return digest.hexdigest()[:16]


def main():
    signal.signal(signal.SIGALRM, alarm)
    for i in range(int(sys.argv[1]), int(sys.argv[2])):
        status = 'ok'
        signal.setitimer(signal.ITIMER_REAL, LIMIT)
        try:
            h = run_case(i)
        except (CaseTimeout, subprocess.TimeoutExpired) as e:
            status = 'timeout'
            h = hashlib.sha256(type(e).__name__.encode()).hexdigest()[:16]
        except (MemoryError, RecursionError, ProcessResource) as e:
            status = 'resource'
            h = hashlib.sha256(type(e).__name__.encode()).hexdigest()[:16]
        except ProcessCrash as e:
            status = 'crash'
            h = hashlib.sha256(type(e).__name__.encode()).hexdigest()[:16]
        except Exception as e:
            status = 'uncaught'
            h = hashlib.sha256(type(e).__name__.encode()).hexdigest()[:16]
        finally:
            signal.setitimer(signal.ITIMER_REAL, 0)
        print(json.dumps({'i': i, 'st': status, 'h': h}, separators=(',', ':')), flush=True)


if __name__ == '__main__':
    main()
