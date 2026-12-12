'use strict';
// Dedicated ephemeral browser, offline, synthetic data only. All pages enter via the hub.
const {chromium}=require(process.env.PLAYWRIGHT_MODULE||'playwright');
const path=require('node:path');
const {pathToFileURL}=require('node:url');
const assert=require('node:assert/strict');
const root=process.env.OMNI_CANDIDATE_DIR||__dirname;
const hub=pathToFileURL(path.join(process.env.OMNI_RELEASE_ROOT || path.join(root,'..','build'),'index.html')).href;
const keys={
  search:'omniflow.search.standalone.v1',todo:'omniflow.todo.demo.v1',media:'omniflow.media.demo.v1',
  notes:'omniflow.notes.local-demo.v2',home:'omniflow.home.sandbox.v1',
  actions:'omniflow.actions.local-demo.v1',browser:'omniflow.browser.fixture.v2.clip',rss:'omniflow.rss.demo.v1',ai:'omniflow.ai.demo.v1.'
};
const changes={
  actions: async p=>{
    for(const kind of ['pick','confirm']){
      for(const id of ['notes','todo'])await p.locator('label[for="'+kind+'-'+id+'"]').tap();
      await p.locator('#advance').tap();
    }
    assert.match(await p.locator('.receipt-banner').innerText(),/执行成功/);
    for(const id of ['notes','todo'])assert.equal(await p.locator('[data-written="'+id+'"]').innerText(),'+1');
  },
  browser: async p=>{
    await p.getByRole('button',{name:'添加书签',exact:true}).tap();
    await p.locator('[data-action="reader"]:visible').first().tap();
    await p.locator('.sentence').nth(1).tap();
    await p.locator('[data-action="excerpt"]:visible').first().tap();
    await p.locator('#sheet [data-action="confirm-send"]').tap();
    assert.match(await p.locator('#sheet-title').innerText(),/模拟 Notes 已接收/);
  },
  rss: async p=>{
    await p.locator('[data-key="star-light"]:visible').tap();
    await p.locator('[data-key="open-light"]:visible').tap();
    await p.locator('button[data-act="excerpt"]:visible').tap();
    await p.locator('button[data-act="confirm-save"]:visible').tap();
    assert.match(await p.locator('#toast').innerText(),/Notes/);
    await p.locator('button[data-act="back"]:visible').tap();
    await p.locator('#feed').waitFor({state:'visible'});
  },
  ai: async p=>{
    await p.locator('input[value="notes-1"]').tap();
    await p.locator('#review').tap();
    await p.locator('[data-act="organize"]').tap();
    await p.locator('.workspace.results').waitFor();
    await p.locator('.destination.notes').tap();
    await p.locator('#commit').tap();
    assert.ok(await p.evaluate(()=>JSON.parse(localStorage.getItem('omniflow.ai.demo.v1.records'))[0].notes));
  },
  search: async p=>{
    await p.locator('#current-default').click();
    await p.locator('[data-set-default="wiki"]').click();
  },
  todo: async p=>{
    await p.locator('[data-do=new]:visible').click();
    await p.locator('#task-title').fill('展览策划样例');
    await p.locator('#sheet button[type=submit]').click();
  },
  media: async p=>{
    await p.locator('#library [data-id=city][data-act=add]').click();
    assert.equal(await p.locator('#queue-count').innerText(),'4');
  },
  notes: async p=>{
    await p.locator('[data-action=new]:visible').click();
    await p.locator('#title').fill('纸张纹理记录');
    await p.locator('#body').fill('冷压纸张的样例记录');
    await p.locator('#save').click();
  },
  home: async p=>{
    await p.locator('#main .board [data-widget="todo"] button').click();
    await p.getByRole('button',{name:'模拟断开来源',exact:true}).click();
    assert.match(await p.locator('#main .board [data-widget="todo"]').innerText(),/来源不可用/);
  }
};
let actionOrigin;
async function state(page) {
  const values=await page.evaluate(keys=>Object.fromEntries(Object.entries(keys).map(([name,key])=>[name,name==='ai'?JSON.stringify(Object.keys(localStorage).filter(k=>k.startsWith(key)).sort().map(k=>[k,localStorage.getItem(k)])):localStorage.getItem(key)])),keys);
  // Actions commits its own receipts in IndexedDB. Only read that database from the Actions test page.
  values.actions=await actionOrigin.evaluate(database=>new Promise((resolve,reject)=>{
    const req=indexedDB.open(database);
    req.onupgradeneeded=()=>req.transaction.abort();
    req.onerror=()=>reject(req.error);
    req.onsuccess=()=>{
      const db=req.result,tx=db.transaction('sandbox','readonly'),get=tx.objectStore('sandbox').get('state');
      get.onsuccess=()=>{db.close();resolve(JSON.stringify(get.result));};
      get.onerror=()=>{db.close();reject(get.error);};
    };
  }),keys.actions);
  assert.ok(values.actions,'未读取到 Actions 回执数据库');
  return values;
}
(async()=>{
  const browser=await chromium.launch({headless:true,executablePath:process.env.CHROME_BIN||undefined});
  try {
    const ctx=await browser.newContext({viewport:{width:390,height:844},isMobile:true,hasTouch:true,locale:'zh-CN',offline:true,serviceWorkers:'block',reducedMotion:'reduce'});
    ctx.setDefaultTimeout(5000);
    const issues=[],pages={};
    ctx.on('request',request=>{if(!/^(?:file|data|blob):/.test(request.url()))issues.push(request.url())});
    ctx.on('page',p=>{p.on('pageerror',e=>issues.push(e.message));p.on('popup',()=>issues.push('unexpected popup'))});
    for(const slug of Object.keys(keys)){
      const p=pages[slug]=await ctx.newPage();
      await p.goto(hub);
      const href='./'+slug+'/index.html';
      await p.locator('a[href="'+href+'"]').tap();
      await p.waitForURL(new URL(href,hub).href);
    }
    actionOrigin=pages.actions;
    await actionOrigin.locator('#advance').waitFor({state:'visible'});
    const current=await state(pages.search);
    for(const p of Object.values(pages))assert.deepEqual(await state(p),current,'需在一个共享存储的浏览器上下文运行');
    for(const [slug,p] of Object.entries(pages)) {
      await p.bringToFront();
      const before=await state(p);
      await changes[slug](p);
      const after=await state(p);
      assert.notEqual(after[slug],before[slug],slug+' 未写入');
      for (const other of Object.keys(keys))if(other!==slug)assert.equal(after[other],before[other],slug+' 影响 '+other);
      for(const other of Object.values(pages))assert.deepEqual(await state(other),after,'跨页面存储不一致');
      console.log('通过 · '+slug+' 写入，其他 '+(Object.keys(keys).length-1)+' 个应用的存储值不变');
    }
    const result=await state(pages.home);
    assert.equal(JSON.parse(result.search).defaultId,'wiki');
    assert.ok(JSON.parse(result.todo).tasks.some(t=>t.title==='展览策划样例'));
    assert.ok(JSON.parse(result.media).queue.includes('city'));
    assert.ok(JSON.parse(result.notes).notes.some(n=>n.title==='纸张纹理记录'));
    assert.equal(JSON.parse(result.home).providers.todo,false);
    for (const p of Object.values(pages))await p.reload();
    await pages.todo.getByRole('button',{name:'展览策划样例',exact:true}).waitFor();
    assert.match(await pages.search.locator('#default-run').getAttribute('aria-label'),/维基百科/);
    assert.equal(await pages.media.locator('#queue-count').innerText(),'4');
    await pages.notes.locator('#query').fill('冷压纸张');
    assert.equal(await pages.notes.locator('#notes .note-title').innerText(),'纸张纹理记录');
    assert.match(await pages.home.locator('#main .board [data-widget="todo"]').innerText(),/来源不可用/);
    assert.equal(await pages.actions.locator('#badge').innerText(),'1');
    assert.equal(await pages.browser.getByRole('button',{name:'移除书签',exact:true}).count(),1);
    assert.equal(await pages.rss.locator('[data-key="star-light"]:visible').getAttribute('aria-pressed'),'true');
    assert.ok(await pages.ai.evaluate(()=>JSON.parse(localStorage.getItem('omniflow.ai.demo.v1.records'))[0].notes));
    assert.deepEqual(issues,[]);
    assert.equal(ctx.pages().length,Object.keys(keys).length);
    console.log('通过 · Chromium '+browser.version()+' · 390×844 同一上下文，刷新后各项可见状态正常。Home 模拟断开 Todo 未改动 Todo 原数据，无外部请求或脚本异常。');
    await ctx.close();
  } finally {await browser.close();}
})().catch(e=>{console.error(e);process.exitCode=1});
