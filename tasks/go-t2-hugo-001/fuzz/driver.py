#!/usr/bin/env python3
"""Differential full-build cases derived from CONTRACT.md, using only Hugo's CLI.

No expected values are stored. Each case is generated from (CPB_SEED, i) and
hashed from all files of every full build in that case. The supervising process
bounds the complete case, including its build descendants, by the case timeout.
"""
import hashlib
import json
import os
from pathlib import Path
import random
import signal
import struct
import subprocess
import sys
import tempfile


class CaseDeadline(Exception):
    pass


class HugoBuildError(Exception):
    pass


class HugoResourceError(Exception):
    pass


class HugoCrash(Exception):
    pass


def seed_rng(i):
    value = f"{int(os.environ.get('CPB_SEED', '1'))}/{i}".encode()
    return random.Random(int.from_bytes(hashlib.sha256(value).digest(), 'big'))


def write(path, data):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(data, encoding='utf-8')


def matter(meta, fmt, body=''):
    # All emitted values are scalar strings/bools/ints or arrays of strings.
    if fmt == 'json':
        return json.dumps(meta, ensure_ascii=False) + '\n\n' + body + '\n'
    delim = '+++' if fmt == 'toml' else '---'
    sep = ' = ' if fmt == 'toml' else ': '
    entries = [key + sep + json.dumps(val, ensure_ascii=False) for key, val in meta.items()]
    return delim + '\n' + '\n'.join(entries) + '\n' + delim + '\n\n' + body + '\n'


def hash_tree(h, root):
    paths = sorted(p for p in root.rglob('*') if p.is_file())
    h.update(struct.pack('>Q', len(paths)))
    for path in paths:
        rel = path.relative_to(root).as_posix().encode('utf-8')
        data = path.read_bytes()
        h.update(struct.pack('>Q', len(rel)))
        h.update(rel)
        h.update(struct.pack('>Q', len(data)))
        h.update(data)


def templates(site, taxonomies, pager, list_terms, order):
    # Retain GetTerms order. Template map ranges have sorted basic-type keys.
    emit = '''<span class="page">{{ .Kind }}|{{ .Title }}|{{ .LinkTitle }}|{{ .RelPermalink }}|{{ .Date.Format "2006-01-02T15:04:05Z07:00" }}|{{ .Weight }}</span>'''
    calls = []
    for name in taxonomies:
        calls.append('<div class="' + name + '">{{ range .GetTerms "' + name + '" }}' + emit + '{{ end }}</div>')
    terms = ''.join(calls)
    # Interleave one repeated taxonomy call with the others.
    if taxonomies:
        terms += '<aside>{{ range .GetTerms "' + taxonomies[0] + '" }}' + emit + '{{ end }}</aside>'
    shared = '{{ .Content }}' + terms
    single = '''{{ define "main" }}<article>''' + emit + shared + '''{{ with .PrevInSection }}<a class="prev" href="{{ .RelPermalink }}">{{ .Title }}</a>{{ end }}{{ with .NextInSection }}<a class="next" href="{{ .RelPermalink }}">{{ .Title }}</a>{{ end }}</article>{{ end }}'''
    listing = '''{{ define "main" }}''' + emit + shared + '{{ $pager := .Paginate .Pages' + order + ' ' + str(pager) + ' }}<ol>{{ range $pager.Pages }}<li>' + emit + (terms if list_terms else '') + '</li>{{ end }}</ol>{{ template "_internal/pagination.html" . }}{{ end }}'
    # Both documented taxonomy orders are observed, including each weighted page.
    termlist = '''{{ define "main" }}''' + emit + shared
    termlist += '{{ range .Data.Terms.Alphabetical }}<section>{{ .Term }}|{{ .Count }}|{{ .Page.Title }}|{{ .Page.RelPermalink }}{{ range .Pages }}' + emit + '{{ end }}</section>{{ end }}'
    termlist += '{{ range .Data.Terms.ByCount }}<div>{{ .Term }}|{{ .Count }}{{ range .Pages }}' + emit + '{{ end }}</div>{{ end }}{{ end }}'
    for name, data in {
        'baseof.html': '<!doctype html><html><head><title>{{ .Title }} | {{ site.Title }}</title></head><body>{{ block "main" . }}{{ end }}</body></html>\n',
        'single.html': single,
        'list.html': listing,
        'terms.html': termlist,
    }.items():
        write(site / 'layouts' / '_default' / name, data)


