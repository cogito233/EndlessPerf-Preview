"use strict";

const crypto = require("crypto");
const { Worker, isMainThread, parentPort } = require("worker_threads");

function randomFor(seed, i) {
  let state = crypto.createHash("sha256").update(`${BigInt(seed)}:case:${i}`)
    .digest().readUInt32LE(0);
  return () => {
    state = (state + 0x6d2b79f5) >>> 0;
    let t = Math.imul(state ^ (state >>> 15), state | 1);
    t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}

function generateCase(seed, i) {
  const random = randomFor(seed, i);
  const int = (a, b) => a + Math.floor(random() * (b - a + 1));
  const pick = (xs) => xs[int(0, xs.length - 1)];
  const chance = (p) => random() < p;
  const mode = i % 10;
  const parser = ["html", "vue", "html", "angular", "markdown",
    "html", "vue", "lwc", "html", "markdown"][mode];
  const lexicon = ["alpha", "beta", "gamma", "word", "café", "東京", "λ",
    "😀", "&amp;", "&nbsp;", "&#160;", "delta", "omega"];
  const words = (min = 1, max = 5) => Array.from({ length: int(min, max) },
    () => pick(lexicon)).join(pick([" ", " ", "  ", "\n", "\t"]));
  const gap = () => pick(["", " ", " ", "  ", "\n", "\n  ", "\t"]);
  const attrs = () => {
    let a = chance(0.7) ? ` class="c${int(0, 40)} c${int(41, 70)}"` : "";
    if (chance(0.4)) a += ` data-value="${int(0, 999999)}"`;
    if (chance(0.3)) a += ` title="${words()}"`;
    if (chance(0.15)) a += ' style="color:red;display: inline-block"';
    return a;
  };
  const inline = () => {
    const tag = pick(["span", "em", "strong", "b", "i", "code", "small", "abbr", "a"]);
    const a = tag === "a" ? ` href="/p/${int(0, 99999)}?x=1&amp;y=2"` : attrs();
    return `<${tag}${a}>${words()}</${tag}>`;
  };
  const mixed = () => {
    let s = words();
    for (let k = int(0, 12); k > 0; k--) s += gap() + inline() + gap() + words();
    if (parser === "vue") s += gap() + pick([
      "{{ user.name }}", "{{ count+1 }} {{ enabled ? label : other }}",
      "prefix {{ items[index].label }} suffix {{ rows.length }}",
    ]);
    if (parser === "angular") s += gap() + pick([
      "{{ user.name | uppercase }}", "{{ count + 1 }} {{ ready ? label : other }}",
      "{{ values[index] }} after {{ total }}",
    ]);
    if (parser === "lwc") s += gap() + "{item.label} {count}";
    return s;
  };
  const table = () => {
    let s = `<table${attrs()}><thead><tr>`;
    const cols = int(1, 6);
    for (let c = 0; c < cols; c++) s += `<th scope="col">${words(1, 2)}</th>`;
    s += "</tr></thead><tbody>";
    for (let r = int(1, 9); r > 0; r--) {
      s += "<tr>";
      for (let c = 0; c < cols; c++) s += `<td>${chance(0.5) ? inline() : words()}</td>`;
      s += "</tr>";
    }
    return s + "</tbody></table>";
  };
  const templateNode = () => {
    if (parser === "vue") return pick([
      `<section v-if="ready" :class="{active: enabled}" @click="select($event)">${mixed()}</section>`,
      `<ul><li v-for="(item, index) in items" :key="item.id">{{ index+1 }} ${inline()} {{ item.name }}</li></ul>`,
      `<Widget :value="count + 1" @update="count = $event"><template #default="slot">{{ slot.label }}</template></Widget>`,
      `<div v-pre>${words()} {{ untouched + value }}</div>`,
    ]);
    if (parser === "angular") return pick([
      `<div *ngIf="ready; else fallback" [class.active]="selected" (click)="select($event)">${mixed()}</div>`,
      `<ul><li *ngFor="let item of items; index as i; trackBy: track">{{ i+1 }} ${inline()} {{ item.name }}</li></ul>`,
      `<ng-template #fallback><input [(ngModel)]="name" [disabled]="!ready" /></ng-template>`,
    ]);
    if (parser === "lwc") return pick([
      `<template if:true={ready}><div class={classes}>${mixed()}</div></template>`,
      `<template for:each={items} for:item="item"><div key={item.id}>{item.name} ${inline()}</div></template>`,
      `<c-widget value={value} onclick={handleClick}><span slot="label">${words()}</span></c-widget>`,
    ]);
    return `<x-card${attrs()}>${mixed()}</x-card>`;
  };
  function block(depth = 0) {
    const kind = int(0, depth < 3 ? 13 : 10);
    if (kind === 0) return `<p${attrs()}>${mixed()}</p>`;
    if (kind === 1) return table();
    if (kind === 2) {
      const t = pick(["ul", "ol"]);
      return `<${t}>` + Array.from({ length: int(1, 8) },
        () => `<li${attrs()}>${mixed()}</li>`).join(gap()) + `</${t}>`;
    }
    if (kind === 3) return `<pre${attrs()}>\n  ${words(2, 9)}\n\t${words()}\n</pre>`;
    if (kind === 4) return `<form action="/submit/${int(0, 999)}"><label>${words()}` +
      `<input type="text" value="${words(1, 2)}" /></label><textarea rows="3">\n${words(2, 12)}\n</textarea>` +
      `<select><option value="1">${words()}</option><option selected>${words()}</option></select>` +
      `<button type="submit">${words()}</button></form>`;
    if (kind === 5) return `<!-- ${words(1, 8)} -->${gap()}<div>${mixed()}</div>`;
    if (kind === 6) return `<svg viewBox="0 0 10 10"><g><path d="M0 0 L10 10" />` +
      `<text x="1">${chance(0.5) ? "<![CDATA[alpha < beta & gamma]]>" : words()}</text></g></svg>`;
    if (kind === 7) return templateNode();
    if (kind === 8) return `<!-- prettier-ignore -->\n<div    class="keep${int(0, 99)}" > ${words()} </div>`;
    if (kind === 9 && parser === "html") return pick([
      `<!--[if lt IE 9]><div${attrs()}>${inline()}</div><![endif]-->`,
      `<!--[if !IE]><!--><div><!--<![endif]-->${mixed()}</div>`,
    ]);
    if (kind === 10) return `<div>${Array.from({ length: int(4, 60) }, inline).join(gap())}</div>`;
    const tag = pick(["div", "section", "article", "aside"]);
    return `<${tag}${attrs()}>${gap()}${block(depth + 1)}${gap()}${block(depth + 1)}${gap()}</${tag}>`;
  }

  const large = i % 17 === 0;
  const medium = !large && i % 4 === 0;
  const target = large ? int(160, 300) * 1024 : medium ? int(8, 48) * 1024 : int(0, 4096);
  let body = "";
  if (mode === 2) {
    while (body.length < target) {
      body += `<div${attrs()}>` + Array.from({ length: int(5, 90) },
        () => gap() + inline() + gap() + words()).join("") + "</div>\n";
    }
  } else if (mode === 5) {
    while (body.length < target) {
      let open = "", close = "";
      for (let d = int(3, 40); d > 0; d--) {
        const t = pick(["div", "section", "article", "aside"]);
        open += `<${t}${attrs()}>${chance(0.2) ? inline() : gap()}`;
        close = `</${t}>${gap()}` + close;
      }
      body += open + mixed() + close;
    }
  } else {
    while (body.length < target) body += block() + gap();
  }

  let source = body;
  if (parser === "vue") {
    source = `<template>\n<div id="app">${body}</div>\n</template>\n` +
      `<script>\n` +
      `const values=[1,2,3]; export default {data(){return {items:values,ready:true,name:"alpha"}},methods:{select(e){return e.target}}}\n` +
      `</script>\n<style${chance(0.5) ? ' scoped' : ''}>.row{display:flex;color:red}.row > span { margin:0 2px }</style>\n`;
  } else if (parser === "lwc") source = `<template>${body}</template>`;
  else if (parser === "markdown") {
    const heading = `# Heading ${int(0, 999999)}\n\nSome **bold** and _italic_ text with [a link](/p).\n\n`;
    source = heading + (chance(0.5) ? "```html\n" + body + "\n```\n" : body + "\n\n") +
      "- item one\n- item two\n";
  } else if (mode === 8 || (parser === "html" && chance(0.25))) {
    source = `<!DOCTYPE html>\n<html lang="en"><head><meta charset="utf-8"/><title>${words()}</title>` +
      `<script>const nums=[${int(0, 99)},2,3];window.value=nums.map(x=>x+1)</script>` +
      `<style>body{margin:0;color:red} .row > span{display:inline}</style></head><body>${body}</body></html>`;
  }
  // Cover source boundaries separately from the randomized structural cases.
  if (!large && i % 41 === 7) source = pick(["", " ", "\t\n\n", "\r\n"]);
  else if (!large && i % 29 === 11) source = `<div>${words(1, 1)}</div>`;
  if (chance(0.2)) source = "<!-- @format -->\n\n" + source;
  const inputEol = pick(["\n", "\n", "\r\n", "\r", "mixed"]);
  source = source.replace(/\n/g, () => inputEol === "mixed" ? pick(["\n", "\r\n", "\r"]) : inputEol);
  if (chance(0.1)) source = "\ufeff" + source;

  const options = { parser };
  if (chance(0.8)) {
    Object.assign(options, {
      printWidth: pick([20, 40, 60, 80, 100, 120, 160]),
      tabWidth: pick([1, 2, 3, 4, 8]),
      useTabs: chance(0.5),
      htmlWhitespaceSensitivity: pick(["css", "strict", "ignore"]),
      bracketSameLine: chance(0.5),
      singleAttributePerLine: chance(0.5),
      vueIndentScriptAndStyle: chance(0.5),
      endOfLine: pick(["lf", "crlf", "cr", "auto"]),
      embeddedLanguageFormatting: pick(["auto", "off"]),
      semi: chance(0.5),
      singleQuote: chance(0.5),
      trailingComma: pick(["none", "es5", "all"]),
      proseWrap: pick(["always", "never", "preserve"]),
    });
  }
  if (chance(0.12)) options.requirePragma = true;
  else if (chance(0.12)) options.insertPragma = true;
  if (chance(0.2) && ["html", "vue", "markdown"].includes(parser)) {
    delete options.parser;
    options.filepath = `/cpbfuzz/input.${{html: "html", vue: "vue", markdown: "md"}[parser]}`;
  }
  const variantOptions = {
    ...options,
    printWidth: pick([20, 40, 80, 120, 160]),
    htmlWhitespaceSensitivity: pick(["css", "strict", "ignore"]),
    bracketSameLine: chance(0.5),
    endOfLine: pick(["lf", "crlf", "cr", "auto"]),
  };
  const start = int(0, source.length);
  const end = int(start, source.length);
  // Cursor translation's general text diff can dwarf formatting on heavily
  // expanded indentation. Cover it on a separate valid, small document, while
  // the primary format calls retain the full randomly generated document.
  let cursorSource = `<div${attrs()}>${inline()} ${words()} ${inline()}</div>`;
  if (parser === "vue") cursorSource = `<template>${cursorSource}{{ user.name }}</template>`;
  else if (parser === "lwc") cursorSource = `<template>${cursorSource}</template>`;
  else if (parser === "markdown") cursorSource = `# ${words()}\n\n${cursorSource}\n`;
  else if (parser === "angular") cursorSource = `<section>${cursorSource}{{ count + 1 }}</section>`;
  return {
    source, options, variantOptions, large, medium, cursorSource,
    cursorOffset: int(0, cursorSource.length),
    rangeStart: start, rangeEnd: end,
    sequence: Math.floor(i / 10) % 4,
  };
}

let prettier;
function executeCase(seed, i) {
  if (!prettier) prettier = require(process.env.REPO || "/work/repo");
  const c = generateCase(seed, i);
  const result = [];
  const formatted = prettier.format(c.source, { ...c.options });
  result.push(["format", formatted]);
  // Large cases exercise the large-input path twice without expensive cursor diffs.
  result.push(["format-output", prettier.format(formatted, { ...c.options })]);
  if (!c.large) {
    result.push(["check-source", prettier.check(c.source, { ...c.options })]);
    result.push(["check-output", prettier.check(formatted, { ...c.options })]);
    if (c.sequence === 0) {
      result.push(["changed-options", prettier.format(c.source, { ...c.variantOptions })]);
      result.push(["original-options-again", prettier.format(c.source, { ...c.options })]);
    } else if (c.sequence === 1 && !c.medium) {
      const cursor = prettier.formatWithCursor(c.cursorSource, { ...c.options, cursorOffset: c.cursorOffset });
      result.push(["cursor", { formatted: cursor.formatted, cursorOffset: cursor.cursorOffset }]);
    } else if (c.sequence === 2) {
      result.push(["range", prettier.format(c.source, {
        ...c.options, rangeStart: c.rangeStart, rangeEnd: c.rangeEnd,
      })]);
    }
  }
  return result;
}

function hash(value) {
  return crypto.createHash("sha256").update(JSON.stringify(value)).digest("hex").slice(0, 16);
}

function classify(error) {
  return error && (error.code === "ERR_WORKER_OUT_OF_MEMORY" ||
    (error.name === "RangeError" && /stack|allocation|memory/i.test(error.message)))
    ? "resource" : "uncaught";
}

if (!isMainThread) {
  parentPort.on("message", ({ seed, i }) => {
    try {
      parentPort.postMessage({ i, st: "ok", h: hash(executeCase(seed, i)) });
    } catch (error) {
      parentPort.postMessage({ i, st: classify(error), h: hash(error && error.name || typeof error) });
    }
  });
} else if (require.main === module) {
  const start = Number(process.argv[2]), end = Number(process.argv[3]);
  const seed = process.env.CPB_SEED || "1";
  const timeout = Number(process.env.CPB_CASE_TIMEOUT_S || "30") * 1000;
  let worker;
  async function one(i) {
    if (!worker) worker = new Worker(__filename, { resourceLimits: { maxOldGenerationSizeMb: 768 } });
    const active = worker;
    return new Promise((resolve) => {
      const finish = (line, terminate) => {
        clearTimeout(timer);
        active.removeListener("message", message);
        active.removeListener("error", error);
        active.removeListener("exit", exit);
        if (terminate) {
          worker = undefined;
          active.terminate().then(() => resolve(line), () => resolve(line));
        } else resolve(line);
      };
      const message = (line) => finish(line, false);
      const error = (e) => finish({ i, st: classify(e) === "resource" ? "resource" : "crash", h: hash(e.name) }, true);
      const exit = () => finish({ i, st: "crash", h: hash("worker-exit") }, true);
      const timer = setTimeout(() => finish({ i, st: "timeout", h: hash("timeout") }, true), timeout);
      active.once("message", message);
      active.once("error", error);
      active.once("exit", exit);
      active.postMessage({ seed, i });
    });
  }
  (async () => {
    for (let i = start; i < end; i++) process.stdout.write(JSON.stringify(await one(i)) + "\n");
    if (worker) await worker.terminate();
  })().catch((e) => { console.error(e); process.exitCode = 1; });
}

module.exports = { generateCase, executeCase };
