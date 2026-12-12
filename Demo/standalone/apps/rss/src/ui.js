const $=id=>document.getElementById(id);
const feedScroll=$('results'), pageScroll=$('pages'), modal=$('dialog'), searchInput=$('search');
const actionLabels = {
  feed:['inbox','全部文章','文章'],sources:['sources','订阅源','订阅源'],
  stars:['bookmark','我的收藏','收藏'],clips:['notes','我的摘录','摘录']
};
let toastTimer,undoAction=null,refreshing='',syncTimer=0,refreshTimer=0,report=null;
function speak(message){
  $('announce').textContent='';
  requestAnimationFrame(()=>$('announce').textContent=message);
}
function dismissToast(){
  clearTimeout(toastTimer);$('toast').hidden=true;$('toast').replaceChildren();undoAction=null;
}
function toast(message,label='',fn=null){
  dismissToast();undoAction=fn;
  $('toast').innerHTML=`${icon('check',18)}<span>${safe(message)}</span>${label?`<button data-act="toast-action">${safe(label)}</button>`:''}`;
  $('toast').hidden=false;speak(message+(label?'，'+label:''));
  toastTimer=setTimeout(dismissToast,fn?7500:2800);
}
function focusKey(key,fallback,scroll=false){
  const targets=[...document.querySelectorAll('[data-key]')];
  const el=targets.find(n=>n.dataset.key===key&&n.getClientRects().length)||fallback;
  if(el) el.focus({preventScroll:!scroll});
}
function sourceRows(expanded=false) {
  const all=visibleArticles(),row=(src,items)=>{
    const id=src?.id||'',name=src?.name||'全部订阅', active=view.source===id&&view.shelf==='feed';
    const failed=id&&data.stale.includes(id);
    const status=failed?'上次刷新超时':(src?src.format+' · '+items.length+' 篇':sources.length+' 个订阅源');
    return `<button class="row source-row" data-act="source" data-id="${id}" data-key="source-${id}" aria-pressed="${active}" aria-label="${name}，${unreadCount(items)} 篇未读${failed?'，上次刷新超时':''}">
      ${id?badge(id):icon('inbox',21)}
      <span class="row-label">${name}${expanded?`<small class="${failed?'stale':''}">${status}</small>`:''}</span>
      ${failed&&!expanded?icon('alert',16):''}<span class="count">${unreadCount(items)}</span>
    </button>`;
  };
  return (expanded?row(null,all):'')+sources.map(s=>row(s,bySource(s.id))).join('');
}
function navigation(){
  const nav=(key,compact=false)=>{
    const [symbol,label,tiny]=actionLabels[key];
    const count=({feed:visibleArticles().length, stars:data.stars.length, clips:data.clips.length})[key];
    const selected=key==='sources'?!!view.source:view.shelf===key&&!view.source;
    return `<button data-act="${key==='sources'?'sources':'shelf'}" data-id="${key}" data-key="nav-${key}" aria-pressed="${selected}" class="${compact?'dock-link':'row'}">
    ${icon(symbol,compact?22:20)}<span>${compact?tiny:label}</span>${compact?'':`<span class="count">${count}</span>`}</button>`;
  };
  $('shelves').innerHTML=['feed','stars','clips'].map(k=>nav(k)).join('');
  $('dock').innerHTML=Object.keys(actionLabels).map(k=>nav(k,true)).join('');
  $('source-total').textContent=sources.length;
  $('sources').innerHTML=sourceRows();
}
function renderSync(){
  const {stale,time}=refreshInfo(),button=$('refresh');
  const source=view.source?sourceBy[view.source].name:'全部订阅';
  const title=refreshing?'正在刷新':(stale.length?'重试刷新':'刷新')+source;
  button.disabled=!!refreshing;
  button.title=title;
  button.setAttribute('aria-label',title);
  button.classList.toggle('working',!!refreshing);
  button.hidden=isClips();
  let out='';
  if(!isClips()){
    if(refreshing && (!view.source||refreshing==='*'||view.source===refreshing)){
      out=`<div class="status wait">${icon('refresh',17)}<span>正在刷新${refreshing==='*'?'全部订阅':sourceBy[refreshing].name}…</span></div>`;
    }else if(stale.length){
      const text=sourceBy[stale[0]].name+(stale.length>1?`等 ${stale.length} 个订阅源`:'');
      out=`<div class="status failed">${icon('alert',18)}<div><strong>${text}刷新超时</strong><small>已保留上次内容 · ${fmtDate(time)}</small></div><button data-act="refresh" data-key="retry" ${refreshing?'disabled':''}>重试</button></div>`;
    }else if(report&&report.scope===view.source){
      out=`<div class="status done">${icon('read',18)}<span>${report.text}</span><button data-act="dismiss-sync" aria-label="收起刷新结果">${icon('x',17)}</button></div>`;
    }
  }
  $('sync').innerHTML=out;
  $('feed-tail').innerHTML=isClips()?'本页模拟的 Notes 保存回执':`${stale.length?'上次内容':'最近更新'} · ${fmtDate(time,true)} <span>离线样例</span>`;
}
function feedHeader(base,rows){
  const count=base.length,unread=base.filter(({item})=>!isRead(item.id)).length;
  $('section-title').textContent=heading();
  $('total').textContent=rows.length;
  $('scope-line').innerHTML=(view.source||view.shelf!=='feed')?
    `<button class="scope" data-act="shelf" data-id="feed" aria-label="返回全部文章">${view.source?badge(view.source,true):icon(actionLabels[view.shelf][0],17)}<strong>${heading()}</strong>${icon('x',15)}</button><span>${rows.length} ${isClips()?'条':'篇'}</span>`:'';
  $('clear').hidden=!view.query;
  $('search').placeholder=isClips()?'搜索摘录、标题或订阅源':'搜索文章、摘要或订阅源';
  $('search').setAttribute('aria-label',$('search').placeholder);
  $('sort-title').textContent=view.oldest?'最早':'最新';
  $('tabs').innerHTML=isClips()?`<span class="clip-subhead">本地回执 · ${rows.length} 条</span>`:
    [['any','全部',count],['unread','未读',unread],['read','已读',count-unread]].map(([key,label,n])=>
      `<button data-act="filter" data-key="filter-${key}" data-id="${key}" aria-pressed="${view.filter===key}">${label}<span>${n}</span></button>`).join('');
  renderSync();
}
function storyCard({item,clip},index){
  const id=item.id,key=rowId(item,clip),active=currentKey()===key,read=isRead(id);
  const source=sourceBy[item.feed];
  const label=clip?'查看摘录，'+item.title:'打开文章，'+item.title+'，'+(read?'已读':'未读');
  const date=clip?fmtDate(clip.date):stampLabel(item);
  const desc=clip?clip.text:item.description;
  const favorite=isStar(id),hero=index===0&&!clip&&!view.query.trim()&&view.shelf==='feed'&&view.filter==='any'&&!view.source;
  return `<article class="story${hero?' lead':''}${active?' selected':''}${read?' read':''}${clip?' clipping':''}" data-row="${key}">
    <button class="open" data-act="open" data-id="${key}" data-key="open-${key}" aria-label="${safe(label)}" ${active?'aria-current="true"':''}>
      ${hero?cover(item,'featured'):''}
      <span class="byline">${badge(item.feed,true)}<span class="by-name">${highlight(source.name)}</span><span class="mid-dot">·</span><time>${date}</time>${!clip&&!read?'<span class="unread-dot" title="未读"></span>':''}</span>
      <span class="teaser"><span class="text-summary"><strong class="story-title">${highlight(item.title)}</strong><span class="story-desc">${clip?'“':''}${highlight(desc)}${clip?'”':''}</span></span>${clip?'':cover(item,'thumb')}</span>
    </button>
    ${clip?`<span class="clip-kind">${clip.kind}</span>`:`<button class="save-star icon" data-act="star" data-id="${id}" data-key="star-${key}" aria-pressed="${favorite}" title="${favorite?'取消收藏':'收藏'}" aria-label="${favorite?'取消收藏':'收藏'}，${item.title}">${icon('bookmark',18)}</button>`}
  </article>`;
}
function emptyFeed(){
  const filtering=view.query.trim()||view.filter!=='any';
  const title=view.query.trim()?'没有匹配的结果':view.filter==='unread'?'这里的文章都读完了':view.filter==='read'?'还没有已读文章':isClips()?'还没有摘录':'还没有收藏';
  const text=filtering?'换个关键词，或清除当前筛选条件。':isClips()?'打开文章，点「保存摘录」并确认后，回执会出现在这里。':'点文章旁的书签，即可把它留在这里。';
  return `<div class="empty">${icon(filtering?'search':isClips()?'notes':'bookmark',32)}<h2>${title}</h2><p>${text}</p><button class="secondary" data-act="${filtering?'clear-filter':'shelf'}" data-id="feed">${filtering?'清除筛选':'浏览全部文章'}</button></div>`;
}

