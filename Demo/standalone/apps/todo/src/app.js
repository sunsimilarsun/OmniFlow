// Interaction controller. All changes stay in this document and its own storage key.
let toastTimer,toastAction=null;
let lastDay=day();
const notice=$('#notice');
function clearToast(){
  clearTimeout(toastTimer);
  notice.replaceChildren();
  toastAction=null;
}
function toast(message,run=null,label='撤销'){
  clearToast();
  toastAction=run;
  if(storageMode!=='local' && message==='已保存更改') message='已更新，仅在本页保留';
  notice.innerHTML=`<span>${esc(message)}</span>${run?`<button data-do="notice">${esc(label)}</button>`:''}`;
  toastTimer=setTimeout(clearToast,run?6800:2800);
}
notice.addEventListener('focusin',()=>clearTimeout(toastTimer));
notice.addEventListener('focusout',()=>{if(notice.childNodes.length) toastTimer=setTimeout(clearToast,5000);});
function locator(el){
  if(!el?.dataset?.do) return null;
  const parent=el.closest('[id]');
  return {action:el.dataset.do,id:el.dataset.id||'',base:parent?.id};
}
function restoreFocus(loc){
  if(!loc || sheet.open) return;
  const target=b=>b?.dataset.do===loc.action && (b.dataset.id||'')===loc.id && b.getClientRects().length;
  const local=document.getElementById(loc.base);
  const match=(local&&$$('[data-do]',local).find(target))||$$('[data-do]').find(target);
  (match||$('#main')).focus({preventScroll:true});
}
function refresh(loc=null){
  save(); render(); restoreFocus(loc);
}
function selectView(next){
  if(!names[next]&&!getList(next)) return;
  clearToast();
  view=next;
  closedPending=false;
  closedDone=false;
  render();
  window.scrollTo(0,0);
  $('#main').focus({preventScroll:true});
}
function reveal(t,message,run,label){
  if(!forView(view).includes(t)) view=t.date===day()?'today':t.list;
  if(t.done) closedDone=false; else closedPending=false;
  refresh();
  const rowEl=$(`[data-task="${t.id}"]`);
  if(rowEl){
    $('.task-title',rowEl).focus({preventScroll:true});
    rowEl.classList.add('revealed');
    rowEl.scrollIntoView({block:'nearest'});
  }
  if(message) toast(message,run,label);
}
function toggleTask(id,loc){
  const t=getTask(id); if(!t) return;
  const before=copy(t);
  setDone(t,!t.done);
  if(t.done) closedDone=false; else closedPending=false;
  refresh(loc);
  toast(t.done?'已完成任务':'已恢复为待办',()=>{
    const live=getTask(id);
    if(!live) return;
    Object.assign(live,before);
    reveal(live,'已撤销');
  });
}
function deleteItem(isList){
  const index=(isList?state.lists:state.tasks).findIndex(o=>o.id===originalId);
  if(index<0) return dismiss();
  if(isList){
    const l=state.lists[index]; if(l.id===DEFAULT_LIST) return dismiss();
    const affected=forView(l.id);
    affected.forEach(t=>t.list=DEFAULT_LIST);
    state.lists.splice(index,1);
    dismiss(); save(); selectView(DEFAULT_LIST);
    toast('已删除清单',()=>{
      state.lists.splice(index,0,l); affected.forEach(t=>t.list=l.id);
      save(); selectView(l.id); toast('已恢复清单');
    });
  }else{
    const [t]=state.tasks.splice(index,1);
    dismiss(); refresh();
    toast('已删除任务',()=>{state.tasks.splice(index,0,t);reveal(t,'已恢复任务');});
  }
}
function syncDates(){
  $$('.date-shortcuts button',sheet).forEach(b=>b.setAttribute('aria-pressed',String(b.dataset.id===$('#task-date').value)));
}
function handle(btn){
  const {do:action,id,parent}=btn.dataset;
  const loc=locator(btn);
  if(action!=='notice') clearToast();
  switch(action){
    case 'nav': selectView(id); break;
    case 'go-all': selectView('all'); break;
    case 'sort': sortMenu(); break;
    case 'order': state.order=id; dismiss(); refresh({action:'sort',id:''}); break;
    case 'collapse':
      if(id==='done') closedDone=!closedDone; else closedPending=!closedPending;
      render(); restoreFocus(loc); break;
    case 'notice': { const run=toastAction;clearToast();run?.();break; }
    case 'toggle': toggleTask(id,loc);break;
    case 'star': {
      const t=getTask(id);t.star=!t.star;
      refresh(loc);break;
    }
    case 'children':
      if(expanded.has(id)) expanded.delete(id);else expanded.add(id);
      render();restoreFocus(loc);break;
    case 'sub': {
      const t=getTask(parent);
      flipStep(t,id);
      if(!t.done) closedPending=false;
      if(view==='done'&&!t.done){reveal(t,'已恢复为待办');break;}
      refresh(loc);break;
    }
    case 'new': editor(); break;
    case 'edit': editor(id); break;
    case 'draft-star': draft.star=!draft.star;btn.setAttribute('aria-pressed',String(draft.star));break;
    case 'draft-done': setDone(draft,!draft.done);draftSteps();break;
    case 'delete-prompt': confirmDelete(id,false);break;
    case 'delete-list': confirmDelete(id,true);break;
    case 'add-list': listDialog(); break;
    case 'edit-list': listDialog(id); break;
    case 'add-step': addStep(); break;
    case 'remove-step':
      draft.steps=draft.steps.filter(s=>s.id!==id);
      draft.auto=draft.auto.filter(sid=>sid!==id);
      removeError();draftSteps();$('#new-step').focus();break;
    case 'draft-check': flipStep(draft,id);draftSteps();$(`[data-do="draft-check"][data-id="${id}"]`,sheet)?.focus();break;
    case 'date': removeError();$('#task-date').value=id;syncDates();break;
    case 'preview': preview(proposals.find(p=>p.id===id));break;
    case 'simulate': simulate();break;
    case 'receipt': receipt(id);break;
    case 'locate': dismiss();reveal(getTask(id));editor(id);break;
    case 'search': search();break;
    case 'search-hit': dismiss();reveal(getTask(id));editor(id);break;
    case 'info': info();break;
    case 'close': backOrDismiss(); break;
  }
}
document.addEventListener('click',e=>{
  const btn=e.target.closest('button[data-do]');
  if(btn) handle(btn);
});
sheet.addEventListener('cancel',e=>{e.preventDefault();backOrDismiss();});
sheet.addEventListener('input',e=>{
  removeError();
  const el=e.target;
  if(el.id==='query') searchResults();
  if(el.dataset.step) draft.steps.find(s=>s.id===el.dataset.step).text=el.value;
  if(el.id==='task-date') syncDates();
});
sheet.addEventListener('submit',e=>{
  e.preventDefault();
  switch(dialogName){
    case 'editor':commitEditor();break;
    case 'list':commitList();break;
    case 'preview':commitPreview();break;
    case 'delete':deleteItem(false);break;
    case 'deleteList':deleteItem(true);break;
    case 'simulate':{
      const title=$('#sample-title').value.trim();
      if(!title) return fail('请填写原任务标题。','#sample-title');
      preview({id:uid(),app:$('#sample-app').value,text:$('#sample-text').value.trim()||title,title,list:DEFAULT_LIST});break;
    }
    case 'search':$('#results button')?.click();break;
  }
});
document.addEventListener('keydown',e=>{
  if(e.isComposing || e.keyCode===229 || e.defaultPrevented) return;
  if(sheet.open){
    if(e.key==='Enter'&&(e.ctrlKey||e.metaKey)&&['editor','list','preview','simulate'].includes(dialogName)){
      e.preventDefault(); $('#modal-form').requestSubmit();
    }else if(e.key==='Enter' && e.target.id==='new-step'){
      e.preventDefault(); addStep();
    }else if(e.key==='Enter' && e.target.id==='query'){
      e.preventDefault(); $('#results button')?.click();
    }else if(e.key==='Enter' && e.target.dataset.step){
      e.preventDefault(); $('#new-step').focus();
    }
    return;
  }
  if(e.ctrlKey||e.altKey||e.metaKey||e.repeat) return;
  if(e.key.toLowerCase()==='n'){e.preventDefault();clearToast();editor();}
  else if(e.key==='/'){e.preventDefault();clearToast();search();}
  else if(e.key==='Escape') clearToast();
});
function updateDay(){
  if(day()===lastDay||sheet.open) return;
  lastDay=day();
  render();
}
window.addEventListener('focus',updateDay);
document.addEventListener('visibilitychange',updateDay);
setInterval(updateDay,60000);
window.addEventListener('storage',e=>{
  if(e.key!==KEY && e.key!==null) return;
  if(storageMode!=='local') return;
  if(sheet.open){storageMode='conflict';storeWarning();return;}
  state=readData();
  if(!names[view]&&!getList(view)) view='today';
  clearToast();render();
  if(storageMode==='local') toast('已同步其他页面的更改');
});
$$('[data-icon]').forEach(el=>el.innerHTML=icon(el.dataset.icon));
render();
