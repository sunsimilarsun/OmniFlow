'use strict';
// No app internals are exposed to the page. Tests execute the bundled pure functions.
const assert = require('node:assert/strict');
const path = require('node:path');
const vm = require('node:vm');
const fs = require('node:fs');
const src = path.resolve(__dirname,'../src');
const raw = fs.readFileSync(path.resolve(__dirname,'../fixtures/browser-sample.clip.json'));
const sample = JSON.parse(raw.toString('utf8'));
const code = ['clip.js','core.js'].map(file=>fs.readFileSync(path.join(src,file),'utf8')).join('\n');
const M = vm.runInNewContext(code + '\n({parseClip,checkClipSize,fileNote,isNote,decode,seed,inRange,idOfClip,MODEL_KEY,DRAFT_KEY})',{ TextDecoder });
const tests = [];
function test(label, fn) {
  try { fn(); tests.push(label); }
  catch (e) { console.error('FAIL',label); throw e; }
}
const bytes = value => Buffer.from(typeof value==='string' ? value : JSON.stringify(value),'utf8');
const ok = (label,data,original) => test(label,()=>assert.deepEqual(JSON.parse(JSON.stringify(M.parseClip(data))),original));
const reject = (label, data, code) => test(label,()=>assert.throws(()=>M.parseClip(data),e=>e.code===code));
const patch = (fields)=>bytes({...sample,...fields});
const now = Date.UTC(2026,11,12,12);
ok('fixture',raw,sample);
ok('UTF-8 BOM',Buffer.concat([Buffer.from([239,187,191]),raw]),sample);
ok('exactly 32 KiB',Buffer.concat([raw,Buffer.alloc(32768-raw.length,32)]),sample);
reject('32 KiB + 1',Buffer.concat([raw,Buffer.alloc(32769-raw.length,32)]),'SIZE');
reject('empty',Buffer.alloc(0),'EMPTY');
reject('malformed UTF-8',Buffer.from([0xC0,0xAF]),'ENCODING');
reject('UTF-16LE',Buffer.from(JSON.stringify(sample),'utf16le'),'ENCODING');
reject('truncated JSON',raw.subarray(0,raw.length-5),'JSON');
reject('whitespace-only file',bytes('   \n\t '),'JSON');
reject('trailing tokens',bytes('{} {}'),'JSON');
for (const [name,value] of Object.entries({array:[sample],nil:null,number:4,str:'abc',boolean:true})) {
  reject('root '+name,Buffer.from(JSON.stringify(value)),'FIELDS');
}
for (const key of Object.keys(sample)) {
  const copy={...sample}; delete copy[key];
  reject('missing '+key,bytes(copy),'FIELDS');
}
reject('extra top field',patch({url:'ignored'}),'FIELDS');
reject('extra source field',patch({source:{...sample.source,href:'ignored'}}),'FIELDS');
reject('empty source',patch({source:{}}),'FIELDS');
reject('source as string',patch({source:'label'}),'FIELDS');
reject('source as array',patch({source:[sample.source]}),'FIELDS');
reject('source null',patch({source:null}),'FIELDS');
reject('duplicate title',bytes(JSON.stringify(sample).replace('{"schema"', '{"title":"first","schema"')),'DUPLICATE_KEY');
reject('duplicate escaped source key',bytes(JSON.stringify(sample).replace('{"label"', '{"la\\u0062el":"first","label"')),'DUPLICATE_KEY');
reject('unknown schema',patch({schema:'omniflow.clip/v2'}),'VERSION');
reject('non-string schema',patch({schema:1}),'VERSION');
reject('schema whitespace',patch({schema:'omniflow.clip/v1 '}),'VERSION');
for (const [index,id] of ['a'.repeat(16),'clip_','clip_'+'a'.repeat(11),'clip_'+'a'.repeat(65),'clip_BB1111111111',
    'clip_zz0000000000','clip_aabbccddeeff\n',' clip_aabbccddeeff',1,null,[],{}].entries()) {
  reject('bad ID '+index,patch({id}),'ID');
}
const one = {schema:sample.schema,id:'clip_001122aabbcc',title:'🌿',text:'微',source:{label:'1'}};
ok('minimal strings, 12 digit ID',bytes(one),one);
const large = {schema:sample.schema,id:'clip_'+'f'.repeat(64),title:'🍀'.repeat(120),text:'🌙'.repeat(4000),source:{label:'🌊'.repeat(120)}};
ok('max strings as Unicode code points',bytes(large),large);
const special = {id:sample.id,schema:sample.schema,title:'  “摘录”\n保留  ',text:'a : b , "quoted" { : } \\ : \r\n\u2028\t<span>原文</span>',source:{label:'🌿 / A:B'}};
ok('field order, punctuation, line breaks and exact whitespace',bytes(special),special);
for (const [field,code,max] of [['title','TITLE',120],['text','TEXT',4000],['label','LABEL',120]]) {
  const write=value=>field==='label'?patch({source:{label:value}}):patch({[field]:value});
  for (const [index,val] of ['', '\t \r\n\u3000', '\u0085', '\u00A0', '\uFEFF', true, null, 7, {}, ['a'], '\ud800', '\udfff', '🌱'.repeat(max+1)].entries()) {
    reject('invalid '+field+' '+index,write(val),code);
  }
}
const n = M.fileNote(large,'new-id',now);
test('no truncation on creation',()=>assert(n.title===large.title && n.source===large.source.label && n.body===large.text));
test('v2 storage independent',()=>assert(M.MODEL_KEY.endsWith('.v2') && M.DRAFT_KEY.endsWith('.v2')));
test('literal metadata',()=>assert(n.plain===true && n.clipId===large.id && M.isNote(n)));
test('regular source whitelist retained',()=>assert(!M.isNote({...M.seed(now)[0],source:'unlisted'})));
test('no ID on normal notes',()=>assert(!M.isNote({...M.seed(now)[0],clipId:sample.id})));
test('reject malformed stored clip ID',()=>assert(!M.isNote({...n,clipId:'bad'})));
test('IDs remain unique after archive',()=>assert.throws(()=>M.decode(JSON.stringify({v:2,order:'recent',notes:[n,{...n,id:'other',archived:true}]}))));
test('same content with a different valid ID is allowed',()=>assert.equal(M.decode(JSON.stringify({v:2,order:'recent',notes:[n,{...n,id:'other',clipId:sample.id}]})).notes.length,2));
test('round-trip 4000 non-BMP characters',()=>assert.equal(M.decode(JSON.stringify({v:2,order:'recent',notes:[n]})).notes[0].body,large.text));
console.log(JSON.stringify({status:'PASS',assertions:tests.length,tests}));
