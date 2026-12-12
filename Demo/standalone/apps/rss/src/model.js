// Only this versioned, app-specific key is used. Drafts and queries are intentionally in memory.
const storageKey = 'omniflow.rss.demo.v1';
const initial = () => ({
  v:1, read:['summary','tide','empty','steps'], stars:['valley','summary','index'], clips:[],
  browser:true, notes:true, font:1, serif:false, extra:false, stale:[], updated:{}, simulate:true
});
const uniqueKnown = (array,known) => [...new Set((Array.isArray(array)?array:[]).filter(x => typeof x === 'string' && Object.hasOwn(known,x)))];
const isDate = x => Number.isSafeInteger(x)&&x>0&&x<8640000000000000;
const validClip = clip => clip && typeof clip.id==='string' && /^[a-z0-9-]{1,45}$/.test(clip.id) &&
  Object.hasOwn(articleBy,clip.article) && typeof clip.text==='string' && !!clip.text.trim() &&
  clip.text.length<=600 && isDate(clip.date) && ['摘要','正文选段','自选摘录'].includes(clip.kind);
let storageOK=true, corrupt=false;
function hydrate(){
  let raw;
  try { raw=localStorage.getItem(storageKey) }
  catch { storageOK=false; return initial() }
  if(!raw) return initial();
  try{
    const value=JSON.parse(raw), base=initial();
    if(!value||value.v!==1) throw Error('version');
    for(const k of ['browser','notes','extra','serif','simulate']) if(typeof value[k]==='boolean') base[k]=value[k];
    if([0,1,2,3].includes(value.font)) base.font=value.font;
    base.read=uniqueKnown(value.read,articleBy);
    base.stars=uniqueKnown(value.stars,articleBy);
    base.stale=uniqueKnown(value.stale,sourceBy);
    if(Array.isArray(value.clips)) base.clips=value.clips.filter(validClip).filter(c=>base.extra||!articleBy[c.article].extra);
    for(const {id} of sources) if(isDate(value.updated?.[id])) base.updated[id]=value.updated[id];
    return base;
  } catch {corrupt=true;return initial()}
}
function persist(){
  try {localStorage.setItem(storageKey,JSON.stringify(data)); storageOK=true; corrupt=false}
  catch {storageOK=false}
  const notice=document.getElementById('storage-warning');
  notice.hidden=storageOK&&!corrupt;
  notice.textContent=storageOK?'旧样例记录无法读取，已载入初始数据。':'本地存储不可用，改动仅在当前页面有效。';
}
let data=hydrate();
const drafts=new Map();
const cleanView=()=>({shelf:'feed',source:'',filter:'any',query:'',oldest:false,selected:'',activeClip:'',mobile:false});
let view=cleanView();
const mobile=matchMedia('(max-width: 839px)');
const railHidden=matchMedia('(max-width: 1129px)');
const visibleArticles=()=>articles.filter(item=>!item.extra||data.extra);
const isRead = id=>data.read.includes(id);
const isStar = id=>data.stars.includes(id);
const toggle = (arr,id) => arr.includes(id)?arr.filter(x=>x!==id):[...arr,id];
const folded = text => text.normalize('NFKC').toLocaleLowerCase('zh-CN');
const terms = () => folded(view.query.trim()).split(/\s+/).filter(Boolean);
const selectedArticle = () => articleBy[view.selected];
const selectedClip = () => data.clips.find(c=>c.id===view.activeClip);
const bySource = id => visibleArticles().filter(a=>a.feed===id);
const unreadCount = arr => arr.filter(a=>!isRead(a.id)).length;
const isClips = () => view.shelf==='clips';
const heading = () => view.source?sourceBy[view.source].name:({feed:'全部文章',stars:'我的收藏',clips:'我的摘录'})[view.shelf];
const matchFields = item => [item.title,item.description,sourceBy[item.feed].name];
function matching(){
  const keys=terms();
  const rows=(isClips()?data.clips.map(clip=>({item:articleBy[clip.article],clip})):
    visibleArticles().filter(a=>view.shelf!=='stars'||isStar(a.id)).map(item=>({item})));
  return rows.filter(({item,clip})=>{
    if (view.source && item.feed!==view.source) return false;
    const haystack=folded([...matchFields(item),clip?.text||''].join(' '));
    return keys.every(term=>haystack.includes(term));
  }).sort((a,b)=>(view.oldest?-1:1)*(a.clip?b.clip.date-a.clip.date:b.item.stamp.localeCompare(a.item.stamp)));
}
function filtered(rows=matching()){
  return rows.filter(({item})=>isClips()||view.filter==='any'||(view.filter==='read')===isRead(item.id));
}
function setSelected(row){
  view.selected=row?.item.id||'';
  view.activeClip=row?.clip?.id||'';
}
function fmtDate(time,showSeconds=false){
  if(!time) return '初始样例 12/12 10:24';
  const d=new Date(time);
  const two=v=>String(v).padStart(2,'0');
  return `${two(d.getMonth()+1)}/${two(d.getDate())} ${two(d.getHours())}:${two(d.getMinutes())}${showSeconds?':'+two(d.getSeconds()):''}`;
}
function refreshInfo(source=view.source){
  const ids=source?[source]:sources.map(s=>s.id);
  const stale=ids.filter(id=>data.stale.includes(id));
  const time=Math.min(...ids.map(id=>data.updated[id]||0));
  return {ids,stale,time};
}
const rowId = (item,clip) => clip?.id||item.id;
const currentKey = () => view.activeClip||view.selected;
const sizeLabels=['小','标准','大','特大'];
const sizeValues=[15,17,19,22];
const canSelect=id=>typeof id==='string'&&Object.hasOwn(articleBy,id)&&(!articleBy[id].extra||data.extra);
function safe(value){
  return String(value).replace(/[&<>"']/g,ch=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[ch]));
}
function highlight(text) {
  const segments=terms().filter(x=>x.length>0).map(x=>x.replace(/[.*+?^${}()|[\]\\]/g,'\\$&'));
  if(!segments.length) return safe(text);
  const pattern = new RegExp('('+segments.join('|')+')','igu');
  return String(text).split(pattern).map((part,i)=>i%2===1?'<mark>'+safe(part)+'</mark>':safe(part)).join('');
}
function excerptKind(item,text){
  if(item.description===text) return '摘要';
  return item.story.some(p=>p.includes(text))?'正文选段':'自选摘录';
}
