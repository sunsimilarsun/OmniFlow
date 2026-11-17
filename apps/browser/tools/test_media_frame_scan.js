#!/usr/bin/env node
'use strict';

// Executes the production snapshots; no network, hooks, persistent page state or Android doubles.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const { test } = require('node:test');
const source = fs.readFileSync(path.resolve(__dirname,
  '../app/src/main/java/dev/omniflow/omniflow/BrowserDynamicMediaSources.kt'), 'utf8');
const scriptValues = {};
const scripts = Object.fromEntries(['FRAME_SCAN_JS', 'SCAN_JS'].map(name => {
  const match = source.match(new RegExp('val ' + name + '\\s*=\\s*"""([\\s\\S]*?)"""\\.trimIndent\\(\\)'));
  assert.ok(match && !match[1].includes('${'), 'Run the production constant without interpolation');
  scriptValues[name] = match[1];
  return [name, new vm.Script(match[1], { filename: name + '.production.js' })];
}));
const snapshotSource = fs.readFileSync(path.resolve(__dirname,
  '../app/src/main/java/dev/omniflow/omniflow/BrowserMediaDocumentSnapshot.kt'), 'utf8');
const snapshotExpression = snapshotSource.match(/val SCRIPT: String by lazy\s*\{([\s\S]*?)\n\s*\}/);
assert.ok(snapshotExpression, 'Production combined snapshot expression must be found');
const snifferSource = fs.readFileSync(path.resolve(__dirname,
  '../app/src/main/java/dev/omniflow/omniflow/MediaSniffer.kt'), 'utf8');
assert.match(snifferSource, /val DOM_SCAN_JS\s*=\s*BrowserDynamicMediaSources\.SCAN_JS/);
const linkSource = fs.readFileSync(path.resolve(__dirname,
  '../app/src/main/java/dev/omniflow/omniflow/BrowserMediaPageLinks.kt'), 'utf8');
scriptValues.LINK_SCAN_JS = linkSource.match(/val SCAN_JS\s*=\s*"""([\s\S]*?)"""\.trimIndent\(\)/)[1];
// Expand only the actual Kotlin literal concatenation and its production references.
// Reject any new expression form so this harness cannot silently keep executing an obsolete copy.
const expression = snapshotExpression[1].trim();
const tokens = /\s+|"(?:[^"\\]|\\.)*"|BrowserDynamicMediaSources\.FRAME_SCAN_JS|MediaSniffer\.DOM_SCAN_JS|BrowserMediaPageLinks\.SCAN_JS|\+/gy;
let combinedSource = '', expressionOffset = 0;
while (expressionOffset < expression.length) {
  tokens.lastIndex = expressionOffset;
  const token = tokens.exec(expression);
  assert.ok(token && token.index === expressionOffset, 'Update harness for new Kotlin expression syntax');
  expressionOffset = tokens.lastIndex;
  if (token[0].startsWith('"')) combinedSource += JSON.parse(token[0]);
  else if (token[0] === 'BrowserDynamicMediaSources.FRAME_SCAN_JS') combinedSource += scriptValues.FRAME_SCAN_JS;
  else if (token[0] === 'MediaSniffer.DOM_SCAN_JS') combinedSource += scriptValues.SCAN_JS;
  else if (token[0] === 'BrowserMediaPageLinks.SCAN_JS') combinedSource += scriptValues.LINK_SCAN_JS;
}
const combinedScript = new vm.Script(combinedSource, { filename: 'BrowserMediaDocumentSnapshot.production.js' });
const TOP = 'https://page.example/watch';
function documentDouble(url = TOP, { base = url, frames = [], nodes = [], records = [], inheritedOrigin } = {}) {
  return {
    URL: url, baseURI: base,
    defaultView: {
      location: { href: url, origin: inheritedOrigin || new URL(url).origin },
      performance: { getEntriesByType() { return records; } }
    },
    querySelectorAll(selector) {
      if (selector === 'iframe,frame' || selector === 'iframe') return frames;
      if (selector === 'video,audio,source') return nodes;
      if (selector === 'a[href]') return [];
      throw new Error('Unexpected selector ' + selector);
    }
  };
}
function frame(src, child = null, { srcdoc = false, inaccessible = false } = {}) {
  return {
    src,
    getAttribute(name) { return name === 'srcdoc' && srcdoc ? '<p>inline</p>' : name === 'src' ? src : null; },
    get contentDocument() {
      if (inaccessible) throw new Error('Cross-origin DOM must not be inspected');
      return child;
    }
  };
}
function media(url, { tag = 'VIDEO', parent = null } = {}) {
  return { tagName: tag, currentSrc: url, src: url, parentElement: parent,
    getAttribute(name) { return name === 'src' ? url : null; } };
}
function run(name, doc) {
  const globals = { document: doc, URL };
  for (const name of ['fetch', 'XMLHttpRequest', 'MediaSource', 'PerformanceObserver'])
    Object.defineProperty(globals, name, { get() { throw new Error('Unexpected active API'); } });
  const serialized = scripts[name].runInNewContext(globals, { timeout: 1000 });
  assert.ok(Buffer.byteLength(serialized, 'utf8') <= (name === 'FRAME_SCAN_JS' ? 16 : 64) * 1024);
  const rows = JSON.parse(serialized);
  assert.ok(rows.length <= (name === 'FRAME_SCAN_JS' ? 32 : 40));
  return rows;
}
const scanFrames = doc => run('FRAME_SCAN_JS', doc);
const scanMedia = doc => run('SCAN_JS', doc);

