/* Independent known-answer and boundary tests for the standalone encoder. */
'use strict';
const assert=require('node:assert/strict');
const fs=require('node:fs');
const path=require('node:path');
const vm=require('node:vm');
const {createHash}=require('node:crypto');
const SRC=fs.readFileSync(path.join(__dirname,'../src/clip.js'),'utf8');
const codec=vm.runInNewContext(SRC+'\nClipFile',{TextEncoder});
const SCHEMA='omniflow.clip/v1';
let cases=0,negatives=0;
function verify(title,text,label){
  const file=codec.create(title,text,label);
  const hash=createHash('sha256').update(JSON.stringify([SCHEMA,title,text,label]),'utf8').digest('hex');
  assert.equal(file.clip.id,'clip_'+hash);
  assert.deepEqual(JSON.parse(file.json),{schema:SCHEMA,id:'clip_'+hash,title,text,source:{label}});
  assert.equal(file.bytes,Buffer.byteLength(file.json,'utf8'));
  assert(file.bytes<=32768);
  assert.equal(file.json,codec.create(title,text,label).json);
  assert.equal(file.filename,'omniflow-clip-'+hash.slice(0,16)+'.json');
  cases++;
  return file
}
function reject(fn){
  assert.throws(fn);negatives++
}
const first=verify('沿着湖岸，走进松林','清晨六点，湖面还没有起风。','山屿志');
const {clip}=first;
for(let n=1;n<=132;n++)verify('一','x'.repeat(n),'二');
verify('🌊'.repeat(120),'🌿'.repeat(4000),'🌾'.repeat(120));
verify('《山》','  苇荡\n高山\t“松林”，“云”。\n  ','山屿志');
verify('A','e\u0301'.repeat(2000),'B');
verify('A','\u0000'.repeat(3999)+'字','B');
assert.notEqual(verify('另一篇',clip.text,'山屿志').clip.id,clip.id);
assert.notEqual(verify(clip.title,clip.text+'。','山屿志').clip.id,clip.id);
assert.notEqual(verify(clip.title,clip.text,'另一来源').clip.id,clip.id);
for(const field of [0,1,2]){
  for(const value of [null,undefined,true,42,{},[],['字'],'','\t　 \n','\u200b\u2060','\ud800','\udfff','🌲'.repeat(field===1?4001:121)]){
    const args=['标题','摘录','来源'];args[field]=value;
    reject(()=>codec.create(...args))
  }
}
for(const id of ['clip_'+ 'a'.repeat(11),'clip_'+'0'.repeat(65),'clip_ABCDEF012345','clip_123456789abg','prefix_123456abcdef',null,10,[]]){
  reject(()=>codec.serialize({...clip,id}))
}
for(const key of Object.keys(clip)){
  const copy={...clip};delete copy[key];reject(()=>codec.serialize(copy))
}
for(const o of [{url:'https://fixture.invalid'},{history:[]},{account:'test'},{body:'全文'},{schema:'other/v1'},{source:{label:'测试',extra:'x'}},{source:null},{source:{}},{source:[]},{source:'测试'}]){
  reject(()=>codec.serialize({...clip,...o}))
}
for(const length of [12,64])codec.serialize({...clip,id:'clip_'+'0'.repeat(length)});
console.log('PASS contract: '+cases+' SHA-256 vectors and '+negatives+' rejected invalid inputs.');
