// Only identifiers, layout settings and synthetic switches are persisted.
// No provider content or application data is copied into the saved layout.
const HomeModel = (() => {
  const KEY = 'omniflow.home.sandbox.v1';
  const DRAFT_KEY = KEY + '.draft';
  const APPS = Object.freeze({
    search:  {name:'Search', title:'搜索', icon:'search', note:'统一搜索与入口选择'},
    browser: {name:'Browser', title:'浏览器', icon:'globe', note:'网页浏览与阅读'},
    notes:   {name:'Notes', title:'笔记', icon:'note', note:'文件笔记与摘录'},
    todo:    {name:'Todo', title:'待办', icon:'checkBox', note:'任务清单与提醒'},
    rss:     {name:'RSS', title:'订阅', icon:'rss', note:'订阅文章与阅读'},
    media:   {name:'Media', title:'媒体', icon:'music', note:'播放队列与离线任务'},
    ai:      {name:'AI', title:'整理', icon:'spark', note:'选材与整理'},
    actions: {name:'Actions', title:'动作', icon:'bolt', note:'动作预览与确认'}
  });
  const PROVIDERS = ['todo','rss','notes','media'];
  const WIDGETS = Object.freeze({
    clock:    {name:'山水时钟', icon:'clock', provider:null, size:'wide', desc:'模拟时钟与壁纸'},
    todo:     {name:'今日待办', icon:'checkBox', provider:'todo', size:'auto', desc:'今天的完成进度与剩余数量'},
    rss:      {name:'订阅速览', icon:'rss', provider:'rss', size:'auto', desc:'最新文章的标题、来源与摘要'},
    notes:    {name:'最近笔记', icon:'note', provider:'notes', size:'auto', desc:'一则公开的笔记摘要'},
    media:    {name:'收听进度', icon:'headphones', provider:'media', size:'auto', desc:'音频标题与上次收听位置'},
    week:     {name:'本周完成', icon:'chart', provider:'todo', size:'auto', desc:'一周的任务完成趋势'},
    download: {name:'离线队列', icon:'download', provider:'media', size:'auto', desc:'离线任务的数量与进度'}
  });
  const SCENES = ['mist','sunset','night'];
  const THEMES = ['light','dark','auto'];
  const defined = (o,k) => typeof k === 'string' && Object.prototype.hasOwnProperty.call(o,k);
  const clone = value => JSON.parse(JSON.stringify(value));
  const equal = (a,b) => JSON.stringify(a) === JSON.stringify(b);
  const item = id => ({id, size:WIDGETS[id].size});
  const defaults = () => ({
    columns:4, scene:'mist', dock:['search','browser','notes','todo'],
    pages:[
      {id:1, name:'日常', items:['clock','todo','rss','notes','media'].map(item)},
      {id:2, name:'阅读', items:[{id:'rss',size:'wide'},item('notes'),item('download')]}
    ]
  });
  const fresh = () => ({
    version:1, saved:defaults(), previous:null, current:1,
    providers:Object.fromEntries(PROVIDERS.map(p=>[p,true])), theme:'light'
  });
  const pageFor = (layout,id) => layout.pages.find(p=>p.id === id) || layout.pages[0];
  const unique = arr => new Set(arr).size === arr.length;
  function cleanName(value) {
    if (typeof value !== 'string') return '';
    return Array.from(value.replace(/[\u0000-\u001f\u007f\u200b-\u200f\u202a-\u202e\u2066-\u2069]/gu,'').trim()).slice(0,8).join('');
  }
  // Reconstruct from known fields only. Never pass through arbitrary objects.
  function validLayout(raw) {
    if (!raw || ![3,4,5,6].includes(raw.columns) || !SCENES.includes(raw.scene)
      || !Array.isArray(raw.dock) || raw.dock.length > 4 || !unique(raw.dock)
      || !raw.dock.every(key=>defined(APPS,key)) || !Array.isArray(raw.pages)
      || !raw.pages.length || raw.pages.length > 5) return null;
    const pages=[];
    for (const page of raw.pages) {
      if (!page || !Number.isSafeInteger(page.id) || page.id < 1 || page.id > 5
        || !page.name || cleanName(page.name) !== page.name || !Array.isArray(page.items)
        || page.items.length > Object.keys(WIDGETS).length) return null;
      const items=[];
      for (const entry of page.items) {
        if (!entry || !defined(WIDGETS,entry.id) || !['wide','auto'].includes(entry.size)) return null;
        items.push({id:entry.id,size:entry.size});
      }
      if (!unique(items.map(entry=>entry.id))) return null;
      pages.push({id:page.id,name:page.name,items});
    }
    if (!unique(pages.map(p=>p.id)) || !unique(pages.map(p=>p.name))) return null;
    return {columns:raw.columns,scene:raw.scene,dock:[...raw.dock],pages};
  }
  function readRecord(raw) {
    const saved = raw?.version === 1 && validLayout(raw.saved);
    if (!saved || !raw.providers || !PROVIDERS.every(p=>typeof raw.providers[p]==='boolean')) return null;
    return {
      version:1, saved, previous:validLayout(raw.previous),
      current:pageFor(saved,raw.current).id,
      providers:Object.fromEntries(PROVIDERS.map(p=>[p,raw.providers[p]])),
      theme:THEMES.includes(raw.theme)?raw.theme:'light'
    };
  }
  function commit(state,layout,current) {
    const clean = validLayout(layout);
    if (!clean) throw new Error('Invalid Home layout');
    if (!equal(clean,state.saved)) {
      state.previous=state.saved;
      state.saved=clean;
    }
    state.current=pageFor(state.saved,current).id;
  }
  function restore(state) {
    if (!state.previous) return false;
    commit(state,state.previous,state.current);
    return true;
  }
  function shift(array,from,delta) {
    const at = from+delta;
    if (from<0 || from>=array.length || at<0 || at>=array.length) return false;
    [array[from],array[at]]=[array[at],array[from]];
    return true;
  }
  function moveTo(layout,from,to,id) {
    const target=layout.pages.find(p=>p.id===to), source=layout.pages.find(p=>p.id===from);
    if (!source || !target || target.items.some(i=>i.id===id)) return false;
    const index=source.items.findIndex(entry=>entry.id===id);
    if (index<0) return false;
    target.items.push(...source.items.splice(index,1));
    return true;
  }
  // Cards that share a row divide the available grid cells. A lone card
  // expands to the full row, so hiding another card never leaves a hole.
  function arrange(items,columns) {
    const capacity=columns===3?1:columns===6?3:2;
    const slots=[];
    let row=[];
    const flush=()=>{
      row.forEach((entry,index)=>slots.push({...entry,
        span:Math.floor(columns/row.length) + (index<columns%row.length?1:0)
      }));
      row=[];
    };
    for (const entry of items) {
      if (entry.size==='wide') {flush();slots.push({...entry,span:columns});}
      else {row.push(entry); if(row.length===capacity)flush();}
    }
    flush();
    return slots;
  }
  return {KEY,DRAFT_KEY,APPS,PROVIDERS,WIDGETS,SCENES,THEMES,clone,equal,item,defaults,fresh,
    validLayout,readRecord,commit,restore,pageFor,cleanName,shift,moveTo,arrange};
})();
