/* Actions only accepts two immutable local records. No payload comes from a URL or form. */
const ActionModel = (() => {
  'use strict';

  const sample = Object.freeze({
    title: '浅滩上的白鹭',
    excerpt: '清晨，白鹭走过浅滩，水面泛起一圈圈涟漪。',
    todo: '整理白鹭的晨间观察记录'
  });
  const targets = Object.freeze([
    Object.freeze({
      id: 'notes', bit: 1, name: 'Notes', shelf: '阅读摘录', action: '保存摘录',
      summary: '保存标题和摘录正文', unit: '条摘录', done: '已保存'
    }),
    Object.freeze({
      id: 'todo', bit: 2, name: 'Todo', shelf: '收集箱', action: '建立待办',
      summary: sample.todo, unit: '项待办', done: '已建立'
    })
  ]);

  const idOK = value => typeof value === 'string' && /^[0-9a-f]{32}$/.test(value);
  const maskOK = value => Number.isInteger(value) && value >= 0 && value <= 3;
  const selected = mask => targets.filter(item => (mask & item.bit) !== 0);
  const count = mask => selected(mask).length;
  const insist = (test, code = 'invalid') => {
    if (!test) throw new Error(code);
  };

  function empty(epoch) {
    insist(idOK(epoch));
    return {schema: 1, epoch, available: 3, log: []};
  }

  // One event is the only source of truth for a receipt and both virtual lists.
  // A rejection can never materialise as a partial note or task.
  function items(model, target) {
    insist(target === 1 || target === 2);
    return model.log.filter(event => event.missing === 0 && (event.mask & target) !== 0);
  }

  function validate(model) {
    insist(model && model.schema === 1 && idOK(model.epoch));
    insist(maskOK(model.available) && Array.isArray(model.log));
    const known = new Set();
    for (const [index, event] of model.log.entries()) {
      insist(event && event.number === index + 1 && idOK(event.token) && !known.has(event.token));
      insist(Number.isSafeInteger(event.time) && event.time >= 0 && event.time < 8640000000000000);
      insist(maskOK(event.mask) && event.mask && maskOK(event.missing) && !(event.missing & ~event.mask));
      insist(event.stage === 'execute' || (event.stage === 'review' && event.missing !== 0));
      known.add(event.token);
    }
    return model;
  }

  function changedSince(model, reviewedLength, mask) {
    insist(Number.isSafeInteger(reviewedLength) && reviewedLength >= 0 && reviewedLength <= model.log.length);
    return model.log.slice(reviewedLength).some(event => !event.missing && (event.mask & mask) !== 0);
  }

  function reduce(model, command) {
    validate(model);
    insist(command && command.epoch === model.epoch, 'stale');
    const {type, mask, token} = command;
    if (type === 'reset') {
      insist(command.nextEpoch !== model.epoch);
      return {model: empty(command.nextEpoch)};
    }
    if (type === 'availability') {
      insist((mask === 1 || mask === 2) && typeof command.on === 'boolean');
      const available = command.on ? model.available | mask : model.available & ~mask;
      return {model: {...model, available}};
    }
    insist(type === 'review' || type === 'execute');
    insist(maskOK(mask) && mask > 0 && idOK(token));
    if (type === 'execute') insist(command.confirmed === mask, 'unconfirmed');
    const prior = model.log.find(e => e.token === token);
    if (prior) {
      insist(prior.mask === mask, 'token-conflict');
      return {model, receipt: prior, duplicate: true};
    }

    // Always re-check the current availability within the write transaction.
    const missing = mask & ~model.available;
    if (type === 'review' && missing === 0) return {model};
    // An independent tab may have committed the same payload while this page was in review.
    if (type === 'execute' && !missing && changedSince(model, command.reviewedLength, mask)) {
      return {model, needsReview: true};
    }
    insist(Number.isSafeInteger(command.time) && command.time >= 0 && command.time < 8640000000000000);
    const receipt = {number: model.log.length + 1, token, time: command.time, mask, missing, stage: type};
    return {model: {...model, log: [...model.log, receipt]}, receipt};
  }
  return Object.freeze({sample, targets, selected, count, items, empty, validate, changedSince, reduce});
})();

if (typeof module !== 'undefined' && module.exports) module.exports = ActionModel;
