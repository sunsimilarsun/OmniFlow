(() => {
  'use strict';
  const M=MediaModel, $=id=>document.getElementById(id);
  const art={}; // EMBED_ARTWORK
  const cover=id=>art[id] || 'art/'+id+'.webp';
  const mobile=window.matchMedia('(max-width:879px)');
  const taskText={running:'模拟中', paused:'已暂停', failed:'模拟失败', canceled:'已取消', done:'模拟完成'};
  const currentTaskText={running:'任务进行中',paused:'任务暂停',failed:'任务失败',canceled:'任务取消',done:'任务完成'};
  const modeIcon={'顺序播放':'sequential','列表循环':'loop','单曲循环':'single'};
  const speed=r=>String(Number.isInteger(r)?r.toFixed(1):r)+'×';
  const taskPane=$('offline');
  let s=M.fresh(), writable=true, broken=false, filter='全部', finding=false;
  let lastCover='', toastTimer=0, undoAction=null, currentDialog='', dialogId='', returnTo=null;
  let currentTick=0, prevTime=0, lastSave=0, dragging=false;
  function reportStorage(){
    $('save-text').textContent=writable?'记录仅保存在当前浏览器':'存储受限，记录仅在本页保留';
    $('save-note').classList.toggle('failed',!writable)
  }
  try {
    const saved=localStorage.getItem(M.storageKey);
    if(saved!==null){
      try{ s=M.load(JSON.parse(saved)) }catch{ broken=true }
    }else localStorage.setItem(M.storageKey,JSON.stringify(s))
  }catch{writable=false}
  function persist(){
    lastSave=performance.now();
    if(!writable)return;
    try{localStorage.setItem(M.storageKey,JSON.stringify({...s,playing:false}))}
    catch{writable=false;reportStorage()}
  }
  for(const el of document.querySelectorAll('[data-icon]'))el.innerHTML=icon(el.dataset.icon);
  $('mode').innerHTML=M.modes.map(mode=>`<option>${mode}</option>`).join('');
  $('rate').innerHTML=M.rates.map(rate=>`<option value="${rate}">${speed(rate)}</option>`).join('');
  const typeIcon=t=>icon(t.kind==='音频'?'music':'video');
  const sub=t=>`${typeIcon(t)}${t.kind}<i aria-hidden="true"></i>${t.by}`;
  function speak(text){
    $('announcer').textContent=text
  }
  function clearToast(){
    clearTimeout(toastTimer);
    $('toast').hidden=true;undoAction=null
  }
  function message(text,undo=null){
    clearToast();speak(text+(undo?'，可撤销':''));undoAction=undo;
    $('toast-copy').textContent=text;$('undo').hidden=!undo;$('toast').hidden=false;
    const fade=()=>{
      if($('toast').matches(':focus-within,:hover'))toastTimer=setTimeout(fade,1500);
      else clearToast()
    };
    toastTimer=setTimeout(fade,undo?6500:2700)
  }
  function focus(el,preventScroll=false){
    if(el && !el.disabled && !(el.closest('[hidden]')))el.focus({preventScroll})
  }
  function actionTarget(parent,act,id){
    return Array.from(parent.querySelectorAll('button[data-act]')).find(el=>el.dataset.act===act&&el.dataset.id===id&&!el.disabled)
  }
  function restoreListFocus(root,previous){
    if(!previous||!previous.act)return;
    const direct=actionTarget(root,previous.act,previous.id);
    const row=root.querySelector(`[data-row="${previous.id}"]`);
    const fallback=row?.querySelector('[data-act="retry"]')||row?.querySelector('button:not(:disabled)')||root.querySelector('button:not(:disabled)')||$('tab-'+s.view);
    focus(direct||fallback,true)
  }
  function wave(id){
    const index=M.ids.indexOf(id)+1;
    let seed=index*1433;
    const r=()=>{seed=(seed*16807)%2147483647;return seed/2147483647};
    let bars='';
    for(let i=0;i<84;i++){
      const height=5+(6+Math.sin(i*.32+index)*4+Math.sin(i*.1-index)*3+r()*11)*(.48+r()*.88);
      bars+=`<i style="height:${Math.max(4,Math.round(height))}px"></i>`
    }
    $('bars').innerHTML=bars;$('elapsed').innerHTML=bars
  }
  function timeline(){
    const t=M.track(s), sec=M.position(s);
    $('time').textContent=M.timer(sec);
    $('scrub').style.setProperty('--pos',Math.min(100,sec/t.length*100)+'%');
    if(!dragging)$('seek').value=Math.floor(sec);
    $('seek').setAttribute('aria-valuetext',M.timer(sec)+'，总时长 '+M.timer(t.length));
    $('dock-state').textContent=(s.playing?'模拟中':'已暂停')+' · '+M.timer(sec)+' / '+M.timer(t.length)
  }
  function paintPlayer(){
    const t=M.track(s);
    if(lastCover!==t.id){
      lastCover=t.id;
      for(const el of [$('cover'),$('dock-cover')])el.src=cover(t.id);
      $('name').textContent=$('dock-title').textContent=t.title;
      $('by').innerHTML=sub(t);
      $('duration').textContent=M.timer(t.length);
      $('seek').max=t.length;
      wave(t.id)
    }
    $('status').classList.toggle('running',s.playing);
    const state=s.playing?'模拟播放中':M.position(s)>=t.length?'已结束':'已暂停';
    $('state').textContent=state;
    for(const el of [$('play'),$('dock-play')]){
      const label=s.playing?'暂停模拟播放':M.position(s)>=t.length?'重新模拟播放':'模拟播放';
      el.setAttribute('aria-label',label);el.title=label;
      el.innerHTML=icon(s.playing?'pause':'play')
    }
    $('prev').disabled=!M.neighbor(s,-1);$('next').disabled=!M.neighbor(s,1);
    $('mode').value=s.mode;$('mode-label').textContent=s.mode;$('mode-icon').innerHTML=icon(modeIcon[s.mode]);
    $('rate').value=String(s.rate);$('rate-label').textContent=speed(s.rate)+' 倍速';
    const task=M.task(s,t.id), off=$('current-offline');
    off.dataset.state=task?.status||'none';
    off.innerHTML=task?icon(task.status==='failed'?'alert':task.status==='done'?'checkCircle':'offline')+currentTaskText[task.status]:icon('offline')+'模拟离线';
    off.setAttribute('aria-label',task?'查看离线任务，'+currentTaskText[task.status]:'新建模拟离线任务');
    off.title=task?'查看模拟离线任务':'新建模拟离线任务';
    if(task)off.removeAttribute('aria-haspopup');else off.setAttribute('aria-haspopup','dialog');
    timeline()
  }
  function paintTabs(){
    document.querySelector('.skip').href='#tab-'+s.view;
    for(const view of M.views){
      const active=s.view===view;
      const tab=$('tab-'+view);
      tab.setAttribute('aria-selected',String(active));tab.tabIndex=active?0:-1;
      $('panel-'+view).hidden=!active
    }
    $('queue-count').textContent=s.queue.length;$('offline-count').textContent=s.tasks.length;
    const failed=s.tasks.filter(t=>t.status==='failed').length;
    $('offline-count').classList.toggle('error',failed>0);
    $('tab-offline').setAttribute('aria-label',`离线任务 ${s.tasks.length}${failed?'，其中 '+failed+' 项失败':''}`)
  }
  const signal=()=>'<span class="signal" aria-hidden="true"><i></i><i></i><i></i><i></i></span>';
  function artwork(t,active=false){
    const marker=active?`<span class="art-active ${s.playing?'running':''}">${s.playing?signal():icon('play')}</span>`:'';
    return `<span class="art"><img data-cover="${t.id}" width="56" height="56" alt="">${marker}</span>`
  }
  function tool(act,id,label,glyph,extra='',disabled=false){
    return `<button type="button" class="ico ${extra}" title="${label}" aria-label="${label}" data-act="${act}" data-id="${id}" ${disabled?'disabled':''} ${act==='more'?'aria-haspopup="dialog"':''}>${icon(glyph)}</button>`
  }
  function mediaRow(t,q=false){
    const id=t.id, title=t.title, active=s.current===id, playing=active&&s.playing;
    const i=s.queue.indexOf(id), added=i>=0;
    const label=`${playing?'暂停模拟播放':'模拟播放'}《${title}》，${t.kind}，${M.timer(t.length)}`;
    const tools=q?
      tool('up',id,'上移《'+title+'》','up','',i===0)+
      tool('down',id,'下移《'+title+'》','down','',i===s.queue.length-1)+
      tool('remove',id,'移出队列《'+title+'》','close'):
      (added?tool('queued',id,'《'+title+'》已在队列，查看队列','queued','in-queue'):
        tool('add',id,'加入队列《'+title+'》','add'))+tool('more',id,'更多操作《'+title+'》','more');
    return `<li class="row${active?' current':''}" data-row="${id}">
      <button type="button" class="track" data-act="choose" data-id="${id}" aria-label="${label}" ${active?'aria-current="true"':''}>
        ${artwork(t,active)}<span class="copy"><b>${title}</b>
          <span class="meta">${q?t.kind+'<i aria-hidden="true"></i>'+M.timer(t.length):sub(t)}</span>
        </span>${q?'':'<span class="length">'+M.timer(t.length)+'</span>'}
      </button><span class="row-tools">${tools}</span></li>`
  }
  function empty(glyph,title,explain,buttons){
    return `<li class="empty">${icon(glyph)}<b>${title}</b><p>${explain}</p>${buttons}</li>`
  }
  function paintLibrary(){
    $('filters').hidden=finding;$('findbar').hidden=!finding;
    for(const b of $('filters').querySelectorAll('[data-filter]'))b.setAttribute('aria-pressed',String(b.dataset.filter===filter));
    const query=$('query').value.trim().toLowerCase();
    const items=M.catalog.filter(t=>finding?(t.title+' '+t.by).toLowerCase().includes(query):filter==='全部'||t.kind===filter);
    $('library').innerHTML=items.length?items.map(t=>mediaRow(t)).join(''):
      empty('search','没有匹配的示例','换个标题或作者名再试。','<button type="button" class="secondary" data-act="clear-find">清空搜索</button>');
    return items.length
  }
  function paintQueue(){
    const total=s.queue.reduce((n,id)=>n+M.byId[id].length,0);
    $('queue-info').textContent=`共 ${s.queue.length} 条 · ${Math.floor(total/60)} 分 ${total%60} 秒`;
    $('queue').innerHTML=s.queue.length?s.queue.map(id=>mediaRow(M.byId[id],true)).join(''):
      empty('list','播放队列为空','从示例库加入条目，也可以重新添加当前示例。',`<button type="button" class="primary" data-act="add" data-id="${s.current}">${icon('plus')}添加当前示例</button>`)
  }
  function summary(t,detail=''){
    return `<div class="task-summary">${artwork(t)}<span class="copy"><b>${t.title}</b><span class="quiet">${detail||t.kind+' · '+t.by+' · '+M.timer(t.length)}</span></span></div>`
  }
  function taskRow(t){
    const item=M.byId[t.id], name=item.title, percent=Math.floor(t.progress);
    const button=(act,label,primary=false)=>`<button type="button" data-act="${act}" data-id="${t.id}" aria-label="${label}《${name}》" class="${primary?'strong':''}">${label}</button>`;
    const actions={
      running:button('cancel','取消')+button('pause','暂停',true),
      paused:button('cancel','取消')+button('resume','继续',true),
      failed:button('cancel','取消')+button('retry','重试',true),
      canceled:button('delete','移除')+button('restart','重新开始',true),
      done:button('delete','移除')+button('play-task',s.playing&&s.current===t.id?'暂停播放':'模拟播放',true)
    };
    const detail={running:t.interrupt?'将在 40% 中断':'正在记录进度',paused:'已保留进度',failed:'连接中断',canceled:'进度已清空',done:'仅保存了演示记录'};
    const hint={running:'可随时取消',paused:'等待继续',failed:'可从 40% 重试',canceled:'未保存文件',done:'未下载文件'};
    return `<li class="task" data-row="${t.id}" data-state="${t.status}">
      <div class="task-summary">${artwork(item)}<div class="copy"><b>${name}</b>
       <span class="quiet">${taskText[t.status]} · ${detail[t.status]}</span></div>
       <b class="percent" id="pct-${t.id}">${percent}%</b></div>
      <div class="progress" role="progressbar" aria-label="《${name}》模拟离线进度" aria-valuemin="0" aria-valuemax="100" aria-valuenow="${percent}" id="meter-${t.id}"><span style="width:${percent}%"></span></div>
      <div class="task-bottom"><span class="state-text">${hint[t.status]}</span><div class="task-buttons">${actions[t.status]}</div></div></li>`
  }
  function paintTasks(){
    taskPane.innerHTML=s.tasks.length?s.tasks.map(taskRow).join(''):
      empty('offline','还没有离线任务','选择一条示例，体验创建、取消和重试。只保存模拟记录。',`<button class="primary" type="button" data-act="new-task">${icon('plus')}新建模拟任务</button><button class="text" type="button" data-act="demo-failure">演示失败重试</button>`)
  }
  function updateMeters(){
    if(s.view!=='offline')return;
    for(const task of s.tasks){
      const meter=$('meter-'+task.id);
      if(!meter||task.status!=='running')continue;
      const percent=Math.floor(task.progress);
      if(meter.getAttribute('aria-valuenow')===String(percent))continue;
      meter.setAttribute('aria-valuenow',String(percent));
      meter.firstElementChild.style.width=percent+'%';
      $('pct-'+task.id).textContent=percent+'%'
    }
  }
  function imageSources(root){
    for(const img of root.querySelectorAll('img[data-cover]'))img.src=cover(img.dataset.cover)
  }
  function paintList(){
    const root=$(s.view);
    const previous=root.contains(document.activeElement)?{...document.activeElement.dataset}:null;
    if(s.view==='library')paintLibrary();else if(s.view==='queue')paintQueue();else paintTasks();
    imageSources(root);restoreListFocus(root,previous)
  }
  function render(save=true){
    paintPlayer();paintTabs();paintList();
    if(save)persist();
    schedule()
  }
  function schedule(){
    if(currentTick||document.hidden||(!s.playing&&!s.tasks.some(t=>t.status==='running')))return;
    prevTime=performance.now();currentTick=setTimeout(tick,100)
  }
  function tick(){
    currentTick=0;
    if(document.hidden)return;
    const now=performance.now(),delta=Math.min(2,(now-prevTime)/1000);
    const previous=s.current,playing=s.playing;
    if(!dragging)M.advance(s,delta);
    const changed=M.tickTasks(s,delta);
    if(previous!==s.current||playing!==s.playing||changed.length){
      if(previous!==s.current||playing!==s.playing)clearToast();
      paintPlayer();paintTabs();
      if(s.view==='offline'||previous!==s.current||playing!==s.playing)paintList();
      const text=changed.map(t=>`《${M.byId[t.id].title}》${t.status==='failed'?'模拟中断，可重试':'模拟离线任务完成'}`);
      if(previous!==s.current)text.push('正在模拟播放《'+M.track(s).title+'》');
      if(playing&&!s.playing)text.push('队列播放完毕');
      if(text.length) {
        if(currentDialog || undoAction || (s.view==='offline'&&changed.length))speak(text.join('。'));else message(text.join('。'))
      }
      persist()
    }else{
      if(playing&&!dragging)timeline();
      updateMeters();
      if(now-lastSave>=900)persist()
    }
    schedule()
  }
  function switchView(view,force=false){
    if(!M.views.includes(view))return;
    const oldView=s.view;
    s.view=view;
    if(oldView==='library'&&view!=='library'){finding=false;$('query').value=''}
    render();
    focus($('tab-'+view),true);
    if(force&&mobile.matches){
      const top=$('shelf').getBoundingClientRect().top;
      if(top<0||top>window.innerHeight-280)$('shelf').scrollIntoView({block:'start'})
    }
    window.requestAnimationFrame(checkDock)
  }
  function jumpToRow(id,act='choose'){
    const row=$(s.view).querySelector(`[data-row="${id}"]`);
    if(!row)return;
    const b=actionTarget(row,act,id)||row.querySelector('button:not(:disabled)');
    focus(b,true);
    if(row.getBoundingClientRect().top<5||row.getBoundingClientRect().bottom>window.innerHeight-70)row.scrollIntoView({block:'center'})
  }
  function checkDock(){
    const off=mobile.matches&&$('play').getBoundingClientRect().bottom<0&&!currentDialog;
    $('dock').hidden=!off
  }
  function popup(which,title,body,id=''){
    clearToast();
    const dialog=$('dialog');
    if(!dialog.open)returnTo=document.activeElement;
    currentDialog=which;dialogId=id;
    $('dialog-title').textContent=title;$('dialog-body').innerHTML=body;
    imageSources($('dialog-body'));
    if(!dialog.open)dialog.showModal();
    dialog.scrollTop=0;
    focus(dialog.querySelector('[data-act=close]'),true)
  }
  function closeDialog(){
    if(!$('dialog').open)return;
    $('dialog').close();currentDialog='';dialogId='';
    if(returnTo?.isConnected)focus(returnTo,true);
    else if(returnTo?.dataset?.act)restoreListFocus($(s.view),returnTo.dataset);
    returnTo=null;checkDock()
  }
  function actionButton(act,text,style='secondary',id=''){
    return `<button type="button" class="${style}" data-act="${act}" data-id="${id}">${text}</button>`
  }
  function menuItem(act,name,ic,id){
    return actionButton(act,icon(ic)+name,'menu-btn'+(act==='remove'?' danger':''),id)
  }
  function info(){
    const storage=writable?'刷新后保留队列、每条进度、播放设置和模拟任务。播放器会暂停，进行中的任务会继续。':'浏览器阻止了本地存储，刷新后会恢复初始示例。';
    popup('info','模拟说明',`<p class="muted-card">六条示例均为合成数据。播放器只推进时间轴，视频只显示封面。不会播放音视频、访问外部链接或下载文件。</p>
      <h3>选择示例</h3><p>点标题模拟播放并加入队列。点列表加号只加入队列，点更多可设为下一条。移出当前条目时，会切到相邻示例。</p>
      <h3>试试中断和重试</h3><p>新建离线任务时勾选「模拟一次失败」。进度到 40% 会停下，点「重试」可接着完成。切到后台会暂停计时。</p>
      <h3>键盘与记录</h3><p>在空白处按空格切换播放，左右键进退 15 秒。聚焦时间轴后用左右键调整 1 秒，Home / End 到起点或终点。</p>
      <p style="margin-top:9px">${storage}</p>
      <div class="actions">${actionButton('reset-ask','重置演示','secondary danger')}${actionButton('close','知道了','primary')}</div>`)
  }
  function more(id){
    const t=M.byId[id],added=s.queue.includes(id);
    popup('more','示例操作',summary(t)+
      menuItem('choose',s.playing&&s.current===id?'暂停模拟播放':'模拟播放',s.playing&&s.current===id?'pause':'play',id)+
      (s.current!==id?menuItem('play-next','设为下一条','playNext',id):'')+
      (!added?menuItem('add','加入播放队列','add',id):menuItem('queued','查看播放队列','queued',id))+
      menuItem('offline-item',M.task(s,id)?'查看离线任务':'新建模拟离线任务','offline',id)+
      (added?menuItem('remove','移出播放队列','close',id):''),id)
  }
  function newTaskList(){
    const items=[M.track(s),...M.catalog.filter(t=>t.id!==s.current)];
    const rows=items.map(t=>{
      const task=M.task(s,t.id);
      return `<li><button class="menu-btn" type="button" data-act="offline-item" data-id="${t.id}">${artwork(t)}<span class="copy"><b>${t.title}</b><span class="meta">${t.kind} · ${M.timer(t.length)}${t.id===s.current?' · 当前':''}</span></span><span class="quiet">${task?taskText[task.status]:'新建'}</span></button></li>`
    });
    popup('list','选择示例',`<p>同一示例只保留一条模拟记录，点已有记录可查看任务。</p><ul class="dialog-items">${rows.join('')}</ul>`)
  }
  function confirmTask(id,fail=false){
    if(M.task(s,id)){
      closeDialog();switchView('offline',true);jumpToRow(id,'retry');return
    }
    popup('confirm','新建模拟离线任务',summary(M.byId[id])+`<p>任务约需 10 秒。只模拟进度，不会请求网络或下载文件。</p>
      <label class="choice"><input type="checkbox" id="interrupt" ${fail?'checked':''}><span><b>模拟一次失败</b><small>在 40% 模拟连接中断，点「重试」从中断处继续。</small></span></label>
      <div class="actions">${actionButton('close','取消')}${actionButton('create','创建任务','primary',id)}</div>`,id)
  }
  function choose(id){
    if(s.current===id)M.toggle(s);else M.choose(s,id);
    render();
    speak((s.playing?'模拟播放':'暂停')+'《'+M.track(s).title+'》')
  }
  function setPosition(n){
    M.seek(s,n);
    if(!s.playing)paintPlayer();else timeline();
    persist()
  }
  function removeItem(id){
    const removal=M.remove(s,id);
    if(!removal)return;
    render();
    if(s.view==='queue'){
      const row=s.queue[Math.min(removal.index,s.queue.length-1)];
      focus(row?actionTarget($('queue'),'choose',row):$('queue').querySelector('button'),true)
    }
    message('《'+M.byId[id].title+'》已移出队列',()=>{
      M.undo(s,removal);render();
      if(s.view==='queue')jumpToRow(id);
      speak('已恢复《'+M.byId[id].title+'》')
    })
  }
  function taskAction(id,act){
    const oldIndex=s.tasks.findIndex(t=>t.id===id),old=M.task(s,id);
    if(!M.taskAction(s,id,act))return;
    render();
    if(act==='delete'){
      message('已移除《'+M.byId[id].title+'》的模拟记录',()=>{
        if(!M.task(s,id))s.tasks.splice(oldIndex,0,old);render();
        if(s.view==='offline')jumpToRow(id);
        speak('已恢复记录')
      });
      return
    }
    const task=M.task(s,id);
    const target=({pause:'resume',resume:'pause',retry:'pause',restart:'pause',cancel:'restart'})[act];
    focus(actionTarget(taskPane,target,id),true);
    speak(act==='retry'?'正在从 40% 重试模拟任务':'《'+M.byId[id].title+'》'+taskText[task.status])
  }
  document.addEventListener('click',event=>{
    const b=event.target.closest('button[data-act]');
    if(!b||b.disabled)return;
    const {act,id,view}=b.dataset;
    if(act==='undo'){
      const undo=undoAction;
      clearToast();if(undo)undo();
      if(document.activeElement===document.body)focus($('tab-'+s.view),true);
      return
    }
    if(act!=='tab'&&act!=='queued')clearToast();
    if(currentDialog==='more'&&act!=='offline-item')closeDialog();
    switch(act){
      case 'tab':switchView(view);break;
      case 'filter':filter=b.dataset.filter;paintList();speak('显示 '+$('library').children.length+' 条示例');break;
      case 'find':finding=true;paintList();focus($('query'));break;
      case 'end-find':finding=false;$('query').value='';paintList();focus($('filters').querySelector('[data-act=find]'));break;
      case 'clear-find':$('query').value='';paintList();focus($('query'));break;
      case 'play':choose(s.current);break;
      case 'choose':case 'play-task':choose(id);break;
      case 'back':case 'forward':setPosition(M.position(s)+(act==='forward'?15:-15));speak(M.timer(M.position(s)));break;
      case 'prev':case 'next':
        if(M.skip(s,act==='prev'?-1:1)){
          render();speak('当前示例《'+M.track(s).title+'》');
          if(b.disabled)focus($('play'),true)
        }
        break;
      case 'queued':switchView('queue',true);jumpToRow(id);break;
      case 'more':more(id);break;
      case 'add':
        if(M.enqueue(s,id)){
          render();
          if(s.view==='library')focus(actionTarget($('library'),'queued',id),true);
          message('《'+M.byId[id].title+'》已加入队列')
        }
        break;
      case 'play-next':
        if(M.next(s,id)){render();message('下一条将播放《'+M.byId[id].title+'》')}
        break;
      case 'up':case 'down':
        if(M.move(s,id,act==='up'?-1:1)){
          render();
          speak('《'+M.byId[id].title+'》已移到第 '+(s.queue.indexOf(id)+1)+' 位');
          jumpToRow(id,act)
        }
        break;
      case 'remove':removeItem(id);break;
      case 'info':info();break;
      case 'close':closeDialog();break;
      case 'reset-ask':
        popup('reset','重置 Media 演示',`<p>将清空本浏览器中这份 Media 演示的任务和进度，恢复初始示例队列。其他应用的数据不受影响。</p>
          <div class="actions">${actionButton('close','取消')}${actionButton('reset','确认重置','primary danger')}</div>`);break;
      case 'reset':
        if(currentDialog!=='reset')break;
        closeDialog();s=M.fresh();filter='全部';finding=false;$('query').value='';
        render();focus($('play'));window.scrollTo(0,0);message('已恢复初始示例');break;
      case 'to-player':window.scrollTo(0,0);focus($('play'),true);checkDock();break;
      case 'offline-current':confirmTask(s.current);break;
      case 'offline-item':confirmTask(id);break;
      case 'new-task':newTaskList();break;
      case 'demo-failure':confirmTask(s.current,true);break;
      case 'create':{
        if(currentDialog!=='confirm'||dialogId!==id)break;
        const fail=$('interrupt').checked;
        closeDialog();M.createTask(s,id,fail);switchView('offline',true);jumpToRow(id,'pause');
        speak('已创建《'+M.byId[id].title+'》的模拟任务'+(fail?'，将在 40% 中断':''));break
      }
      case 'pause':case 'resume':case 'retry':case 'restart':case 'cancel':case 'delete':taskAction(id,act);break
    }
  });
  $('query').addEventListener('input',()=>{
    paintList();
    speak('找到 '+$('library').querySelectorAll('.row').length+' 条示例')
  });
  $('query').addEventListener('keydown',event=>{
    if(event.key==='Escape'){
      event.preventDefault();$('findbar').querySelector('button').click()
    }
  });
  $('mode').addEventListener('change',event=>{s.mode=event.target.value;paintPlayer();persist()});
  $('rate').addEventListener('change',event=>{s.rate=Number(event.target.value);paintPlayer();persist()});
  $('seek').addEventListener('pointerdown',()=>{dragging=true});
  const release=()=>{if(dragging){dragging=false;timeline()}};
  window.addEventListener('pointerup',release);
  window.addEventListener('pointercancel',release);
  window.addEventListener('blur',release);
  $('seek').addEventListener('input',event=>setPosition(Number(event.target.value)));
  $('dialog').addEventListener('cancel',event=>{event.preventDefault();closeDialog()});
  $('dialog').addEventListener('click',event=>{
    if(event.target!==$('dialog'))return;
    const r=$('dialog').getBoundingClientRect();
    if(event.clientX<r.left||event.clientX>r.right||event.clientY<r.top||event.clientY>r.bottom)closeDialog()
  });
  document.addEventListener('keydown',event=>{
    if(currentDialog||event.altKey||event.ctrlKey||event.metaKey||event.isComposing)return;
    const key=event.key,el=event.target;
    if(el.matches('input,select,textarea,[contenteditable]'))return;
    if(el.matches('[role=tab]')&&['ArrowLeft','ArrowRight','Home','End'].includes(key)){
      event.preventDefault();
      const i=M.views.indexOf(s.view);
      const j=key==='Home'?0:key==='End'?2:(i+(key==='ArrowRight'?1:2))%3;
      switchView(M.views[j]);return
    }
    if(key===' '&&!el.closest('button,a')){
      event.preventDefault();if(!event.repeat)choose(s.current)
    }else if(key==='ArrowLeft'||key==='ArrowRight'){
      event.preventDefault();setPosition(M.position(s)+(key==='ArrowRight'?15:-15));speak(M.timer(M.position(s)))
    }
  });
  document.addEventListener('visibilitychange',()=>{
    if(document.hidden){clearTimeout(currentTick);currentTick=0;dragging=false;persist()}
    else schedule()
  });
  window.addEventListener('pagehide',()=>{clearTimeout(currentTick);currentTick=0;persist()});
  window.addEventListener('pageshow',()=>{schedule();checkDock()});
  window.addEventListener('scroll',checkDock,{passive:true});
  window.addEventListener('resize',checkDock,{passive:true});
  reportStorage();render(false);
  if(broken)message('本地记录无法读取，已恢复初始示例');
})();