test('cross-origin iframe src establishes ownership without reading its document', () => {
  let accesses = 0;
  const foreign = frame('https://embed.example/player#position');
  Object.defineProperty(foreign, 'contentDocument', { get() { accesses++; throw new Error('SecurityError'); } });
  assert.deepEqual(scanFrames(documentDouble(TOP, { frames: [foreign] })), [
    { source: 'frame', documentUrl: 'https://embed.example/player', parentDocumentUrl: TOP }
  ]);
  assert.equal(accesses, 0);
});

test('same-origin actual document and its foreign child retain the observed parent chain', () => {
  const actual = 'https://page.example/redirected-player?track=1';
  const inner = documentDouble(actual, { frames: [frame('https://embed.example/inner', null, { inaccessible: true })] });
  assert.deepEqual(scanFrames(documentDouble(TOP, { frames: [frame('/old-player', inner)] })), [
    { source: 'frame', documentUrl: actual, parentDocumentUrl: TOP },
    { source: 'frame', documentUrl: 'https://embed.example/inner', parentDocumentUrl: actual }
  ]);
});

test('blank and srcdoc inherit the actual parent URL even with a foreign base element', () => {
  for (const url of ['about:blank', 'about:srcdoc']) {
    const nested = documentDouble(url, { base: 'https://base.example/', inheritedOrigin: 'https://page.example',
      frames: [frame('https://embed.example/player', null, { inaccessible: true })] });
    const root = documentDouble(TOP, { base: 'https://not-a-document.example/',
      frames: [frame(url, nested, { srcdoc: url === 'about:srcdoc' })] });
    assert.deepEqual(scanFrames(root), [
      { source: 'frame', documentUrl: 'https://embed.example/player', parentDocumentUrl: TOP }
    ]);
  }
});

test('only frame elements provide source evidence; credentials and unsafe URLs are ignored', () => {
  const frames = ['javascript:alert(1)', 'data:text/html,x', 'file:///tmp/player',
    'https://user:secret@embed.example/player', 'https://embed.example/' + 'x'.repeat(2048)]
    .map(src => frame(src, null, { inaccessible: true }));
  const rows = scanFrames(documentDouble(TOP, { frames, nodes: [media('https://unrelated.example/video.mp4')] }));
  assert.deepEqual(rows, []);
});

test('relative src uses base URI but parent authority always uses real document URL', () => {
  assert.deepEqual(scanFrames(documentDouble(TOP, {
    base: 'https://embed.example/base/', frames: [frame('relative', null, { inaccessible: true })]
  })), [{ source: 'frame', documentUrl: 'https://embed.example/base/relative', parentDocumentUrl: TOP }]);
});

test('frame depth, element inspection, unique rows and UTF-8 bytes have independent bounds', () => {
  const fourth = documentDouble('https://page.example/4');
  const third = documentDouble('https://page.example/3', { frames: [frame('/4', fourth)] });
  const second = documentDouble('https://page.example/2', { frames: [frame('/3', third)] });
  const first = documentDouble('https://page.example/1', { frames: [frame('/2', second)] });
  assert.equal(scanFrames(documentDouble(TOP, { frames: [frame('/1', first)] })).length, 3);
  const many = Array.from({ length: 100 }, (_, i) => frame('https://embed.example/' + i));
  assert.equal(scanFrames(documentDouble(TOP, { frames: many })).length, 32);
  const long = Array.from({ length: 32 }, (_, i) => frame('https://embed.example/' + i + 'x'.repeat(1900)));
  const rows = scanFrames(documentDouble(TOP, { frames: long }));
  assert.ok(rows.length > 0 && rows.length < 32);
  const duplicates = Array.from({ length: 100 }, () => frame('https://embed.example/same'));
  assert.equal(scanFrames(documentDouble(TOP, { frames: duplicates })).length, 1);
});

