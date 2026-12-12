'use strict';
// Node 18+ only. Exercises the exact same rule functions as the browser build.
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const assert = require('node:assert/strict');
const model = fs.readFileSync(path.join(__dirname, '../src/model.js'), 'utf8');
const engine = vm.runInThisContext('(() => {\n' + model + '\nreturn createEngine();})()');
const a = engine.all;
const ids = a.map(x => x.id);
assert.equal(engine.sources.length, 3);
assert.equal(a.length, 9);
assert.equal(new Set(ids).size, 9);
const baseline = JSON.stringify(a);
const flags = {notes: true, todo: true};
for (let mask = 1; mask < 1 << a.length; mask++) {
  // Reverse order on purpose. The engine should follow user selection rather than source order.
  const input = a.filter((_, i) => (mask & (1 << i)) !== 0).reverse();
  const selection = input.map(x => x.id);
  const lines = engine.organize(selection);
  const note = engine.note(selection);
  assert.equal(lines.length, selection.length);
  assert.deepEqual(lines.map(x => x.id), selection);
  const info = engine.describe(selection);
  assert.equal(info.chars, Array.from(input.map(x => x.text).join('')).length);
  assert.equal(info.names.length, new Set(input.map(x => x.source)).size);
  input.forEach((x, i) => {
    const parts = x.text.split('。');
    assert.equal(parts.length, 3);
    const expected = parts[1].replace(/^(请|记得)/u, '');
    assert.ok(expected);
    assert.equal(lines[i].fact, parts[0] + '。');
    assert.equal(lines[i].task, expected);
    assert.ok(note.body.includes(parts[0]));
    assert.ok(note.body.includes(expected));
  });
  for (const item of a.filter(x => !selection.includes(x.id))) {
    assert.ok(!note.body.includes(item.text.split('。')[0]));
  }
  const record = {key: 'test-' + mask, at: 101, ids: selection, notes: null, todo: null};
  const initial = JSON.stringify(record);
  for (const type of ['notes', 'todo']) {
    const off = engine.prepareTransfer(record, type, selection, {...flags, [type]: false}, 200);
    assert.deepEqual(off, {error: 'offline'});
    assert.equal(engine.prepareTransfer(record, type, selection, {}, 200).error, 'offline');
    const single = [selection[0], selection[0], 'unknown'];
    const next = engine.prepareTransfer(record, type, single, flags, 200).value;
    assert.ok(next);
    assert.equal(next[type].at, 200);
    if (type === 'todo') assert.deepEqual(next.todo.ids, selection.slice(0, 1));
    assert.equal(engine.prepareTransfer(next, type, selection, flags, 201).error, 'exists');
    assert.deepEqual(engine.records([next]), [next]);
  }
  assert.equal(engine.prepareTransfer(record, 'todo', [], flags, 200).error, 'empty');
  assert.equal(JSON.stringify(record), initial);
}
assert.equal(JSON.stringify(a), baseline);
assert.deepEqual(engine.clean(['web-1', 'no', null, 'web-1', 'notes-1']), ['web-1','notes-1']);
assert.deepEqual(engine.draft({source:'<svg>', ids:'something'}), {source:'notes', ids:[]});
assert.deepEqual(engine.targets(null), flags);
assert.deepEqual(engine.targets({notes:1, todo: 'yes'}), {notes:false,todo:false});
assert.deepEqual(engine.targets({notes:false,todo:true}), {notes:false,todo:true});
assert.equal(engine.prepareTransfer(null,'todo',['notes-1'],flags,200).error,'missing');
const r = {key: 'safe-1', at: 30, ids: ['rss-2'], notes: null, todo: null};
assert.equal(engine.prepareTransfer(r,'todo',['web-1'],flags,200).error,'empty');
assert.equal(engine.prepareTransfer(r,'other',['rss-2'],flags,200).error,'missing');
assert.equal(engine.prepareTransfer(r,'todo',['rss-2'],flags,-1).error,'time');
assert.deepEqual(engine.records([null, {key: 'weird"><',ids:ids,at:2}, {...r, todo:{ids:['web-1'], at:20}},r]), [r]);
console.log('PASS · 511 non-empty selections × both targets. Filtering, order, unavailable, duplicate and malformed cases passed.');
const {createHash} = require('node:crypto');
const entry = fs.readFileSync(path.join(__dirname, '../ai.html'), 'utf8');
assert.equal((entry.match(/<script>/g) || []).length, 1);
const [_, inline] = entry.match(/<script>([\s\S]+)<\/script>/);
const digest = createHash('sha256').update(inline).digest('base64');
assert.ok(entry.includes("script-src 'sha256-" + digest + "'"));
assert.ok(entry.includes("connect-src 'none'") && entry.includes("form-action 'none'"));
assert.doesNotMatch(entry, /<(?:iframe|object|embed|form|audio|video)\b/i);
assert.doesNotMatch(entry, /\b(?:src|href)=["'](?:https?:|\/\/|javascript:|file:)/i);
assert.doesNotMatch(entry, /\b(?:fetch|sendBeacon|WebSocket|XMLHttpRequest|FileReader|showOpenFilePicker|EventSource)\b/);
assert.doesNotMatch(entry, /@import|type=["']file["']|navigator\.clipboard/i);
for (const src of ['model.js','icons.js','app.js','styles.css','empty.svg','notes.svg','web.svg','rss.svg']) {
  assert.ok(entry.includes(fs.readFileSync(path.join(__dirname,'../src',src),'utf8').trimEnd()), src);
}
console.log('PASS · offline entry structure, embedded source, CSP hash and external input checks.');