def build_case(i, root):
    r = seed_rng(i)
    # A stratified distribution exercises tiny, ordinary and large taxonomy sites.
    profile = i % 24
    if profile == 23:
        n = r.choice([4000, 6000, 10000, 16000])
    elif profile in (7, 15):
        n = r.randint(350, 1100)
    elif profile in (0, 1, 2, 3):
        n = r.choice([0, 1, 2, 3, 8])
    else:
        n = r.randint(12, 160)
    sections = r.randint(1, 8)
    namesets = [
        [('tag', 'tags'), ('category', 'categories')],
        [('tag', 'tags'), ('category', 'categories'), ('series', 'series')],
        [('author', 'authors'), ('genre', 'genres')],
        [('tag', 'tags'), ('topic', 'topics'), ('collection', 'collections')],
    ]
    taxes = r.choice(namesets)
    plurals = [plural for _, plural in taxes]
    fmt = r.choice(['yaml', 'toml', 'json'])
    langs = ['en', 'fr'] if r.randrange(5) == 0 and n < 1500 else ['en']
    nested = r.choice([False, True])
    pager = r.choice([1, 3, 7, 10, 20, 31]) if n < 1500 else r.choice([10, 20, 31])
    termcount = r.choice([1, 2, 5, 12, 37, 60, 200, 1500])
    # Large regimes use lightweight markup, retaining repeated GetTerms calls.
    termcount = min(termcount, max(1, 2 * n + 5))
    disabled = ['RSS', 'sitemap', 'robotsTXT', '404']
    kindmode = r.randrange(6)
    if kindmode == 0:
        disabled += ['taxonomy']
    elif kindmode == 1:
        disabled += ['taxonomy', 'term']
    prefix = '/docs/' if r.randrange(2) else '/'
    cfg = {
        'baseURL': 'https://example.org' + prefix,
        'title': 'Fuzz site ' + str(r.getrandbits(62)),
        'disableKinds': disabled,
        'taxonomies': dict(taxes),
        'defaultContentLanguage': 'en',
        'defaultContentLanguageInSubdir': len(langs) == 2 and bool(r.randrange(2)),
    }
    if len(langs) == 2:
        cfg['languages'] = {lang: {'contentDir': 'content/' + lang, 'weight': j + 1, 'title': 'Site ' + lang} for j, lang in enumerate(langs)}
    site = root / 'site'
    write(site / 'hugo.json', json.dumps(cfg, ensure_ascii=False))
    templates(site, plurals, pager, bool(r.randrange(2)), r.choice(['', '.ByTitle', '.ByWeight']))
    spellings = ['plain', 'Café', 'North & West', 'Web Tools', '日本語', 'naïve', 'alpha-beta', 'a.b']
    pools = {tax: [f't{j:04d}-' + r.choice(spellings) for j in range(termcount)] for tax in plurals}
    postfiles = []
    local_counts = {}
    sectionfiles = []
    termfiles = []
    for lang in langs:
        content = site / 'content' / lang if len(langs) == 2 else site / 'content'
        home_meta = {'title': 'Home ' + lang, 'date': '2020-01-01T12:00:00Z'}
        if r.randrange(3) == 0:
            home_meta[plurals[0]] = r.sample(pools[plurals[0]], min(2, termcount))
        write(content / '_index.md', matter(home_meta, fmt, '# Home\n\nSeeded home content.'))
        for s in range(sections):
            sd = content / f'section{s}'
            sm = {'title': f'Section {s} {lang}', 'weight': r.randint(-3, 10), 'date': '2020-01-02T12:00:00Z'}
            if r.randrange(3) == 0:
                sm[plurals[0]] = r.sample(pools[plurals[0]], min(3, termcount))
            path = sd / '_index.md'
            write(path, matter(sm, fmt, 'Section **body**.'))
            sectionfiles.append((path, sm))
            if nested:
                for sub in range(2):
                    write(sd / f'sub{sub}' / '_index.md', matter({'title': f'Subsection {s}-{sub}', 'date': '2020-01-02T12:00:00Z'}, fmt))
        # Explicit term metadata is independent from each assignment's ordering.
        for tax in plurals:
            for j in r.sample(range(termcount), min(termcount, r.randint(0, 5))):
                term = pools[tax][j]
                # ASCII index as prefix keeps all normalized term paths distinct.
                path = content / tax / term / '_index.md'
                meta = {'title': f'Term {j} {lang}', 'linkTitle': f'Link {lang} {j}', 'weight': r.randint(-5, 7), 'date': '2019-12-20T00:00:00Z'}
                write(path, matter(meta, fmt, 'Term **metadata** and [link](https://example.org/).'))
                termfiles.append((path, meta))
        for j in range(n):
            s = r.randrange(sections)
            parent = content / f'section{s}'
            if nested and r.randrange(2):
                parent /= f'sub{r.randrange(2)}'
            # Root-level and nested pages, file-backed pages and leaf bundles.
            if r.randrange(25) == 0:
                parent = content
            # Reuse local basenames in different sections, as in the documented
            # sections/page-bundles examples; each full source path stays unique.
            local = local_counts.get(parent, 0)
            local_counts[parent] = local + 1
            # Root-level pages get their own stem so no page path is a suffix of another (CONTRACT out-of-contract 5).
            stem = (f'r{local:05d}' if parent == content else f'p{local:05d}')
            path = parent / (stem + '/index.md' if r.randrange(7) == 0 else stem + '.md')
            meta = {
                'title': f'Post {j} {lang} {r.getrandbits(24):06x}',
                'date': f'2020-{1+r.randrange(12):02d}-{1+r.randrange(28):02d}T12:00:00Z',
                'weight': r.choice([0, 0, 0, -5, 1, 2, 9, 20]),
            }
            if r.randrange(4) == 0:
                meta['linkTitle'] = f'Brief {j} {lang}'
            if r.randrange(9) == 0:
                meta['slug'] = f'entry-{j}-{r.getrandbits(16):04x}'
            for tax in plurals:
                mode = r.randrange(8)
                if mode == 0:
                    continue
                count = min(termcount, r.randint(0, 9))
                values = r.sample(pools[tax], count)
                meta[tax] = values[0] if mode == 1 and count == 1 else values
                if r.randrange(3) == 0:
                    meta[tax + '_weight'] = r.choice([-7, 0, 1, 3, 9])
            words = ' '.join(r.choice(['river', 'tree', '*italic*', '**bold**', '`code`', 'café', '日本語']) for _ in range(r.randint(5, 60)))
            body = f'## Heading {j}\n\n{words}\n\n- first\n- second\n'
            write(path, matter(meta, fmt, body))
            postfiles.append((path, meta, body))
    h = hashlib.sha256(b'Hugo full build case v1\0')

    def build(step):
        dst = root / f'public{step}'
        cmd = [os.environ.get('HUGO', '/work/hugo'), '--quiet', '--source', str(site), '--destination', str(dst), '--cacheDir', str(root / f'cache{step}'), '--noBuildLock']
        result = subprocess.run(cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        if result.returncode:
            diagnostic = result.stderr.decode('utf-8', errors='replace')
            print(diagnostic[-3000:], file=sys.stderr)
            if b'out of memory' in result.stderr or b'stack overflow' in result.stderr or result.returncode == -signal.SIGKILL:
                raise HugoResourceError()
            if result.returncode < 0 or b'panic:' in result.stderr or b'fatal error:' in result.stderr:
                raise HugoCrash()
            raise HugoBuildError()
        h.update(struct.pack('>Q', step))
        h.update(b'ok\0')
        hash_tree(h, dst)

    build(0)
    # Multiple fresh full builds after valid edits, avoiding stale destination files.
    if n < 1500 and r.randrange(3) == 0:
        for path, meta, body in r.sample(postfiles, min(len(postfiles), 1 + r.randrange(8))):
            meta = dict(meta)
            for tax in plurals:
                meta[tax] = r.sample(pools[tax], min(termcount, 1 + r.randrange(6)))
            meta['title'] += ' revised'
            write(path, matter(meta, fmt, body + '\nA changed paragraph.'))
        for path, meta in r.sample(termfiles, min(len(termfiles), r.randrange(4))):
            meta = dict(meta)
            meta['linkTitle'] += ' updated'
            write(path, matter(meta, fmt, 'Updated term body.'))
        for path, meta in r.sample(sectionfiles, min(len(sectionfiles), r.randrange(3))):
            meta = dict(meta)
            meta[plurals[-1]] = r.sample(pools[plurals[-1]], min(2, termcount))
            write(path, matter(meta, fmt, 'Updated section.'))
        if postfiles and r.randrange(2):
            r.choice(postfiles)[0].unlink()
        content = site / 'content' / langs[0] if len(langs) == 2 else site / 'content'
        write(content / 'new-post.md', matter({'title': 'New post', 'date': '2020-02-10T00:00:00Z', plurals[0]: r.sample(pools[plurals[0]], min(3, termcount))}, fmt, 'A newly added **post**.'))
        build(1)
    return h.hexdigest()[:16]


def result(i, st, payload):
    return {'i': i, 'st': st, 'h': hashlib.sha256(payload.encode()).hexdigest()[:16]}


def worker(i, root):
    def expire(_signum, _frame):
        raise CaseDeadline()
    signal.signal(signal.SIGALRM, expire)
    signal.setitimer(signal.ITIMER_REAL, float(os.environ.get('CPB_CASE_TIMEOUT_S', '30')))
    try:
        return {'i': i, 'st': 'ok', 'h': build_case(i, Path(root))}
    except CaseDeadline as exc:
        return result(i, 'timeout', type(exc).__name__)
    except MemoryError as exc:
        return result(i, 'resource', type(exc).__name__)
    except HugoResourceError as exc:
        return result(i, 'resource', type(exc).__name__)
    except HugoCrash as exc:
        return result(i, 'crash', type(exc).__name__)
    except Exception as exc:
        print(f'{type(exc).__name__}: {exc}', file=sys.stderr)
        return result(i, 'uncaught', type(exc).__name__)
    finally:
        signal.setitimer(signal.ITIMER_REAL, 0)


def supervise(i):
    with tempfile.TemporaryDirectory(prefix='cpbfuzz_hugo_') as root:
        cmd = [sys.executable, __file__, '--case', str(i), root]
        proc = subprocess.Popen(cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE, start_new_session=True)
        try:
            stdout, stderr = proc.communicate(timeout=2 + float(os.environ.get('CPB_CASE_TIMEOUT_S', '30')))
        except subprocess.TimeoutExpired:
            try:
                os.killpg(proc.pid, signal.SIGKILL)
            except ProcessLookupError:
                pass
            proc.communicate()
            return result(i, 'timeout', 'CaseTimeout')
        if os.environ.get('FUZZ_DIAGNOSTICS') == '1' and stderr:
            sys.stderr.buffer.write(stderr)
        if proc.returncode:
            st = 'resource' if proc.returncode == -signal.SIGKILL or b'out of memory' in stderr or b'stack overflow' in stderr else 'crash'
            return result(i, st, f'WorkerExit:{proc.returncode}')
        try:
            rec = json.loads(stdout)
            assert rec['i'] == i and rec['st'] in ('ok', 'uncaught', 'timeout', 'resource', 'crash')
            return rec
        except Exception as exc:
            return result(i, 'crash', type(exc).__name__)


def main():
    if hasattr(os, 'sched_getaffinity'):
        allowed = os.sched_getaffinity(0)
        os.sched_setaffinity(0, {min(allowed)})
    if sys.argv[1] == '--case':
        rec = worker(int(sys.argv[2]), sys.argv[3])
        print(json.dumps(rec, separators=(',', ':')), flush=True)
        return
    for i in range(int(sys.argv[1]), int(sys.argv[2])):
        print(json.dumps(supervise(i), separators=(',', ':')), flush=True)


if __name__ == '__main__':
    main()