test('same player alternatives share a compact key; independent players and documents do not', () => {
  const owner = media('https://cdn.example/current.m3u8');
  const alternative = media('https://cdn.example/backup.mp4', { tag: 'SOURCE', parent: owner });
  const second = media('https://cdn.example/other.mp4');
  const childOwner = media('https://cdn.example/iframe.mp4');
  const child = documentDouble('https://page.example/embed', { nodes: [childOwner] });
  const doc = documentDouble(TOP, { nodes: [owner, alternative, second], frames: [frame('/embed', child)] });
  const rows = scanMedia(doc);
  assert.equal(rows[0].playerKey, rows[1].playerKey);
  assert.notEqual(rows[0].playerKey, rows[2].playerKey);
  assert.notEqual(rows[0].playerKey, rows[3].playerKey);
  assert.equal(rows[3].documentUrl, 'https://page.example/embed');
  assert.ok(rows.every(row => /^p\d+-[a-f0-9]+-[a-f0-9]+$/.test(row.playerKey) && row.playerKey.length <= 256));
  assert.deepEqual(scanMedia(doc), rows);
  owner.currentSrc = 'https://cdn.example/replaced.m3u8';
  assert.notEqual(scanMedia(doc)[0].playerKey, rows[0].playerKey);
});

test('source-only player owner is shared and its key changes when its first candidate changes', () => {
  const owner = media('');
  const first = media('https://cdn.example/a.mp4', { tag: 'SOURCE', parent: owner });
  const second = media('https://cdn.example/b.mp4', { tag: 'SOURCE', parent: owner });
  const doc = documentDouble(TOP, { nodes: [owner, first, second] });
  const before = scanMedia(doc);
  assert.equal(before[0].playerKey, before[1].playerKey);
  first.currentSrc = 'https://cdn.example/new.mp4';
  assert.notEqual(scanMedia(doc)[0].playerKey, before[0].playerKey);
});

test('oversized player owner source cannot create unbounded grouping-key work', () => {
  const owner = media('https://cdn.example/' + 'x'.repeat(10000));
  const alternative = media('https://cdn.example/safe.mp4', { tag: 'SOURCE', parent: owner });
  const rows = scanMedia(documentDouble(TOP, { nodes: [owner, alternative] }));
  assert.equal(rows.length, 1);
  assert.equal(rows[0].url, 'https://cdn.example/safe.mp4');
  assert.equal(rows[0].playerKey, '');
});

test('media and Performance document metadata never follows a foreign base URI', () => {
  const owner = media('https://cdn.example/visible.mp4');
  const doc = documentDouble(TOP + '#position', { base: 'https://foreign.example/', nodes: [owner],
    records: [{ name: 'https://cdn.example/history.m3u8' }] });
  const rows = scanMedia(doc);
  assert.equal(rows.length, 2);
  assert.ok(rows.every(row => row.documentUrl === TOP));
  assert.equal(rows[1].source, 'performance');
  assert.equal(rows[1].playerKey, undefined);
});

test('frame metadata does not use the media row quota', () => {
  const nodes = Array.from({ length: 40 }, (_, i) => media('https://cdn.example/' + i + '.mp4'));
  const frames = Array.from({ length: 32 }, (_, i) => frame('https://embed.example/' + i));
  const doc = documentDouble(TOP, { nodes, frames });
  assert.equal(scanFrames(doc).length, 32);
  assert.equal(scanMedia(doc).length, 40);
});

test('same media URL in different documents stays separate and protection never crosses frames', () => {
  const url = 'https://cdn.example/shared.mp4';
  const topOwner = media(url);
  const childOwner = media(url);
  childOwner.mediaKeys = Object.freeze({});
  const child = documentDouble('https://page.example/embed', { nodes: [childOwner], records: [{ name: url }] });
  const rows = scanMedia(documentDouble(TOP, { nodes: [topOwner], frames: [frame('/embed', child)] }));
  assert.equal(rows.length, 2);
  assert.equal(rows[0].documentUrl, TOP);
  assert.equal(rows[0].hint, 'video');
  assert.equal(rows[1].documentUrl, 'https://page.example/embed');
  assert.equal(rows[1].hint, 'protected');
  assert.notEqual(rows[0].playerKey, rows[1].playerKey);
  const history = scanMedia(documentDouble(TOP, { records: [{ name: url }],
    frames: [frame('/embed', documentDouble('https://page.example/embed', { records: [{ name: url }] }))] }));
  assert.equal(history.length, 2);
  assert.notEqual(history[0].documentUrl, history[1].documentUrl);
});

test('actual combined production snapshot returns independent frame and media arrays', () => {
  const docs = [documentDouble('about:blank'), documentDouble(TOP), documentDouble(TOP, {
    frames: [frame('https://embed.example/player', null, { inaccessible: true })],
    nodes: [media('https://cdn.example/movie.mp4')]
  })];
  for (const doc of docs) {
    const serialized = combinedScript.runInNewContext({ document: doc, URL }, { timeout: 1000 });
    assert.ok(Buffer.byteLength(serialized, 'utf8') <= 112 * 1024 + 128);
    const result = JSON.parse(serialized);
    assert.deepEqual(result.frames, scanFrames(doc));
    assert.deepEqual(result.media, scanMedia(doc));
    assert.deepEqual(result.links, []);
  }
  const populated = JSON.parse(combinedScript.runInNewContext({ document: docs[2], URL }, { timeout: 1000 }));
  assert.equal(populated.frames[0].documentUrl, 'https://embed.example/player');
  assert.equal(populated.media[0].documentUrl, TOP);
});
