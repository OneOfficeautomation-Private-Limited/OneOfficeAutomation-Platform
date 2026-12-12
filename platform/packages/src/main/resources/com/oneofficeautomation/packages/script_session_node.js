// A JavaScript session for OOA (Scripts > Open JavaScript session) with Node.js: one process kept for the steps of a run.
// Requests arrive one JSON object per line on standard input and are handled one at a time; each answer is one line on
// standard output that starts with the result marker. console.log output is captured and sent back inside the answer.
// Code runs in Node's own global context, so variables and functions defined by one step stay for the next.
'use strict';
const fs = require('fs'), path = require('path'), vm = require('vm'), util = require('util'), readline = require('readline');
const { createRequire } = require('module');
const MARK = '__OOA_RESULT__';
const realLog = console.log, realInfo = console.info, realErr = console.error, realWarn = console.warn;
const loadedExports = [];
globalThis.require = createRequire(path.join(process.cwd(), 'session.js'));

function ascii(text) {
  return text.replace(/[\u007f-￿]/g, c => '\\u' + ('0000' + c.charCodeAt(0).toString(16)).slice(-4));
}
function send(o) {
  let text;
  try { text = JSON.stringify(o, (k, v) => typeof v === 'bigint' ? String(v) : v); }
  catch (e) { o.result = String(o.result); text = JSON.stringify(o); }
  process.stdout.write(MARK + ascii(text) + '\n');
}
function find(name) {
  const parts = name.split('.');
  let target = globalThis;
  for (const p of parts) target = target == null ? undefined : target[p];
  if (target !== undefined) return target;
  for (let i = loadedExports.length - 1; i >= 0; i--) {
    let t = loadedExports[i];
    for (const p of parts) t = t == null ? undefined : t[p];
    if (t !== undefined) return t;
  }
  if (parts.length === 1) {
    // a top-level let, const or class of an earlier step is not a property of globalThis
    try { return vm.runInThisContext('typeof ' + parts[0] + ' === "undefined" ? undefined : ' + parts[0]); } catch (e) { }
  }
  return undefined;
}
async function handle(line) {
  if (!line.trim()) return;
  let req;
  try { req = JSON.parse(line); }
  catch (e) { send({ ok: false, type: 'ProtocolError', message: String(e.message), trace: '', output: '', error_output: '' }); return; }
  if (req.op === 'quit') { send({ ok: true, result: null, output: '', error_output: '' }); process.exit(0); }
  const printed = [], errors = [];
  console.log = console.info = (...a) => printed.push(util.format(...a));
  console.error = console.warn = (...a) => errors.push(util.format(...a));
  try {
    if (req.variables) for (const k of Object.keys(req.variables)) globalThis[k] = req.variables[k];
    if (req.argv) process.argv = [process.argv[0], 'session'].concat(req.argv.map(String));
    let result = null;
    if (req.op === 'exec') {
      result = vm.runInThisContext(req.code || '', { filename: req.name || 'step.js' });
    } else if (req.op === 'load') {
      const full = path.resolve(req.path);
      const mod = { exports: {} };
      globalThis.module = mod; globalThis.exports = mod.exports;
      globalThis.require = createRequire(full);
      globalThis.__filename = full; globalThis.__dirname = path.dirname(full);
      vm.runInThisContext(fs.readFileSync(full, 'utf8').replace(/^﻿/, '').replace(/^#!.*/, ''), { filename: full });
      loadedExports.push(globalThis.module.exports);
    } else if (req.op === 'call') {
      const fn = find(req.name);
      if (typeof fn !== 'function') throw new TypeError(req.name + ' is not a function');
      result = fn(...(req.args || []));
    } else if (req.op !== 'ping') {
      throw new Error('unknown request ' + req.op);
    }
    if (result && typeof result.then === 'function') result = await result;
    if (req.return_variable) result = find(req.return_variable);
    send({ ok: true, result: result === undefined ? null : result, output: printed.join('\n'), error_output: errors.join('\n') });
  } catch (e) {
    send({ ok: false, type: (e && e.name) || 'Error', message: String(e && e.message !== undefined ? e.message : e),
      trace: String((e && e.stack) || '').slice(-2000), output: printed.join('\n'), error_output: errors.join('\n') });
  } finally {
    console.log = realLog; console.info = realInfo; console.error = realErr; console.warn = realWarn;
  }
}
send({ ok: true, result: 'Node.js ' + process.version, output: '', error_output: '' });
let queue = Promise.resolve();
const rl = readline.createInterface({ input: process.stdin, terminal: false });
rl.on('line', line => { queue = queue.then(() => handle(line)); });
rl.on('close', () => { queue.then(() => process.exit(0)); });
