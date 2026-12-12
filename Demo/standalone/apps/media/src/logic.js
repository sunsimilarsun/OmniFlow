/* Pure state transitions, shared by the demo and the offline test suite. */
const MediaModel = (() => {
  'use strict';
  const catalog = [
    {id:'valley', title:'山谷晨雾', kind:'音频', by:'青屿电台', length:768},
    {id:'reading',title:'阅读工作流', kind:'视频', by:'纸上工作室', length:504},
    {id:'tide',   title:'潮汐来信', kind:'音频', by:'海岸声场', length:1456},
    {id:'city',   title:'城市慢行', kind:'视频', by:'街角映像', length:376},
    {id:'orbit',  title:'OmniFlow 介绍', kind:'音频', by:'OmniFlow', length:193},
    {id:'snow',   title:'雪岭之上', kind:'视频', by:'远行手记', length:641}
  ];
  const ids = catalog.map(x=>x.id);
  const byId = Object.fromEntries(catalog.map(item=>[item.id,item]));
  const isId = id=>typeof id==='string' && ids.includes(id);
  const modes = ['顺序播放','列表循环','单曲循环'];
  const rates = [.5,.75,1,1.25,1.5,2];
  const views = ['library','queue','offline'];
  const statuses = ['running','paused','failed','canceled','done'];
  const storageKey = 'omniflow.media.demo.v1';
  const finite = n=>typeof n==='number' && Number.isFinite(n);
  function clamp(n,max){return Math.min(max,Math.max(0,finite(n)?n:0))}
  function timer(n) {
    n=Math.max(0,Math.floor(n||0));
    const two=n=>String(n).padStart(2,'0');
    return two(Math.floor(n/60))+':'+two(n%60)
  }
  function fresh(){
    return {version:1,view:'library',current:'valley',queue:['valley','reading','tide'],
      positions:{valley:222},playing:false,rate:1,mode:'顺序播放',tasks:[]}
  }
  function load(raw) {
    if(!raw || raw.version!==1 || !isId(raw.current) || !Array.isArray(raw.queue))return fresh();
    const s=fresh();
    s.current=raw.current;
    s.queue=[...new Set(raw.queue.filter(isId))];
    if(!s.queue.includes(s.current) && s.queue.length)s.current=s.queue[0];
    if(rates.includes(raw.rate))s.rate=raw.rate;
    if(modes.includes(raw.mode))s.mode=raw.mode;
    if(views.includes(raw.view))s.view=raw.view;
    s.positions={};
    for(const id of ids)s.positions[id]=clamp(raw.positions?.[id],byId[id].length);
    for(const t of Array.isArray(raw.tasks)?raw.tasks:[]){
      if(!t || !isId(t.id) || !statuses.includes(t.status) || s.tasks.some(i=>i.id===t.id))continue;
      let progress=clamp(t.progress,100);
      if(t.status==='done')progress=100;
      if(t.status==='failed')progress=40;
      if(t.status==='canceled')progress=0;
      const status=progress===100?'done':t.status;
      s.tasks.push({id:t.id,status,progress,interrupt:!!t.interrupt && progress<40 && ['running','paused'].includes(status)})
    }
    // A restored player always waits for an explicit play action.
    return s
  }
  const position=s=>s.positions[s.current]||0;
  const track=s=>byId[s.current];
  function seek(s,n){
    s.positions[s.current]=clamp(n,track(s).length)
  }
  function enqueue(s,id){
    if(!isId(id)||s.queue.includes(id))return false;
    if(!s.queue.length && s.current!==id){s.current=id;s.playing=false}
    s.queue.push(id);return true
  }
  function choose(s,id,play=true,reset=false){
    if(!isId(id))return;
    enqueue(s,id);s.current=id;
    if(reset || (play&&position(s)>=track(s).length))seek(s,0);
    s.playing=play
  }
  function toggle(s){
    if(s.playing)s.playing=false;else choose(s,s.current)
  }
  function neighbor(s,delta){
    const i=s.queue.indexOf(s.current);
    if(i<0 || s.queue.length<2)return null;
    const j=i+delta;
    if(s.mode==='列表循环')return s.queue[(j+s.queue.length)%s.queue.length];
    return s.queue[j]||null
  }
  function skip(s,delta){
    const id=neighbor(s,delta);
    if(!id)return false;
    choose(s,id,s.playing,true);return true
  }
  function move(s,id,delta){
    const i=s.queue.indexOf(id),j=i+delta;
    if(i<0||j<0||j>=s.queue.length||!Number.isInteger(j))return false;
    s.queue.splice(i,1);s.queue.splice(j,0,id);return true
  }
  function next(s,id){
    if(!isId(id)||s.current===id)return false;
    if(!s.queue.length)enqueue(s,s.current);
    s.queue=s.queue.filter(x=>x!==id);
    s.queue.splice(s.queue.indexOf(s.current)+1,0,id);return true
  }
  function remove(s,id){
    const i=s.queue.indexOf(id);
    if(i<0)return null;
    const removed={id,index:i,wasCurrent:s.current===id,wasPlaying:s.playing};
    s.queue.splice(i,1);
    if(!s.queue.length)s.playing=false;
    else if(removed.wasCurrent)choose(s,s.queue[i]||s.queue.at(-1),s.playing);
    return removed
  }
  function undo(s,removal){
    if(!removal||!isId(removal.id)||s.queue.includes(removal.id))return;
    s.queue.splice(removal.index,0,removal.id);
    if(removal.wasCurrent)choose(s,removal.id,removal.wasPlaying)
  }
  function advance(s,seconds) {
    if(!s.playing || !finite(seconds) || seconds<=0)return;
    const end=track(s).length;
    const time=position(s)+seconds*s.rate;
    if(time<end){seek(s,time);return}
    seek(s,end);
    if(s.mode==='单曲循环'||(s.mode==='列表循环'&&s.queue.length===1)){
      seek(s,time%end)
    }else if(skip(s,1)){
      seek(s,time-end)
    }else{
      s.playing=false
    }
  }
  const task=(s,id)=>s.tasks.find(t=>t.id===id);
  function createTask(s,id,interrupt=false){
    if(!isId(id)||task(s,id))return false;
    s.tasks.unshift({id,status:'running',progress:0,interrupt:!!interrupt});
    return true
  }
  function taskAction(s,id,action){
    const t=task(s,id);
    if(!t)return false;
    if(action==='pause' && t.status==='running')t.status='paused';
    else if(action==='resume' && t.status==='paused')t.status='running';
    else if(action==='retry' && t.status==='failed'){
      t.status='running';t.interrupt=false
    }else if(action==='cancel' && ['running','paused','failed'].includes(t.status)){
      t.status='canceled';t.progress=0;t.interrupt=false
    }else if(action==='restart' && t.status==='canceled'){
      t.status='running';t.interrupt=false
    }else if(action==='delete' && ['done','canceled'].includes(t.status)){
      s.tasks=s.tasks.filter(t=>t.id!==id)
    }else return false;
    return true
  }
  function tickTasks(s,seconds) {
    const changed=[];
    if(!finite(seconds)||seconds<=0)return changed;
    for(const t of s.tasks){
      if(t.status!=='running')continue;
      // Ten seconds of visible demo time. No transfer, timer or worker outside this page.
      t.progress=Math.min(100,t.progress+seconds*10);
      if(t.interrupt&&t.progress>=40){
        t.interrupt=false;t.progress=40;t.status='failed';changed.push(t)
      }else if(t.progress>=100){
        t.status='done';changed.push(t)
      }
    }
    return changed
  }
  return {catalog,byId,ids,isId,modes,rates,views,storageKey,timer,fresh,load,track,position,seek,
    enqueue,choose,toggle,neighbor,skip,move,next,remove,undo,advance,task,createTask,taskAction,tickTasks}
})();
if (typeof module==='object' && module.exports)module.exports=MediaModel;
