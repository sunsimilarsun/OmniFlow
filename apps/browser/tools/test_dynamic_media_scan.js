#!/usr/bin/env node
'use strict';

// Runs the production JavaScript, without Android, a server, or external requests.
// These DOM/Performance doubles test scan boundaries; they do not prove WebView
// ResourceTiming coverage, real playback, or Android lifecycle behavior.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const { test } = require('node:test');

const sourceDirectory = path.resolve(__dirname, '../app/src/main/java/dev/omniflow/omniflow');
const sniffer = fs.readFileSync(path.join(sourceDirectory, 'MediaSniffer.kt'), 'utf8');
const delegated = /val DOM_SCAN_JS\s*=\s*BrowserDynamicMediaSources\.SCAN_JS/.test(sniffer);
const source = delegated
  ? fs.readFileSync(path.join(sourceDirectory, 'BrowserDynamicMediaSources.kt'), 'utf8')
  : sniffer;
const constant = delegated ? 'SCAN_JS' : 'DOM_SCAN_JS';
const match = source.match(new RegExp('val ' + constant + '\\s*=\\s*"""([\\s\\S]*?)"""\\.trimIndent\\(\\)'));
assert.ok(match, 'Production scan constant must be found; never substitute a test implementation');
assert.ok(!match[1].includes('${'), 'Harness must be updated if Kotlin string interpolation is introduced');
const scanScript = new vm.Script(match[1], { filename: constant + '.production.js' });
const ORIGIN = 'https://fixture.example';

function media(url, options = {}) {
  const attributes = { src: url, ...options.attributes };
  return {
    tagName: options.tagName || 'VIDEO', currentSrc: url, src: url,
    mediaKeys: options.protected ? Object.freeze({}) : null,
    parentElement: options.parent || null,
    videoWidth: options.width || 0, videoHeight: options.height || 0,
    getAttribute(name) { return attributes[name] ?? null; }
  };
}

function documentDouble({ nodes = [], records = [], frames = [], origin = ORIGIN, performance } = {}) {
  const metrics = { resourceCalls: 0, mutations: 0, nodeReads: 0, entryReads: 0 };
  const countedNodes = new Proxy(nodes, {
    get(target, key) {
      if (/^\d+$/.test(String(key))) metrics.nodeReads++;
      return Reflect.get(target, key);
    }
  });
  const countedEntries = new Proxy(records, {
    get(target, key) {
      if (/^\d+$/.test(String(key))) metrics.entryReads++;
      return Reflect.get(target, key);
    }
  });
  const defaultPerformance = Object.freeze({
    getEntriesByType(type) {
      assert.equal(type, 'resource');
      metrics.resourceCalls++;
      return countedEntries;
    },
    clearResourceTimings() { metrics.mutations++; throw new Error('Must not clear page timings'); },
    setResourceTimingBufferSize() { metrics.mutations++; throw new Error('Must not change page timings'); }
  });
  const doc = {
    baseURI: origin + '/page.html', URL: origin + '/page.html',
    defaultView: { location: { origin, href: origin + '/page.html' }, performance: performance === undefined ? defaultPerformance : performance },
    querySelectorAll(selector) {
      if (selector === 'video,audio,source') return countedNodes;
      if (selector === 'iframe') return frames;
      throw new Error('Unexpected DOM selector: ' + selector);
    }
  };
  return { doc, metrics };
}

