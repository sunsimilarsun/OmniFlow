let dialogMode='',previousFocus=null,chosenText='',pendingBatch=[],feedOffset=0;
const primary=(act,label,id='')=>`<button class="primary" data-act="${act}" data-id="${id}">${label}</button>`;
const secondary=(act,label)=>`<button class="secondary" data-act="${act}">${label}</button>`;
const closeBtn=(label='取消')=>secondary('close',label);
const tip=text=>`<p class="fine">${text}</p>`;
const warning=text=>`<div class="warn" role="alert">${icon('alert',18)}<span>${text}</span></div>`;
const choices=(name,active,options)=>`<div class="choices">${options.map(([v,label])=>`<button aria-pressed="${String(v)===String(active)}" data-act="${name}" data-id="${v}">${label}</button>`).join('')}</div>`;
function showModal(mode,title,body,actions='',focus=''){
  if(!modal.open) {
    previousFocus={node:document.activeElement,key:document.activeElement?.dataset?.key};
    dismissToast();
  }
  dialogMode=mode;
  modal.className='modal-'+mode;
  modal.innerHTML=`<div class="modal-top"><h2 id="modal-title" tabindex="-1">${title}</h2><button class="icon" data-act="close" aria-label="关闭">${icon('x')}</button></div>
    <div class="modal-body">${body}</div>${actions?`<div class="modal-foot">${actions}</div>`:''}`;
  if(!modal.open) modal.showModal();
  const target=focus?modal.querySelector(focus):$('modal-title');
  (target||$('modal-title')).focus({preventScroll:true});
}
function closeModal(restore=true){
  if(!modal.open) return;
  modal.close();modal.replaceChildren();dialogMode='';
  if(restore){
    if(previousFocus?.node?.isConnected) previousFocus.node.focus({preventScroll:true});
    else if(previousFocus?.key) focusKey(previousFocus.key);
  }
  previousFocus=null;
}
function showSources(){
  showModal('sources','订阅源',`<p class="fine">选择一个来源筛选文章，右侧数字为未读数。</p><div class="source-list">${sourceRows(true)}</div>`);
}
function settingSwitch(key,title,desc){
  return `<label class="setting-line"><span><strong>${title}</strong><small>${desc}</small></span>
      <input type="checkbox" role="switch" aria-label="${title}" data-setting="${key}" ${data[key]?'checked':''}></label>`;
}
function showSettings(){
  showModal('settings','演示设置',
    `<p class="local-note">${icon('offline',19)}固定样例，所有操作均在当前浏览器内模拟。</p>
    <h3>应用可用性</h3>
    ${settingSwitch('browser','Browser 可用','预览并打开本地阅读页')}
    ${settingSwitch('notes','Notes 可用','确认后生成本地摘录回执')}
    <h3>刷新演示</h3>
    ${settingSwitch('simulate','模拟刷新超时','每轮首次刷新超时。点「重试」恢复，已有内容始终保留。')}
    <details class="updates"><summary>查看各订阅源的更新时间</summary>
      ${sources.map(s=>`<div>${s.name}<small>${data.stale.includes(s.id)?'超时 · ':''}${fmtDate(data.updated[s.id],true)}</small></div>`).join('')}
    </details>
    <h3>本地数据</h3>
    ${tip(storageOK?'已读、收藏、摘录回执和偏好只保存在这个浏览器。':'此浏览器无法持久保存，关闭页面后更改会丢失。')}
    <button class="plain-danger" data-act="reset">恢复初始样例</button>
    <details class="shortcuts"><summary>键盘操作</summary><p>按 /、Ctrl+K 或 ⌘+K 聚焦搜索框。用 ↑ ↓ 在文章间移动，按 Enter 打开。按 Esc 关闭对话框或返回列表。</p></details>`,
    primary('close','完成')
  );
}
function showFonts(focus=''){
  showModal('fonts','阅读外观',
    `<h3>正文字号</h3>${choices('set-size',data.font,sizeLabels.map((name,i)=>[i,name]))}
    <h3>正文字体</h3>${choices('set-family',data.serif?'serif':'sans',[['sans','黑体'],['serif','宋体']])}
    <p class="font-sample">${selectedArticle()?.story[0]||articles[0].story[0]}</p>`,
    primary('close','完成'),focus);
}
function showOptions(){
  const count=filtered().filter(r=>!isRead(r.item.id)).length;
  showModal('options','排序与操作',
    `<h3>${isClips()?'按保存时间':'按发布时间'}</h3>${choices('sort',view.oldest?'old':'new',[['new','最新优先'],['old','最早优先']])}
    ${isClips()?'':`<h3>当前筛选</h3><button class="full-option" data-act="batch" ${count?'':'disabled'}>${icon('batch')}<span>将 ${count} 篇未读文章标为已读</span>${icon('next',18)}</button>`}
    ${tip('更新于 '+fmtDate(refreshInfo().time,true)+' · 离线样例')}`,
    primary('close','完成')
  );
}
function batchRead(){
  pendingBatch=filtered().filter(r=>!isRead(r.item.id)).map(r=>r.item.id);
  if(!pendingBatch.length) return;
  showModal('batch','批量标为已读',
    `<p>将「${heading()}」当前结果中的 ${pendingBatch.length} 篇文章标为已读。</p>
     <ol class="scope-list">${pendingBatch.map(id=>`<li>${articleBy[id].title}</li>`).join('')}</ol>`,
    closeBtn()+primary('confirm-batch','确认标记'));
}
function applyBatch(){
  const ids=pendingBatch.filter(id=>!isRead(id));
  data.read=[...new Set([...data.read,...ids])];
  closeModal();persist();updateVisible();
  toast(`已标记 ${ids.length} 篇文章`,'撤销',()=>{
    data.read=data.read.filter(id=>!ids.includes(id));
    persist();updateVisible();toast('已撤销批量标记');
  });
}
function articleInfo(article){
  return `<div class="payload"><strong>${article.title}</strong><small>${sourceBy[article.feed].name} · ${sampleDate(article)}</small>${urlLabel(article)}</div>`;
}
function browserDialog(){
  const article=selectedArticle();
  if(!data.browser){
    showModal('missing','Browser 不可用',
      warning('未打开其他应用。原文与阅读位置均已保留。')+articleInfo(article)+tip('可恢复模拟目标，再自行确认打开。'),
      closeBtn('继续阅读')+primary('restore-browser','恢复 Browser'));
    return;
  }
  showModal('browser','在 Browser 阅读',
    tip('仅向模拟的 OmniFlow Browser 交接这条样例地址。不会联网或启动其他应用。')+articleInfo(article),
    closeBtn()+primary('launch-browser','确认打开'));
}
function launchBrowser(){
  if(!data.browser) return browserDialog();
  const article=selectedArticle();
  if(!isRead(article.id)){
    data.read.push(article.id);persist();updateVisible();
  }
  showModal('browser-view',`${icon('globe',20)} Browser <small>本地阅读样例</small>`,articleHTML(article,true),primary('close','返回 RSS'));
}

