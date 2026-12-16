'use strict';
// Inputs depend only on (CPB_SEED, case index). The parent watchdog can interrupt
// synchronous library calls, hung callbacks, and serialization in the worker.
const crypto = require('crypto');
const {Worker, isMainThread, parentPort} = require('worker_threads');
const hash = value => crypto.createHash('sha256').update(value).digest('hex').slice(0, 16);
function canonical(x) {
  if (x === undefined) return ['undefined'];
  if (x === null) return ['null'];
  if (Array.isArray(x)) return ['array', x.map(canonical)];
  if (typeof x === 'object') return ['object', Object.keys(x).sort().map(k => [k, canonical(x[k])])];
  return [typeof x, x];
}
const encode = x => JSON.stringify(canonical(x));
function generator(i) {
  const bytes = crypto.createHash('sha256').update((process.env.CPB_SEED || '1') + ':' + i).digest();
  let state = bytes.readUInt32LE(0);
  const r = () => {
    state = state + 0x6D2B79F5 | 0;
    let t = Math.imul(state ^ state >>> 15, 1 | state);
    t = t + Math.imul(t ^ t >>> 7, 61 | t) ^ t;
    return ((t ^ t >>> 14) >>> 0) / 4294967296;
  };
  return {r, int: n => Math.floor(r() * n), pick: a => a[Math.floor(r() * a.length)], chance: p => r() < p};
}
const WORDS = ['alpha', 'beta', 'gamma', 'delta', 'red', 'blue', 'node', 'value', 'return', 'école',
  'ångström', '中文', '😀', 'A', 'a', 'foo_bar', '123', '<tag>', '&', '"q"', '!', '?'];