function runScan(fixture) {
  let forbiddenAccesses = 0;
  const globals = { document: fixture.doc, URL };
  for (const name of ['fetch', 'XMLHttpRequest', 'MediaSource', 'PerformanceObserver']) {
    Object.defineProperty(globals, name, {
      get() { forbiddenAccesses++; throw new Error('Passive snapshot must not access ' + name); },
      set() { forbiddenAccesses++; throw new Error('Passive snapshot must not replace ' + name); }
    });
  }
  globals.window = globals;
  const serialized = scanScript.runInNewContext(globals, { timeout: 1000 });
  assert.equal(forbiddenAccesses, 0, 'No hooks, network requests, or persistent observer');
  assert.equal(fixture.metrics.mutations, 0, 'Page resource history remains unchanged');
  assert.equal(typeof serialized, 'string');
  assert.ok(Buffer.byteLength(serialized, 'utf8') <= 64 * 1024, 'Serialized UTF-8 payload is bounded');
  const rows = JSON.parse(serialized);
  assert.ok(Array.isArray(rows));
  assert.ok(rows.length <= 40, 'Total result count is bounded');
  assert.ok(rows.filter(row => row.source === 'performance').length <= 24, 'Resource history has its own limit');
  assert.ok(rows.every(row => typeof row.url === 'string' && row.url.length <= 2048));
  return rows;
}

const resource = (name, initiatorType = 'fetch') => ({ name, initiatorType });
const urls = rows => rows.map(row => row.url);

test('DOM media retains title, dimensions, and source ownership', () => {
  const owner = media(ORIGIN + '/movie.mp4', { width: 1280, height: 720, attributes: { title: '演示'.repeat(100) } });
  const fixture = documentDouble({ nodes: [owner, media(ORIGIN + '/sound', { tagName: 'AUDIO' })] });
  const rows = runScan(fixture);
  assert.equal(rows[0].source, 'dom');
  assert.equal(rows[0].title.length, 160);
  assert.equal(rows[0].width, 1280);
  assert.equal(rows[0].height, 720);
  assert.equal(rows[1].hint, 'audio');
});

test('only complete media suffixes qualify as Performance hints', () => {
  const extensions = ['mp4', 'm4v', 'webm', 'mp3', 'm4a', 'aac', 'ogg', 'oga', 'wav', 'flac', 'opus', 'm3u8', 'mpd'];
  const fixture = documentDouble({ records: extensions.map(ext => resource(ORIGIN + '/asset.' + ext + '?token=fixture#old')) });
  const rows = runScan(fixture);
  assert.equal(rows.length, extensions.length);
  assert.ok(rows.every(row => row.source === 'performance' && !row.url.includes('#')));
  assert.equal(rows.find(row => row.url.includes('.m3u8')).hint, 'hls');
  assert.equal(rows.find(row => row.url.includes('.mpd')).hint, 'dash');
  for (const extension of ['flac', 'opus']) assert.equal(rows.find(row => row.url.includes('.' + extension)).hint, 'audio');
});

test('audio source elements retain their owner or explicit MIME without requiring a suffix', () => {
  const audio = media('', { tagName: 'AUDIO' });
  const video = media('', { tagName: 'VIDEO' });
  const sources = [
    media(ORIGIN + '/audio-get?id=1', { tagName: 'SOURCE', parent: audio }),
    media(ORIGIN + '/audio-get?id=2', { tagName: 'SOURCE', parent: video, attributes: { type: 'audio/ogg' } }),
    media(ORIGIN + '/manifest?id=3', { tagName: 'SOURCE', parent: audio, attributes: { type: 'audio/mpegurl' } })
  ];
  const rows = runScan(documentDouble({ nodes: sources }));
  assert.deepEqual(rows.map(row => row.hint), ['audio', 'audio', 'hls']);
  assert.ok(rows.every(row => row.playerKey));
});

test('picture and detached sources do not crowd an audio player out of the media budget', () => {
  const picture = { tagName: 'PICTURE' };
  const nodes = Array.from({ length: 45 }, (_, i) => media(ORIGIN + '/responsive-' + i + '.webp',
    { tagName: 'SOURCE', parent: picture }));
  nodes.push(media(ORIGIN + '/detached', { tagName: 'SOURCE', attributes: { type: 'audio/ogg' } }));
  nodes.push(media(ORIGIN + '/actual-audio', { tagName: 'AUDIO' }));
  const rows = runScan(documentDouble({ nodes }));
  assert.deepEqual(urls(rows), [ORIGIN + '/actual-audio']);
  assert.equal(rows[0].hint, 'audio');
});

