// The entry renders the same task model in the rail, dock and current view.
const $ = (selector,base=document) => base.querySelector(selector);
const $$ = (selector,base=document) => Array.from(base.querySelectorAll(selector));
const esc = value => String(value??'').replace(/[&<>"']/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));
const copy = data => JSON.parse(JSON.stringify(data));
const sheet = $('#sheet');
const names = {today:'今日',all:'全部任务',done:'已完成',inboxView:'来源交接',listsView:'我的清单'};
const glyph = {today:'sun',all:'layers',done:'complete',inboxView:'tray',listsView:'folder'};
const expanded = new Set();
let view='today', closedPending=false,closedDone=false;
const badge = (num,kind='') => `<span class="number ${kind}">${num}</span>`;
const dot = l => `<i class="dot ${l.color}" aria-hidden="true"></i>`;
function buttonIcon(action,name,ico,id='',extra='') {
  return `<button type="button" class="icon-btn" aria-label="${esc(name)}" title="${esc(name)}" data-do="${action}" data-id="${id}" ${extra}>${icon(ico)}</button>`;
}
function navBtn(type,kind){
  const count = type==='inboxView' ? pending().length : type==='done' ? forView(type).length : forView(type).filter(t=>!t.done).length;
  const current = view===type || (type==='listsView' && getList(view));
  const label=kind==='dock'?({all:'全部',inboxView:'交接',listsView:'清单'}[type]||names[type]):names[type];
  return `<button data-do="nav" data-id="${type}" ${current?'aria-current="page"':''}>
    <span class="nav-glyph">${icon(glyph[type],kind==='dock'?22:20)}${kind==='dock'&&type==='inboxView'&&count?'<i class="nudge"></i>':''}</span>
    <span>${label}</span>${kind==='rail'&&count?badge(count,type==='inboxView'?'warm':''):''}</button>`;
}
function listBtn(l,compact=false) {
  const num=forView(l.id).filter(t=>!t.done).length;
  return `<button data-do="nav" data-id="${l.id}" ${view===l.id?'aria-current="page"':''}>
      ${dot(l)}<span class="list-name">${esc(l.name)}</span>${num?badge(num):''}${compact?icon('right',18):''}</button>`;
}
function navigation(){
  $('#views').innerHTML=['today','all','done','inboxView'].map(x=>navBtn(x,'rail')).join('');
  $('#lists').innerHTML=state.lists.map(l=>listBtn(l)).join('');
  $('#dock').innerHTML=['today','all','new','listsView','inboxView'].map(x=>x==='new'?
    `<button class="fab" aria-label="新建任务" data-do="new">${icon('plus',27)}</button>`:navBtn(x,'dock')).join('');
}
function storeWarning() {
  const msg={
    session:'浏览器存储不可用。本次更改只保留到页面关闭或刷新。',
    invalid:'本地数据无法读取，已保留原数据。以下为临时演示，刷新后更改会丢失。',
    conflict:'另一个页面已更改数据。此页后续操作仅临时保留，刷新可读取最新版本。'
  }[storageMode];
  $('#warning').hidden=!msg;
  $('#warning').textContent=msg||'';
  $('#kind').textContent=msg?'临时演示':'离线演示';
}
function heading(){
  const l=getList(view);
  const title=l?l.name:names[view];
  const date=niceDate(day(),false)+' · 星期'+'日一二三四五六'[new Date().getDay()];
  $('#headline').innerHTML=`${l?dot(l):''}<h1>${esc(title)}</h1>${view==='today'?`<span class="date">${date}</span>`:''}
    ${l&&view!==DEFAULT_LIST?buttonIcon('edit-list','编辑清单','edit',view):''}`;
  document.title=title+' · OmniFlow Todo';
}
function overview(tasks) {
  const done=tasks.filter(t=>t.done).length;
  const count=tasks.length;
  const left=count-done;
  const caption=!count?'还没有任务':!left?'全部完成了！':`还剩 <b>${left}</b> 项任务`;
  $('#summary').innerHTML=`<div class="progress-title">${caption}</div>
    <div class="progress-line"><progress value="${done}" max="${count||1}" aria-label="任务完成进度"></progress>
      <span>已完成 <strong>${done}</strong> / ${count}</span></div>`;
}
function tickBtn(id,done,title,action='toggle',parent=''){
  const txt=(done?'撤销完成':'完成')+'「'+title+'」';
  return `<button type="button" class="tick ${done?'is-done':''}" data-do="${action}" data-id="${id}" data-parent="${parent}" role="checkbox" aria-checked="${done}" aria-label="${esc(txt)}" title="${esc(txt)}"><span>${icon('check',15)}</span></button>`;
}
function subRows(t){
  return `<ul class="children" id="children-${t.id}">${t.steps.map(s=>`<li class="${s.done?'checked':''}">
      ${tickBtn(s.id,s.done,s.text,'sub',t.id)}
      <button class="sub-label" data-do="sub" data-parent="${t.id}" data-id="${s.id}">${esc(s.text)}</button></li>`).join('')}</ul>`;
}
function row(t){
  const source=origin(t.id);
  const l=getList(t.list);
  const sub=t.steps.length;
  const open=expanded.has(t.id);
  const checked=t.steps.filter(s=>s.done).length;
  const showDate=view!=='today';
  const starText=(t.star?'取消星标':'添加星标')+'「'+t.title+'」';
  return `<li class="task ${t.done?'checked':''}" data-task="${t.id}">
    <div class="task-head">
      ${tickBtn(t.id,t.done,t.title)}
      <div class="task-copy">
        <button class="task-title" data-do="edit" data-id="${t.id}">${esc(t.title)}</button>
        <div class="metadata">
          <span>${dot(l)}${esc(l.name)}</span>
          ${showDate?`<span class="${!t.done && t.date && t.date<day()?'overdue':''}">${icon('calendar',14)}${niceDate(t.date)}</span>`:''}
          ${sub?`<button data-do="children" data-id="${t.id}" aria-expanded="${open}" aria-label="${open?'收起':'展开'}「${esc(t.title)}」的子任务，已完成 ${checked} 项，共 ${sub} 项">${icon('child',15)}${checked}/${sub}${icon('down',14)}</button>`:''}
          ${source?`<button class="origin" data-do="receipt" data-id="${source.id}">${icon('tray',14)}来自 ${source.app}</button>`:''}
        </div>
      </div>
      <button class="star icon-btn" data-do="star" data-id="${t.id}" aria-pressed="${t.star}" aria-label="${esc(starText)}" title="${esc(starText)}">${icon('star',21)}</button>
    </div>
    ${open&&sub?subRows(t):''}</li>`;
}
function section(tasks,done) {
  const label=done?'已完成':'待办';
  const closed=done?closedDone:closedPending;
  const order=`<button class="sort-btn" data-do="sort" aria-label="排序，当前${orders[state.order]}">${icon('sort',16)}${orders[state.order]}${icon('down',14)}</button>`;
  return `<section class="group" aria-label="${label}"><div class="group-top">
    <h2><button data-do="collapse" data-id="${done?'done':'open'}" aria-expanded="${!closed}">${icon('down',17)}${label} ${badge(tasks.length)}</button></h2>
    ${!done&&tasks.length>1?order:''}
    </div>${!closed?`<ul class="tasks">${tasks.sort(compareTasks).map(row).join('')}</ul>`:''}</section>`;
}
function empty(title,subtitle,action='',label=''){
  return `<div class="empty">${icon('complete',30)}<h2>${title}</h2><p>${subtitle}</p>
    ${action?`<button class="soft" data-do="${action}">${label}</button>`:''}</div>`;
}
function taskView(){
  const items=forView(view);
  const open=items.filter(t=>!t.done), done=items.filter(t=>t.done);
  if(view!=='done') overview(items);
  if(!items.length) return view==='done'?empty('还没有已完成任务','勾选任务后，可以在这里回看和恢复。','go-all','查看全部任务'):
    empty(view==='today'?'今天还没有安排':'这个清单还是空的','可以新建一项任务，或从交接中接收。','new','新建任务');
  return (open.length?section(open,false):'')+(done.length?section(done,true):'');
}
function sourceBadge(app) {
  return `<span class="app-badge ${app==='AI'?'ai':'actions'}">${icon(app==='AI'?'spark':'bolt',21)}</span>`;
}
function sources(){
  const queue=pending();
  return `<div class="explainer"><p>模拟来源，确认接收后才会新建任务。</p>
    <button class="primary" data-do="simulate">${icon('plus',18)}模拟交接</button></div>
    <section class="group"><h2 class="plain-title">待接收 ${badge(queue.length)}</h2>
      ${queue.length?queue.map(p=>`<article class="packet">${sourceBadge(p.app)}
        <div><span class="source-tag">${p.app} · 模拟</span><h3>${esc(p.title)}</h3><p>${esc(p.text)}</p></div>
        <button class="soft" data-do="preview" data-id="${p.id}">预览${icon('right',16)}</button>
      </article>`).join(''):'<p class="subtle">没有待接收的内容。可通过「模拟交接」继续体验。</p>'}</section>
    <section class="group"><h2 class="plain-title">交接记录 ${badge(state.receipts.length)}</h2>
      ${state.receipts.length?state.receipts.map(r=>`<button class="history" data-do="receipt" data-id="${r.id}">
          ${sourceBadge(r.app)}<span><strong>${esc(r.title)}</strong><small>${r.app} · 已接收 · ${stamp(r.time)}</small></span>${icon('right')}</button>`).join(''):
        '<p class="subtle">接收后，可在这里查看原文和对应任务。</p>'}</section>`;
}
function render(){
  navigation();
  storeWarning();
  heading();
  $('#hero').hidden=['inboxView','done','listsView'].includes(view);
  $('#content').innerHTML=view==='inboxView'?sources():view==='listsView'?
    `<div class="mobile-lists">${state.lists.map(l=>listBtn(l,true)).join('')}</div>
      <button class="soft add-list" data-do="add-list">${icon('plus')}新建清单</button>
      <button class="done-link" data-do="nav" data-id="done">${icon('complete')}已完成 ${badge(forView('done').length)}${icon('right')}</button>`:taskView();
}