function word(g) { return g.pick(WORDS) + (g.chance(0.2) ? g.int(100) : ''); }
function line(g) {
  return g.pick(['', ' ', '  ', '\t']) + Array.from({length: g.int(7)}, () => word(g)).join(g.pick([' ', '  ', '\t'])) + g.pick(['', ' ', '\t']);
}
function edits(g, a, n, item) {
  const b = a.slice();
  for (let e = 0; e < n; e++) {
    const op = g.int(5), p = g.int(b.length + 1);
    if (op === 0 || b.length === 0) b.splice(p, 0, item());
    else if (op === 1) b.splice(Math.min(p, b.length - 1), 1 + g.int(3));
    else if (op === 2) b[Math.min(p, b.length - 1)] = item();
    else if (op === 3) {
      const old = b.splice(g.int(b.length), 1)[0];
      b.splice(g.int(b.length + 1), 0, old);
    } else b.splice(p, 0, item(), item());
  }
  return b;
}
function pair(g, kind, large = false) {
  const n = large ? 4800 + g.int(2401) : g.int(g.chance(0.5) ? 8 : 55);
  const pool = Array.from({length: 2 + g.int(large ? 50 : 10)}, () => line(g));
  const item = () => large ? line(g) + ' ' + g.int(1000000) : g.pick(pool);
  const a = Array.from({length: n}, item);
  const b = edits(g, a, large ? 500 + g.int(801) : g.int(18), item);
  const nl = g.pick(['\n', '\n', '\r\n']);
  let A, B;
  if (kind === 'diffSentences') {
    const join = xs => xs.map(x => x + g.pick(['.', '!', '?']) + g.pick([' ', '\n', '  '])).join('');
    A = join(a); B = join(b);
  } else if (kind === 'diffCss') {
    const join = xs => xs.map(x => '.' + x.replace(/\s+/g, '_') + '{color:' + g.pick(['red', 'blue', 'inherit']) + '; margin:0;}').join('\n');
    A = join(a); B = join(b);
  } else {
    A = a.join(nl) + (g.chance(0.7) && a.length ? nl : '');
    B = b.join(nl) + (g.chance(0.7) && b.length ? nl : '');
  }
  if (!large) {
    const shape = g.int(12);
    if (shape === 0) B = A;
    if (shape === 1) A = '';
    if (shape === 2) B = '';
    if (shape === 3) B = A.toUpperCase();
    if (shape === 4) B = A.replace(/ /g, '  ');
    if (shape === 5) { A = g.pick(['aaa', 'abababa', '\n\n', ' x\n x', '😀aé\ud83d']); B = g.pick(['bbb', 'bababab', '\n', 'x\nx ', 'é😀a\ud83d']); }
  }
  // Corpus v2 contract-ambiguity exclusion (CONTRACT.md §5.5, G14):
  // Upstream docs do not specify [] vs [{value:'', count:0}] on ('', '').
  if (A === '' && B === '') B = 'a';
  return [A, B];
}
function jsonObject(g, depth = 0) {
  const obj = {};
  for (let k = 0, n = g.int(7); k < n; k++) {
    const key = g.pick(['alpha', 'beta', 'z', 'x', 'punct"', 'ü', 'node' + k]);
    switch (g.int(depth < 3 ? 8 : 5)) {
      case 0: obj[key] = g.int(100) - 50; break;
      case 1: obj[key] = word(g); break;
      case 2: obj[key] = g.chance(0.5); break;
      case 3: obj[key] = null; break;
      case 4: obj[key] = undefined; break;
      case 5: obj[key] = jsonObject(g, depth + 1); break;
      default: obj[key] = Array.from({length: g.int(6)}, () => depth < 2 ? jsonObject(g, depth + 1) : g.int(20));
    }
  }
  return obj;
}
const changeView = out => {
  if (out === undefined) return undefined;
  const v = out.map(c => [c.value, c.count, !!c.added, !!c.removed]);
  if (v.length === 1 && (v[0][0] === '' || (Array.isArray(v[0][0]) && v[0][0].length === 0)) && v[0][1] === 0 && !v[0][2] && !v[0][3]) return [];
  return v;
};
function patchView(p) {
  if (Array.isArray(p)) return p.map(patchView);
  if (p === undefined) return undefined;
  return {oldFileName: p.oldFileName, newFileName: p.newFileName, oldHeader: p.oldHeader, newHeader: p.newHeader,
    hunks: p.hunks.map(h => ({oldStart: h.oldStart, oldLines: h.oldLines, newStart: h.newStart, newLines: h.newLines, lines: h.lines}))};
}
function mergeView(p) {
  return {index: p.index, oldFileName: p.oldFileName, newFileName: p.newFileName,
    oldHeader: p.oldHeader, newHeader: p.newHeader, conflict: !!p.conflict,
    hunks: p.hunks.map(h => ({oldStart: h.oldStart, oldLines: h.oldLines,
      newStart: h.newStart, newLines: h.newLines, conflict: !!h.conflict, lines: h.lines}))};
}
const errorType = e => e && e.constructor ? e.constructor.name : typeof e;
async function runCase(D, i) {
  const g = generator(i), kind = i % 20, out = [];
  const cbDiff = (fn, a, b, opts, direct) => new Promise((resolve, reject) => {
    const callback = (err, result) => {
      try { if (err) reject(err); else resolve(changeView(result)); } catch (e) { reject(e); }
    };
    if (direct) D[fn](a, b, callback);
    else D[fn](a, b, Object.assign({}, opts, {callback}));
  });
  const diffCall = (fn, a, b, opts) => out.push([fn, changeView(D[fn](a, b, opts))]);
  if (kind < 7 || kind === 16) {
    const names = ['diffChars', 'diffWords', 'diffWordsWithSpace', 'diffLines', 'diffTrimmedLines', 'diffSentences', 'diffCss'];
    const fn = kind === 16 ? 'diffLines' : names[kind];
    const [a, b] = pair(g, fn);
    const opts = {};
    if (kind < 3) opts.ignoreCase = g.chance(0.5);
    if (fn === 'diffLines' || fn === 'diffTrimmedLines') {
      opts.ignoreWhitespace = g.chance(0.5);
      opts.newlineIsToken = g.chance(0.5);
      // Corpus v2 contract-ambiguity exclusion (CONTRACT.md §5.5, G13):
      // Upstream README.md:79 states ignoreWhitespace + newlineIsToken has undefined results.
      if (opts.ignoreWhitespace || fn === 'diffTrimmedLines') opts.newlineIsToken = false;
    }
    if (kind === 16 || g.chance(0.15)) opts.maxEditLength = 1 + g.int(35);
    if (kind === 16) {
      const instance = new D.Diff();
      out.push(['Diff-instance', changeView(instance.diff(a, b, {maxEditLength: opts.maxEditLength}))]);
      out.push(['Diff-instance-reuse', changeView(instance.diff(b, a, {}))]);
    }
    diffCall(fn, a, b, opts);
    diffCall(fn, b, a, {}); // Same singleton, new settings and direction.
    diffCall(fn, a, b, {});
    if (g.chance(0.35)) out.push(['callback-options', await cbDiff(fn, a, b, opts, false)]);
    if (g.chance(0.2)) out.push(['callback-function', await cbDiff(fn, a, b, {}, true)]);
    const c = D[fn](a, b);
    out.push(['xml', D.convertChangesToXML(c)], ['dmp', D.convertChangesToDMP(c)]);
  } else if (kind === 7 || kind === 8 || kind === 14) {
    const large = kind === 14, objects = kind === 8;
    const n = large ? 7200 + g.int(3601) : g.int(60);
    const domain = large ? 500 : 1 + g.int(9);
    const item = () => objects ? {id: g.int(domain), value: word(g)} : g.pick([g.int(domain), String(g.int(domain)), null, false, '']);
    const a = Array.from({length: n}, item);
    const b = edits(g, a, large ? 650 + g.int(301) : g.int(25), item);
    const opts = objects ? {comparator: (l, r) => l.id === r.id} : {};
    if (large) opts.comparator = (l, r) => typeof l === typeof r && (typeof l === 'number' ? l % 250 === r % 250 : l === r);
    else if (!objects && g.chance(0.5)) opts.comparator = (l, r) => String(l) === String(r);
    diffCall('diffArrays', a, b, opts);
    if (!large) {
      diffCall('diffArrays', b, a, {});
      out.push(['array-callback', await cbDiff('diffArrays', a, b, opts, false)]);
      diffCall('diffArrays', a, b, {maxEditLength: 1 + g.int(15)});
    }
  } else if (kind === 9 || kind === 17) {
    let a = jsonObject(g);
    let b = g.chance(0.5) ? jsonObject(g) : Object.fromEntries(Object.keys(a).reverse().map(k => [k, a[k]]));
    if (kind === 17 && g.chance(0.5)) { a = [a, jsonObject(g)]; b = [b, jsonObject(g)]; }
    const mode = g.int(4), opts = {};
    if (mode > 0) opts.undefinedReplacement = g.pick([null, 0, 'undefined-value']);
    if (mode > 1) opts.stringifyReplacer = (k, v) => typeof v === 'undefined' ? 'U' : typeof v === 'number' ? Math.floor(v / 3) : v;
    diffCall('diffJson', a, b, opts);
    diffCall('diffJson', b, a, {});
    out.push(['json-callback', await cbDiff('diffJson', a, b, opts, false)]);
    out.push(['canonicalize-a', D.canonicalize(a)], ['canonicalize-b', D.canonicalize(b)]);
    out.push(['canonicalize-replacer', D.canonicalize(a, null, null,
      (key, value) => key === 'beta' ? 'replacement' : value)]);
  } else if (kind === 12 || kind === 13) {
    if (kind === 12) {
      const [a, b] = pair(g, 'diffLines', true);
      diffCall('diffLines', a, b, {});
    } else {
      const a = Array.from({length: 5600 + g.int(2801)}, () => word(g));
      const b = edits(g, a, 450 + g.int(251), () => word(g));
      diffCall('diffWordsWithSpace', a.join(' '), b.join(' '), {});
    }
  } else {
    // Kinds 10/11/15/18/19 cover creation, parsing, applying and callback flow.
    const large = kind === 15;
    const [a, b] = pair(g, 'diffLines', large);
    const opts = g.chance(0.2) ? {} : {context: g.int(9)};
    if (kind === 11) {
      opts.ignoreWhitespace = g.chance(0.5);
      opts.newlineIsToken = g.chance(0.5);
      if (opts.ignoreWhitespace) opts.newlineIsToken = false;
    }
    const oldName = 'old_' + g.int(1000) + '.txt', newName = g.chance(0.3) ? oldName : 'new_' + g.int(1000) + '.txt';
    const oldHeader = g.chance(0.25) ? undefined : 'revision ' + g.int(1000);
    const newHeader = g.chance(0.25) ? undefined : 'revision ' + g.int(1000);
    const patch = D.createTwoFilesPatch(oldName, newName, a, b, oldHeader, newHeader, Object.assign({}, opts));
    const struct = D.structuredPatch(oldName, newName, a, b, oldHeader, newHeader, Object.assign({}, opts));
    out.push(['two', patch], ['structured', patchView(struct)]);
    if (!large) {
      out.push(['one', D.createPatch(oldName, a, b, oldHeader, newHeader, Object.assign({}, opts))]);
      const parsed = D.parsePatch(patch);
      out.push(['parsed', patchView(parsed)], ['applied-string', D.applyPatch(a, patch)], ['applied-struct', D.applyPatch(a, struct)], ['applied-parsed', D.applyPatch(a, parsed)]);
      // Valid generated patches may be applied to a related revision with documented fuzz settings.
      const shifted = 'prefix\n' + a.replace(/alpha/g, 'ALPHA');
      out.push(['apply-fuzz', D.applyPatch(shifted, patch, {fuzzFactor: g.int(3)})]);
      const compared = D.applyPatch(shifted, patch, {compareLine(n, line, op, content) {
        return typeof line === 'string' && line.trim().toLowerCase() === content.trim().toLowerCase();
      }});
      // The documented comparator controls equality; speculative fit probes are internal.
      out.push(['apply-compare', compared]);
      if (kind === 10 || kind === 18 || kind === 19) {
        const c = edits(g, a.split('\n'), 1 + g.int(9), () => line(g)).join('\n');
        const theirName = g.chance(0.5) ? newName : 'branch.txt';
        // Index headers make even zero-hunk/empty-base patches unambiguous to loadPatch.
        const mineIndexed = D.createPatch(oldName, a, b, oldHeader, newHeader, {context: 2});
        const theirsIndexed = D.createPatch(oldName, a, c, oldHeader, newHeader, {context: 2});
        out.push(['merge-strings', mergeView(D.merge(mineIndexed, theirsIndexed, a))]);
        out.push(['merge-structured', mergeView(D.merge(
          D.structuredPatch(oldName, newName, a, b, oldHeader, newHeader, {context: 2}),
          D.structuredPatch(oldName, theirName, a, c, oldHeader, newHeader, {context: 2}), a))]);
        if (a) out.push(['merge-texts', mergeView(D.merge(b, c, a))]);
      }
      if (kind === 18 || kind === 19) {
        const second = D.createPatch('second.txt', b, a, '', '', {context: 2});
        const p2 = D.createPatch('first.txt', a, b, '', '', {context: 2});
        const events = [];
        const fail = kind === 19 ? g.pick(['load', 'patched', 'none']) : 'none';
        await new Promise(resolve => D.applyPatches(p2 + second, {
          loadFile(index, cb) {
            events.push(['load', patchView(index)]);
            cb(fail === 'load' ? new Error('supplied load error') : undefined, index.oldFileName === 'first.txt' ? a : b);
          },
          patched(index, content, cb) {
            events.push(['patched', index.oldFileName, content]);
            cb(fail === 'patched' ? new Error('supplied patch error') : undefined);
          },
          complete(err) { events.push(['complete', err ? errorType(err) : undefined]); resolve(); }
        }));
        out.push(['applyPatches', events]);
      }
    } else {
      out.push(['applied', D.applyPatch(a, patch)]);
    }
  }
  return out;
}

