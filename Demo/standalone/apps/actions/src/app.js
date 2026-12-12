(() => {
  'use strict';
  const el = id => document.getElementById(id);
  const surface = el('surface');
  const archive = el('archive');
  const state = {
    model: null, step: 0, mask: 0, confirmed: 0, token: null, reviewedLength: 0,
    receipt: null, busy: true, tab: 'all', resetAsked: false
  };
  let store;
  let toastTimer;
  let refreshPending = false;

  function say(text) {
    el('live').textContent = text;
  }
  function dismissNotice() {
    clearTimeout(toastTimer);
    el('notice').hidden = true;
  }
  function notify(text, error = false) {
    dismissNotice();
    const notice = el('notice');
    notice.textContent = text;
    notice.classList.toggle('error', error);
    notice.hidden = false;
    toastTimer = setTimeout(dismissNotice, error ? 7000 : 4000);
  }
  function paint(moveFocus = true) {
    surface.innerHTML = View.screen(state);
    if (state.step === 0) el('sceneBox').append(el('scene').content.cloneNode(true));
    update();
    if (moveFocus) {
      window.scrollTo({top: 0, behavior: 'instant'});
      el('heading').focus({preventScroll: true});
    }
  }
  function update() {
    surface.setAttribute('aria-busy', String(state.busy));
    el('history').disabled = !state.model;
    if (!state.model) return;
    const total = state.model.log.length;
    const badge = el('badge');
    badge.textContent = total > 99 ? '99+' : String(total);
    badge.hidden = !total;
    if (state.step !== 2) View.updateScope(state);
    for (const t of ActionModel.targets) {
      const count = surface.querySelector('[data-total="' + t.id + '"]');
      if (count) count.textContent = ActionModel.items(state.model, t.bit).length;
    }
  }
  function choose(mask = 0) {
    Object.assign(state, {step: 0, mask, confirmed: 0, token: null, receipt: null});
    paint();
  }
  function cancel() {
    if (state.step !== 1 || state.busy) return;
    choose(state.mask);
    notify('已取消执行，没有写入任何内容。');
  }
  function showArchive(focusId) {
    el('archiveBody').innerHTML = View.archive(state.model, state.tab, state.resetAsked, store.persistent);
    if (!archive.open) archive.showModal();
    el(focusId || 'closeArchive').focus({preventScroll:true});
  }
  function openTab(tab) {
    if (!['all','notes','todo'].includes(tab)) return;
    dismissNotice();
    state.tab = tab;
    state.resetAsked = false;
    showArchive(archive.open ? 'filter-' + tab : 'closeArchive');
  }
  function applyReceipt(event) {
    Object.assign(state, {step: 2, token: null, confirmed: 0, receipt: event, mask: 0});
    paint();
    say(event.missing ? '整批已拒绝，所有目标均未写入。' : '执行成功，已生成本地回执。');
  }

  async function perform(command, onSuccess) {
    if (state.busy || !state.model) return;
    const epoch = state.model.epoch;
    state.busy = true;
    dismissNotice();
    update();
    let saved = false;
    try {
      const result = await store.run({...command, epoch, time: Date.now()});
      saved = true;
      state.model = result.model;
      onSuccess(result);
    } catch (error) {
      if (archive.open) archive.close();
      if (saved) {
        notify('本地操作已提交，页面未能更新。请刷新查看记录。', true);
      } else if (error.message === 'stale') {
        choose();
        refreshPending = true;
        notify('另一页面已重置演示。请重新选择动作。', true);
      } else {
        notify('本地保存失败，本次没有写入。请重试或刷新页面。', true);
      }
    } finally {
      state.busy = false;
      update();
      if (refreshPending) refresh();
    }
  }
  function review(mask) {
    if (!mask) return;
    const token = ActionStore.nonce();
    perform({type: 'review', mask, token}, result => {
      if (result.receipt) return applyReceipt(result.receipt);
      Object.assign(state, {step: 1, mask, confirmed: 0, token, reviewedLength: result.model.log.length, receipt: null});
      paint();
      say('请逐项核对并勾选确认。');
    });
  }
  function refreshApproval() {
    state.confirmed = 0;
    state.reviewedLength = state.model.log.length;
    paint();
    notify('其他页面已写入相同内容。继续前请重新确认。');
  }
  function execute() {
    if (state.step !== 1 || !state.token || !state.mask || state.mask !== state.confirmed) return;
    perform({type: 'execute', token: state.token, mask: state.mask, confirmed: state.confirmed,
      reviewedLength: state.reviewedLength}, result => {
        if (result.needsReview) refreshApproval();
        else applyReceipt(result.receipt);
      });
  }
  function toggle(mask) {
    if (state.step === 2) return;
    const on = !(state.model.available & mask);
    perform({type:'availability', mask, on}, () => {
      const name = ActionModel.selected(mask)[0].name;
      say(name + (on ? ' 已恢复可用。' : ' 已模拟为缺失。'));
    });
  }

  // A page coming back into view picks up sibling-tab changes without reusing approvals after a reset.
  async function refresh() {
    if (!store || !state.model || !store.persistent) return;
    if (state.busy) {
      refreshPending = true;
      return;
    }
    refreshPending = false;
    const before = state.model;
    try {
      const {model} = await store.run();
      if (before !== state.model || state.busy) return;
      if (before.epoch === model.epoch && before.available === model.available && before.log.length === model.log.length) return;
      state.model = model;
      if (before.epoch !== model.epoch) {
        if (archive.open) archive.close();
        choose();
        notify('另一页面已重置演示。');
      } else {
        if (state.step === 1 && ActionModel.changedSince(model, state.reviewedLength, state.mask)) {
          refreshApproval();
        } else update();
        if (archive.open) showArchive();
      }
    } catch {
      notify('无法读取本地记录，请刷新后重试。', true);
    }
  }

  // A fast second pointer click must not hit a different control that replaced the first.
  let lastPointer = null;
  function carriedClick(event) {
    if (!lastPointer || !event.detail || lastPointer.from.isConnected) return false;
    const {at, x, y} = lastPointer;
    return event.timeStamp - at < 400 && Math.hypot(event.clientX - x, event.clientY - y) < 18;
  }
  document.addEventListener('mousedown', event => {
    if (carriedClick(event)) event.preventDefault();
  }, true);
  document.addEventListener('click', event => {
    if (state.busy || carriedClick(event)) {
      event.preventDefault();
      return;
    }
    // A separate action (including a checkbox label) ends the previous pointer sequence.
    lastPointer = null;
    const button = event.target.closest('button');
    if (!button || button.disabled) return;
    if (event.detail) lastPointer = {from:button, at:event.timeStamp, x:event.clientX, y:event.clientY};
    if (button.id === 'history') return openTab('all');
    const {act, toggle: bit, tab} = button.dataset;
    if (tab) return openTab(tab);
    if (bit) return toggle(Number(bit));
    switch (act) {
      case 'review': if (state.step === 0) review(state.mask); break;
      case 'execute': execute(); break;
      case 'cancel': cancel(); break;
      case 'back': if (state.step === 2) choose(state.receipt.missing ? state.receipt.mask : 0); break;
      case 'repeat':
        if (state.step === 2 && !state.receipt.missing) review(state.receipt.mask);
        break;
      case 'close': archive.close(); break;
      case 'ask-reset':
        state.resetAsked = true;
        showArchive('keepData');
        break;
      case 'keep':
        state.resetAsked = false;
        showArchive('askReset');
        break;
      case 'reset':
        if (archive.open && state.resetAsked) perform({type: 'reset', nextEpoch: ActionStore.nonce()}, () => {
          archive.close();
          choose();
          notify('本地演示已重置。');
        });
        break;
    }
  });

  surface.addEventListener('change', event => {
    const input = event.target;
    if (!input.matches('input[data-phase]')) return;
    const key = state.step === 1 ? 'confirmed' : 'mask';
    const bit = Number(input.dataset.bit);
    if (state.busy) {
      input.checked = Boolean(state[key] & bit);
      return;
    }
    dismissNotice();
    state[key] = input.checked ? state[key] | bit : state[key] & ~bit;
    if (state.step === 1) state.confirmed &= state.mask;
    update();
    say(el('actionCount').textContent + '。' + el('guard').textContent);
  });
  document.addEventListener('keydown', event => {
    if (event.repeat && ['Enter',' '].includes(event.key)) event.preventDefault();
    if (event.key !== 'Escape') return;
    if (archive.open) {
      if (state.resetAsked || state.busy) {
        event.preventDefault();
        if (!state.busy) {
          state.resetAsked = false;
          showArchive('askReset');
        }
      }
      return;
    }
    if (state.step === 1) {
      event.preventDefault();
      cancel();
    } else dismissNotice();
  });
  archive.addEventListener('cancel', event => {
    if (state.busy) event.preventDefault();
  });
  archive.addEventListener('close', () => { state.resetAsked = false; });
  window.addEventListener('focus', refresh);
  window.addEventListener('pageshow', event => { if (event.persisted) refresh(); });
  document.addEventListener('visibilitychange', () => { if (!document.hidden) refresh(); });

  async function boot() {
    try {
      store = await ActionStore.connect();
      state.model = (await store.run()).model;
      if (!store.persistent) {
        el('storage').hidden = false;
        el('storage').textContent = '此浏览器未开放本地存储。当前仅在本页演示，刷新后记录将清空。';
      }
      state.busy = false;
      paint(false);
    } catch {
      surface.setAttribute('aria-busy', 'false');
      surface.innerHTML = '<section class="startup panel"><h1>无法打开本地演示</h1><p>原有数据未被覆盖。请关闭其他演示页面或检查浏览器存储权限，再重新载入。</p><button class="secondary" id="retry">重新载入</button></section>';
      el('retry').addEventListener('click', () => location.reload());
    }
  }
  boot();
})();