test('API names, query hints, media fragments, keys, and images do not qualify', () => {
  const paths = ['/manifest', '/playlist', '/master/', '/video', '/play?format=m3u8', '/api?url=video.mp4',
    '/part.ts', '/part.m4s', '/part.m4f', '/part.cmfv', '/init.mp4/segment', '/secret.key',
    '/poster.jpg', '/poster.png', '/player.js', '/movie.mp4.json', '/video.mp4/manifest'];
  const fixture = documentDouble({ records: paths.map(p => resource(ORIGIN + p, 'video')) });
  assert.deepEqual(runScan(fixture), []);
});

test('relative, malformed, credential-bearing, blob, and oversized Performance URLs are ignored', () => {
  const bad = ['/relative.mp4', 'not a url', 'https://user:password@fixture.example/file.mp4',
    'blob:https://fixture.example/uuid', 'data:video/mp4;base64,AAAA', 'file:///video.mp4',
    ORIGIN + '/bad%zz.mp4', ORIGIN + '/' + 'a'.repeat(2050) + '.mp4'];
  assert.deepEqual(runScan(documentDouble({ records: bad.map(url => resource(url)) })), []);
});

test('two blobs and a manifest stay independent without inferred title or relationship', () => {
  const fixture = documentDouble({
    nodes: [media('blob:' + ORIGIN + '/first', { attributes: { title: '第一段' } }), media('blob:' + ORIGIN + '/second')],
    records: [resource(ORIGIN + '/unrelated.m3u8')]
  });
  const rows = runScan(fixture);
  assert.equal(rows.length, 3);
  const manifest = rows.find(row => row.source === 'performance');
  assert.deepEqual(Object.keys(manifest).sort(), ['documentUrl', 'hint', 'source', 'url']);
  assert.equal(manifest.documentUrl, ORIGIN + '/page.html');
});

test('deduplication keeps the DOM metadata and never downgrades protected duplicates', () => {
  const url = 'blob:' + ORIGIN + '/duplicate';
  for (const nodes of [[media(url), media(url, { protected: true })], [media(url, { protected: true }), media(url)]]) {
    const rows = runScan(documentDouble({ nodes }));
    assert.equal(rows.length, 1);
    assert.equal(rows[0].hint, 'protected');
  }
  const mp4 = ORIGIN + '/same.mp4';
  const rows = runScan(documentDouble({ nodes: [media(mp4, { attributes: { title: '页面标题' } })], records: [resource(mp4), resource(mp4)] }));
  assert.equal(rows.length, 1);
  assert.equal(rows[0].source, 'dom');
  assert.equal(rows[0].title, '页面标题');
});

test('a protected element within the DOM inspection budget survives a full result list', () => {
  const nodes = Array.from({ length: 40 }, (_, i) => media('blob:' + ORIGIN + '/plain-' + i));
  nodes.push(media('blob:' + ORIGIN + '/protected', { protected: true }));
  const rows = runScan(documentDouble({ nodes }));
  assert.ok(rows.some(row => row.hint === 'protected'));
});

test('same-origin iframe is scanned but cross-origin or inaccessible frame is not', () => {
  const same = documentDouble({ records: [resource(ORIGIN + '/same-frame.mp4')] });
  const foreign = documentDouble({ origin: 'https://foreign.example', records: [resource('https://foreign.example/private.mp4')] });
  const inaccessible = Object.defineProperty({}, 'contentDocument', { get() { throw new Error('SecurityError'); } });
  const fixture = documentDouble({ frames: [{ contentDocument: same.doc }, { contentDocument: foreign.doc }, inaccessible] });
  assert.deepEqual(urls(runScan(fixture)), [ORIGIN + '/same-frame.mp4']);
  assert.equal(foreign.metrics.resourceCalls, 0);
});