if (!isMainThread) {
  const D = require('/repo/lib/index.js');
  parentPort.on('message', async i => {
    try {
      const out = await runCase(D, i);
      parentPort.postMessage({i, st: 'ok', h: hash(encode(out))});
    } catch (e) {
      const resource = e && (e.code === 'ERR_WORKER_OUT_OF_MEMORY' || /maximum call stack|out of memory/i.test(String(e.message)));
      parentPort.postMessage({i, st: resource ? 'resource' : 'uncaught', h: hash(encode(errorType(e)))});
    }
  });
} else {
  (async () => {
    const start = Number(process.argv[2]), end = Number(process.argv[3]);
    if (!Number.isSafeInteger(start) || !Number.isSafeInteger(end) || start < 0 || end < start) process.exit(2);
    const timeoutMs = Math.max(1, Number(process.env.CPB_CASE_TIMEOUT_S || 30) * 1000);
    let worker;
    function stop() { if (worker) { worker.terminate(); worker = undefined; } }
    for (let i = start; i < end; i++) {
      if (!worker) worker = new Worker(__filename, {resourceLimits: {maxOldGenerationSizeMb: 1024}});
      const current = worker;
      const result = await new Promise(resolve => {
        let done = false;
        const finish = (result, discard = false) => {
          if (done) return;
          done = true;
          clearTimeout(timer);
          current.removeListener('message', onMessage);
          current.removeListener('error', onError);
          current.removeListener('exit', onExit);
          if (discard) stop();
          resolve(result);
        };
        const onMessage = result => finish(result);
        const onError = err => finish({i, st: err.code === 'ERR_WORKER_OUT_OF_MEMORY' ? 'resource' : 'crash', h: hash(encode(errorType(err)))}, true);
        const onExit = code => finish({i, st: 'crash', h: hash(encode(['exit', code]))}, true);
        const timer = setTimeout(() => finish({i, st: 'timeout', h: hash(encode('timeout'))}, true), timeoutMs);
        current.once('message', onMessage);
        current.once('error', onError);
        current.once('exit', onExit);
        current.postMessage(i);
      });
      process.stdout.write(JSON.stringify(result) + '\n');
    }
    stop();
  })().catch(() => process.exit(2));
}
