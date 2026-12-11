// Diagnostic only: inspect ordinary public callback-return shapes without assertions.
import { Marked } from '/repo/lib/marked.esm.js';
const m = new Marked();
const token = { type: 'text', raw: 'x', text: 'x' };
const promise = Promise.resolve();
const sparse = new Array(1);
const mixed = new Array(3); mixed[0] = promise; mixed[2] = undefined;
const shapes = [['void', undefined], ['empty', []], ['dense', [undefined]], ['sparse', sparse], ['mixed', mixed]];
const result = [];
for (const [shape, returned] of shapes) {
  const values = m.walkTokens([token], () => returned);
  result.push({ shape, isArray: Array.isArray(values), length: values.length,
    slots: Array.from({ length: values.length }, (_, i) => ({
      present: Object.hasOwn(values, i), value: values[i] === promise ? 'same-promise' : typeof values[i],
    })) });
}
console.log(JSON.stringify(result));
