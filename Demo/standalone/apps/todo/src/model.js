// Domain model. Date-only values always use the browser's local calendar.
const KEY = 'omniflow.todo.demo.v1';
const palette = {green:'青绿',orange:'琥珀',blue:'海蓝',purple:'紫罗兰',rose:'玫瑰',gray:'岩灰'};
const DEFAULT_LIST = 'inbox';
const uid = () => Date.now().toString(36) + '-' + Math.random().toString(36).slice(2,11);
const pad = n => String(n).padStart(2,'0');
function day(offset=0) {
  const d = new Date();
  d.setHours(12,0,0,0);
  d.setDate(d.getDate()+offset);
  return `${d.getFullYear()}-${pad(d.getMonth()+1)}-${pad(d.getDate())}`;
}
const validDay = date => {
  if (date === '') return true;
  if (typeof date!=='string' || !/^\d{4}-\d{2}-\d{2}$/.test(date) || date < '1900-01-01') return false;
  const d = new Date(date+'T12:00:00Z');
  return !Number.isNaN(+d) && d.toISOString().slice(0,10)===date;
};
function niceDate(date,relative=true) {
  if (!date) return '未设日期';
  if (relative && date===day()) return '今天';
  if (relative && date===day(1)) return '明天';
  if (relative && date===day(-1)) return '昨天';
  const [y,m,d] = date.split('-');
  return (y!==day().slice(0,4) ? y+'年' : '') + (+m)+'月'+(+d)+'日';
}
function stamp(ms){
  const d = new Date(ms);
  return `${d.getFullYear()}-${pad(d.getMonth()+1)}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}`;
}
const step = (text,done=false) => ({id:uid(),text,done});
function task(data) {
  return {id:uid(),title:'',notes:'',list:DEFAULT_LIST,date:day(),star:false,
          steps:[],created:Date.now(),completed:null,done:false,auto:[],...data};
}
function initialState(){
  const lists = [
    {id:'work',name:'工作',color:'green'},
    {id:'life',name:'生活',color:'orange'},
    {id:'study',name:'学习',color:'purple'},
    {id:DEFAULT_LIST,name:'收件箱',color:'blue'}
  ];
  const t=Date.now();
  const tasks = [
    task({title:'整理本周阅读笔记',list:'study',star:true,notes:'挑三条值得回看的摘录，写进周末读书会的分享卡片。',
      steps:[step('整理标记过的段落',true),step('提炼三个观点'),step('做一张分享卡片')]}),
    task({title:'确认新一期的插画稿',list:'work',notes:'核对封面配色和页边距，再给出修改意见。'}),
    task({title:'补齐周末露营用品',list:'life',
      steps:[step('检查帐篷和地垫'),step('准备饮用水'),step('打包防晒用品'),step('带上充电宝')]}),
    task({title:'傍晚去公园散步',list:'life'}),
    task({title:'给窗台的薄荷浇水',list:'life',done:true,completed:t-1000}),
    task({title:'发送项目周报',list:'work',done:true,completed:t-2000}),
    task({title:'预约下周的方案评审',list:'work',date:day(1)}),
    task({title:'挑选两张旅行照片',list:DEFAULT_LIST,date:day(2)}),
    task({title:'列出下个月的书单',list:'study',date:''})
  ];
  tasks.forEach((a,i)=>{a.created=t-(i+1)*60000;});
  return {version:1,lists,tasks,receipts:[],order:'star'};
}
// Demo proposals are synthetic constants. No URL payloads or cross-app APIs are consumed.
const proposals = [
  {id:'ai-reading',app:'AI',title:'整理读书会讨论提纲',text:'把书摘分成三个主题，每个主题准备一个讨论问题。',list:'study',offset:0},
  {id:'act-photo',app:'Actions',title:'跟进摄影展的预约时间',text:'从收藏的摄影展介绍中建立跟进任务，确认周末入场时段。',list:'life',offset:1}
];
const plain = (s,n) => typeof s==='string' && s.length<=n;
const named = (s,n) => plain(s,n) && !!s.trim();
const validId = s => named(s,80) && /^[-a-z0-9]+$/.test(s);
const unique = a => Array.isArray(a) && a.every(o=>o && validId(o.id)) && new Set(a.map(o=>o.id)).size===a.length;
const isTime = v => Number.isSafeInteger(v) && Math.abs(v)<8.64e15;
const isBool = b => typeof b==='boolean';
function validData(d){
  if (!d || d.version!==1 || !unique(d.lists) || !unique(d.tasks) || !unique(d.receipts)) return false;
  const lists = new Set(d.lists.map(l=>l.id));
  return Object.hasOwn(orders,d.order) && lists.has(DEFAULT_LIST) &&
    d.lists.every(l=>named(l.name,18) && Object.hasOwn(palette,l.color)) &&
    d.tasks.every(t=>lists.has(t.list) && validDay(t.date) && named(t.title,100) && plain(t.notes,600) &&
      isTime(t.created) && isBool(t.done) && isBool(t.star) && (t.done ? isTime(t.completed) : t.completed===null) &&
      unique(t.steps) && t.steps.every(s=>named(s.text,100) && isBool(s.done)) &&
      Array.isArray(t.auto) && t.auto.every(validId)) &&
    d.receipts.every(r=>validId(r.taskId) && ['AI','Actions'].includes(r.app) && named(r.text,600) &&
      named(r.original,100) && named(r.title,100) && validDay(r.date) && named(r.listName,18) && isTime(r.time));
}
const orders = {star:'星标优先',date:'日期优先',recent:'最新创建'};
let storageMode='local', rawState=null;
function readData(){
  try { rawState=localStorage.getItem(KEY); }
  catch { storageMode='session'; }
  if (rawState!==null) {
    try {
      const obj=JSON.parse(rawState);
      if (validData(obj)) return obj;
    } catch { /* Preserve unreadable data in place. */ }
    storageMode='invalid';
  }
  return initialState();
}
function save(){
  if(storageMode!=='local') return;
  try {
    if(localStorage.getItem(KEY)!==rawState){storageMode='conflict';return;}
    const data=JSON.stringify(state);
    localStorage.setItem(KEY,data);
    rawState=data;
  } catch {storageMode='session';}
}
let state=readData();
if (rawState===null) save();
const getList = id => state.lists.find(l=>l.id===id);
const getTask = id => state.tasks.find(t=>t.id===id);
const received = id => state.receipts.find(r=>r.id===id);
const origin = taskId => state.receipts.find(r=>r.taskId===taskId);
const pending = () => proposals.filter(p=>!received(p.id));
function forView(view) {
  return state.tasks.filter(t=>{
    if(view==='all') return true;
    if(view==='today') return t.date===day();
    if(view==='done') return t.done;
    return t.list===view;
  });
}
function compareTasks(a,b) {
  if(a.done && b.done) return b.completed-a.completed;
  if(state.order==='star' && a.star!==b.star) return Number(b.star)-Number(a.star);
  if(state.order==='date' && a.date!==b.date) return (a.date||'z').localeCompare(b.date||'z');
  return b.created-a.created;
}
// Remember only the child tasks completed by the parent, including across reloads.
function setDone(t,done){
  if(t.done===done) return;
  t.done=done;
  t.completed=done?Date.now():null;
  if(done) {
    t.auto=t.steps.filter(s=>!s.done).map(s=>s.id);
    t.steps.forEach(s=>{s.done=true;});
  } else {
    t.steps.forEach(s=>{if(t.auto.includes(s.id)) s.done=false;});
    t.auto=[];
  }
}
function flipStep(t,id) {
  const s=t.steps.find(item=>item.id===id);
  if(!s) return;
  s.done=!s.done;
  if(!s.done && t.done) { t.done=false;t.completed=null;t.auto=[]; }
}
function acceptSource(draft,t){
  if (received(draft.id)) return false;
  state.receipts.unshift({id:draft.id,app:draft.app,original:draft.title,text:draft.text,
    taskId:t.id,time:Date.now(),title:t.title,date:t.date,listName:getList(t.list).name});
  state.tasks.unshift(t);
  return true;
}
