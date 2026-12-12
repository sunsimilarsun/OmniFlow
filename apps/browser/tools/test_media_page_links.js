#!/usr/bin/env node
'use strict';

// Executes the production passive scan against synthetic DOMs; no remote files or playback.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const { test } = require('node:test');
const source = fs.readFileSync(path.join(__dirname, '../app/src/main/java/dev/omniflow/omniflow/BrowserMediaPageLinks.kt'), 'utf8');
const match = source.match(/val SCAN_JS\s*=\s*"""([\s\S]*?)"""\.trimIndent\(\)/);
assert.ok(match);
assert.ok(!match[1].includes('${'));
const script = new vm.Script(match[1]);
const PAGE = 'https://page.example/Top%E6%8E%92%E8%A1%8C%E6%A6%9C';
const ORIGIN = new URL(PAGE).origin;
function link(href, attrs = {}, text = '') {
  return { href, textContent: text, getAttribute(name) { return attrs[name] ?? null; } };
}
function doc(url = PAGE, links = [], frames = []) {
  let reads = 0;
  const counted = new Proxy(links, {get(target, key) {
    if (/^\d+$/.test(String(key))) reads++;
    return Reflect.get(target, key);
  }});
  return {baseURI: url + '/', URL: url, defaultView: {location: {href: url, origin: new URL(url).origin}},
    querySelectorAll(selector) {
      if (selector === 'a[href]') return counted;
      if (selector === 'iframe') return frames;
      throw Error('Unexpected selector: ' + selector);
    }, reads: () => reads};
}
function scan(document) {
  const globals = {document, URL};
  for (const name of ['fetch', 'XMLHttpRequest', 'MutationObserver', 'PerformanceObserver']) {
    Object.defineProperty(globals, name, {get() { throw Error('No network or hooks'); }});
  }
  const raw = script.runInNewContext(globals, {timeout: 1000});
  assert.ok(Buffer.byteLength(raw, 'utf8') <= 32768);
  const rows = JSON.parse(raw);
  assert.ok(rows.length <= 40);
  return rows;
}
test('directory entries preserve exact signed href and descriptive names without requesting media', () => {
  const href = PAGE + '/song.m4a?sig=a%2Bb#position';
  const name = {getAttribute() { return 'Song.m4a'; }};
  const anchor = link(href, {}, 'Song.m4a 12 MB');
  anchor.querySelector = selector => { assert.equal(selector, '[title]'); return name; };
  const rows = scan(doc(PAGE, [anchor]));
  assert.equal(rows[0].url, href.split('#')[0]);
  assert.equal(rows[0].title, 'Song.m4a');
  assert.equal(rows[0].documentUrl, PAGE);
  assert.equal(rows[0].hint, undefined);
});
test('only complete media suffixes qualify, independent of query hints or API names', () => {
  const names = ['song.mp3', 'sound.FLAC', 'voice.opus', 'clip.mp4', 'master.m3u8', 'media.mpd',
    'preview?type=audio', 'part.ts', 'chunk.m4s', 'key.bin', 'cover.jpg', 'music.js', 'song.m4a/path'];
  assert.deepEqual(scan(doc(PAGE, names.map(name => link(ORIGIN + '/' + name)))).map(r => r.url),
    names.slice(0, 6).map(name => ORIGIN + '/' + name));
});
test('duplicate and unsafe anchors are omitted and base URI only resolves real relative hrefs', () => {
  const document = doc(PAGE, [link('song.mp3'), link(PAGE + '/song.mp3'),
    link('javascript:play()'), link('file:///song.mp3'), link('blob:' + ORIGIN + '/a'),
    link('https://account:secret@page.example/song.mp3'), link(ORIGIN + '/bad%zz.mp3')]);
  assert.deepEqual(scan(document).map(r => r.url), [PAGE + '/song.mp3']);
});
test('node reads, output count, title and UTF-8 payload are bounded', () => {
  const noMedia = doc(PAGE, Array.from({length: 1000}, (_, i) => link(ORIGIN + '/' + i + '.txt')));
  assert.equal(scan(noMedia).length, 0);
  assert.equal(noMedia.reads(), 240);
  const many = scan(doc(PAGE, Array.from({length: 100}, (_, i) => link(ORIGIN + '/' + i + '.m4a', {title: '音'.repeat(500)}))));
  assert.equal(many.length, 40);
  assert.ok(many.every(r => r.title.length === 160));
  const wide = scan(doc(PAGE, Array.from({length: 100}, (_, i) => link(ORIGIN + '/' + 'x'.repeat(1700) + i + '.mp3'))));
  assert.ok(wide.length > 0 && wide.length < 40);
});
test('same-origin iframe links retain their actual owner and cross-origin documents are skipped', () => {
  const own = doc(ORIGIN + '/frame', [link(ORIGIN + '/own.mp3')]);
  const foreign = doc('https://foreign.example/player', [link('https://foreign.example/foreign.mp3')]);
  const rows = scan(doc(PAGE, [], [{contentDocument: own}, {contentDocument: foreign}]));
  assert.deepEqual(rows.map(r => r.url), [ORIGIN + '/own.mp3']);
  assert.equal(rows[0].documentUrl, ORIGIN + '/frame');
});
test('fresh scans discover later links without retained state and do not retain removed anchors', () => {
  const anchors = [];
  const document = doc(PAGE, anchors);
  assert.deepEqual(scan(document), []);
  anchors.push(link(ORIGIN + '/late.m4a'));
  assert.equal(scan(document).length, 1);
  anchors.length = 0;
  assert.deepEqual(scan(document), []);
});