test('iframe depth and count are bounded across the whole snapshot', () => {
  const depth3 = documentDouble({ records: [resource(ORIGIN + '/depth3.mp4')] });
  const depth2 = documentDouble({ records: [resource(ORIGIN + '/depth2.mp4')], frames: [{ contentDocument: depth3.doc }] });
  const depth1 = documentDouble({ records: [resource(ORIGIN + '/depth1.mp4')], frames: [{ contentDocument: depth2.doc }] });
  const nested = runScan(documentDouble({ frames: [{ contentDocument: depth1.doc }] }));
  assert.ok(urls(nested).includes(ORIGIN + '/depth2.mp4'));
  assert.ok(!urls(nested).includes(ORIGIN + '/depth3.mp4'));
  assert.equal(depth3.metrics.resourceCalls, 0);
  const children = Array.from({ length: 8 }, (_, i) => documentDouble({ records: [resource(ORIGIN + '/frame-' + i + '.mp4')] }));
  const rows = runScan(documentDouble({ frames: children.map(child => ({ contentDocument: child.doc })) }));
  assert.equal(rows.length, 4);
  assert.ok(children.slice(4).every(child => child.metrics.resourceCalls === 0));
});

test('Performance reads use a shared 240-entry budget and prefer recent entries', () => {
  const records = [resource(ORIGIN + '/too-old.mp4'), ...Array.from({ length: 300 }, (_, i) => resource(ORIGIN + '/script-' + i + '.js'))];
  const child = documentDouble({ records: [resource(ORIGIN + '/child.mp4')] });
  const fixture = documentDouble({ records, frames: [{ contentDocument: child.doc }] });
  assert.deepEqual(runScan(fixture), []);
  assert.equal(fixture.metrics.entryReads, 240);
  assert.equal(child.metrics.entryReads, 0);
});

test('row caps do not let resource history displace DOM media', () => {
  const records = Array.from({ length: 300 }, (_, i) => resource(ORIGIN + '/history-' + i + '.mp4'));
  assert.equal(runScan(documentDouble({ records })).length, 24);
  const nodes = Array.from({ length: 32 }, (_, i) => media('blob:' + ORIGIN + '/dom-' + i));
  const rows = runScan(documentDouble({ records, nodes }));
  assert.equal(rows.length, 40);
  assert.equal(rows.filter(row => row.source === 'dom').length, 32);
  assert.ok(rows.slice(0, 32).every(row => row.source === 'dom'));
});

test('media inspection stops at 120 elements even when none is eligible', () => {
  const fixture = documentDouble({ nodes: Array.from({ length: 500 }, () => media('')) });
  assert.deepEqual(runScan(fixture), []);
  assert.equal(fixture.metrics.nodeReads, 120);
});

test('UTF-8 byte budget remains valid with long URLs and multibyte titles', () => {
  const nodes = Array.from({ length: 40 }, (_, i) => media(ORIGIN + '/' + 'x'.repeat(1700) + i + '.mp4',
    { attributes: { title: '测试'.repeat(80) } }));
  const rows = runScan(documentDouble({ nodes }));
  assert.ok(rows.length > 0 && rows.length < 40, 'Byte budget applies before the row cap');
});

test('missing or throwing Performance APIs preserve ordinary DOM results', () => {
  const url = ORIGIN + '/still-visible.mp4';
  for (const performance of [null, {}, { getEntriesByType() { throw new Error('Unavailable'); } }]) {
    assert.deepEqual(urls(runScan(documentDouble({ nodes: [media(url)], performance }))), [url]);
  }
});

test('repeated snapshots are deterministic and leave page resource records untouched', () => {
  const record = Object.freeze(resource(ORIGIN + '/stable.m3u8#fragment'));
  const records = Object.freeze([record]);
  const fixture = documentDouble({ records });
  assert.deepEqual(runScan(fixture), runScan(fixture));
  assert.equal(record.name, ORIGIN + '/stable.m3u8#fragment');
  assert.equal(records.length, 1);
});