function renderFeed(){
  const base=matching(),rows=filtered(base);
  const scroll=feedScroll.scrollTop;
  navigation();
  feedHeader(base,rows);
  $('items').innerHTML=rows.length?rows.map(storyCard).join(''):emptyFeed();
  $('results').setAttribute('aria-label',heading()+'，'+rows.length+(isClips()?' 条':' 篇'));
  feedScroll.scrollTop=scroll;
}
function communication(item){
  const n=data.clips.filter(c=>c.article===item.id).length;
  return `<button class="secondary excerpt" data-act="excerpt" data-key="excerpt" title="选择正文后可摘录选中的文字">${icon('notes',18)}保存摘录${n?`<span class="tiny-number">${n}</span>`:''}</button>
          <button class="primary" data-act="browser" data-key="browser">${icon('external',18)}在 Browser 阅读</button>`;
}
function renderReaderActions(){
  const item=selectedArticle(),clip=selectedClip();
  if(!item){ $('reader-actions').innerHTML='';$('reader-dock').innerHTML='';return }
  const read=isRead(item.id),star=isStar(item.id),label=read?'标为未读':'标为已读';
  const actions=clip?
    `<button class="secondary" data-act="remove-clip" data-key="remove-clip">${icon('trash',18)}移除回执</button><button class="primary" data-act="origin" data-key="origin">${icon('book',18)}查看原文</button>`:
    communication(item);
  $('reader-actions').innerHTML=`
    <button class="back" data-act="back" data-key="back" aria-label="返回列表">${icon('back',22)}<span>${clip?'摘录':'列表'}</span></button>
    <div class="read-tools">
      ${!clip?`<button class="read-flag" data-act="read" data-key="read" aria-label="${label}" title="${label}">${icon(read?'unread':'read',19)}<span>${label}</span></button>
      <button class="icon" data-act="star" data-key="star-reader" aria-pressed="${star}" aria-label="${star?'取消收藏':'收藏文章'}" title="${star?'取消收藏':'收藏文章'}">${icon('bookmark',20)}</button>`:''}
      <button class="icon font-btn" data-act="fonts" data-key="fonts" aria-label="阅读外观" title="阅读外观">Aa</button>
      <button class="icon compact-config" data-act="settings" data-key="settings-reader" aria-label="演示设置" title="演示设置">${icon('settings',19)}</button>
    </div>
    <div class="desktop-ctas">${actions}</div>`;
  $('reader-dock').innerHTML=actions;
}
function adjustText(){
  document.documentElement.style.setProperty('--reader-size',sizeValues[data.font]+'px');
  document.body.classList.toggle('serif',data.serif);
}
function sourceMeta(item){
  return `<div class="article-meta">${badge(item.feed)}<div><b>${sourceBy[item.feed].name}</b><span>${sampleDate(item)} · ${item.stamp.slice(6)}</span></div></div>`;
}
function prose(item){
  return item.story.map(text=>text.startsWith('#')?`<h3>${text.slice(1)}</h3>`:`<p>${text}</p>`).join('');
}
function urlLabel(item){
  return `<span class="url">${articleURL(item).replace('.invalid/', '.invalid<wbr>/')}</span>`;
}
function articleHTML(item,external=false){
  return `<article class="paper">
    ${sourceMeta(item)}
    <h2 tabindex="-1" class="article-title">${item.title}</h2>
    <p class="standfirst">${item.description}</p>
    ${cover(item)}
    <div class="prose">${prose(item)}</div>
    <footer class="endmark"><span>${icon('rss',16)}${sourceBy[item.feed].name} · ${external?'Browser 本地阅读样例':'样例原文地址'}</span>${urlLabel(item)}</footer>
  </article>`;
}
function clipHTML(item,clip){
  return `<article class="paper clip-paper">
    <div class="receipt-title">${icon('read')} Notes 模拟回执</div>
    <h2 tabindex="-1" class="article-title">${item.title}</h2>
    ${sourceMeta(item)}
    <blockquote>${safe(clip.text)}</blockquote>
    <div class="receipt-meta"><span>保存范围</span><b>${clip.kind} · 非全文</b><span>保存时间</span><b>${fmtDate(clip.date,true)}</b><span>样例原文</span>${urlLabel(item)}</div>
    <p class="fine">这是本页模拟的保存记录，仅在此浏览器内可见。</p>
  </article>`;
}
function mainLayout(){
  const reading=mobile.matches&&view.mobile&&!!selectedArticle();
  document.body.classList.toggle('reading',reading);
  $('feed').inert=reading;
  $('reader').inert=mobile.matches&&!reading;
  $('rail').inert=railHidden.matches;
  const title=reading?selectedArticle().title:heading();
  document.title=title+' · OmniFlow RSS';
}
function renderReader(reset=true){
  const item=selectedArticle(),clip=selectedClip();
  mainLayout();
  renderReaderActions();
  if(reset){
    pageScroll.innerHTML=!item?`<div class="empty reading-empty">${icon('book',37)}<h2>${isClips()?'从列表选择一条摘录':'从列表选择一篇文章'}</h2></div>`:clip?clipHTML(item,clip):articleHTML(item);
    pageScroll.scrollTop=0;
  }
}
function renderAll(pickFirst=true){
  if(pickFirst) setSelected(filtered()[0]);
  renderFeed();renderReader(true);
}
function updateVisible(){
  renderFeed();renderReader(false);
}
function moveToFirst(){
  feedScroll.scrollTop=0;renderAll();
}
