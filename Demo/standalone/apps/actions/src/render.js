/* All interpolated values are static copy, validated numbers, or display labels from known states. */
const View = (() => {
  'use strict';
  const {sample, targets, selected, count, items} = ActionModel;
  const paths = {
    arrow: 'M4 12h16m-7-7 7 7-7 7',
    right: 'M9 5l7 7-7 7',
    down: 'M5 9l7 7 7-7',
    check: 'm5 12 4.5 4.5L19 7',
    close: 'M6 6l12 12M6 18 18 6',
    book: 'M12 6C9 4 6 4 2 5v14c4-1 7-1 10 1 3-2 6-2 10-1V5c-4-1-7-1-10 1Zm0 0v14',
    notes: 'M5 3h14a1 1 0 0 1 1 1v10l-7 7H5a1 1 0 0 1-1-1V4a1 1 0 0 1 1-1Z M13 21v-6a1 1 0 0 1 1-1h6M8 8h8m-8 4h3',
    todo: 'M20 11v7a3 3 0 0 1-3 3H6a3 3 0 0 1-3-3V7a3 3 0 0 1 3-3h9m-7 8 4 4L21 5',
    shield: 'M12 2c3 2 5 3 9 3v5c0 6-4 10-9 12-5-2-9-6-9-12V5c4 0 6-1 9-3Zm-4 9 3 3 5-5',
    scope: 'M4 9V5a1 1 0 0 1 1-1h4m6 0h4a1 1 0 0 1 1 1v4m0 6v4a1 1 0 0 1-1 1h-4m-6 0H5a1 1 0 0 1-1-1v-4m4-3a4 4 0 1 0 8 0 4 4 0 1 0-8 0Z',
    storage: 'M4 10v10h16V10M3 4h18v5H3ZM9 13h6',
    lock: 'M6 10h12a2 2 0 0 1 2 2v7a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2v-7a2 2 0 0 1 2-2ZM7 10V7a5 5 0 1 1 10 0v3m-5 4v3',
    warning: 'M12 8v5m0 3.5v.1M2 12a10 10 0 1 0 20 0 10 10 0 1 0-20 0Z',
    success: 'M2 12a10 10 0 1 0 20 0 10 10 0 1 0-20 0ZM7 12l3.5 3.5L17 9',
    repeat: 'M4 10a8 8 0 1 1 1 7m-1-13v6h6',
    receipt: 'M5 22V3l3 2 4-2 4 2 3-2v19l-3-2-4 2-4-2ZM9 10h6m-6 4h4'
  };

  const icon = (name, css = '') => `<svg class="icon ${css}" aria-hidden="true" viewBox="0 0 24 24"><path d="${paths[name]}"/></svg>`;
  const appIcon = target => `<span class="app-icon ${target.id}">${icon(target.id)}</span>`;
  const number = event => '#' + String(event.number).padStart(4, '0');
  function when(time) {
    const at = new Date(time);
    const two = value => String(value).padStart(2, '0');
    return `${at.getFullYear()}/${two(at.getMonth()+1)}/${two(at.getDate())}  ${two(at.getHours())}:${two(at.getMinutes())}:${two(at.getSeconds())}`;
  }
  const names = mask => selected(mask).map(item => item.name).join('、');
  const destination = target => `<b>${target.name}</b><span class="route-sep">/</span>${target.shelf}`;
  function payload(target) {
    return target.id === 'notes'
      ? `<p class="payload-title">${sample.title}</p><p>${sample.excerpt}</p>`
      : `<p class="task-line">${sample.todo}</p>`;
  }
  function heading(step, skipped) {
    const stages = ['选择', '确认', '回执'];
    const titles = ['动作预览', '核对范围', '执行回执'];
    return `<div class="page-title">
      <h1 id="heading" tabindex="-1">${titles[step]}</h1>
      <ol aria-label="执行进度" class="stepper">${stages.map((stage, index) =>
        `<li class="${index === step ? 'here' : skipped && index === 1 ? 'skip' : index < step ? 'done' : ''}" ${index === step ? 'aria-current="step"' : ''}>
        <span>${skipped && index === 1 ? '–' : index < step ? icon('check') : index + 1}</span>${stage}${skipped && index === 1 ? '<span class="sr-only">已跳过</span>' : ''}</li>`).join('')}</ol>
    </div>`;
  }
  function sampleCard() {
    return `<article class="sample" aria-label="本地示例">
      <div class="copy">
        <div class="eyebrow">${icon('book')}本地示例<span>·</span>自然手记</div>
        <h2>${sample.title}</h2><p>${sample.excerpt}</p>
      </div>
      <div id="sceneBox"></div>
    </article>`;
  }

  function checkbox(target, phase, mask) {
    const isReview = phase === 'confirm';
    const label = (isReview ? '确认' : '选择') + target.action + '到 ' + target.name;
    return `<span class="tick-control">
      <input type="checkbox" id="${phase}-${target.id}" data-phase="${phase}" data-bit="${target.bit}"
        aria-label="${label}" aria-describedby="info-${target.id}" ${mask & target.bit ? 'checked' : ''}>
      <span class="box">${icon('check')}</span>
      ${isReview ? '<span class="tick-name">确认此项</span>' : ''}
    </span>`;
  }

  function selection(state) {
    return `${sampleCard()}
      <section class="action-list" aria-labelledby="actionHeading">
        <div class="section-title"><h2 id="actionHeading">选择动作</h2>
          <span id="actionCount" class="counter"></span>
        </div>
        <div class="choice-list">
          ${targets.map(t => `<label class="choice panel" for="pick-${t.id}">
            ${appIcon(t)}
            <span class="choice-text"><span class="choice-title"><strong>${t.action}</strong>${icon('arrow')}<span>${t.name}</span></span>
              <span class="summary" id="info-${t.id}">${t.summary}</span></span>
            ${checkbox(t, 'pick', state.mask)}
          </label>`).join('')}
        </div>
      </section>`;
  }

  function confirmation(state) {
    const repeated = selected(state.mask).filter(t => items(state.model, t.bit).length).map(t => t.name).join('、');
    return `<section class="review-list" aria-labelledby="approvalTitle">
      <div class="section-title"><h2 id="approvalTitle">逐项确认</h2><span id="actionCount" class="counter"></span></div>
      <p class="sub">只会新增下列内容，已有记录不会被覆盖。</p>
      ${repeated ? `<p class="repeat-warning">${icon('repeat')}<span>${repeated} 已有相同内容。再次执行会新增一份。</span></p>` : ''}
      <div class="choice-list">
      ${selected(state.mask).map(t => `<label class="choice review-choice panel" for="confirm-${t.id}">
        <span class="review-top">${appIcon(t)}<span class="choice-text">
          <strong>${t.action}</strong><span class="summary">${destination(t)}</span>
        </span>
        ${checkbox(t, 'confirm', state.confirmed)}</span>
        <span class="payload" id="info-${t.id}">${payload(t).replaceAll('<p', '<span').replaceAll('</p>', '</span>')}</span>
      </label>`).join('')}
      </div>
    </section>`;
  }

  function scope(state) {
    const list = state.step === 1 ? selected(state.mask) : targets;
    return `<section class="scope panel" aria-labelledby="scopeHeading">
      <div class="scope-title"><h2 id="scopeHeading">${icon('scope')}目标范围</h2>
        <span class="switch-tip">关闭开关可模拟缺失</span></div>
      <div class="scope-list">
      ${list.map(t => `<div class="scope-row" id="target-${t.id}">
        <div class="scope-copy"><div class="route">${destination(t)}</div>
          <div class="write-label" id="write-${t.id}"></div>
        </div>
        <button type="button" class="switch" role="switch" data-toggle="${t.bit}" id="toggle-${t.id}"
          aria-label="模拟 ${t.name} 可用" aria-checked="${Boolean(state.model.available & t.bit)}">
          <span class="toggle-caption"></span><span class="knob" aria-hidden="true"></span>
        </button>
      </div>`).join('')}
      </div>
      <div class="guard" id="guard" role="note"></div>
      <div class="dock ${state.step === 1 ? 'confirm-dock' : ''}">
        <div class="mobile-block" id="blockMobile" hidden></div><div class="dock-inner">
          ${state.step === 1 ? '<button class="secondary" type="button" data-act="cancel" id="cancel">取消执行</button>'
            : '<div class="mobile-count"><b id="countMobile"></b><span id="mobileHint">仅本地模拟</span></div>'}
          <button type="button" class="primary" data-act="${state.step === 1 ? 'execute' : 'review'}" id="advance" aria-describedby="guard" disabled></button>
        </div>
      </div>
    </section>`;
  }

  function results(model) {
    return `<section class="inventory panel" aria-labelledby="resultHeading">
      <h2 id="resultHeading">${icon('storage')}本地结果</h2>
      <div class="inventory-list">
        ${targets.map(t => `<button type="button" class="inventory-button" data-tab="${t.id}" aria-haspopup="dialog" id="open-${t.id}" aria-label="查看 ${t.name} 本地结果">
          <span><b data-total="${t.id}">${items(model,t.bit).length}</b>${t.unit}</span>${icon('right')}
        </button>`).join('')}
      </div>
    </section>`;
  }
  function outcome(event, target) {
    if (!event.missing) return target.done;
    return event.missing & target.bit ? '目标缺失' : '整批未写入';
  }

  function receiptDetails(event) {
    return selected(event.mask).map(t => `<article class="entry ${event.missing ? 'blocked' : ''}">
      <div class="review-top">${appIcon(t)}<span class="choice-text">
        <strong>${t.action}</strong><span class="summary">${destination(t)}</span></span>
        <span class="result-status">${outcome(event, t)}</span>
      </div>
      <div class="payload">${payload(t)}</div>
    </article>`).join('');
  }

  function receiptPage(state) {
    const e = state.receipt;
    const ok = e.missing === 0;
    const explanation = ok ? `${count(e.mask)} 项动作已完成，仅写入本地示例。`
      : `${names(e.missing)} 目标缺失。所选 ${count(e.mask)} 项均未写入。`;
    return `<div class="layout receipt-layout">
      <div class="left-column">
        <section class="receipt-banner ${ok ? 'success' : 'blocked'}">
          ${icon(ok ? 'success' : 'warning')}
          <div><h2>${ok ? '执行成功' : '整批已拒绝'}</h2>
            <p>${explanation}</p>
            <p class="receipt-meta">${number(e)} <span>·</span> ${when(e.time)}</p>
          </div>
        </section>
        <section class="detail panel" aria-label="本次动作结果">${receiptDetails(e)}</section>
      </div>
      <aside class="right-column">
        <section class="next panel">
          <h2>${icon('receipt')}本次写入</h2>
          <div class="totals">${targets.map(t => `<div><span>${t.name}<span class="shelf"> · ${t.shelf}</span></span>
            <b data-written="${t.id}">+${!e.missing && (e.mask & t.bit) ? 1 : 0}</b></div>`).join('')}</div>
          <p class="sub">${ok ? '再次执行需要重新确认，每项会另加一份。' : '恢复缺失的目标，或取消勾选相应动作后再试。'}</p>
          <div class="next-actions">
            <button class="primary" data-act="back" type="button">${ok ? '重新选择动作' : '返回调整目标'}${icon('arrow')}</button>
            ${ok ? `<button class="secondary" data-act="repeat" type="button" aria-label="再次执行此组动作">${icon('repeat')}<span>再次执行<span class="expand">此组动作</span></span></button>` : ''}
          </div>
        </section>
        ${results(state.model)}
      </aside>
    </div>`;
  }
  function screen(state) {
    return heading(state.step, state.receipt?.stage === 'review') + (state.step === 2 ? receiptPage(state)
      : `<div class="layout">
          <div class="left-column">${state.step === 0 ? selection(state) : confirmation(state)}</div>
          <aside class="right-column">${scope(state)}${results(state.model)}</aside>
        </div>`);
  }

  function updateScope(state) {
    const el = id => document.getElementById(id);
    const review = state.step === 1;
    const active = count(state.mask);
    const checked = count(state.confirmed);
    const missing = state.mask & ~state.model.available;
    el('actionCount').textContent = review ? `已确认 ${checked} / ${active}` : `已选 ${active} / 2`;
    if (!review) {
      el('countMobile').textContent = `已选 ${active} 项`;
      el('mobileHint').textContent = missing ? '将整批拒绝' : '仅本地模拟';
      el('mobileHint').classList.toggle('warn', Boolean(missing));
    }
    el('blockMobile').hidden = !review || !missing;
    el('blockMobile').textContent = review && missing ? '目标缺失，继续仅生成拒绝回执。' : '';
    for (const t of targets) {
      const button = el('toggle-' + t.id);
      if (!button) continue;
      const on = Boolean(state.model.available & t.bit);
      const chosen = Boolean(state.mask & t.bit);
      button.setAttribute('aria-checked', String(on));
      button.querySelector('.toggle-caption').textContent = on ? '可用' : '缺失';
      const row = el('target-' + t.id);
      row.classList.toggle('included', chosen);
      row.classList.toggle('missing', chosen && !on);
      el('write-' + t.id).textContent = !chosen ? '本次不写入' :
        !on ? '目标缺失，无法写入' : missing ? '本批不会写入' : `将新增 1 ${t.unit}`;
    }
    const guard = el('guard');
    guard.classList.toggle('warn', !!missing);
    guard.innerHTML = missing
      ? `${icon('warning')}<span>${names(missing)} 缺失，整批将被拒绝。</span>`
      : `${icon('shield')}<span>任一已选目标缺失，整批不写入。</span>`;
    const advance = el('advance');
    advance.disabled = !active || (review && checked !== active) || state.busy;
    advance.innerHTML = review
      ? `确认执行 ${active} 项${icon('check')}`
      : `核对范围${icon('arrow')}`;
  }

  function logBody(model, tab) {
    const all = tab === 'all';
    const target = targets.find(t => t.id === tab);
    const events = all ? model.log : items(model, target.bit);
    if (!events.length) return `<div class="empty">
      ${icon(all ? 'receipt' : target.id)}
      <h3>${all ? '还没有执行记录' : '暂无' + target.unit.slice(1)}</h3>
      <p>${all ? '完成或拒绝的批次会显示在这里。' : '成功写入的本地示例会显示在这里。'}</p>
    </div>`;
    return [...events].reverse().map(e => all
      ? `<details class="log-entry">
        <summary><span class="stamp ${e.missing ? 'bad' : ''}">${icon(e.missing ? 'warning' : 'success')}</span>
          <span class="log-copy"><strong>${e.missing ? '整批已拒绝' : '执行成功'} · ${names(e.mask)}</strong>
          <span class="receipt-meta">${number(e)} · ${when(e.time)}</span></span>${icon('down')}</summary>
        <div class="log-details">${e.missing ? `<p class="why">${names(e.missing)} 缺失，未写入任何目标。</p>` : ''}
          ${receiptDetails(e)}</div></details>`
      : `<article class="item-entry"><div class="item-header">
          <strong>${destination(target)}</strong><span>${target.id === 'todo' ? '待处理' : '已保存'}</span>
        </div>
        <div class="payload">${payload(target)}</div>
        <p class="receipt-meta">${number(e)} · ${when(e.time)}</p>
      </article>`).join('');
  }

  function archive(model, tab, confirmReset, persistent) {
    const close = `<button type="button" class="square" id="closeArchive" data-act="close" aria-label="关闭执行记录">${icon('close')}</button>`;
    if (confirmReset) return `<div class="dialog-head"><h2 id="archiveTitle">重置本地演示？</h2>${close}</div>
      <div class="reset-body"><p>将清空本演示的 ${model.log.length} 份回执、${items(model,1).length} 条摘录和 ${items(model,2).length} 项待办，恢复两个目标为可用，并取消当前选择。</p>
      <p>此操作无法撤销。</p></div>
      <div class="reset-actions"><button type="button" class="secondary" id="keepData" data-act="keep">取消</button>
      <button type="button" class="danger" data-act="reset">确认重置</button></div>`;
    const tabs = [['all', '全部', model.log.length], ...targets.map(t => [t.id, t.name, items(model,t.bit).length])];
    return `<div class="dialog-head"><h2 id="archiveTitle">执行记录</h2>${close}</div>
      <div class="filters" role="group" aria-label="查看不同记录">
        ${tabs.map(([id,label,n]) => `<button type="button" id="filter-${id}" data-tab="${id}"
        aria-pressed="${id === tab}">${label} <span>${n}</span></button>`).join('')}
      </div>
      <div class="log-body" tabindex="0" aria-label="本地记录列表">${logBody(model,tab)}</div>
      <div class="dialog-foot"><span>${icon('lock')}${persistent ? '仅保存在此浏览器' : '仅保留在本页'}</span>
        <button type="button" data-act="ask-reset" id="askReset">重置演示</button>
      </div>`;
  }
  return Object.freeze({screen, updateScope, archive, icon});
})();
