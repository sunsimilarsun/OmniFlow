'use strict';
// The workflow checks always start on HTML reached through a relative hub link.
const assert = require('node:assert/strict');
const saved = (page,k) => page.evaluate(key=>localStorage.getItem(key),k);
const mediaKey = 'omniflow.media.demo.v1';
const notesKey = 'omniflow.notes.local-demo.v2';
const homeKey = 'omniflow.home.sandbox.v1';

async function media(p, tap, direct) {
  const click = selector => tap(p.locator(selector));
  const task = p.locator('#offline .task').first();
  if (direct) {
    assert.equal(await task.getAttribute('data-state'),'paused');
    assert.equal(await p.locator('#queue-count').innerText(),'4');
    assert.equal(await p.locator('#name').innerText(),'阅读工作流');
    assert.equal(await p.locator('#state').innerText(),'已暂停');
    await click('#offline [data-act=cancel]');
    assert.equal(await task.getAttribute('data-state'),'canceled');
    return;
  }
  assert.equal(await p.locator('#library .row').count(),6);
  await click('[data-filter="视频"]');
  await click('#library [data-act=choose][data-id=reading]');
  assert.equal(await p.locator('#state').innerText(),'模拟播放中');
  await click('#play');
  await click('[data-act=forward]');
  assert.ok(Number(await p.locator('#seek').inputValue())>=15);
  await click('[data-filter=全部]');
  await click('#library [data-id=city][data-act=add]');
  await click('#tab-queue');
  assert.equal(await p.locator('#queue-count').innerText(),'4');
  await click('#queue [data-id=city][data-act=remove]');
  await click('#undo');
  assert.ok(JSON.parse(await saved(p,mediaKey)).queue.includes('city'));
  await click('#tab-offline');
  await click('[data-act=demo-failure]');
  assert.ok(await p.locator('#interrupt').isChecked());
  await click('#dialog [data-act=create]');
  await click('#offline [data-act=pause]');
  await p.reload();
  assert.equal(await task.getAttribute('data-state'),'paused');
}

async function notes(p, tap, direct) {
  const click = selector=>tap(p.locator(selector));
  const title='展览现场手记';
  const phrase='浅蓝色陶瓷花瓶';
  if (direct) {
    await p.locator('#query').fill(phrase);
    assert.equal(await p.locator('#notes .note-title').innerText(),title+'（修订）');
    return;
  }
  await click('[data-action=new]:visible');
  await p.locator('#title').fill(title);
  await p.locator('#body').fill('参展样本 '+phrase);
  await click('#save');
  assert.equal(await p.locator('#article .paper-title').innerText(),title);
  await click('#edit');
  await p.locator('#title').fill(title+'（修订）');
  await click('#save');
  if (p.viewportSize().width < 800) {
    await p.goBack();
    await p.locator('#library').waitFor({state:'visible'});
  }
  await p.locator('#query').fill(phrase);
  assert.equal(await p.locator('#notes .note-title').innerText(),title+'（修订）');
  const before=await saved(p,notesKey);
  await click('[data-action=clip]:visible');
  await click('.clip-switch button:nth-child(2)');
  assert.match(await p.locator('.clip-preview').innerText(),/每周阅读/);
  await click('#modal-actions .outline');
  assert.equal(await saved(p,notesKey),before,'取消摘录不应写入');
}

