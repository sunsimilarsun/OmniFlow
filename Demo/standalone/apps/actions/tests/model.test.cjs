'use strict';
const assert = require('node:assert/strict');
const test = require('node:test');
const A = require('../src/model.js');

const id = value => value.toString(16).padStart(32,'0');
const base = (available = 3) => ({...A.empty(id(90)), available});
const cmd = (mask = 3, available = mask, number = 1, type = 'execute') => ({
  type, mask, confirmed: available, reviewedLength: number - 1, time: 1234567890 + number, token: id(number), epoch: id(90)
});
const counts = model => [1,2].map(bit => A.items(model,bit).length);

test('默认两目标可用，固定输入不可更改，初始无结果', () => {
  assert.equal(A.empty(id(1)).available, 3);
  assert.equal(A.count(0), 0);
  assert.equal(A.count(3), 2);
  assert.deepEqual(counts(base()), [0,0]);
  assert.deepEqual(A.targets.map(t=>t.name), ['Notes', 'Todo']);
  assert.throws(() => { A.targets[0].bit = 2; });
  assert.throws(() => { A.sample.title = 'other'; });
});

test('3 种非空选择 × 4 种可用状态，预检和正式提交均检查目标，拒绝没有部分结果', () => {
  for (let mask = 1; mask <= 3; mask++) {
    for (let available = 0; available <= 3; available++) {
      const original = base(available);
      const missing = mask & ~available;
      const reviewed = A.reduce(original, cmd(mask, 0, 1, 'review'));
      assert.deepEqual(counts(reviewed.model), [0,0]);
      assert.equal(reviewed.model.log.length, missing ? 1 : 0);
      assert.equal(reviewed.receipt?.missing || 0, missing);
      const result = A.reduce(original, cmd(mask));
      assert.equal(result.model.log.length, 1);
      assert.equal(result.receipt.missing, missing);
      assert.deepEqual(counts(result.model), [1,2].map(bit => Number(!missing && Boolean(mask & bit))));
      assert.deepEqual(original, base(available));
      assert.equal(A.validate(result.model), result.model);
    }
  }
});

test('拒绝空选择、未知目标、无效命令、未逐项确认和过量确认', () => {
  const m = base();
  for (const mask of [0,4,5,-1,1.5, '1', null, undefined, NaN]) {
    assert.throws(() => A.reduce(m, {...cmd(), mask, confirmed:mask}));
  }
  for (const mask of [1,2,3]) {
    for (const confirmed of [0,1,2,3,4, undefined, '3']) {
      if (confirmed !== mask) assert.throws(() => A.reduce(m, {...cmd(mask),confirmed}), /unconfirmed/);
    }
  }
  assert.throws(() => A.reduce(m, {...cmd(),type:'unknown'}));
  assert.throws(() => A.reduce(m, {...cmd(),type:'availability',on:true}));
  assert.throws(() => A.reduce(m, {...cmd(),token:''}));
  assert.deepEqual(m, base());
});

test('已核对后目标消失，两个结果都不增加，原有历史保持不变', () => {
  const first = A.reduce(base(), cmd()).model;
  const review = A.reduce(first, cmd(3,0,2,'review'));
  const loss = A.reduce(review.model,{type:'availability',epoch:first.epoch,mask:2,on:false}).model;
  const before = JSON.stringify(loss);
  const refused = A.reduce(loss,cmd(3,3,2));
  assert.equal(refused.receipt.missing,2);
  assert.deepEqual(counts(refused.model), [1,1]);
  assert.equal(JSON.stringify(loss),before);
  assert.equal(refused.model.log[0],first.log[0]);
  const restored = A.reduce(refused.model,{type:'availability',epoch:first.epoch,mask:2,on:true}).model;
  const same = A.reduce(restored,cmd(3,3,2));
  assert.equal(same.duplicate,true);
  assert.equal(same.receipt.missing,2);
  assert.deepEqual(counts(same.model), [1,1]);
});

test('相同提交只返回原回执，新批次才能新增两份内容', () => {
  const first = A.reduce(base(),cmd());
  for (let i=0;i<100;i++) {
    const next = A.reduce(first.model,cmd());
    assert.equal(next.duplicate,true);
    assert.equal(next.receipt, first.receipt);
    assert.equal(next.model, first.model);
  }
  assert.throws(()=>A.reduce(first.model,cmd(1)),/token-conflict/);
  const second = A.reduce(first.model,cmd(3,3,2));
  assert.deepEqual(counts(second.model), [2,2]);
  assert.equal(second.receipt.number,2);
  assert.equal(second.model.log.length,2);
});

test('重置后旧确认失效，异常状态不会被当作成功写入', () => {
  const first = A.reduce(base(),cmd()).model;
  const reset = A.reduce(first,{type:'reset',epoch:first.epoch,nextEpoch:id(91)}).model;
  assert.deepEqual(counts(reset),[0,0]);
  assert.equal(reset.available,3);
  assert.throws(()=>A.reduce(reset,cmd(3,3,2)),/stale/);
  const invalid = [
    {...first,schema:99}, {...first,available:5}, {...first,log:[{}]},
    {...first,log:[{...first.log[0], stage:'review'}]},
    {...first,log:[{...first.log[0], mask:1, missing:2}]},
    {...first,log:[first.log[0],{...first.log[0],number:2}]}
  ];
  invalid.forEach(model=>assert.throws(()=>A.validate(model)));
});

test('不同页面的重叠写入需重新确认，独立目标可继续，缺失目标仍整批拒绝', () => {
  const first = A.reduce(base(),cmd(1,1,1)).model;
  const other = {...cmd(3,3,2),reviewedLength:0};
  const stale = A.reduce(first,other);
  assert.equal(stale.needsReview,true);
  assert.equal(stale.model,first);
  assert.equal(stale.receipt,undefined);
  assert.deepEqual(counts(A.reduce(first,{...other,reviewedLength:1}).model),[2,1]);
  assert.deepEqual(counts(A.reduce(first,{...other,mask:2,confirmed:2}).model),[1,1]);
  const refused = A.reduce({...first,available:1},other);
  assert.equal(refused.receipt.missing,2);
  assert.deepEqual(counts(refused.model),[1,0]);
});
