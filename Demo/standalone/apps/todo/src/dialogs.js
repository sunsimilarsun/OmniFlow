// All editing happens in a draft. A dialog's close or Cancel never commits the draft.
let dialogName='', draft=null, originalId='', sourceDraft=null;
let opener=null, suspended=null;
function show(name,title,body,footer='',focus=''){
  // Keep the actual form nodes so nested confirmation / source review cannot discard edits.
  if(sheet.open && ['editor','list'].includes(dialogName) && ['receipt','delete','deleteList'].includes(name)){
    suspended={name:dialogName,form:$('#modal-form'),focus:document.activeElement,scroll:$('.sheet-body',sheet).scrollTop};
    suspended.form.remove();
  }
  dialogName=name;
  if(!sheet.open) opener=locator(document.activeElement);
  sheet.innerHTML=`<form id="modal-form" novalidate autocomplete="off">
    <header class="sheet-head"><h2 id="sheet-title">${esc(title)}</h2>${buttonIcon('close','关闭','x')}</header>
    <div class="sheet-body">${body}<p class="error" role="alert" id="error" hidden></p></div>
    ${footer?`<footer class="sheet-foot">${footer}</footer>`:''}</form>`;
  if(!sheet.open) sheet.showModal();
  const target=focus?$(focus,sheet):$('.sheet-head button',sheet);
  target?.focus({preventScroll:true});
  $('.sheet-body',sheet).scrollTop=0;
}
function backOrDismiss(){
  if(!suspended) return dismiss();
  const previous=suspended;
  suspended=null;
  dialogName=previous.name;
  sheet.replaceChildren(previous.form);
  $('.sheet-body',sheet).scrollTop=previous.scroll;
  const target=previous.form.contains(previous.focus)?previous.focus:$('.sheet-head button',sheet);
  target.focus({preventScroll:true});
}
function dismiss(){
  suspended=null;
  if(sheet.open) sheet.close();
  dialogName='';
  restoreFocus(opener);
}
function foot(label,left='',cancel='取消'){
  return `${left}<button class="ghost" type="button" data-do="close">${cancel}</button><button class="primary" type="submit">${esc(label)}</button>`;
}
function fail(message,selector){
  const el=$('#error');
  el.hidden=false;
  el.textContent=message;
  const focus=$(selector,sheet);
  if(focus){
    focus.setAttribute('aria-invalid','true');
    focus.setAttribute('aria-describedby','error');
    // Put the error near the field, so even a short mobile viewport shows both.
    const field=focus.closest('.field');
    if(field) field.append(el); else focus.after(el);
    focus.focus();
    focus.scrollIntoView({block:'center'});
  }
  return false;
}
function removeError(){
  const el=$('#error');
  if(el) el.hidden=true;
  $$('[aria-invalid]',sheet).forEach(f=>{f.removeAttribute('aria-invalid');f.removeAttribute('aria-describedby');});
}
function listOptions(selected) {
  return state.lists.map(l=>`<option value="${l.id}"${selected===l.id?' selected':''}>${esc(l.name)}</option>`).join('');
}
function targetFields(t) {
  return `<div class="field"><label for="task-title">任务名称</label>
    <input id="task-title" maxlength="100" placeholder="想完成什么？" required value="${esc(t.title)}"></div>
    <div class="target-pair">
      <div class="field"><label for="task-date">日期</label>
        <input id="task-date" type="date" min="1900-01-01" max="9999-12-31" value="${t.date}"></div>
      <div class="field"><label for="task-list">清单</label>
        <select id="task-list">${listOptions(t.list)}</select></div>
    </div>
    <div class="date-shortcuts" role="group" aria-label="快捷日期">${[['今天',day()],['明天',day(1)],['不设日期','']].map(([name,date])=>
      `<button type="button" class="chip" data-do="date" data-id="${date}" aria-pressed="${t.date===date}">${name}</button>`).join('')}</div>`;
}
function readTarget(t){
  const title=$('#task-title').value.trim(), date=$('#task-date');
  if(!title) return fail('请填写任务名称，不能只输入空格。','#task-title');
  if(!date.validity.valid || !validDay(date.value)) return fail('请填写有效日期，或选择「不设日期」。','#task-date');
  t.title=title;
  t.list=$('#task-list').value;
  t.date=date.value;
  return true;
}
function draftSteps(){
  const base=$('#steps');
  base.innerHTML=draft.steps.map((s,i)=>`<li>
    ${tickBtn(s.id,s.done,s.text,'draft-check')}
    <input data-step="${s.id}" aria-label="子任务 ${i+1}" maxlength="100" value="${esc(s.text)}" class="${s.done?'strike':''}">
    ${buttonIcon('remove-step','移除子任务 '+(i+1),'x',s.id)}</li>`).join('');
  const n=draft.steps.filter(s=>s.done).length;
  $('#step-count').textContent=draft.steps.length?`${n}/${draft.steps.length}`:'';
  const parent=$('#parent-check');
  if(parent){
    parent.setAttribute('aria-pressed',String(draft.done));
    parent.innerHTML=icon('complete',18)+(draft.done?'已完成，点击恢复':'标为完成');
  }
}
function addStep(){
  const input=$('#new-step');
  const text=input.value.trim();
  if(!text) return fail('先填写一项子任务。','#new-step');
  removeError();
  draft.steps.push(step(text));
  if(draft.done){draft.done=false;draft.completed=null;draft.auto=[];}
  input.value='';
  draftSteps();
  input.focus();
}
function editor(id){
  originalId=id||'';
  const base=getTask(id);
  if(id&&!base) return;
  draft=base?copy(base):task({list:getList(view)?view:DEFAULT_LIST});
  const r=origin(id);
  const extra=base?buttonIcon('delete-prompt','删除任务','trash',id,'data-danger="true"'):'';
  show('editor',base?'任务详情':'新建任务',`
    ${r?`<button type="button" class="source-link" data-do="receipt" data-id="${r.id}">${icon('tray',18)}来自 ${r.app} · 查看交接记录${icon('right',16)}</button>`:''}
    ${targetFields(draft)}
    <div class="field"><label for="notes">备注 <small>选填</small></label>
      <textarea id="notes" rows="2" maxlength="600" placeholder="补充任务信息">${esc(draft.notes)}</textarea></div>
    <div class="field"><label for="new-step">子任务 <small id="step-count"></small></label>
      <ul id="steps"></ul><div class="step-input">
      <input id="new-step" maxlength="100" placeholder="添加子任务" enterkeyhint="done">
      <button type="button" class="soft" data-do="add-step" aria-label="添加子任务">${icon('plus',18)}添加</button></div>
    </div>
    <div class="draft-tools"><button type="button" class="draft-star" data-do="draft-star" aria-pressed="${draft.star}">${icon('star',18)}星标</button>
      ${base?'<button type="button" id="parent-check" data-do="draft-done"></button>':''}</div>`,
    foot(base?'保存更改':'创建任务',extra),base?'':'#task-title');
  draftSteps();
}
function commitEditor(){
  if(!readTarget(draft)) return;
  draft.notes=$('#notes').value.trim();
  const empty=draft.steps.find(s=>!s.text.trim());
  if(empty) return fail('请填写子任务，或将空白项移除。',`[data-step="${empty.id}"]`);
  draft.steps.forEach(s=>{s.text=s.text.trim();});
  if($('#new-step').value.trim()) addStep();
  if(originalId) state.tasks=state.tasks.map(t=>t.id===originalId?draft:t);
  else {draft.created=Date.now();state.tasks.unshift(draft);}
  const msg=originalId?'已保存更改':'已创建任务';
  dismiss();
  reveal(draft,msg);
}
function listDialog(id=''){
  originalId=id;
  const l=getList(id)||{name:'',color:'blue'};
  show('list',id?'编辑清单':'新建清单',`<div class="field"><label for="list-name">清单名称</label>
    <input id="list-name" maxlength="18" value="${esc(l.name)}" placeholder="例如：周末出行" required></div>
    <fieldset class="colors"><legend>清单颜色</legend>${Object.keys(palette).map(c=>`<label title="${palette[c]}">
      <input type="radio" name="color" value="${c}" aria-label="${palette[c]}" ${c===l.color?'checked':''}><span class="${c}">${icon('check',16)}</span></label>`).join('')}</fieldset>`,
    foot(id?'保存更改':'创建清单',id?buttonIcon('delete-list','删除清单','trash',id,'data-danger="true"'):''),'#list-name');
}
function commitList(){
  const name=$('#list-name').value.trim();
  if(!name) return fail('请填写清单名称。','#list-name');
  if(state.lists.some(l=>l.id!==originalId && l.name.toLowerCase()===name.toLowerCase())) return fail('已有同名清单，请换一个名称。','#list-name');
  const color=$('[name="color"]:checked').value;
  const l=originalId?getList(originalId):{id:uid()};
  Object.assign(l,{name,color});
  if(!originalId) state.lists.push(l);
  dismiss();
  save();
  selectView(l.id);
  toast(originalId?'已更新清单':'已创建清单');
}
function simulate(){
  show('simulate','模拟交接',`<p class="hint">输入一段示例内容，模拟其他应用准备交给 Todo 的任务。</p>
    <div class="field"><label for="sample-app">模拟来源</label>
      <select id="sample-app"><option>AI</option><option>Actions</option></select></div>
    <div class="field"><label for="sample-title">原任务标题</label>
      <input id="sample-title" maxlength="100" placeholder="例如：整理下次的选题" required></div>
    <div class="field"><label for="sample-text">原文 <small>选填</small></label>
      <textarea id="sample-text" rows="3" maxlength="600" placeholder="补充来自模拟来源的原文"></textarea></div>`,
    foot('预览交接'),'#sample-title');
}
function preview(p) {
  if(!p || received(p.id)) return;
  sourceDraft=copy(p);
  draft=task({title:p.title,notes:p.text,list:getList(p.list)?p.list:DEFAULT_LIST,date:day(p.offset||0)});
  show('preview','交接预览',`
    <div class="excerpt"><div class="from">${sourceBadge(p.app)}${p.app} <span>模拟来源</span>${icon('arrow',16)} Todo</div>
      <h3>${esc(p.title)}</h3><p>${esc(p.text)}</p></div>
    <p class="hint">确认后将在 Todo 新建 1 项任务，原文将保存在备注中。取消不会写入任何内容。</p>
    ${targetFields(draft)}`,foot('确认接收'));
}
function commitPreview(){
  if(!readTarget(draft)) return;
  draft.created=Date.now();
  if(!acceptSource(sourceDraft,draft)){dismiss();toast('已接收过这项任务');return;}
  dismiss();
  reveal(draft,'已接收，任务已创建',()=>receipt(sourceDraft.id),'回看');
}
function receipt(id){
  const r=received(id);
  if(!r) return;
  const t=getTask(r.taskId);
  const inEditor=dialogName==='editor';
  show('receipt','交接记录',`<div class="excerpt"><div class="from">${sourceBadge(r.app)}${r.app} <span>模拟来源</span>${icon('arrow',16)} Todo</div>
    <h3>${esc(r.original)}</h3><p>${esc(r.text)}</p></div>
    <dl class="facts">
      <dt>接收时间</dt><dd>${stamp(r.time)}</dd>
      <dt>接收标题</dt><dd>${esc(r.title)}</dd>
      <dt>接收日期</dt><dd>${r.date||'未设日期'}</dd>
      <dt>接收清单</dt><dd>${esc(r.listName)}</dd>
      <dt>当前状态</dt><dd>${t?(t.done?'已完成':'待办'):'任务已删除'}</dd>
    </dl>`,inEditor?'<button type="button" class="primary" data-do="close">返回任务</button>':`<button type="button" class="ghost" data-do="close">关闭</button>
    ${t?`<button type="button" class="primary" data-do="locate" data-id="${t.id}">查看任务</button>`:''}`);
}
function search(){
  show('search','搜索任务',`<div class="field"><label for="query" class="sr">搜索关键词</label>
    <input id="query" type="search" placeholder="搜索任务、备注和子任务" maxlength="100"></div>
    <p class="subtle" id="search-count" aria-live="polite"></p><div id="results"></div>`,'','#query');
  searchResults();
}
function searchResults(){
  const q=$('#query').value.trim().toLowerCase();
  const hits=state.tasks.filter(t=>[t.title,t.notes,...t.steps.map(s=>s.text)].some(s=>s.toLowerCase().includes(q)));
  $('#search-count').textContent=q?`找到 ${hits.length} 项任务`:'全部任务';
  $('#results').innerHTML=hits.length?hits.map(t=>`<button type="button" class="history" data-do="search-hit" data-id="${t.id}">
    ${dot(getList(t.list))}<span><strong class="${t.done?'strike':''}">${esc(t.title)}</strong>
    <small>${esc(getList(t.list).name)} · ${niceDate(t.date)}${t.done?' · 已完成':''}</small></span>${icon('right',16)}</button>`).join(''):'<p class="hint">没有匹配的任务，试试其他关键词。</p>';
}
function sortMenu(){
  show('sort','任务排序',`<div class="sort-menu">${Object.entries(orders).map(([key,label])=>`<button type="button" data-do="order" data-id="${key}" aria-pressed="${key===state.order}">${label}${key===state.order?icon('check'):''}</button>`).join('')}</div>`,'','[aria-pressed=true]');
}
function confirmDelete(id,isList){
  originalId=id;
  const item=isList?getList(id):getTask(id);
  if(!item||id===DEFAULT_LIST) return;
  const body=isList?`清单中的 ${forView(id).length} 项任务会移到收件箱。`:
    (origin(id)?'子任务也将删除，原交接记录会保留。':'这项任务及其子任务将一并删除。');
  show(isList?'deleteList':'delete','删除'+(isList?'清单':'任务'),`<p class="question">确定删除「${esc(isList?item.name:item.title)}」吗？</p>
      <p class="hint">${body}</p>`,
      '<button type="button" class="ghost" data-do="close">取消</button><button type="submit" class="danger">确认删除</button>');
}
function info(){
  show('info','关于 Todo',`<div class="about"><h3>独立离线演示</h3>
    <p>示例任务和交接都是合成数据。仅在此页面模拟操作，不读取设备数据、发送通知、登录账号或同步日历。</p>
    <h3>本地保存</h3><p>${storageMode==='local'?'更改保存在当前浏览器。换浏览器、移动文件或清除站点数据后，可能无法继续读取。':esc($('#warning').textContent)}</p>
    <h3>任务与子任务</h3><p>「今日」只显示日期为今天的任务。「全部任务」包含其他日期和未设日期的任务。完成主任务时会勾选剩余子任务，撤销后会恢复之前的勾选状态。</p>
    <h3>键盘操作</h3><p><kbd>N</kbd> 新建任务　<kbd>/</kbd> 搜索　<kbd>Esc</kbd> 关闭<br><kbd>Ctrl</kbd> ＋ <kbd>Enter</kbd> 保存表单</p></div>`,
    '<button type="button" data-do="close" class="primary">知道了</button>');
}
