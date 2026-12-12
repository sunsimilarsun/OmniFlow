'use strict';
const {test}=require('node:test');
const assert=require('node:assert/strict');
const M=require('../src/logic.js');
const restore=s=>M.load(JSON.parse(JSON.stringify(s)));
test('库、时间格式和进度边界',()=>{
 const s=M.fresh();
 assert.equal(M.catalog.length,6);
 assert.equal(M.catalog.filter(t=>t.kind==='视频').length,3);
 assert.equal(M.timer(M.position(s)),'03:42');
 M.seek(s,Infinity);assert.equal(M.position(s),0);
 M.seek(s,-8);assert.equal(M.position(s),0);
 M.seek(s,4000);assert.equal(M.position(s),M.track(s).length);
 M.toggle(s);assert.equal(M.position(s),0);
 M.advance(s,2);assert.equal(M.position(s),2);
 s.rate=2;M.advance(s,4);assert.equal(M.position(s),10);
 M.toggle(s);M.advance(s,3);assert.equal(M.position(s),10)
});
test('播放队列去重、设为下一条、排序和撤销',()=>{
 const s=M.fresh();
 assert.equal(M.enqueue(s,'reading'),false);
 assert.equal(M.enqueue(s,'city'),true);
 assert.equal(M.enqueue(s,'__proto__'),false);
 M.next(s,'city');assert.deepEqual(s.queue,['valley','city','reading','tide']);
 assert.equal(M.move(s,'valley',-1),false);
 assert.equal(M.move(s,'tide',1),false);
 M.move(s,'reading',-1);
 assert.deepEqual(s.queue,['valley','reading','city','tide']);
 M.choose(s,'reading');M.seek(s,30);
 const snapshot=M.remove(s,'reading');
 assert.equal(s.current,'city');assert.ok(s.playing);
 M.undo(s,snapshot);
 assert.equal(s.current,'reading');assert.equal(M.position(s),30);
 assert.deepEqual(s.queue,['valley','reading','city','tide']);
 M.undo(s,snapshot);assert.equal(s.queue.length,4);
 for(const id of [...s.queue])M.remove(s,id);
 assert.equal(s.playing,false);
 assert.equal(M.neighbor(s,1),null);
 assert.deepEqual(restore(s).queue,[]);
 M.toggle(s);assert.deepEqual(s.queue,[s.current]);
 M.remove(s,s.current);M.enqueue(s,'snow');assert.equal(s.current,'snow')
});
test('切换与恢复后按条目保留进度，恢复时禁止自动播放',()=>{
 const s=M.fresh();M.choose(s,'reading');M.seek(s,34.25);
 M.choose(s,'valley');assert.equal(M.position(s),222);
 M.choose(s,'reading');assert.equal(M.position(s),34.25);
 s.view='queue';s.rate=1.5;s.mode='单曲循环';
 const t=restore(s);
 assert.ok(!t.playing);assert.equal(t.current,'reading');
 assert.equal(t.view,'queue');assert.equal(t.mode,'单曲循环');assert.equal(t.rate,1.5);
 assert.equal(M.position(t),34.25)
});
test('顺序、单曲和列表循环包括空、单条和末项边界',()=>{
 const s=M.fresh();M.choose(s,'valley');M.seek(s,767.5);
 M.advance(s,1);assert.equal(s.current,'reading');assert.equal(M.position(s),.5);
 M.choose(s,'tide');M.seek(s,1455);M.advance(s,1);
 assert.ok(!s.playing);assert.equal(M.position(s),1456);
 s.mode='列表循环';M.toggle(s);M.seek(s,1455);
 M.advance(s,1);assert.equal(s.current,'valley');assert.equal(M.position(s),0);
 assert.equal(M.neighbor(s,-1),'tide');
 s.mode='单曲循环';M.seek(s,767);M.advance(s,2);
 assert.equal(s.current,'valley');assert.equal(M.position(s),1);
 s.queue=['valley'];s.mode='列表循环';M.seek(s,767);M.advance(s,1);
 assert.equal(s.playing,true);assert.equal(M.position(s),0)
});
test('失败一次精确停在 40%，刷新重试后完成并去重',()=>{
 let s=M.fresh();
 assert.equal(M.createTask(s,'reading',true),true);
 assert.equal(M.createTask(s,'reading'),false);
 assert.equal(M.createTask(s,'bogus'),false);
 M.tickTasks(s,3.7);
 assert.equal(M.task(s,'reading').progress,37);
 s=restore(s);
 assert.equal(M.tickTasks(s,1.6).length,1);
 assert.deepEqual(M.task(s,'reading'),{id:'reading',status:'failed',progress:40,interrupt:false});
 M.tickTasks(s,9);s=restore(s);
 assert.equal(M.task(s,'reading').progress,40);
 assert.equal(M.taskAction(s,'reading','retry'),true);
 assert.equal(M.taskAction(s,'reading','retry'),false);
 M.tickTasks(s,2);assert.equal(M.task(s,'reading').progress,60);
 M.tickTasks(s,4);assert.equal(M.task(s,'reading').status,'done');
 assert.equal(M.taskAction(s,'reading','cancel'),false);
 assert.equal(M.taskAction(s,'reading','delete'),true);
 assert.equal(s.tasks.length,0)
});
test('多个任务互不干扰，暂停、取消、重启和中断取消',()=>{
 let s=M.fresh();
 for(const id of s.queue)M.createTask(s,id,id==='reading');
 M.tickTasks(s,1);M.taskAction(s,'valley','pause');
 assert.equal(M.taskAction(s,'valley','delete'),false);
 M.tickTasks(s,3.5);
 assert.equal(M.task(s,'valley').progress,10);
 assert.equal(M.task(s,'reading').status,'failed');
 assert.equal(M.task(s,'tide').progress,45);
 M.taskAction(s,'reading','cancel');M.taskAction(s,'tide','cancel');s=restore(s);
 assert.equal(M.task(s,'tide').progress,0);
 assert.equal(M.task(s,'reading').status,'canceled');
 M.taskAction(s,'reading','restart');M.taskAction(s,'valley','resume');
 M.tickTasks(s,10);assert.deepEqual(s.tasks.map(t=>t.status),['canceled','done','done'])
});
test('损坏或未知版本的本地数据不能写入任意条目或 HTML',()=>{
 assert.deepEqual(M.load(null),M.fresh());
 assert.deepEqual(M.load({version:2}),M.fresh());
 const bad={version:1,current:'valley',queue:['toString','tide','tide',{},'__proto__'],
   view:'<img>',positions:{valley:NaN,tide:2200},rate:99,mode:false,
   tasks:[{id:'orbit',status:'failed',progress:3},{id:'orbit',status:'done'},{id:'toString',status:'done'},null]};
 const s=M.load(bad);
 assert.deepEqual(s.queue,['tide']);assert.equal(s.current,'tide');assert.equal(s.view,'library');
 assert.equal(s.rate,1);assert.equal(M.position(s),1456);assert.equal(s.tasks.length,1);
 assert.equal(s.tasks[0].progress,40)
});
test('20,000 次固定种子乱序操作后仍满足队列、播放和任务约束',()=>{
 let s=M.fresh(),seed=56017;
 const r=n=>{seed=seed*16807%2147483647;return seed%n};
 const acts=['cancel','pause','resume','retry','delete','restart'];
 for(let i=0;i<20000;i++){
  const id=M.ids[r(6)],delta=r(2)?1:-1;
  switch(r(14)){
   case 0:M.enqueue(s,id);break;
   case 1:M.next(s,id);break;
   case 2:M.choose(s,id);break;
   case 3:M.move(s,id,delta);break;
   case 4:M.remove(s,id);break;
   case 5:M.createTask(s,id,!!r(2));break;
   case 6:M.taskAction(s,id,acts[r(6)]);break;
   case 7:M.tickTasks(s,r(40)/10);break;
   case 8:M.toggle(s);break;
   case 9:M.advance(s,r(20)/10);break;
   case 10:s.mode=M.modes[r(3)];M.skip(s,delta);break;
   case 11:s=restore(s);break;
   case 12:M.seek(s,r(2000)-100);break;
   case 13:M.undo(s,M.remove(s,id));break
  }
  assert.equal(new Set(s.queue).size,s.queue.length);
  assert.ok(s.queue.length?s.queue.includes(s.current):!s.playing);
  assert.ok(M.position(s)>=0&&M.position(s)<=M.track(s).length);
  assert.equal(new Set(s.tasks.map(t=>t.id)).size,s.tasks.length);
  assert.ok(s.tasks.every(t=>t.progress>=0&&t.progress<=100))
 }
});