async function home(p,tap,direct) {
  const widget = name=>p.locator('#main .board [data-widget="'+name+'"]');
  const btn = async name=>{
    const sheet=p.locator('#sheet[open]');
    const root=(await sheet.count()) ? sheet : p.locator('#main');
    await tap(root.getByRole('button',{name,exact:true}));
  };
  if (direct) {
    assert.equal(JSON.parse(await saved(p,homeKey)).saved.columns,6);
    assert.match(await widget('week').innerText(), /来源不可用/);
    await tap(widget('todo').locator('button'));
    await btn('恢复模拟来源');
    assert.match(await widget('todo').innerText(), /09:38/);
    return;
  }
  await btn('添加组件');
  await btn('添加本周完成');
  await btn('6 列');
  await btn('预览');
  assert.equal(await widget('week').count(),1);
  await btn('保存布局');
  await p.reload();
  assert.equal(JSON.parse(await saved(p,homeKey)).saved.columns,6);
  const prior=await widget('notes').innerText();
  await tap(widget('todo').locator('button'));
  await btn('模拟断开来源');
  assert.match(await widget('week').innerText(), /来源不可用/);
  assert.match(await widget('todo').innerText(), /来源不可用/);
  assert.equal(await widget('notes').innerText(),prior);
}
async function actions(p,tap,direct) {
  const click=s=>tap(p.locator(s));
  const total=async n=>{
    for(const id of ['notes','todo'])assert.equal(await p.locator('[data-total="'+id+'"]').innerText(),String(n));
  };
  if(direct) {
    await total(1);
    assert.equal(await p.locator('#badge').innerText(),'2');
    return;
  }
  await total(0);
  for(const id of ['notes','todo'])await click('label[for="pick-'+id+'"]');
  await click('#advance');
  await click('label[for="confirm-notes"]');
  assert.ok(await p.locator('#advance').isDisabled());
  await click('#cancel');
  await total(0);
  await click('#toggle-todo');
  await click('#advance');
  assert.match(await p.locator('.receipt-banner').innerText(),/整批已拒绝/);
  await total(0);
  await click('[data-act="back"]');
  await click('#toggle-todo');
  await click('#advance');
  for(const id of ['notes','todo'])await click('label[for="confirm-'+id+'"]');
  await click('#advance');
  assert.match(await p.locator('.receipt-banner').innerText(),/执行成功/);
  await total(1);
}
async function browser(p,tap,direct) {
  const state=async()=>JSON.parse(await saved(p,'omniflow.browser.fixture.v2.clip'));
  const hit=async(a,v)=>{
    const root=(await p.locator('#sheet').isVisible())?'#sheet':'#app';
    const attrs=v===undefined?'':'[data-value="'+v+'"]';
    await tap(p.locator(root+' [data-action="'+a+'"]'+attrs+':visible').first());
  };
  if (direct){
    assert.equal((await state()).receipts.length,1);
    await hit('menu');
    assert.ok(await p.locator('#sheet').isVisible());
    await hit('cancel');
    return;
  }
  await p.locator('#address').fill('松林');
  await hit('go');
  await hit('open','lake');
  assert.match(await p.locator('#view h1').first().innerText(),/沿着湖岸/);
  await hit('reader');
  await hit('sentence',1);
  const excerpt=await p.locator('.sentence').nth(1).innerText();
  await hit('excerpt');
  assert.equal(await p.locator('.preview blockquote').innerText(),excerpt);
  await hit('notes-switch');
  assert.ok(await p.getByRole('button',{name:'确认发送'}).isDisabled());
  assert.equal((await state()).receipts.length,0);
  await hit('cancel');
  await hit('excerpt');
  await hit('notes-switch');
  await hit('confirm-send');
  assert.equal(await p.locator('.sent-text').innerText(),excerpt);
  assert.equal((await state()).receipts.length,1);
}
async function rss(p,tap,direct){
  const key=k=>p.locator('button[data-key="'+k+'"]:visible');
  const hit=k=>tap(key(k));
  const mobile=p.viewportSize().width<840;
  if (direct){
    await hit('nav-stars');
    assert.equal(await key('star-light').getAttribute('aria-pressed'),'true');
    assert.equal(await p.locator('#items article').count(),4);
    return;
  }
  if(p.viewportSize().width<1130){
    await hit('nav-sources');
    await tap(p.locator('#dialog [data-act="source"][data-id="coast"]'));
  }else await hit('source-coast');
  await p.locator('#search').fill('灯塔');
  assert.equal(await p.locator('#items article').count(),1);
  await hit('open-light');
  assert.match(await p.locator('#pages h2').innerText(),/沿着海岸/);
  await hit('star-reader');
  await tap(p.locator('[data-act="excerpt"]:visible'));
  assert.ok(await p.locator('#draft').isVisible());
  await tap(p.locator('#dialog .modal-top button'));
  if (mobile) {
    await p.goBack();
    await p.locator('#feed').waitFor({state:'visible'});
    assert.ok(!new URL(p.url()).hash);
  }
}
async function ai(p,tap,direct) {
  const key='omniflow.ai.demo.v1.records';
  const records=async()=>JSON.parse(await saved(p,key))||[];
  const click=selector=>tap(p.locator(selector));
  if (direct){
    assert.equal((await records()).length,1);
    return;
  }
  assert.ok(await p.locator('#review').isDisabled());
  for (const selector of ['input[value="notes-1"]','#tab-web','input[value="web-2"]','#tab-rss','input[value="rss-3"]'])await click(selector);
  await click('#review');
  assert.equal((await p.locator('.metadata').textContent()).replaceAll(' ',''),'3个来源·3段·74字');
  await click('.review .secondary');
  assert.equal((await records()).length,0);
  await click('#review');
  await click('[data-act="organize"]');
  await p.locator('.workspace.results').waitFor({state:'visible'});
  assert.equal((await records()).length,1);
  assert.equal(await p.locator('section.list .output-list li').count(),3);
  await click('.destination.notes');
  await click('#sheet [data-act="settings"]');
  await click('#aux input[value="notes"]');
  await click('#aux .btn');
  assert.match(await p.locator('#blocked').innerText(),/不可用/);
  assert.ok(await p.locator('#commit').isDisabled());
}

module.exports={media,notes,home,actions,browser,rss,ai};
