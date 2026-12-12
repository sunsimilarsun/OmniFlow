'use strict';
// 从产物入口和单体地址实际打开页面。只用临时离线上下文，不访问用户配置。
const assert = require('node:assert/strict');
const path = require('node:path');
const fs = require('node:fs');
const { pathToFileURL } = require('node:url');
const { chromium } = require(process.env.PLAYWRIGHT_MODULE || 'playwright');
const apps = [
  {
    "id": "search",
    "name": "Search",
    "group": "查找阅读"
  },
  {
    "id": "browser",
    "name": "Browser",
    "group": "查找阅读"
  },
  {
    "id": "media",
    "name": "Media",
    "group": "媒体工具"
  },
  {
    "id": "notes",
    "name": "Notes",
    "group": "记录整理"
  },
  {
    "id": "todo",
    "name": "Todo",
    "group": "记录整理"
  },
  {
    "id": "rss",
    "name": "RSS",
    "group": "查找阅读"
  },
  {
    "id": "ai",
    "name": "AI",
    "group": "记录整理"
  },
  {
    "id": "home",
    "name": "Home",
    "group": "媒体工具"
  },
  {
    "id": "actions",
    "name": "Actions",
    "group": "媒体工具"
  }
];
const flows = require('./test_workflows.cjs');
const root = path.resolve(process.env.OMNI_RELEASE_ROOT || path.join(__dirname, '..','build'));
const hub = pathToFileURL(path.join(root, 'index.html')).href;
const requested = new Set(process.argv.slice(2));
const runApps = requested.size ? apps.filter(app => requested.has(app.id)) : apps;
assert.ok(!requested.size || runApps.length === requested.size, '应用名称不匹配');
const href = id => './' + id + '/index.html';
const address = id => new URL(href(id), hub).href;
const sizes = [[1400,900], [390,844], [360,640]];
const allowed = ['index.html', ...apps.map(app => app.id + '/index.html')].sort();
const list = fs.readdirSync(root, {recursive:true}).map(name => name.split(path.sep).join('/'));
const files = list.filter(name => {
  const stat = fs.lstatSync(path.join(root,name));
  assert.ok(!stat.isSymbolicLink(), '不允许分发软链接 ' + name);
  return !stat.isDirectory();
}).sort();
assert.deepEqual(files, allowed, '生成目录只能包含总入口与九个独立页面');
async function layout(page) {
  assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth + 1),
    '横向溢出 ' + page.url());
}
async function checkSearch(page, tap, isDirect) {
  const input = page.locator('#query');
  assert.equal(await input.inputValue(), '');
  if (isDirect) {
    await input.fill('@wiki 松林');
    await input.press('Enter');
  } else {
    await input.fill('xj');
    await tap(page.locator('#results [data-result="photo"]'));
  }
  const dialog = page.locator('#overlay[open]');
  await dialog.waitFor();
  assert.equal(await page.locator('#dialog-title').innerText(), '交接预览');
  assert.match(await dialog.innerText(), isDirect ? /维基百科/ : /相机 · 拍照模式/);
  if (isDirect) assert.match(await dialog.innerText(), /松林/);
  await layout(page);
  await tap(page.locator('#close-overlay'));
  await dialog.waitFor({ state: 'hidden' });
  assert.equal(await input.inputValue(), isDirect ? '@wiki 松林' : 'xj');
}
async function checkTodo(page, tap, isDirect, name) {
  const key = 'omniflow.todo.demo.v1';
  const searchKey = 'omniflow.search.standalone.v1';
  const read = k => page.evaluate(item => localStorage.getItem(item), k);
  const title = page.locator('#headline h1');
  assert.equal(await title.innerText(), '今日');
  const task = page.locator('.task').filter({has:page.getByRole('button',{name,exact:true})});
  const press = selector => tap(page.locator(selector));
  const nav = id => press('[data-do="nav"][data-id="' + id + '"]:visible');
  const submit = () => press('#sheet button[type=submit]');
  const row = action => tap(task.locator('[data-do="' + action + '"]').first());
  if (isDirect) {
    assert.equal(await task.count(),1);
    assert.match(await task.innerText(),/1\/2/);
    await nav('inboxView');
    const before = await read(key);
    await press('[data-do="preview"][data-id="ai-reading"]');
    assert.equal(await page.locator('#sheet-title').innerText(), '交接预览');
    await page.locator('#task-title').fill('模拟交接先取消');
    await press('#sheet .sheet-foot [data-do="close"]');
    assert.equal(await read(key), before, '取消交接后不能写入');
    assert.equal(await page.locator('.packet').count(),2);
    return;
  }
  const searchState = await read(searchKey);
  const prior = await read(key);
  await press('[data-do="new"]:visible');
  await page.locator('#task-title').fill('   ');
  await submit();
  await page.locator('#error').waitFor({state:'visible'});
  assert.equal(await read(key),prior);
  await page.locator('#task-title').fill(name);
  await tap(page.getByRole('button',{name:'明天',exact:true}));
  for (const child of ['准备示例照片','校对展览时间']) {
    await page.locator('#new-step').fill(child);
    await press('[data-do="add-step"]');
  }
  await layout(page);
  await submit();
  await nav('today');
  assert.equal(await task.count(),0);
  await nav('all');
  await row('edit');
  await tap(page.getByRole('button',{name:'今天',exact:true}));
  await submit();
  await nav('today');
  await row('children');
  await row('sub');
  assert.match(await task.innerText(),/1\/2/);
  await row('toggle');
  assert.match(await task.innerText(),/2\/2/);
  await press('#notice button');
  assert.match(await task.innerText(),/1\/2/);
  await page.reload();
  assert.match(await task.innerText(),/1\/2/);
  assert.equal(await read(searchKey), searchState, 'Todo 不能改写 Search 设置');
}
async function run(browser, width, height) {
  const mobile = width < 600;
  const tap = locator => mobile ? locator.tap() : locator.click();
  const context = await browser.newContext({
    viewport: {width,height}, isMobile: mobile, hasTouch: mobile, locale:'zh-CN',
    offline:true, serviceWorkers:'block', reducedMotion:'reduce', deviceScaleFactor:1
  });
  context.setDefaultTimeout(5000);
  const issues = [];
  context.on('request', req => {
    if (!/^(file|data|blob):/.test(req.url())) issues.push('外部请求 ' + req.url());
  });
  context.on('page', p => {
    p.on('pageerror', err => issues.push(err.message));
    p.on('popup', () => issues.push('意外打开新窗口'));
  });
  try {
    const page = await context.newPage();
    await page.goto(hub);
    assert.equal(await page.locator('article').count(), apps.length);
    assert.equal(await page.locator('article a').count(), apps.length);
    assert.ok((await page.locator('.meta').innerText()).includes(apps.length + ' / ' + apps.length));
    await layout(page);
    if (process.env.SCREENSHOT_DIR) {
      fs.mkdirSync(process.env.SCREENSHOT_DIR,{recursive:true});
      await page.screenshot({path:path.join(process.env.SCREENSHOT_DIR,'hub-'+width+'.png'),fullPage:true});
    }
    for (const [i,app] of apps.entries()) {
      const card = page.locator('article').nth(i);
      assert.ok((await card.locator('h2').innerText()).includes(app.name));
      assert.equal(await card.getAttribute('data-status'), '可试用');
      assert.equal(await card.locator('a').getAttribute('href'), href(app.id));
    }
    const field = page.getByRole('searchbox');
    const count = async n => assert.equal(await page.locator('article:visible').count(), n);
    for (const s of (['查找阅读','记录整理','媒体工具'])) {
      await tap(page.getByRole('button',{name:s,exact:true}));
      await count(apps.filter(app => (app.group) === s).length);
    }
    await field.fill('找不到这个应用 01234');
    await count(0);
    await tap(page.locator('#empty button'));
    await count(apps.length);
    assert.equal(await field.inputValue(),'');
    for (const app of runApps) {
      const selected=app.group;
      await tap(page.getByRole('button',{name:selected,exact:true}));
      await field.fill(app.name);
      await count(1);
      const link = page.locator('a[href="' + href(app.id) + '"]');
      if (!mobile) {
        await field.focus();
        await field.press('Tab');
        assert.ok(await link.evaluate(node=>node===document.activeElement),'按 Tab 应可到达匹配应用');
        await page.keyboard.press('Enter');
      } else {
        await tap(link);
      }
      await page.waitForURL(address(app.id));
      await layout(page);
      if (process.env.SCREENSHOT_DIR) {
        await page.screenshot({path:path.join(process.env.SCREENSHOT_DIR,app.id+'-'+width+'.png'),animations:'disabled'});
      }
      if (app.id === 'search') await checkSearch(page,tap,false);
      const item = '筹备示例小展 ' + width;
      if (app.id === 'todo') await checkTodo(page,tap,false,item);
      if (flows[app.id]) await flows[app.id](page, tap, false);
      await page.goBack();
      await page.waitForURL(hub);
      await page.locator('article a:visible').first().waitFor();
      assert.equal(await field.inputValue(), app.name, '返回后应保留筛选文本');
      assert.equal(await page.locator('nav [aria-pressed="true"]').innerText(), selected, '返回后应保留筛选状态');
      await count(1);
      const direct = await context.newPage();
      await direct.goto(address(app.id));
      assert.equal(direct.url(),address(app.id));
      assert.ok((await direct.locator('body').innerText()).trim());
      await layout(direct);
      if (app.id === 'search') await checkSearch(direct,tap,true);
      if (app.id === 'todo') {
        await checkTodo(direct,tap,true,item);
        console.log('通过 · Todo · 拦截空标题、明天改今天、子任务、完成与撤销、刷新、直达保留、取消交接不写入');
      }
      if (flows[app.id]) await flows[app.id](direct, tap, true);
      await direct.close();
      console.log('通过 · ' + width + '×' + height + ' · ' + app.name + ' · '+(mobile?'触控点按':'键盘 Tab 和回车')+'、核心操作、返回、筛选恢复、相对路径直达');
    }
    assert.deepEqual(issues, []);
    assert.equal(context.pages().length, 1);
    console.log('通过 · ' + width + '×' + height + ' · 计数、筛选、空结果与清除、无横向溢出、额外请求和脚本错误 0');
  } finally {
    await context.close();
  }
}
(async () => {
  const browser = await chromium.launch({executablePath:process.env.CHROME_BIN || undefined,headless:true});
  try {
    console.log('Chromium ' + browser.version() + ' · file:// · 离线入口 ' + apps.length);
    for (const size of sizes) await run(browser,...size);
  } finally { await browser.close(); }
})().catch(err => { console.error(err); process.exitCode=1; });
