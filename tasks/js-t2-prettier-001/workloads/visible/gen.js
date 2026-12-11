"use strict";
// Deterministic generator of large HTML / Vue documents (seeded PRNG). Usage: node gen.js <kind> <seed> <targetKB>
// kinds: page (tables, lists, paragraphs, forms, comments, <pre>), deep (deeply nested sections), inline (long runs of
// sibling inline elements with significant whitespace), vue (a Vue single-file component with a large template).
function rng(seed) {
  let s = seed >>> 0 || 1;
  return () => ((s = (s * 1664525 + 1013904223) >>> 0) / 4294967296);
}
const WORDS = ("lorem ipsum dolor sit amet consectetur adipiscing elit sed do eiusmod tempor incididunt ut labore et " +
  "dolore magna aliqua enim ad minim veniam quis nostrud exercitation ullamco laboris nisi aliquip ex ea commodo " +
  "consequat duis aute irure in reprehenderit voluptate velit esse cillum fugiat nulla pariatur").split(" ");
function make(kind, seed, targetKB) {
  const r = rng(seed);
  const pick = (a) => a[Math.floor(r() * a.length)];
  const n = (a, b) => a + Math.floor(r() * (b - a + 1));
  const words = (k) => Array.from({ length: k }, () => pick(WORDS)).join(" ");
  const inl = () => {
    const t = pick(["a", "b", "em", "strong", "span", "code", "i", "small", "abbr"]);
    const at = t === "a" ? ` href="/p/${n(1, 9999)}"` : t === "abbr" ? ` title="${words(2)}"` : r() < 0.3 ? ` class="c${n(1, 40)}"` : "";
    return `<${t}${at}>${words(n(1, 4))}</${t}>`;
  };
  const para = () => {
    let s = "";
    for (let i = n(3, 9); i > 0; i--) s += (r() < 0.4 ? inl() : words(n(2, 8))) + (r() < 0.85 ? " " : "");
    return `<p>${s.trim()}</p>`;
  };
  const table = () => {
    const cols = n(3, 7);
    let s = `<table class="t${n(1, 9)}"><thead><tr>`;
    for (let c = 0; c < cols; c++) s += `<th scope="col">${words(1)}</th>`;
    s += "</tr></thead><tbody>";
    for (let i = n(4, 16); i > 0; i--) {
      s += "<tr>";
      for (let c = 0; c < cols; c++) s += `<td${r() < 0.2 ? ' class="num"' : ""}>${r() < 0.3 ? inl() : words(n(1, 3))}</td>`;
      s += "</tr>";
    }
    return s + "</tbody></table>";
  };
  const list = () => {
    const t = pick(["ul", "ol"]);
    let s = `<${t}>`;
    for (let i = n(2, 8); i > 0; i--) s += `<li>${r() < 0.5 ? inl() + " " : ""}${words(n(2, 6))}</li>`;
    return s + `</${t}>`;
  };
  const form = () => `<form action="/f/${n(1, 99)}" method="post"><label for="i${seed}">${words(2)}</label>` +
    `<input id="i${seed}" name="q" type="text" value="${words(1)}"><select name="s"><option value="1">${words(1)}</option>` +
    `<option value="2" selected>${words(1)}</option></select><textarea rows="3">${words(n(3, 9))}</textarea>` +
    `<button type="submit">${words(1)}</button></form>`;
  const pre = () => `<pre>\n${Array.from({ length: n(2, 6) }, () => "  " + words(n(2, 6))).join("\n")}\n</pre>`;
  const comment = () => `<!-- ${words(n(2, 6))} -->`;
  const block = () => {
    const x = r();
    return x < 0.4 ? para() : x < 0.55 ? table() : x < 0.7 ? list() : x < 0.78 ? form() : x < 0.86 ? pre() : x < 0.93 ? comment() : `<h${n(2, 4)}>${words(n(2, 5))}</h${n(2, 4)}>`.replace(/<\/h\d>$/, (m) => m) ;
  };
  const fixH = (s) => s.replace(/<h(\d)>([^<]*)<\/h\d>/g, "<h$1>$2</h$1>");
  const target = targetKB * 1024;
  let body = "";
  if (kind === "page") {
    while (body.length < target) {
      let sec = `<section id="s${body.length}"><h2>${words(n(2, 5))}</h2>`;
      for (let i = n(3, 8); i > 0; i--) sec += fixH(block());
      body += sec + "</section>\n";
    }
  } else if (kind === "deep") {
    while (body.length < target) {
      const depth = n(12, 40);
      let open = "", close = "";
      for (let d = 0; d < depth; d++) {
        const t = pick(["div", "section", "article", "aside", "div", "span"]);
        open += `<${t} class="d${d}">` + (r() < 0.3 ? inl() : "");
        close = `</${t}>` + (r() < 0.2 ? para() : "") + close;
      }
      body += open + para() + close + "\n";
    }
  } else if (kind === "inline") {
    while (body.length < target) {
      let s = "<div>";
      for (let i = n(20, 80); i > 0; i--) s += inl() + (r() < 0.6 ? " " : "") + (r() < 0.1 ? "\n" : "");
      body += s + "</div>\n" + (r() < 0.2 ? `<p>${inl()}${inl()} ${inl()}</p>\n` : "");
    }
  } else if (kind === "vue") {
    while (body.length < target) {
      const v = pick(["items", "rows", "users", "cards"]);
      let s = `<div class="row" v-for="(it, i) in ${v}" :key="it.id" @click="select(it, i)">`;
      s += `<span v-if="it.flag" :class="{ on: it.on, off: !it.off }">{{ it.name }} ${words(n(1, 3))}</span>`;
      s += `<span v-else>{{ i + 1 }} / {{ ${v}.length }}</span>`;
      for (let i = n(1, 4); i > 0; i--) s += fixH(block());
      body += s + "</div>\n";
    }
    return `<template>\n<div id="app">\n${body}</div>\n</template>\n\n<script>\nexport default {\n  data() {\n    return { items: [], rows: [], users: [], cards: [] };\n  },\n  methods: { select(it, i) { this.sel = [it, i]; } },\n};\n</script>\n\n<style scoped>\n.row { display: flex; }\n</style>\n`;
  } else throw new Error("unknown kind " + kind);
  return `<!DOCTYPE html>\n<html lang="en">\n<head>\n<meta charset="utf-8">\n<title>${words(3)}</title>\n` +
    `<style>body { margin: 0 }</style>\n<script>window.x = ${seed};</script>\n</head>\n<body>\n${body}</body>\n</html>\n`;
}
module.exports = make;
if (require.main === module) process.stdout.write(make(process.argv[2], +process.argv[3], +process.argv[4]));
