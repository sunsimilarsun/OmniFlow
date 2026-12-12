'use strict';
/* Node stdlib only. Exercise the same model shipped inline in home.html. */
const fs=require('node:fs');
const path=require('node:path');
const assert=require('node:assert/strict');
const code=fs.readFileSync(path.join(__dirname,'../src/model.js'),'utf8');
const M=Function('"use strict";\n'+code+'\nreturn HomeModel;')();
const state=M.fresh();
const initial=M.clone(state.saved);
assert.equal(M.restore(state),false);
assert.deepEqual(M.readRecord(state),state);
const newLayout=M.clone(initial);
newLayout.columns=6;
newLayout.pages[0].items.splice(1,1);
newLayout.pages[0].items.push(M.item('week'));
assert.deepEqual(state.saved,initial);
M.commit(state,newLayout,1);
newLayout.columns=3;
assert.equal(state.saved.columns,6);
assert.deepEqual(state.previous,initial);
M.commit(state,state.saved,2);
assert.deepEqual(state.previous,initial,'No-op save must preserve undo');
state.providers.todo=false;
assert.equal(M.restore(state),true);
assert.deepEqual(state.saved,initial);
assert.equal(state.providers.todo,false,'Undo must not grant a disconnected source');
assert.equal(M.restore(state),true);
assert.equal(state.saved.columns,6);
assert.equal(state.current,2);
assert.equal(state.providers.todo,false);
assert.equal(JSON.stringify(state).includes('09:38'),false);
assert.equal(M.cleanName('  周末  '),'周末');
assert.equal(M.cleanName('\u200b\u202e'),'');
assert.equal(M.cleanName('🍃一二三四五六七八'),'🍃一二三四五六七');
assert.equal(M.cleanName(null),'');
const p=M.clone(initial);
assert.equal(M.moveTo(p,1,2,'rss'),false);
assert.deepEqual(p,initial);
assert.equal(M.moveTo(p,1,2,'todo'),true);
assert.equal(p.pages[1].items.at(-1).id,'todo');
assert.equal(M.moveTo(p,1,2,'todo'),false);
assert.equal(M.moveTo(p,1,99,'media'),false);
const ids=['a','b'];
assert.equal(M.shift(ids,0,-1),false);
assert.equal(M.shift(ids,1,1),false);
assert.equal(M.shift(ids,0,1),true);
assert.deepEqual(ids,['b','a']);
for (const change of [
  x=>x.columns=0,x=>x.columns='4',x=>x.scene='text',x=>x.dock.push('ai'),
  x=>x.pages=[],x=>x.pages[0].id=8,x=>x.pages[0].id=2,x=>x.pages[0].name='阅读',
  x=>x.pages[0].name='',x=>x.pages[0].name=3,x=>x.pages[0].name='123456789',
  x=>x.pages[0].items.push(M.item('todo')),x=>x.pages[0].items.push(null),
  x=>x.dock=['__proto__'],x=>x.pages[0].items[0].id='toString',
  x=>x.pages[0].items[1].size='auto-fill',x=>x.dock=['rss','rss'],
  x=>x.pages[0].items=undefined,x=>x.pages.push(null)
]) {
  const bad=M.clone(initial);
  change(bad);
  assert.equal(M.validLayout(bad),null,change.toString());
}
const withExtra=M.clone(initial);
withExtra.someData='example';
withExtra.pages[1].items[0].text='example';
assert.deepEqual(M.validLayout(withExtra),initial);
assert.equal(M.readRecord({}),null);
assert.equal(M.readRecord({...M.fresh(),providers:{todo:'true'}}),null);
assert.equal(M.readRecord({...M.fresh(),previous:{foo:1}}).previous,null);
assert.equal(M.readRecord({...M.fresh(),current:999}).current,1);
let arrangements=0;
const widgets=Object.keys(M.WIDGETS);
for(const cols of [3,4,5,6])for(let len=0;len<=widgets.length;len++){
  for(let mask=0; mask<(1<<len); mask++){
    const items=widgets.slice(0,len).map((id,i)=>({id,size:(mask&(1<<i))?'wide':'auto'}));
    const slots=M.arrange(items,cols);
    assert.deepEqual(slots.map(s=>s.id),items.map(s=>s.id));
    let sum=0;
    for(const slot of slots){
      assert.ok(Number.isInteger(slot.span)&&slot.span>0&&slot.span<=cols);
      if(slot.size==='wide')assert.equal(slot.span,cols);
      sum+=slot.span;
      assert.ok(sum<=cols);
      if(sum===cols)sum=0;
    }
    assert.equal(sum,0,'All grid rows must be filled');
    arrangements++;
  }
}
console.log('PASS model — '+arrangements+' grid arrangements, input validation, move, commit, rollback, source isolation');
