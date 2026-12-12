// Local model regression checks. Uses Node built-ins only.
'use strict';
const fs = require('node:fs');
const path=require('node:path');
const vm=require('node:vm');
const crypto=require('node:crypto');
const assert=require('node:assert/strict');
const src=fs.readFileSync(path.join(__dirname,'..','src','model.js'),'utf8');
const report={source:'src/model.js',sha256:crypto.createHash('sha256').update(src).digest('hex'),checks:[]};
function test(name,fn){
  fn();
  report.checks.push({name,pass:true});
  console.log('PASS',name);
}
function environment(initial=null,writeable=true){
  let stored=initial;
  const sandbox={
    localStorage:{
      getItem:()=>stored,
      setItem(k,value){if(!writeable)throw Error('Quota');stored=value;}
    }
  };
  vm.createContext(sandbox);
  vm.runInContext(src,sandbox,{filename:'src/model.js'});
  return {read:()=>stored,update:v=>{stored=v;},call:code=>vm.runInContext(code,sandbox)};
}
const x=environment();
const run=x.call;
test('initial state, local date filters and independent completed set',()=>{
  assert.equal(run('validData(state)'),true);
  assert.equal(run("forView('today').length"),6);
  assert.equal(run("forView('all').length"),9);
  assert.equal(run("forView('done').length"),2);
  assert.equal(run("forView('all').filter(t=>!t.date).length"),1);
  assert.equal(run('state.tasks.some(t=>t.date===day(1))'),true);
});
test('calendar validation including leap days, ranges, optional date and malformed strings',()=>{
  for(const date of ['','2000-02-29','2028-02-29','9999-12-31','1900-01-01'])assert.ok(run('validDay('+JSON.stringify(date)+')'));
  for(const date of ['1900-02-29','2025-02-29','2028-02-30','2027-4-05','2026-13-01','1899-12-31','not-a-date',null,{}]) assert.equal(run('validDay('+JSON.stringify(date)+')'),false);
});
test('repeatable completion and persistence of the original child state',()=>{
  run('const parent=state.tasks[0];setDone(parent,true);setDone(parent,true);save()');
  assert.equal(run('parent.steps.every(s=>s.done)'),true);
  const restored=environment(x.read());
  assert.equal(restored.call('const t=state.tasks[0];setDone(t,false);t.steps.map(s=>Number(s.done)).join("")'),'100');
  assert.equal(restored.call('t.auto.length'),0);
  run('setDone(parent,false)');
});
test('opening a child reopens the parent and keeps other completed children',()=>{
  run('setDone(parent,true);flipStep(parent,parent.steps[0].id)');
  assert.equal(run('parent.done'),false);
  assert.equal(run('parent.steps.map(s=>Number(s.done)).join("")'),'011');
  assert.equal(run('parent.auto.length'),0);
  assert.equal(run('parent.completed'),null);
});
test('one proposal creates at most one task and one immutable receipt',()=>{
  assert.equal(run("const accepted=task({title:'确认接收',list:'work'});acceptSource(proposals[0],accepted)"),true);
  assert.equal(run("acceptSource(proposals[0],task({title:'不会新增'}))"),false);
  run("accepted.title='改名';getList('work').name='工作台';save()");
  assert.equal(run('state.tasks.length'),10);
  assert.equal(run('state.receipts.length'),1);
  assert.equal(run('origin(accepted.id).title'),'确认接收');
  assert.equal(run('origin(accepted.id).listName'),'工作');
  assert.equal(run('pending().length'),1);
  run('state.tasks.shift();save()');
  assert.equal(run('validData(state)'),true);
  assert.equal(environment(x.read()).call('pending().length'),1);
});
test('duplicate ids, invalid dates and invalid list references are rejected',()=>{
  for(const patch of ['d.tasks[0].id=d.tasks[1].id','d.tasks[0].date="2026-13-01"','d.tasks[0].list="missing"','d.order="unknown"','d.lists[0].color="other"','d.tasks[1].title="   "','d.version=0','d.receipts[0].app="other"']){
    assert.equal(run('(()=>{const d=JSON.parse(JSON.stringify(state));'+patch+';return validData(d)})()'),false);
  }
});
test('failed writes and unreadable local state never destroy the previous payload',()=>{
  const bad=environment('{oops');
  assert.equal(bad.call("save(); storageMode"),'invalid');
  assert.equal(bad.read(),'{oops');
  const blocked=environment(x.read(),false);
  assert.equal(blocked.call("state.tasks.pop(); save();storageMode"),'session');
  assert.equal(blocked.read(),x.read());
});
test('a concurrent change prevents a stale overwrite',()=>{
  const old=environment(x.read());
  old.update('new version');
  assert.equal(old.call('state.tasks.pop();save();storageMode'),'conflict');
  assert.equal(old.read(),'new version');
});
test('sort by date keeps undated tasks last',()=>{
  assert.equal(run("state.order='date';forView('all').filter(t=>!t.done).sort(compareTasks).at(-1).date"),'');
});
console.log('PASS',report.checks.length,'model scenarios');
if(process.env.TODO_MODEL_REPORT) fs.writeFileSync(process.env.TODO_MODEL_REPORT,JSON.stringify(report,null,2)+'\n');