function articleSelection(){
  const selected=window.getSelection();
  const paper=pageScroll.querySelector('.paper');
  return !selected?.isCollapsed&&paper?.contains(selected?.anchorNode)&&paper.contains(selected.focusNode)?selected.toString().trim():'';
}
function excerptDialog(){
  const article=selectedArticle();
  const selection=chosenText||articleSelection(); chosenText='';
  const draft=drafts.has(article.id)&&!selection;
  const text=selection||(draft?drafts.get(article.id):article.description);
  if(selection)drafts.set(article.id,text.slice(0,600));
  showModal('excerpt','保存摘录',
    `<div class="destination">${icon('notes',18)}OmniFlow Notes <span>本地模拟</span></div>
     ${articleInfo(article)}
     <label class="label-line" for="draft">摘录内容<span id="char-count"></span></label>
     <textarea id="draft" rows="4" maxlength="600" placeholder="输入要保留的摘录" aria-describedby="draft-hint save-warning">${safe(text.slice(0,600))}</textarea>
     <div id="draft-hint" class="fine">${text.length>600?'已截取选区前 600 个字符，请核对。':draft?'已恢复当前页的未提交草稿。':selection?'已带入所选文字，可编辑。':'默认带入摘要，也可以先选中正文再摘录。'}<br>确认后仅保存标题、来源、样例链接与这段文字。</div>
     <div id="save-warning" role="status"></div>`,
    closeBtn('返回阅读')+primary('confirm-save','保存到 Notes'));
  updateDraft();
}
function updateDraft(){
  const article=selectedArticle(),text=$('draft').value.trim();
  const kind=excerptKind(article,text);
  $('char-count').textContent=(text?kind+' · ':'')+$('draft').value.length+' / 600';
  const duplicate=data.clips.find(c=>c.article===article.id&&c.text===text);
  const error=!text?'请填写摘录内容。':!data.notes?'Notes 不可用，尚未保存。草稿保留在当前页面。':duplicate?'这段文字已有保存回执。':'';
  $('save-warning').innerHTML=error?`<div class="save-warning">${error}${!data.notes&&text?'<button data-act="restore-notes">恢复 Notes</button>':''}</div>`:'';
  const confirm=modal.querySelector('[data-act="confirm-save"]');
  confirm.disabled=!!error;
  confirm.textContent='保存到 Notes';
}
function saveExcerpt(){
  const article=selectedArticle(),text=$('draft').value.trim();
  if(!data.notes||!text||text.length>600||data.clips.some(c=>c.article===article.id&&c.text===text)) return updateDraft();
  const now=Date.now();
  const clip={id:'c-'+now.toString(36)+'-'+Math.random().toString(36).slice(2,7),article:article.id,text,kind:excerptKind(article,text),date:now};
  data.clips.unshift(clip);
  drafts.delete(article.id);persist();
  closeModal(false);updateVisible();focusKey('excerpt');
  toast(storageOK?'已保存到 Notes（模拟）':'已保存模拟回执，仅当前页有效','查看摘录',()=>goShelf('clips'));
}
function removeClip(){
  const clip=selectedClip();
  if(!clip) return;
  showModal('remove','移除这条回执？',
    `<p>只移除此页的模拟回执，文章与阅读状态将保留。</p><blockquote>${safe(clip.text)}</blockquote>`,
    closeBtn()+primary('confirm-remove','确认移除'));
}
function doRemove(){
  const clip=selectedClip();
  if(!clip) return;
  data.clips=data.clips.filter(c=>c.id!==clip.id);
  closeModal(false);persist();leaveReader(false);renderAll();
  toast('已移除回执','撤销',()=>{data.clips.unshift(clip);persist();renderAll();toast('回执已恢复')});
}
function requestRefresh(){
  if(refreshing||isClips()) return;
  const scope=view.source,{ids,stale}=refreshInfo(scope);
  refreshing=scope||'*';report=null;clearTimeout(syncTimer);renderSync();
  refreshTimer=setTimeout(()=>{
    refreshing='';
    const fail=data.simulate&&!stale.length;
    if(fail) {
      data.stale=[...new Set([...data.stale,ids[0]])];
      speak(sourceBy[ids[0]].name+'刷新超时，已保留原有文章，可重试。');
    } else {
      const now=Date.now(),newArticle=ids.includes('coast')&&!data.extra;
      for(const id of ids) data.updated[id]=now;
      data.stale=data.stale.filter(id=>!ids.includes(id));
      if(newArticle) data.extra=true;
      const text=`刷新成功 · ${newArticle?'新增 1 篇':'暂无新文章'} · ${fmtDate(now,true).slice(6)}`;
      report={scope,text};
      syncTimer=setTimeout(()=>{report=null;renderSync()},6500);
      speak(text);
    }
    const oldKey=document.activeElement?.dataset?.key;
    persist();
    const showFirst=!selectedArticle()&&filtered().length;
    if(showFirst) setSelected(filtered()[0]);
    renderFeed();renderReader(!!showFirst);
    if(!modal.open&&oldKey) focusKey(oldKey==='retry'?'refresh':oldKey);
  },620);
}
function resetDemo(){
  closeModal(false);clearTimeout(refreshTimer);clearTimeout(syncTimer);refreshing='';report=null;
  leaveReader(false);data=initial();drafts.clear();view=cleanView();searchInput.value='';
  adjustText();persist();moveToFirst();toast('已恢复初始样例');focusKey('refresh');
}

