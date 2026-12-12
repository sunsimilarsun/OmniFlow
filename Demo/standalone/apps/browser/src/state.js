/* All navigation state is private to this fixture. No Web History API or
 * browser account APIs are used. Only known articles and local terms persist. */
const KEY='omniflow.browser.fixture.v2.clip';
const LIMIT={tabs:12,stack:32,history:64,receipts:24,excerpt:120,term:64};
const ids=new Map(articles.map(a=>[a.id,a]));
const categories=['全部','徒步','观察','旅行'];
const article=id=>ids.get(id);
const url=id=>'shanyu.example/'+id;
const sentences=a=>a.body.flatMap(([, ...ps])=>ps.flatMap(parts));
function parts(p){return p.match(/[^。！？]+[。！？]*[”]?/gu)||[p]}
const safeText=t=>typeof t==='string'?t.trim().slice(0,LIMIT.term):'';
const array=a=>Array.isArray(a)?a:[];
const clamp=(n,lo,hi,d=lo)=>Number.isSafeInteger(n)?Math.max(lo,Math.min(n,hi)):d;
const looksLikeAddress=t=>/[:\\\/.@?%#]|[\u0000-\u001f]|。(?=\w)|\u200b/u.test(t);
function interpret(raw){
  const q=safeText(raw);
  if(!q)return {id:'home'};
  const addr=q.toLowerCase().replace(/^https:\/\//,'').replace(/\/$/,'');
  if(addr==='shanyu.example')return {id:'list',term:'全部'};
  const a=articles.find(it=>addr===url(it.id));
  if(a)return {id:a.id};
  if(looksLikeAddress(q))return {id:'blocked'};
  return {id:'search',term:q};
}
function matches(q){
  const keys=q.toLocaleLowerCase().split(/\s+/).filter(Boolean);
  return articles.filter(a=>keys.every(key=>([a.title,a.author,a.tags,a.section,...a.body.flat()].join(' ')).toLocaleLowerCase().includes(key)))
}
function localStep(incoming){
  const a=article(incoming?.id);
  const x={id:a?.id||'home',y:clamp(incoming?.y,0,50000)};
  if(a){
    x.reader=incoming.reader===true;
    x.ry=clamp(incoming.ry,0,50000);
    x.choice=clamp(incoming.choice,-1,sentences(a).length-1);
    const t=incoming.custom;
    if(!clipIssue(t,a))x.custom=t;
    else if(t!==undefined)x.choice=-1;
  }else if(incoming?.id==='list'){
    x.id='list';x.term=categories.includes(incoming.term)?incoming.term:categories[0];
  }else if(incoming?.id==='search'){
    const q=safeText(incoming.term);
    if(q&&!looksLikeAddress(q)){x.id='search';x.term=q}
  }
  return x
}
// Native text selections can have line breaks between blocks. Keep the
// original bytes in the file and omit layout breaks only for source matching.
const inlineText=text=>text.replace(/[\n\r]/gu,'');
function clipIssue(text,a){
  if(!a||typeof text!=='string'||!text.trim())return '请先点按一句话，或划选一段正文。';
  if(ClipFile.size(text)>ClipFile.maxText)return '摘录超过 4000 个字符，请缩小选区。';
  const fragment=inlineText(text),source=a.body.flat().join('');
  if(!fragment||!source.includes(fragment))return '请只选择本篇文章里的连续正文。';
  if(fragment===source)return '不能导出整篇文章，请只选取需要的段落。';
  return ''
}
function isExcerpt(text,a){
  return !clipIssue(text,a)&&ClipFile.size(text)<=LIMIT.excerpt
}
function newTab(id='home'){
  const route=[localStep({id:'home'})];
  if(article(id))route.push(localStep({id}));
  return {route,at:route.length-1}
}
function fresh(){
  return {tabs:[newTab('lake'),newTab('reeds')],active:0,marks:['coast'],history:[{id:'lake',at:Date.now()}],
    receipts:[],notes:true,theme:'cream',size:19,font:'serif'}
}
function loadState(data){
  if(!Array.isArray(data?.tabs)||!data.tabs.length)return fresh();
  const tabs=data.tabs.slice(0,LIMIT.tabs).map(t=>{
    const route=array(t?.route).slice(0,LIMIT.stack).map(localStep);
    return route.length?{route,at:clamp(t.at,0,route.length-1)}:newTab()
  });
  const validTime=t=>Number.isSafeInteger(t)&&t>0&&t<=8640000000000000;
  const seen=new Set();
  const history=array(data.history).filter(h=>{
    if(!article(h?.id)||seen.has(h.id)||!validTime(h.at))return false;
    seen.add(h.id);return true
  }).slice(0,LIMIT.history).map(({id,at})=>({id,at}));
  const receipts=array(data.receipts).filter(h=>isExcerpt(h?.text,article(h?.id))&&validTime(h.at)).slice(0,LIMIT.receipts)
      .map(({id,text,at,simulated})=>({id,text,at,simulated:simulated!==false}));
  return {tabs,active:clamp(data.active,0,tabs.length-1),marks:[...new Set(array(data.marks).filter(id=>article(id)))],
    history,receipts,notes:data.notes!==false,theme:['cream','white','ink'].includes(data.theme)?data.theme:'cream',
    size:clamp(data.size,16,26,19),font:data.font==='sans'?'sans':'serif'}
}
const $=id=>document.getElementById(id);
let memory=false;
function storageWarning(msg){
  $('notice').hidden=false;
  $('notice').textContent=msg
}
function readState(){
  let source;
  try {source=localStorage.getItem(KEY)}
  catch {memory=true;storageWarning('本地存储不可用，本次浏览只在当前页面保留。');return fresh()}
  // Some file:// contexts return an empty local store immediately after a
  // reload. Only this tab's one-use snapshot may fill that exact gap.
  if(location.protocol==='file:'){
    try{
      const reloading=performance.getEntriesByType('navigation')[0]?.type==='reload';
      if(source===null&&reloading)source=sessionStorage.getItem(KEY);
      sessionStorage.removeItem(KEY)
    }catch{/* A blocked session store never turns off normal local saving. */}
  }
  if(!source)return fresh();
  try{return loadState(JSON.parse(source))}
  catch {storageWarning('本地记录格式有误，已恢复初始示例。');return fresh()}
}
const state=readState();
function store(leaving=false){
  if(memory)return;
  const encoded=JSON.stringify(state);
  try {localStorage.setItem(KEY,encoded)}
  catch {memory=true;storageWarning('本地存储不可用，新的更改只在当前页面保留。');return}
  if(leaving&&location.protocol==='file:'){
    try{sessionStorage.setItem(KEY,encoded)}catch{/* Optional same-tab fallback. */}
  }
}
const tab=()=>state.tabs[state.active];
const step=(t=tab())=>t.route[t.at];
const activeArticle=()=>article(step().id);
const titleOf=s=>article(s.id)?.title||({home:'起始页',list:s.term==='全部'?'全部文章':s.term+'文章',search:'搜索「'+s.term+'」'})[s.id]||'起始页';
const addressOf=s=>article(s.id)?url(s.id):s.id==='list'?'shanyu.example':s.id==='search'?s.term:'';
const excerpt=()=>step().custom||sentences(activeArticle())[step().choice]||'';
function record(id){
  if(!article(id))return;
  state.history=[{id,at:Date.now()},...state.history.filter(x=>x.id!==id)].slice(0,LIMIT.history)
}
function savePosition(){
  step()[step().reader?'ry':'y']=Math.round($('view').scrollTop)
}
function travel(dest,{newOne=false,reader=false,custom=''}={}){
  if(newOne&&state.tabs.length>=LIMIT.tabs){tellLimit();return}
  savePosition();
  if(newOne){state.tabs.push(newTab());state.active=state.tabs.length-1}
  const t=tab();
  const next=localStep({...dest,reader,...(custom?{custom}:{})});
  const last=step(t);
  if(last.id===next.id&&last.term===next.term)t.route[t.at]=next;
  else{
    t.route=t.route.slice(0,t.at+1);
    t.route.push(next);
    if(t.route.length>LIMIT.stack)t.route.shift();
    t.at=t.route.length-1
  }
  record(next.id);
  closeSheet(false);
  render(true)
}
function historyMove(by){
  const t=tab();
  if(t.at+by<0||t.at+by>=t.route.length)return;
  savePosition();t.at+=by;record(step().id);render(true)
}
function toggleReading(){
  const a=activeArticle();if(!a)return;
  savePosition();
  const main=$('view'),pos=main.getBoundingClientRect().top;
  const anchor=[...main.querySelectorAll('[data-paragraph]')].find(p=>p.getBoundingClientRect().bottom>pos+45);
  const delta=anchor?anchor.getBoundingClientRect().top-pos:0;
  const hold=anchor&&main.scrollTop>120&&delta<105;
  step().reader=!step().reader;
  render(true);
  if(hold){
    const el=main.querySelector('[data-paragraph="'+anchor.dataset.paragraph+'"]');
    if(el)main.scrollTop+=el.getBoundingClientRect().top-pos-delta;
  }
}
function chooseTab(i){
  if(!state.tabs[i])return;
  savePosition(); const changed=state.active!==i;state.active=i;
  if(changed)record(step().id);
  closeSheet(false);render(true)
}
let closed;
function closeTab(i){
  if(!state.tabs[i])return;
  savePosition();
  const wasSheet=$('sheet').open&&sheetName==='tabs';
  const item=state.tabs.splice(i,1)[0];
  closed={item,index:i,blank:null};
  if(!state.tabs.length){closed.blank=newTab();state.tabs.push(closed.blank)}
  if(i<state.active)state.active--;
  state.active=Math.min(state.tabs.length-1,state.active);
  render(!wasSheet);
  if(wasSheet)showSheet('tabs');
  else toast('已关闭标签页','撤销','undo')
}
function undoTab(){
  if(!closed||state.tabs.length>=LIMIT.tabs)return;
  savePosition();
  if(state.tabs.length===1&&state.tabs[0]===closed.blank&&step().id==='home'&&tab().route.length===1)state.tabs.pop();
  const i=Math.min(closed.index,state.tabs.length);
  state.tabs.splice(i,0,closed.item);state.active=i;closed=null;
  clearToast();closeSheet(false);render(true)
}
function toggleMark(id){
  if(!article(id))return;
  const had=state.marks.includes(id);
  state.marks=had?state.marks.filter(x=>x!==id):[id,...state.marks];
  store();syncMarks();
  if(!$('sheet').open)toast(had?'已移除书签':'已加入书签','查看书签','marks')
}
