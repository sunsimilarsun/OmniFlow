const M = HomeModel;
const {WIDGETS,APPS,PROVIDERS,clone,equal,pageFor} = M;
const $ = selector=>document.querySelector(selector);
const main=$('#main'), sheet=$('#sheet'), inner=$('#sheetInner');
const esc = value => String(value).replace(/[&<>"']/g,ch=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[ch]));
const warning = $('#warning');
const snapshots = {
  todo:{time:'09:38',title:'今天还有 3 项待办',body:'8 项任务中已完成 5 项，剩余 3 项。这里只显示数量，任务标题和提醒由 Todo 管理。'},
  rss:{time:'09:36',title:'去海边，看一座灯塔',body:'海岸手记 · 阅读约 5 分钟',extra:'穿过渔村，沿着礁石间的木栈道走到海边。雾气消散时，山脚下的红白灯塔才露出轮廓。'},
  notes:{time:'09:32',title:'周末徒步清单',body:'水壶、地图、轻便雨衣，再带一架望远镜。'},
  media:{time:'09:34',title:'山谷来信',body:'林间电台 · 第 12 期',extra:'上次听到 07:12，全长 18:00。进度仅供查看，这里不会播放音频。'},
  week:{time:'09:38',title:'本周已完成 18 项',body:'周一至周六分别完成 2、3、1、4、3、5 项。周日尚未开始。'},
  download:{time:'09:34',title:'3 个离线任务',body:'2 个已完成，1 个等待中。这里不会创建下载或使用网络。'}
};
const sceneNames={mist:'松间晨雾',sunset:'橘色黄昏',night:'月光湖畔'};
const themeNames={light:'浅色',dark:'深色',auto:'跟随系统'};
let storageOK=true, sessionOK=true, state=M.fresh(), draft=null, pageId=1;
let screen='home', panel=null, returnKey='', drawerFilter='', toastTimer=0;
const dirty=()=>Boolean(draft && !equal(draft,state.saved));
const layout=()=>screen==='historyPreview'?state.previous:(draft && screen!=='home'?draft:state.saved);
const pageNow=()=>pageFor(layout(),pageId);
const activeProviders=()=>PROVIDERS.filter(id=>state.providers[id]).length;
const modelSummary=subject=>`${subject.columns} 列 · ${subject.pages.length} 页 · ${subject.pages.reduce((total,p)=>total+p.items.length,0)} 个组件`;
const shortTime=id=>`${APPS[WIDGETS[id].provider].name} · ${snapshots[id].time}`;
function warn(message) {
  warning.hidden=!message;
  warning.textContent=message;
}
function failedSave() {
  storageOK=false;
  warn('此浏览器无法保存布局。修改仅在当前页面有效，刷新后可能丢失。');
}
function readLocal() {
  try {
    const raw=localStorage.getItem(M.KEY);
    if (!raw) return;
    const checked=M.readRecord(JSON.parse(raw));
    if (!checked) throw new SyntaxError();
    state=checked;
  } catch (e) {
    if (e instanceof SyntaxError) {
      PROVIDERS.forEach(id=>state.providers[id]=false);
      warn('保存记录损坏，已加载示例布局并暂停所有模拟来源。可在「模拟来源」中恢复。');
    }
    else failedSave();
  }
}
function persist() {
  try {
    localStorage.setItem(M.KEY,JSON.stringify(state));
    storageOK=true;
    warn('');
  } catch { failedSave(); }
}
function persistDraft() {
  try {
    if (dirty()) sessionStorage.setItem(M.DRAFT_KEY,JSON.stringify({base:state.saved,value:draft,pageId}));
    else sessionStorage.removeItem(M.DRAFT_KEY);
    sessionOK=true;
  } catch { sessionOK=false; }
}
function recoverDraft() {
  try {
    const data=JSON.parse(sessionStorage.getItem(M.DRAFT_KEY) || 'null');
    if (!data || !equal(M.validLayout(data.base),state.saved)) return;
    const checked=M.validLayout(data.value);
    if (!checked || equal(state.saved,checked)) return;
    draft=checked;
    pageId=pageFor(draft,data.pageId).id;
    screen='edit';
  } catch {sessionOK=false;}
}
function message(text) {
  const box=$('#messages');
  clearTimeout(toastTimer);
  box.textContent=text;
  box.classList.add('show');
  toastTimer=setTimeout(()=>box.classList.remove('show'),2700);
}
function focusKey(key,scroll=false) {
  if(!key) return false;
  const nodes=document.querySelectorAll('[data-key]');
  const node=Array.from(nodes).find(el=>el.dataset.key===key && el.getClientRects().length && !el.disabled);
  if(node) {
    node.focus({preventScroll:true});
    if(scroll)node.scrollIntoView({block:'nearest',inline:'nearest'});
    return true;
  }
  return false;
}
function btn(action,text,ico='',cls='button',value='',extra='',key='') {
  return `<button type="button" class="${cls}" data-act="${action}" data-value="${esc(value)}" data-key="${esc(key||action+(value?'-'+value:''))}" ${extra}>${ico?icon(ico,18):''}${text?`<span>${esc(text)}</span>`:''}</button>`;
}
function ibtn(action,title,ico,value='',disabled=false,extra='') {
  return btn(action,'',ico,'ibtn',value,`aria-label="${esc(title)}" title="${esc(title)}" ${disabled?'disabled':''} ${extra}`);
}
const arrow=()=>icon('right',16);
const brandMark = (id,small=false) => `<span class="app-icon app-${id} ${small?'small':''}">${icon(APPS[id].icon,small?21:25)}</span>`;
const badge = id=>`<span class="widget-icon widget-${id}">${icon(WIDGETS[id].icon,21)}</span>`;
const navItems=[
  ['desktop','我的桌面','home'],['library','组件库','boxes'],['providers','模拟来源','source'],
  ['history','布局历史','history'],['drawer','应用抽屉','apps'],['appearance','外观设置','palette']
];
function navRow([action,title,ico],active=false) {
  const disable=(screen!=='home' && ['desktop','history'].includes(action)) || (['preview','historyPreview'].includes(screen) && !['providers','help'].includes(action));
  return `<button type="button" class="nav-row ${active?'selected':''}" data-act="${action}" data-key="nav-${action}" ${disable?'disabled':''}>
    ${icon(ico,20)}<span>${title}</span>
    ${action==='providers'?`<small class="counter ${activeProviders()<4?'alert':''}">${activeProviders()}/4</small>`:''}
  </button>`;
}
function renderNav() {
  $('#rail').innerHTML=`${brand}<nav aria-label="桌面功能">
    ${navItems.map((a,i)=>`${i===4?'<hr>':''}${navRow(a,i===0)}`).join('')}
    </nav>
    <div class="rail-end">${navRow(['help','使用说明','help'])}
      <div class="local">${icon('shield',19)}<div><b>离线演示</b><p>仅显示模拟快照</p></div></div>
    </div>`;
  $('#mobile').innerHTML=`${brand}<div class="inline">
    <button class="mobile-source ${activeProviders()<4?'alert':''}" data-act="providers" data-key="mobile-source" aria-label="模拟来源，4 个来源中有 ${activeProviders()} 个可用">${icon('source',18)}<span class="source-label">来源</span>${activeProviders()}/4</button>
    ${ibtn('menu','更多功能','more')}</div>`;
}
const usePageMenu=()=>layout().pages.length>2 || layout().pages.some(p=>Array.from(p.name).length>2);
function tabs() {
  const pages=layout().pages;
  if (usePageMenu()) {
    return `<button type="button" class="current-page" data-act="switch" data-key="switch" aria-label="切换桌面页，当前${esc(pageNow().name)}"><span>${esc(pageNow().name)}</span>${icon('down',17)}</button>`;
  }
  return `<div role="tablist" aria-label="桌面页" class="tabs">${pages.map(p=>`<button type="button" role="tab" id="tab-${p.id}" aria-controls="page-content" class="tab" data-act="tab" data-key="tab-${p.id}" data-value="${p.id}" aria-selected="${p.id===pageId}" tabindex="${p.id===pageId?'0':'-1'}">${esc(p.name)}</button>`).join('')}</div>`;
}
function homeToolbar() {
  return `<h1 class="sr">我的桌面</h1><div class="toolbar">
    ${tabs()}<div class="actions">
        <button type="button" class="button add" data-act="library" data-key="add" aria-label="添加组件">${icon('plus',18)}<span><span class="full-label">添加</span>组件</span></button>
        ${btn('edit','编辑布局','edit','button primary')}
    </div></div>`;
}
function widgetBody(id) {
  switch (id) {
    case 'todo': return `<span class="todo-metric"><span class="number">3</span><span>项未完成</span>
      <span class="progress" aria-label="已完成 5 项，共 8 项"><svg viewBox="0 0 68 68" aria-hidden="true">
      <circle cx="34" cy="34" r="28" fill="none" stroke="var(--track)" stroke-width="7"/>
      <circle cx="34" cy="34" r="28" fill="none" stroke="var(--green)" stroke-width="7" pathLength="8" stroke-dasharray="5 3" stroke-linecap="round" transform="rotate(-90 34 34)"/></svg><b>5/8</b></span></span>`;
    case 'rss': return `<span class="headline">去海边，<span class="headline-tail">看一座灯塔</span></span><span class="subline">海岸手记 · 5 分钟</span>${lighthouse}`;
    case 'notes': return `<span class="headline">周末<span class="note-tail">徒步清单</span></span><span class="subline">水壶、地图、<span class="note-packing">轻便</span>雨衣</span>${pencil}`;
    case 'media': return `<span class="headline">山谷来信</span><span class="subline duration">07:12 / 18:00</span>${waveform}`;
    case 'week': return `<span class="todo-metric"><span class="number">18</span><span>项</span><span class="bars" aria-hidden="true">${[2,3,1,4,3,5,0].map(n=>`<i style="height:${Math.max(5,n*20)}%"></i>`).join('')}</span></span>`;
    case 'download': return `<span class="headline">2 / 3 已完成</span><span class="loadbar"></span><span class="subline">1 个等待中</span>`;
  }
}
function tile({id,span},sample=false) {
  const w=WIDGETS[id], available=!w.provider || state.providers[w.provider];
  const time=available && w.provider?shortTime(id):'';
  let body, label;
  if(id==='clock') {
    body=`${landscape}<span class="clock-text"><span class="time">09:41</span><span class="date">4 月 18 日<span class="day">星期六</span></span></span>
    <span class="palette-tip">${icon('palette',17)}</span>`;
    label='山水时钟，09:41，4 月 18 日星期六，设置壁纸';
  } else if (!available) {
    body=`<span class="tile-heading">${icon('off',18)}${w.name}${arrow()}</span>
      <span class="headline">来源不可用</span><span class="meta">${APPS[w.provider].name} · 已断开</span>`;
    label=`${w.name}，${APPS[w.provider].name} 来源不可用，查看恢复方式`;
  } else {
    body=`<span class="tile-heading">${icon(w.icon,18)}${w.name}${arrow()}</span>
      <span class="tile-body">${widgetBody(id)}</span><span class="meta">${time}</span>`;
    label=`${w.name}，${snapshots[id].title}，${time} 模拟快照`;
  }
  const skin=id==='clock'?`clock scene-${layout().scene}`:available?`tile-${id}`:'unavailable';
  return `<div class="cell ${id==='clock'?'clock-cell':''}" style="grid-column:span ${span}" data-widget="${id}">
    <${sample?'div':'button'} class="tile ${skin}" ${sample?'':`type="button" data-act="detail" data-value="${id}" data-key="tile-${id}" aria-label="${esc(label)}"`}>${body}</${sample?'div':'button'}></div>`;
}
function dock(sample) {
  const item=(name,text,art,action,value='')=>`<${sample?'div':'button'} class="dock-button" ${sample?'':`type="button" data-act="${action}" data-value="${value}" data-key="dock-${name}" aria-label="${esc(text)}${action==='launch'?'入口预览':''}"`}>${art}<span>${text}</span></${sample?'div':'button'}>`;
  return `<div class="dock" role="group" aria-label="常用入口">
    ${layout().dock.map(id=>item(id,APPS[id].title,brandMark(id),'launch',id)).join('')}
    ${item('apps','全部应用',`<span class="app-icon app-all">${icon('apps',24)}</span>`,'drawer')}</div>`;
}
function board(sample=false) {
  const cols=layout().columns, page=pageNow();
  const grid=page.items.length?`<div class="grid" style="--cols:${cols}">${M.arrange(page.items,cols).map(entry=>tile(entry,sample)).join('')}</div>`:
    `<div class="empty">${icon('boxes',39)}<h3>这一页还没有组件</h3>${sample?'<p>返回编辑即可添加组件。</p>':btn('library','添加组件','plus','button primary','','','empty-add')}</div>`;
  return `<section class="board" ${screen!=='edit' && !usePageMenu()?`id="page-content" role="tabpanel" aria-labelledby="tab-${pageId}"`:`aria-label="${esc(page.name)}桌面"`}>${grid}${dock(sample)}</section>`;
}

function editRows() {
  const entries=pageNow().items;
  if(!entries.length)return `<div class="empty compact">${icon('boxes',27)}<p>这一页还没有组件</p></div>`;
  return `<ol class="edit-rows">${entries.map(({id,size},i)=>{
    const w=WIDGETS[id], off=w.provider&&!state.providers[w.provider];
    return `<li data-entry="${id}">
      <button type="button" class="row-summary" data-act="options" data-value="${id}" data-key="options-${id}" aria-label="设置${w.name}">
        ${badge(id)}<span><strong>${w.name}</strong><small>${size==='wide'?'整行':'自适应'}${off?' · 不可用':''}</small></span>
      </button>
      <div class="movement">
        ${ibtn('up','前移'+w.name,'upMove',id,i===0)}
        ${ibtn('down','后移'+w.name,'downMove',id,i===entries.length-1)}
        ${ibtn('options','尺寸与移页 · '+w.name,'more',id)}
        ${ibtn('hide','隐藏'+w.name,'hide',id)}
      </div></li>`;
  }).join('')}</ol>`;
}
function gridOptions() {
  return `<div class="grid-controls"><div><strong>网格列数</strong><small>${draft.columns===3?'单列卡片':draft.columns===6?'每行最多 3 张卡片':'每行最多 2 张卡片'}</small></div>
  <div role="group" aria-label="网格列数" class="segments">
    ${[3,4,5,6].map(n=>btn('columns',String(n),'','segment',n,`aria-pressed="${draft.columns===n}" aria-label="${n} 列"`)).join('')}
  </div></div>
  <div class="grid-guide" aria-hidden="true">${'<i></i>'.repeat(draft.columns)}</div>`;
}
function editView() {
  return `<div class="toolbar edit-bar"><h1>编辑布局</h1><div class="actions">
    ${btn('cancel','取消','','button plain')}
    ${btn('preview','预览','eye','button')}
    ${btn('save','保存','check','button primary')}</div></div>
    <div class="edit-body"><section class="edit-panel" aria-label="布局草稿">
      <div class="editor-tabs">${tabs()}${btn('pages','管理页面','layers','button plain')}</div>
      ${gridOptions()}
      <div class="list-title"><h2>当前组件 <span>${pageNow().items.length}</span></h2>
        ${btn('library','添加组件','plus','button soft')}</div>
      <div ${!usePageMenu()?`id="page-content" role="tabpanel" aria-labelledby="tab-${pageId}"`:''}>${editRows()}</div>
      <button type="button" class="dock-settings" data-act="dock" data-key="dock">${icon('apps',19)}<strong>常用入口</strong>
        <small>${draft.dock.length}/4</small>${arrow()}</button>
      <p class="footnote">${dirty()?(sessionOK?'草稿已暂存，保存后才会更新桌面。':'草稿尚未保存，请在刷新前保存布局。'):'点组件名称调整尺寸或移到其他页。'}</p>
    </section><div class="live-preview"><h2>实时预览 <small>${esc(pageNow().name)} · ${draft.columns} 列</small></h2>${board(true)}</div></div>`;
}
function previewView() {
  const old=screen==='historyPreview';
  return `<div class="toolbar edit-bar"><h1>${old?'上一版布局':'布局预览'}</h1>
    <div class="actions">${btn(old?'backHistory':'editAgain',old?'返回':'返回编辑','left','button')}
    ${btn(old?'confirmRestore':'save',old?'恢复此版':'保存布局',old?'history':'check','button primary')}</div></div>
    <div class="preview-meta">${tabs()}<small>${layout().columns} 列 · ${pageNow().items.length} 个组件</small></div>
    ${board(true)}`;
}
function render(focus='',scroll=false) {
  document.documentElement.dataset.theme=state.theme;
  document.body.dataset.screen=screen;
  renderNav();
  main.innerHTML=screen==='home'?`${homeToolbar()}${board()}<p class="mobile-note">${icon('shield',15)}离线演示 · 仅显示模拟快照</p>`:
    screen==='edit'?editView():previewView();
  if(focus)focusKey(focus,scroll);
}
function beginEdit() {
  if (!draft) {
    draft=clone(state.saved);
    pageId=state.current;
  }
  screen='edit';
}
function refreshDraft(focus='',scroll=true) {
  persistDraft();
  render(focus,scroll);
}
function leaveEdit(save) {
  const changed=dirty();
  if(save) { M.commit(state,draft,pageId);persist(); }
  draft=null;
  persistDraft();
  pageId=state.current;
  screen='home';
  render('edit');
  window.scrollTo(0,0);
  message(save?(changed?(storageOK?'布局已保存，可从布局历史恢复':'布局已应用，仅在本页有效'):'布局没有变化'):'已取消编辑');
}
function switchPage(id,focus=true) {
  pageId=pageFor(layout(),id).id;
  if(screen==='home') {
    state.current=pageId;
    persist();
  } else if (draft) persistDraft();
  render();
  if(focus)focusKey($('.current-page')?'switch':`tab-${pageId}`);
}
function renderSheet(title,html,buttons='',back=false) {
  const backButton=back?ibtn('back','返回','left'):'';
  inner.innerHTML=`<div class="sheet-header">${backButton}<h2 id="sheetTitle" tabindex="-1">${esc(title)}</h2>${ibtn('close','关闭','close')}</div>
    <div class="sheet-body">${html}</div>
    ${buttons?`<div class="sheet-actions">${buttons}</div>`:''}`;
}
function openPanel(kind,value='',back=null) {
  if(!sheet.open)returnKey=document.activeElement?.dataset?.key || '';
  panel={kind,value,back};
  if(kind==='drawer')drawerFilter='';
  drawPanel();
  if(!sheet.open) {
    sheet.showModal();
    document.body.classList.add('modal');
  }
  $('#sheetTitle')?.focus({preventScroll:true});
}
function closePanel(focus=true) {
  if(sheet.open) sheet.close();
  panel=null;
  inner.replaceChildren();
  document.body.classList.remove('modal');
  if(focus && !focusKey(returnKey))main.focus({preventScroll:true});
}
function popPanel() {
  const p=panel?.back;
  if(p)openPanel(p.kind,p.value,p.back);
  else closePanel();
}
function menuHtml() {
  return `<div class="menu-list">${navItems.slice(1).map(a=>navRow(a)).join('')}${navRow(['help','使用说明','help'])}</div>`;
}
function libraryHtml() {
  const chosen=pageNow().items.map(i=>i.id);
  const ids=Object.keys(WIDGETS).sort((a,b)=>Number(chosen.includes(a))-Number(chosen.includes(b)));
  return `<p class="intro">将组件添加到「${esc(pageNow().name)}」。同一组件每页可放一个。</p>
  <div class="listing">${ids.map(id=>{
    const info=WIDGETS[id], shown=chosen.includes(id), p=info.provider;
    return `<div class="line">
      ${badge(id)}<div class="details"><strong>${info.name}</strong><small>${p?APPS[p].name:'Home'} · ${p&&!state.providers[p]?'来源不可用，保留位置':info.desc}</small></div>
      ${btn(shown?'hide':'addItem',shown?'隐藏':'添加',shown?'minus':'plus',shown?'button plain mini':'button soft mini',id,`aria-label="${shown?'隐藏':'添加'}${info.name}"`,`lib-${id}`)}</div>`;
  }).join('')}</div>`;
}
function providerHtml() {
  return `<p class="intro">模拟来源失联后，组件会保留位置并立即隐藏快照。开关只在 Home 演示中生效。</p>
  <div class="listing">${PROVIDERS.map(id=>{
    const on=state.providers[id];
    const used=Object.values(WIDGETS).filter(w=>w.provider===id).map(w=>w.name).join('、');
    return `<div class="line">
      ${brandMark(id,true)}<div class="details"><strong>${APPS[id].name}<span class="status ${on?'':'bad'}">${on?'可用':'不可用'}</span></strong><small>${used}</small></div>
      <button type="button" class="switch" role="switch" aria-checked="${on}" aria-label="${APPS[id].name} 模拟来源" data-act="sourceSwitch" data-value="${id}" data-key="sourceSwitch-${id}"><i></i></button>
    </div>`;
  }).join('')}</div>
  <div class="split-line"><span>可用来源 ${activeProviders()} / 4</span>
  ${activeProviders()===4?btn('disconnectAll','全部断开','','button plain'):btn('connectAll','全部恢复','reset','button plain')}</div>`;
}
function snapshotPanel(id,back) {
  const w=WIDGETS[id], on=state.providers[w.provider], app=APPS[w.provider];
  if (!on) {
    renderSheet(w.name,`<div class="empty compact">${icon('off',35)}<h3>来源不可用</h3>
      <p>${app.name} 的模拟来源已断开。组件位置会保留，不会显示之前的内容。</p></div>`,
      btn('providers','管理来源','','button')+btn('connect','恢复模拟来源','reset','button primary',w.provider),back);
    return;
  }
  const snap=snapshots[id];
  renderSheet(w.name,`<div class="summary-box">
      <div class="inline">${brandMark(w.provider,true)}<span>${app.name} · ${snap.time} 模拟快照</span></div>
      <h3>${snap.title}</h3><p>${snap.body}</p>${snap.extra?`<p>${snap.extra}</p>`:''}
    </div>
    <p class="privacy">${icon('shield',18)}只读示例，不连接或修改 ${app.name}。</p>`,
    btn('disconnect','模拟断开来源','off','button',w.provider)+btn('close','完成','','button primary'),back);
}
function optionsPanel(id) {
  const w=WIDGETS[id],page=pageNow(),item=page.items.find(t=>t.id===id);
  const targets=draft.pages.filter(p=>p.id!==page.id);
  renderSheet(w.name,`<h3>组件尺寸</h3>
    <div class="segments large">${[['auto','自适应'],['wide','整行']].map(([v,n])=>
      btn('size',n,'','segment',v,`aria-pressed="${item.size===v}"`)).join('')}</div>
    <p class="intro">自适应会根据网格列数和相邻组件分配宽度。单独一张时占满整行。</p>
    <h3>移到其他页面</h3>
    ${targets.length?targets.map(p=>{
      const exists=p.items.some(t=>t.id===id);
      return `<button type="button" class="line link-row" data-act="move" data-value="${p.id}" ${exists?'disabled':''}>
        ${icon('layers',19)}<span>${esc(p.name)}</span><small>${exists?'已有此组件':'移到此页'}</small>${arrow()}</button>`;
    }).join(''):btn('pages','管理页面','layers','button soft')}
    `,btn('hide','隐藏组件','hide','button',id)+btn('close','完成','','button primary'));
}

function pagesPanel() {
  renderSheet('管理页面',`<p class="intro">可保留 1 至 5 个页面。空页会一直保留，直到你主动移除。</p>
    <div class="listing">${draft.pages.map((page,index)=>`<div class="line">
       <div class="details"><strong>${esc(page.name)}</strong><small>${page.items.length} 个组件${page.id===pageId?' · 当前页':''}</small></div>
       <div class="movement">
         ${ibtn('pageUp','前移页面'+page.name,'upMove',page.id,index===0)}
         ${ibtn('pageDown','后移页面'+page.name,'downMove',page.id,index===draft.pages.length-1)}
         ${ibtn('rename','重命名'+page.name,'edit',page.id)}
         ${ibtn('deletePage','移除'+page.name,'minus',page.id,draft.pages.length===1)}
       </div>
    </div>`).join('')}</div>
    <p class="footnote">移除页面只会删除本页的组件摆放方式。</p>`,
    btn('newPage','新增页面','plus','button','',draft.pages.length>=5?'disabled':'')+
    btn('close','完成','','button primary'));
}
function namePanel(id) {
  const isNew=!id;
  const page=id?pageFor(draft,Number(id)):null;
  renderSheet(isNew?'新增页面':'重命名页面',`<label for="pageName">页面名称</label>
    <input id="pageName" type="text" autocapitalize="off" autocomplete="off" maxlength="16" placeholder="例如，周末" value="${page?esc(page.name):''}" aria-describedby="nameHint nameError">
    <p id="nameHint" class="footnote">输入 1 至 8 个字符，避免与其他页面重名。</p>
    <div id="nameError" role="alert"></div>`,btn('back','取消','','button')+btn('applyName',isNew?'添加页面':'确认','','button primary'),true);
}
function historyPanel() {
  const old=state.previous;
  const describe=(data,label)=>`<div class="summary-box"><strong>${label}</strong><p>${modelSummary(data)}</p>
    <small>${data.pages.map(p=>esc(p.name)+'（'+p.items.length+'）').join('　')}</small></div>`;
  renderSheet('布局历史',`${describe(state.saved,'当前布局')}
    ${old?describe(old,'上一版布局'):'<p class="intro">还没有上一版。首次保存改动后，可在这里恢复之前的布局。</p>'}
    <p class="footnote">保留最近一次保存前的页面、网格、组件和常用入口。外观与来源开关保持现状。</p>
    ${btn('resetLayout','使用初始布局','reset','button plain','',equal(state.saved,{...M.defaults(),scene:state.saved.scene})?'disabled':'')}`,
    old?btn('oldPreview','预览上一版','eye','button')+btn('confirmRestore','恢复上一版','history','button primary'):btn('close','知道了','','button primary'));
}
function drawerList() {
  const filter=drawerFilter.trim().toLowerCase();
  const apps=Object.entries(APPS).filter(([id,app])=>!filter||[id,app.name,app.title,app.note].join(' ').toLowerCase().includes(filter));
  return apps.length?apps.map(([id,app])=>
    `<button type="button" class="drawer-item" data-act="launch" data-value="${id}" data-key="app-${id}">
      ${brandMark(id)}<strong>${app.title}</strong><small>${app.name}</small></button>`).join(''):
    '<div class="no-results">没有匹配的示例应用</div>';
}
function drawerPanel() {
  renderSheet('应用抽屉',`<label class="search-field">${icon('search',18)}
     <input type="search" id="drawerQuery" placeholder="搜索示例应用" aria-label="搜索示例应用" autocomplete="off"></label>
     <div id="drawerGrid" class="drawer-grid" aria-live="polite">${drawerList()}</div>
     <p class="footnote">点图标预览入口。这里不会枚举或启动设备上的应用。</p>`,
    btn('dock','编辑常用入口','edit','button')+btn('close','完成','','button primary'));
}
function dockPanel() {
  const d=draft.dock;
  renderSheet('常用入口',`<p class="intro">最多固定 4 个示例入口，所有桌面页共用。可用箭头调整顺序。</p>
    <div class="listing">${d.map((id,index)=>`<div class="line">
      ${brandMark(id,true)}<div class="details"><strong>${APPS[id].title}</strong></div>
      <div class="movement">${ibtn('dockUp','前移入口'+APPS[id].title,'upMove',id,index===0)}
      ${ibtn('dockDown','后移入口'+APPS[id].title,'downMove',id,index===d.length-1)}
      ${ibtn('unpin','取消固定'+APPS[id].title,'minus',id)}</div></div>`).join('')}</div>
    <h3>可添加的入口</h3>
    ${d.length===4?'<p class="footnote">常用入口已满，先移除一个再添加。</p>':''}
    <div class="pin-grid">${Object.keys(APPS).filter(id=>!d.includes(id)).map(id=>btn('pin',APPS[id].title,'plus','button mini',id,d.length===4?'disabled':'')).join('')}</div>`,
    btn('close','返回编辑','','button primary'));
}
function appearancePanel() {
  renderSheet('外观设置',`<h3>显示模式</h3>
    <div class="segments large">
    ${M.THEMES.map(id=>btn('theme',themeNames[id],{light:'sun',dark:'moon',auto:'auto'}[id],'segment',id,`aria-pressed="${state.theme===id}"`)).join('')}</div>
    <h3>时钟壁纸</h3>
    <div class="scene-options">${M.SCENES.map(s=>`<button type="button" class="wallpaper" data-act="scene" data-key="scene-${s}" data-value="${s}" aria-pressed="${state.saved.scene===s}">
      <span class="wall scene-${s}">${landscape}</span>
      <span>${sceneNames[s]}${s===state.saved.scene?icon('check',15):''}</span></button>`).join('')}</div>
    <p class="footnote">外观即时生效，仅影响 Home。时钟使用固定的示例日期与时间。</p>`,
    btn('close','完成','','button primary'));
}
function ask(title,explain,ok,confirmAction,value='',danger=false) {
  renderSheet(title,`<p class="intro">${esc(explain)}</p>`,
    btn('back','取消','','button')+btn(confirmAction,ok,'',`button ${danger?'danger':'primary'}`,value));
}
function drawPanel() {
  const {kind,value,back}=panel;
  switch (kind) {
    case 'menu': renderSheet('更多功能',menuHtml());break;
    case 'providers': renderSheet('模拟来源',providerHtml(),btn('close','完成','','button primary'));break;
    case 'library': renderSheet('组件库',libraryHtml(),btn('close','完成','','button primary'));break;
    case 'snapshot': snapshotPanel(value,!!back);break;
    case 'options': optionsPanel(value);break;
    case 'pages': pagesPanel();break;
    case 'newPage': case 'rename': namePanel(value);break;
    case 'deletePage': ask('移除页面',`确定移除「${pageFor(draft,Number(value)).name}」和本页的组件摆放？保存前仍可取消所有布局改动。`,'移除页面','dropPage',value,true);break;
    case 'switch': renderSheet('切换桌面页',layout().pages.map(p=>`<button type="button" class="line link-row" data-act="tab" data-value="${p.id}">
      ${icon('layers',19)}<span>${esc(p.name)}</span><small>${p.items.length} 个组件</small>${p.id===pageId?icon('check',18):arrow()}</button>`).join(''));break;
    case 'history': historyPanel();break;
    case 'confirmRestore': ask('恢复上一版布局','上一版和当前布局将互换。你可以再次恢复，模拟来源开关不会改变。','确认恢复','restore');break;
    case 'resetLayout': ask('使用初始布局','恢复最初的桌面页、网格、组件和常用入口。当前布局将保留为上一版。','使用初始布局','reset');break;
    case 'discard': ask('放弃布局改动','未保存的布局草稿将被丢弃。已保存的桌面和模拟来源不会改变。','放弃改动','discardDraft','',true);break;
    case 'appearance': appearancePanel();break;
    case 'drawer': drawerPanel();break;
    case 'launch':{
      const app=APPS[value];
      renderSheet('入口预览',`<div class="summary-box">
        <div class="inline">${brandMark(value)}<strong>OmniFlow ${app.name}</strong></div>
        <h3>${app.title}</h3><p>${app.note}</p></div>
        <p class="privacy">${icon('shield',18)}这是模拟入口，没有启动应用或传递数据。</p>`,
        (PROVIDERS.includes(value)?btn('appSnapshot','查看模拟快照','eye','button',value):'')+btn('close','完成','','button primary'),!!back);
      break;
    }
    case 'dock': dockPanel();break;
    case 'help': renderSheet('使用说明',`<div class="help-text">
      <h3>编排桌面</h3><p>在组件库添加或隐藏组件，在编辑布局中调整网格、顺序和尺寸。预览后点保存，布局历史可恢复上一版。</p>
      <h3>模拟来源</h3><p>点卡片查看合成快照。在模拟来源中关闭开关，可检查失联状态。断开后，布局中会保留组件的位置。</p>
      <h3>键盘操作</h3><p>Tab 移动焦点，Enter 或空格确认，Esc 返回。焦点在页签上时用左右键翻页，在编辑行上用 Alt + ↑ 或 ↓ 排序。</p>
      <h3>数据范围</h3><p>仅在当前浏览器记录 Home 的布局、外观和模拟开关。所有内容均为示例，不连接真实服务，不会注册系统桌面。</p></div>`,
      btn('close','知道了','','button primary'));break;
  }
}

function samePanel(key,keepScroll=true) {
  const offset=$('.sheet-body')?.scrollTop||0;
  drawPanel();
  if(keepScroll)$('.sheet-body').scrollTop=offset;
  if(key)focusKey(key,true);
}
function changeSource(id,value) {
  if(PROVIDERS.includes(id))state.providers[id]=value;
  else if(id==='*')PROVIDERS.forEach(p=>state.providers[p]=value);
  persist();
  render();
}
function changeOrder(id,delta) {
  const arr=pageNow().items, i=arr.findIndex(x=>x.id===id);
  if(M.shift(arr,i,delta)){
    const to=i+delta;
    refreshDraft(`${to===0||to===arr.length-1?'options':delta>0?'down':'up'}-${id}`);
    message(`${WIDGETS[id].name}已移到第 ${to+1} 位`);
  }
}
function applyPageName() {
  const input=$('#pageName'),raw=input.value.trim(), name=M.cleanName(raw);
  const id=Number(panel.value);
  const duplicate=draft.pages.some(p=>p.id!==id && p.name===name);
  if (!name || name!==raw || duplicate) {
    $('#nameError').textContent=duplicate?'此名称已被使用，请换一个。':'请输入 1 至 8 个可见字符。';
    input.setAttribute('aria-invalid','true');input.focus();return;
  }
  if (id) pageFor(draft,id).name=name;
  else if(draft.pages.length<5) {
    pageId=[1,2,3,4,5].find(n=>!draft.pages.some(p=>p.id===n));
    draft.pages.push({id:pageId,name,items:[]});
  }
  refreshDraft();
  openPanel('pages');
}
function action(name,v='',key='') {
  $('#messages').classList.remove('show');
  switch(name) {
    case 'desktop': window.scrollTo(0,0);main.focus({preventScroll:true});break;
    case 'close':closePanel();break;
    case 'back':popPanel();break;
    case 'tab': if(sheet.open)closePanel(false);switchPage(Number(v));break;
    case 'switch':case 'library':case 'providers':case 'help':case 'history':case 'menu':
    case 'drawer':case 'pages':case 'appearance':case 'options':
      openPanel(name,v);break;
    case 'detail': if(v==='clock')openPanel('appearance');else openPanel('snapshot',v);break;
    case 'launch': openPanel('launch',v,panel);break;
    case 'appSnapshot':openPanel('snapshot',v,panel);break;
    case 'disconnect':case 'connect':{
      const on=name==='connect';
      closePanel(false);
      changeSource(v,on);
      focusKey(returnKey);
      message(`${APPS[v].name} 模拟来源已${on?'恢复':'断开'}`);
      break;
    }
    case 'sourceSwitch':changeSource(v,!state.providers[v]);samePanel(key);break;
    case 'connectAll':case 'disconnectAll':changeSource('*',name==='connectAll');samePanel(name==='connectAll'?'disconnectAll':'connectAll');break;
    case 'theme':state.theme=v;persist();render();samePanel(key);break;
    case 'scene':
      // Appearance is independent of the undo history and follows it through restores.
      state.saved.scene=v;
      if(state.previous)state.previous.scene=v;
      if(draft)draft.scene=v;
      persist();persistDraft();render();samePanel(key);break;
    case 'edit':beginEdit();refreshDraft('columns-'+draft.columns,false);break;
    case 'cancel':if(dirty())openPanel('discard');else leaveEdit(false);break;
    case 'discardDraft':closePanel(false);leaveEdit(false);break;
    case 'save':leaveEdit(true);break;
    case 'preview':screen='preview';render('editAgain');window.scrollTo(0,0);break;
    case 'editAgain':screen='edit';render('preview');window.scrollTo(0,0);break;
    case 'columns':draft.columns=Number(v);refreshDraft(key,false);break;
    case 'addItem':case 'hide':{
      const adding=name==='addItem';
      closePanel(false);
      beginEdit();
      const items=pageNow().items;
      const index=items.findIndex(x=>x.id===v);
      if(adding && index===-1)items.push(M.item(v));
      if(!adding && index>=0)items.splice(index,1);
      const next=adding?v:items[Math.max(0,Math.min(items.length-1,index))]?.id;
      refreshDraft(next?'options-'+next:'library',true);
      message(`${WIDGETS[v].name}已${adding?'加入草稿':'隐藏'}，保存后生效`);break;
    }
    case 'up':case 'down':changeOrder(v,name==='up'?-1:1);break;
    case 'size':pageNow().items.find(i=>i.id===panel.value).size=v;refreshDraft();samePanel(key);break;
    case 'move':{
      const id=panel.value;
      if(M.moveTo(draft,pageId,Number(v),id)){
        closePanel(false);pageId=Number(v);refreshDraft('options-'+id);
        message(`已移至「${pageNow().name}」`);
      } break;
    }
    case 'rename':case 'newPage':
      openPanel(name,v,panel);$('#pageName').focus();$('#pageName').select();break;
    case 'applyName':applyPageName();break;
    case 'deletePage':openPanel('deletePage',v,panel);break;
    case 'dropPage':
      if(draft.pages.length>1) {
        draft.pages=draft.pages.filter(p=>p.id!==Number(v));
        pageId=pageFor(draft,pageId).id;
        refreshDraft();
      }
      openPanel('pages');break;
    case 'pageUp':case 'pageDown':{
      const index=draft.pages.findIndex(p=>p.id===Number(v));
      M.shift(draft.pages,index,name==='pageUp'?-1:1);
      refreshDraft();samePanel('rename-'+v);break;
    }
    case 'dock':beginEdit();render();openPanel('dock');returnKey='dock';break;
    case 'dockUp':case 'dockDown':case 'pin':case 'unpin':{
      const d=draft.dock, index=d.indexOf(v);
      if(name==='pin' && d.length<4 && index<0)d.push(v);
      if(name==='unpin' && index>=0)d.splice(index,1);
      if(name==='dockUp'||name==='dockDown')M.shift(d,index,name==='dockUp'?-1:1);
      refreshDraft();samePanel((name==='unpin'?'pin-':'unpin-')+v);break;
    }
    case 'oldPreview':
      closePanel(false);screen='historyPreview';pageId=pageFor(state.previous,state.current).id;
      render('backHistory');window.scrollTo(0,0);break;
    case 'backHistory':
      screen='home';pageId=state.current;render();openPanel('history');break;
    case 'confirmRestore':case 'resetLayout':openPanel(name,'',panel);break;
    case 'restore':case 'reset':{
      closePanel(false);
      if(name==='restore')M.restore(state);
      else M.commit(state,{...M.defaults(),scene:state.saved.scene},1);
      persist();screen='home';pageId=state.current;
      render('edit');window.scrollTo(0,0);
      message(name==='restore'?'已恢复上一版布局':'已应用初始布局');break;
    }
  }
}
document.addEventListener('click',e=>{
  if(e.target===sheet) {
    const rect=sheet.getBoundingClientRect();
    if(e.clientX<rect.left || e.clientX>rect.right || e.clientY<rect.top || e.clientY>rect.bottom)popPanel();
    return;
  }
  const control=e.target.closest('button[data-act]');
  if(control&&!control.disabled)action(control.dataset.act,control.dataset.value || '',control.dataset.key || '');
});
sheet.addEventListener('cancel',e=>{e.preventDefault();popPanel();});
document.addEventListener('input',e=>{
  if(e.target.id==='drawerQuery') {
    drawerFilter=e.target.value;
    $('#drawerGrid').innerHTML=drawerList();
  }
  if(e.target.id==='pageName') {
    $('#nameError').textContent='';
    e.target.removeAttribute('aria-invalid');
  }
});
document.addEventListener('keydown',e=>{
  if(sheet.open) {
    if(e.key==='Enter' && e.target.id==='pageName' && !e.isComposing){e.preventDefault();applyPageName();}
    return;
  }
  if(e.key==='Escape') {
    if(screen==='preview')action('editAgain');
    else if(screen==='edit')action('cancel');
    else if(screen==='historyPreview')action('backHistory');
    return;
  }
  const focusRow=e.target.closest('[data-entry]');
  if(e.altKey && focusRow && ['ArrowUp','ArrowDown'].includes(e.key)){
    e.preventDefault();changeOrder(focusRow.dataset.entry,e.key==='ArrowUp'?-1:1);return;
  }
  if(e.ctrlKey || e.metaKey || e.altKey || e.shiftKey)return;
  if(e.target.matches('[role="tab"]') && ['ArrowLeft','ArrowRight','Home','End'].includes(e.key)) {
    e.preventDefault();
    const pages=layout().pages, at=pages.findIndex(p=>p.id===pageId);
    const to=e.key==='Home'?0:e.key==='End'?pages.length-1:(at+(e.key==='ArrowLeft'?-1:1)+pages.length)%pages.length;
    switchPage(pages[to].id);
  }
});
let touchStart=null;
main.addEventListener('touchstart',e=>{
  touchStart=(e.touches.length===1 && e.target.closest('.grid') && !sheet.open)?e.touches[0]:null;
},{passive:true});
main.addEventListener('touchcancel',()=>{touchStart=null;},{passive:true});
main.addEventListener('touchend',e=>{
  if(!touchStart || e.touches.length || !e.changedTouches[0])return;
  const t=e.changedTouches[0],dx=t.clientX-touchStart.clientX,dy=t.clientY-touchStart.clientY;
  touchStart=null;
  if(Math.abs(dx)<68 || Math.abs(dx)<2*Math.abs(dy))return;
  const pages=layout().pages, at=pages.findIndex(p=>p.id===pageId);
  const target=pages[at+(dx<0?1:-1)];
  if(target) {
    if(e.cancelable)e.preventDefault();
    switchPage(target.id,false);
    message(`已切换到「${target.name}」`);
  }
},{passive:false});
// Observe changes from other copies of this demo, never from other apps.
window.addEventListener('storage',event=>{
  if(event.key!==M.KEY)return;
  let incoming;
  try {incoming=M.readRecord(JSON.parse(event.newValue));} catch {incoming=null;}
  if(!incoming) {
    PROVIDERS.forEach(id=>state.providers[id]=false);
    if(sheet.open)closePanel(false);
    warn('保存记录已失效，模拟来源已暂停。请在「模拟来源」中确认可用状态。');
    render();
    return;
  }
  const layoutChanged=!equal(incoming.saved,state.saved);
  const editing=!!draft;
  state=incoming;
  if(layoutChanged && editing)persistDraft();
  if(screen==='home')pageId=pageFor(state.saved,pageId).id;
  if(screen==='historyPreview') {
    if(!state.previous)screen='home';
    pageId=pageFor(layout(),pageId).id;
  }
  if(sheet.open)closePanel(false);
  render();
  if(layoutChanged && editing)message('另一页面已更新布局，保存当前草稿将替换新布局。');
});
readLocal();
pageId=state.current;
recoverDraft();
render();
if(draft)message('已恢复本页未保存的布局草稿');