function goShelf(shelf='feed',source=''){
  closeModal(false);leaveReader(false);dismissToast();
  const keepSearch=!!source&&view.shelf==='feed';
  view.shelf=shelf;view.source=source;
  if(!keepSearch){view.filter='any';view.query='';searchInput.value=''}
  moveToFirst();
  const destination=source?(railHidden.matches?'nav-sources':'source-'+source):'nav-'+shelf;
  focusKey(destination,$('section-title'));
  speak(heading()+'，共 '+filtered().length+(isClips()?' 条':' 篇'));
}
function filterBy(value){
  view.filter=value;
  moveToFirst();focusKey('filter-'+value);
  speak('已筛选出 '+filtered().length+' 篇文章');
}
function clearSearch(alsoFilter=false){
  searchInput.value='';view.query='';
  if(alsoFilter) view.filter='any';
  moveToFirst();searchInput.focus();
}
function showArticle(item,clip=null,historyMode='add'){
  if(!item)return;
  const same=currentKey()===rowId(item,clip);
  setSelected({item,clip});
  if(!clip&&historyMode!=='skip'&&!isRead(item.id)){data.read.push(item.id);persist()}
  if(mobile.matches&&!view.mobile)feedOffset=feedScroll.scrollTop;
  view.mobile=mobile.matches;
  renderFeed();renderReader(!same||view.mobile||!pageScroll.querySelector('.paper'));
  if(view.mobile&&historyMode!=='skip'){
    const hash='#'+(clip?'clip/':'read/')+currentKey();
    try{
      if(historyMode==='replace'||location.hash===hash) history.replaceState({rss:true},'',hash);
      else history.pushState({rss:true},'',hash);
    }catch{ /* Some file viewers block history changes. The visible back button still works. */ }
  }
  if(view.mobile) pageScroll.querySelector('h2')?.focus({preventScroll:true});
  else focusKey('open-'+currentKey(),pageScroll);
  speak(clip?'摘录，'+item.title:item.title+(isRead(item.id)?'，已读':'，未读'));
}
function openRow(key){
  const row=filtered().find(r=>rowId(r.item,r.clip)===key);
  if(row) showArticle(row.item,row.clip);
}
function leaveReader(restore=true){
  const key=currentKey(),wasMobile=view.mobile;view.mobile=false;
  if(/^#(read|clip)\//.test(location.hash)){
    try{history.replaceState(null,'',location.pathname+location.search)}catch{}
  }
  mainLayout();
  if(wasMobile)feedScroll.scrollTop=feedOffset;
  if(restore) focusKey('open-'+key,document.querySelector('#items .open')||$('section-title'));
}
function backToList(){
  if(!view.mobile) return;
  if(history.state?.rss&&/^#(read|clip)\//.test(location.hash)&&history.length>1){
    history.back();return;
  }
  leaveReader();
}
function readLocation(){
  if(modal.open) closeModal(false);
  const match=location.hash.match(/^#(read|clip)\/([a-z0-9-]+)$/);
  if(!match){leaveReader();return}
  const clip=match[1]==='clip'?data.clips.find(c=>c.id===match[2]):null;
  const id=clip?.article||match[2];
  if(!canSelect(id)||(match[1]==='clip'&&!clip)){leaveReader();return}
  if(clip) view.shelf='clips';
  showArticle(articleBy[id],clip,'skip');
}
function toggleStar(btn){
  const id=btn.dataset.id||view.selected;
  if(!canSelect(id))return;
  const key=btn.dataset.key;
  data.stars=toggle(data.stars,id);persist();
  updateVisible();focusKey(key,document.querySelector('#items .open')||$('section-title'));
  toast(isStar(id)?'已加入收藏':'已取消收藏');
}
function toggleRead(){
  const id=view.selected;
  if(!canSelect(id))return;
  data.read=toggle(data.read,id);persist();
  updateVisible();focusKey('read');
  toast(isRead(id)?'已标为已读':'已标为未读');
}
function changeSettings(event){
  const key=event.target.dataset.setting;
  if(['browser','notes','simulate'].includes(key)){
    data[key]=event.target.checked;persist();
  }
}
function onClick(event){
  const btn=event.target.closest('button[data-act]');
  if(!btn||btn.disabled)return;
  const {act,id}=btn.dataset;
  switch(act){
    case 'open':openRow(id);break;
    case 'back':backToList();break;
    case 'shelf':goShelf(id);break;
    case 'sources':showSources();break;
    case 'source':goShelf('feed',id);break;
    case 'filter':filterBy(id);break;
    case 'clear':clearSearch();break;
    case 'clear-filter':clearSearch(true);break;
    case 'refresh':requestRefresh();break;
    case 'dismiss-sync':report=null;renderSync();focusKey('refresh');break;
    case 'star':toggleStar(btn);break;
    case 'read':toggleRead();break;
    case 'settings':showSettings();break;
    case 'options':showOptions();break;
    case 'sort':view.oldest=id==='old';closeModal();moveToFirst();focusKey('options');break;
    case 'fonts':showFonts();break;
    case 'set-size':case 'set-family':
      if(act==='set-size')data.font=Number(id);else data.serif=id==='serif';
      persist();adjustText();showFonts(`[data-act="${act}"][data-id="${id}"]`);break;
    case 'close':closeModal();break;
    case 'batch':batchRead();break;
    case 'confirm-batch':applyBatch();break;
    case 'browser':browserDialog();break;
    case 'restore-browser':data.browser=true;persist();browserDialog();break;
    case 'launch-browser':launchBrowser();break;
    case 'excerpt':excerptDialog();break;
    case 'restore-notes':data.notes=true;persist();updateDraft();$('draft').focus();break;
    case 'confirm-save':saveExcerpt();break;
    case 'remove-clip':removeClip();break;
    case 'confirm-remove':doRemove();break;
    case 'origin':{
      const article=selectedArticle();
      view.shelf='feed';view.query='';searchInput.value='';view.filter='any';view.source='';
      showArticle(article,null,'replace');
      document.querySelector('#items .selected')?.scrollIntoView({block:'nearest'});
      break;
    }
    case 'reset':
      showModal('reset','恢复初始样例？',
        '<p>本页的阅读记录、收藏、摘录回执、未提交草稿和设置将恢复到初始状态。此操作无法撤销。</p>',
        closeBtn()+primary('do-reset','确认恢复'));
      break;
    case 'do-reset':resetDemo();break;
    case 'toast-action':{const fn=undoAction;dismissToast();fn?.();break}
  }
}

function onKeyboard(event){
  if(event.isComposing||event.keyCode===229||event.defaultPrevented||modal.open) return;
  const key=event.key,target=event.target;
  if(key==='Escape'){
    if(view.mobile){event.preventDefault();backToList();return}
    if(target===searchInput&&view.query){event.preventDefault();clearSearch();return}
    if(pageScroll.contains(target)||$('reader-actions').contains(target)){
      focusKey('open-'+currentKey(),document.querySelector('#items .open')||searchInput);
    }
    return;
  }
  const shortcut=(key==='/'&&!event.altKey&&!event.ctrlKey&&!event.metaKey&&target!==searchInput)||
    ((event.ctrlKey||event.metaKey)&&key.toLowerCase()==='k');
  if(shortcut&&!view.mobile){
    event.preventDefault();searchInput.focus();searchInput.select();return;
  }
  const buttons=[...document.querySelectorAll('#items .open')];
  const idx=buttons.indexOf(target);
  if(idx<0&&target!==searchInput) return;
  if(target===searchInput&&key==='Enter'){
    if(buttons.length){event.preventDefault();buttons[0].click()}
    return;
  }
  if(!buttons.length)return;
  if(key==='ArrowUp'||key==='ArrowDown'){
    event.preventDefault();
    const next=idx<0?(key==='ArrowUp'?buttons.length-1:0):Math.max(0,Math.min(buttons.length-1,idx+(key==='ArrowUp'?-1:1)));
    const button=buttons[next];
    button.focus({preventScroll:true});button.scrollIntoView({block:'nearest'});
  }
}
function search(){
  view.query=searchInput.value;
  moveToFirst();
  speak('找到 '+filtered().length+(isClips()?' 条摘录':' 篇文章'));
}
function resizeLayout(){
  if(!mobile.matches&&view.mobile)leaveReader(false);
  mainLayout();
}
function start(){
  mountGraphics();adjustText();renderAll();
  if(!storageOK||corrupt){
    $('storage-warning').hidden=false;
    $('storage-warning').textContent=corrupt?'旧样例记录无法读取，已载入初始数据。':'本地存储不可用，改动仅在当前页面有效。';
  }
  searchInput.addEventListener('input',e=>{if(!e.isComposing)search()});
  searchInput.addEventListener('compositionend',search);
  document.addEventListener('click',onClick);
  document.addEventListener('keydown',onKeyboard);
  document.addEventListener('pointerdown',e=>{
    if(e.target.closest('[data-act="excerpt"]'))chosenText=articleSelection();
    else if(!modal.open)chosenText='';
  });
  modal.addEventListener('cancel',e=>{e.preventDefault();closeModal()});
  modal.addEventListener('change',changeSettings);
  modal.addEventListener('input',e=>{
    if(e.target.id==='draft'){
      drafts.set(view.selected,e.target.value);updateDraft();
    }
  });
  modal.addEventListener('click',e=>{
    if(e.target!==modal)return;
    const box=modal.getBoundingClientRect();
    if(e.clientX<box.left||e.clientX>box.right||e.clientY<box.top||e.clientY>box.bottom) closeModal();
  });
  window.addEventListener('popstate',readLocation);
  mobile.addEventListener('change',resizeLayout);railHidden.addEventListener('change',resizeLayout);
  if(/^#(read|clip)\//.test(location.hash))readLocation();
}
start();
