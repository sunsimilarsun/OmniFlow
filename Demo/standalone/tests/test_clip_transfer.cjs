'use strict';
// 只通过页面交互和下载文件交接，两个临时上下文不共享存储。
const assert = require('node:assert/strict');
const fs = require('node:fs/promises');
const os = require('node:os');
const path = require('node:path');
const { pathToFileURL } = require('node:url');
const { chromium } = require('playwright');

const root = path.resolve(process.env.OMNI_RELEASE_ROOT || path.join(__dirname, '..', 'build'));
const hub = pathToFileURL(path.join(root, 'index.html')).href;

async function check(browser, width, height) {
  const folder = await fs.mkdtemp(path.join(os.tmpdir(), 'omniflow-clip-'));
  const contexts = [], issues = [];
  const mobile = width < 600;
  const hit = node => mobile ? node.tap() : node.click();
  async function open(id) {
    const context = await browser.newContext({
      viewport: { width, height }, offline: true, acceptDownloads: true,
      isMobile: mobile, hasTouch: mobile
    });
    contexts.push(context);
    context.setDefaultTimeout(8000);
    context.on('request', req => {
      if (!/^(file|data|blob):/.test(req.url())) issues.push('意外外部请求');
    });
    const page = await context.newPage();
    page.on('pageerror', e => issues.push(e.message));
    await page.goto(hub);
    const href = './' + id + '/index.html';
    await hit(page.locator('a[href="' + href + '"]'));
    await page.waitForURL(new URL(href, hub).href);
    return page;
  }

  try {
    const source = await open('browser');
    const title = await source.locator('#view h1').innerText();
    const label = await source.locator('.mast-logo strong').innerText();
    await hit(source.locator('#chrome .read-button'));
    const sentence = source.locator('#prose .sentence').nth(1);
    const text = await sentence.textContent();
    await hit(sentence);
    await hit(source.locator('[data-action=export]'));
    assert.equal(await source.locator('.clip-preview blockquote').innerText(), text);
    const [download] = await Promise.all([
      source.waitForEvent('download'), hit(source.locator('#sheet [data-action=download]'))
    ]);
    assert.match(download.suggestedFilename(), /^omniflow-clip-[0-9a-f]{16}\.json$/);
    const file = path.join(folder, download.suggestedFilename());
    await download.saveAs(file);
    const raw = await fs.readFile(file);
    const clip = JSON.parse(raw.toString('utf8'));
    assert.equal(clip.schema, 'omniflow.clip/v1');
    assert.equal(clip.title, title);
    assert.equal(clip.text, text);
    assert.equal(clip.source.label, label);
    await source.close();

    const target = await open('notes');
    const find = selector => target.locator(selector);
    const count = async () => Number(await find('#all-count').textContent());
    const initial = await count();
    async function choose(stage, input = file) {
      await hit(find('[data-action=import]:visible').first());
      const [picker] = await Promise.all([target.waitForEvent('filechooser'), hit(find('#choose-file'))]);
      await picker.setFiles(input);
      await find('#modal[data-file-stage=' + stage + ']').waitFor();
      if (stage === 'preview') {
        assert.equal(await find('#import-panel .file-id').textContent(), clip.id);
        assert.equal(await find('#import-panel .import-text').textContent(), text);
      } else {
        assert.equal(await find('#confirm-import').count(), 0);
      }
    }
    async function cancel() {
      await hit(find('#modal-actions').getByRole('button', {name: '取消', exact: true}));
      await find('#modal').waitFor({state: 'hidden'});
    }
    await choose('preview');
    await cancel();
    await target.reload();
    assert.equal(await count(), initial);
    await choose('preview');
    await hit(find('#confirm-import'));
    assert.equal(await find('#article .paper-title').textContent(), title);
    assert.equal(await find('#article .plain-note p').textContent(), text);
    assert.equal(await find('#article .file-origin .import-label').textContent(), label);
    if (await find('#return').isVisible()) await hit(find('#return'));
    await target.reload();
    assert.equal(await count(), initial + 1);
    await choose('duplicate');
    assert.equal(await find('#import-panel .file-id').textContent(), clip.id);
    await cancel();
    await choose('error', {
      name: 'truncated.json', mimeType: 'application/json', buffer: raw.subarray(0, raw.lastIndexOf(0x7d))
    });
    assert.equal(await find('#modal').getAttribute('data-error'), 'JSON');
    await cancel();
    assert.equal(await count(), initial + 1);
    assert.deepEqual(await fs.readFile(file), raw);
    assert.deepEqual(issues, []);
    console.log(width + '×' + height + ' · 同文件导入、取消、确认、去重与损坏文件拒绝通过');
  } finally {
    for (const context of contexts) await context.close();
    await fs.rm(folder, {recursive: true, force: true});
  }
}

(async () => {
  const browser = await chromium.launch({executablePath: process.env.CHROME_BIN || undefined});
  try {
    for (const [w,h] of [[360,780],[390,844],[1440,960]]) await check(browser,w,h);
  } finally {
    await browser.close();
  }
})().catch(error => {console.error(error); process.exitCode = 1;});
