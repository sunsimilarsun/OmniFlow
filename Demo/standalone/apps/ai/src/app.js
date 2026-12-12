function startDemo() {

  const engine = createEngine();
  const $ = (query, root = document) => root.querySelector(query);
  const $$ = (query, root = document) => Array.from(root.querySelectorAll(query));
  const view = $('#view'), sheet = $('#sheet'), aux = $('#aux');
  const storePrefix = 'omniflow.ai.demo.v1.';
  const targets = {notes: {label: '笔记', app: 'Notes', icon: 'note'}, todo: {label: '待办', app: 'Todo', icon: 'todo'}};
  const scope = {draft: engine.draft, targets: engine.targets, records: engine.records};
  let volatile = false;
  const memory = Object.create(null);
  let selection, result = null, preview = null, transfer = null;
  let timer = null, toastTimer = null;
  const time = ms => {
    const date = new Date(ms);
    const two = x => String(x).padStart(2, '0');
    return `${date.getFullYear()}.${two(date.getMonth() + 1)}.${two(date.getDate())} ${two(date.getHours())}:${two(date.getMinutes())}`;
  };

  function unavailableStorage() {
    volatile = true;
    $('#volatile').hidden = false;
  }
  function read(name) {
    if (!volatile) {
      let raw = null;
      try { raw = localStorage.getItem(storePrefix + name); }
      catch { unavailableStorage(); }
      if (!volatile) {
        try { memory[name] = scope[name](JSON.parse(raw)); }
        catch { memory[name] = scope[name](name === 'targets' ? {} : null); }
      }
    }
    return scope[name](memory[name]);
  }
  function write(name, value) {
    memory[name] = scope[name](value);
    if (!volatile) {
      try { localStorage.setItem(storePrefix + name, JSON.stringify(memory[name])); }
      catch { unavailableStorage(); }
    }
    return memory[name];
  }
  // 即便浏览器拒绝写入，也保留已经读到的演示记录。
  selection = read('draft');
  read('targets');
  read('records');

  function toast(message) {
    clearTimeout(toastTimer);
    const el = $('#toast');
    el.textContent = message;
    el.hidden = false;
    toastTimer = setTimeout(() => { el.hidden = true; }, 2800);
  }
  function announce(text) {
    $('#announce').textContent = text;
  }
  function focusStart() {
    window.scrollTo({top: 0, behavior: 'instant'});
    $('h1', view)?.focus({preventScroll: true});
  }
  function showDialog(dialog, type, title, body, actions = '', extra = '') {
    const open = dialog.open;
    dialog.dataset.type = type;
    dialog.className = `dialog ${type} ${extra}`;
    dialog.innerHTML = `
      <header class="d-head">
        <h2 id="${dialog.id}-title" tabindex="-1">${title}</h2>
        <button class="square-btn" type="button" aria-label="${type === 'working' ? '停止整理' : '关闭'}" data-act="close">${icon('close', 22)}</button>
      </header>
      <div class="d-body">${body}</div>
      ${actions ? `<footer class="d-foot">${actions}</footer>` : ''}`;
    if (!open) dialog.showModal();
    $('h2', dialog).focus({preventScroll: true});
  }
  function dismiss(dialog) {
    if (!dialog.open) return;
    const type = dialog.dataset.type;
    if (type === 'working') {
      clearTimeout(timer);
      timer = null;
      toast('已停止整理，未生成记录');
    }
    if (type === 'review' || type === 'working') step(0);
    if (dialog === sheet) {
      transfer = null;
      preview = null;
    }
    dialog.close();
    dialog.replaceChildren();
    dialog.removeAttribute('data-type');
    if (dialog === aux && sheet.dataset.type === 'transfer') refreshTransfer();
    if (type === 'settings' && result) refreshTargets();
  }
  for (const dialog of [sheet, aux]) {
    dialog.addEventListener('cancel', e => { e.preventDefault(); dismiss(dialog); });
    let outside = false;
    dialog.addEventListener('pointerdown', e => { outside = e.target === dialog; });
    dialog.addEventListener('click', e => {
      if (outside && e.target === dialog) dismiss(dialog);
      outside = false;
    });
  }
  function badge() {
    return `<span class="local-badge">${icon('shield', 15)}本地模拟</span>`;
  }
  function miniSource(x) {
    return `<span class="source-line">${icon(x.icon, 15)}${x.name}<span class="dot">·</span>片段 ${x.number}</span>`;
  }
  function sectionHeader(title, description, current) {
    const steps = ['选择素材', '确认片段', '整理结果'];
    return `<div class="heading">
      <div>
        <div class="heading-title"><h1 tabindex="-1">${title}</h1>${badge()}</div>
        <p>${description}</p>
      </div>
      <ol class="steps" aria-label="整理步骤">${steps.map((label, i) =>
        `<li class="${i < current ? 'done' : ''}" ${i === current ? 'aria-current="step"' : ''}>
          <span>${i < current ? icon('check', 16) : i + 1}</span>${label}
        </li>`).join('')}</ol>
    </div>`;
  }
  function excerpt(text) {
    return text.replace('。', '。<span class="next-sentence">') + '</span>';
  }
  function checkMarkup(id, text, checked, role = 'fragment', description = '') {
    return `<label class="select-row">
      <input type="checkbox" data-check="${role}" value="${id}" ${checked ? 'checked' : ''}>
      <span class="mark-box">${icon('check', 16)}</span>
      <span class="option-content">${text}${description}</span>
    </label>`;
  }
  function step(current) {
    $$('.steps li', view).forEach((li, i) => {
      if (i === current) li.setAttribute('aria-current', 'step');
      else li.removeAttribute('aria-current');
      li.classList.toggle('done', i < current);
      $('span', li).innerHTML = i < current ? icon('check', 16) : String(i + 1);
    });
  }

  function renderSelection(focus = true) {
    document.title = '选材与整理 · OmniFlow AI';
    result = null;
    view.innerHTML = `
      ${sectionHeader('选材与整理', '勾选片段，确认后按本地规则整理，不调用模型。', 0)}
      <div class="workspace">
        <section class="materials" aria-labelledby="source-title">
          <div class="line-title">
            <h2 id="source-title">示例来源</h2>
            <span class="muted small">可跨来源勾选</span>
          </div>
          <div class="sources" role="tablist" aria-labelledby="source-title">
            ${engine.sources.map(s => `
              <button type="button" class="source-card" id="tab-${s.id}" role="tab" aria-controls="fragment-panel"
                      aria-selected="false" data-act="source" data-id="${s.id}">
                <span class="art">${$('#art-' + s.id).innerHTML}</span>
                <span class="tag-count" aria-hidden="true" hidden></span>
                <span class="source-info">
                  <strong>${s.name}</strong>
                  <span class="source-type">${icon(s.icon, 15)}${s.type}</span>
                </span>
              </button>`).join('')}
          </div>
          <section id="fragment-panel" role="tabpanel">
            <div class="line-title">
              <h2>选择片段</h2>
              <button type="button" data-act="select-group" class="text-btn" id="select-group"></button>
            </div>
            <div id="fragments"></div>
          </section>
        </section>
        <aside class="picked-panel" aria-labelledby="picked-title">
          <div class="line-title">
            <h2 id="picked-title">${icon('stack', 21)}已选片段<span class="count" id="selected-count"></span></h2>
            <button type="button" class="text-btn" data-act="clear" id="clear" aria-label="清空已选片段">清空</button>
          </div>
          <div id="picked"></div>
          <div class="preview-bar">
            <div class="mobile-count" id="mobile-count"></div>
            <button type="button" id="review" class="btn primary" data-act="review" aria-haspopup="dialog">预览片段${icon('arrow')}</button>
            <p class="hint">${icon('lock', 15)}仅整理你确认的内容</p>
          </div>
        </aside>
      </div>`;
    renderFragments();
    updateSelection();
    if (focus) focusStart();
  }
  function activeParts() {
    return engine.all.filter(x => x.source === selection.source);
  }
  function renderFragments() {
    $$('.source-card', view).forEach(tab => {
      const active = tab.dataset.id === selection.source;
      tab.tabIndex = active ? 0 : -1;
      tab.setAttribute('aria-selected', String(active));
    });
    $('#fragment-panel').setAttribute('aria-labelledby', 'tab-' + selection.source);
    $('#fragments').innerHTML = activeParts().map(x => checkMarkup(x.id, excerpt(x.text), selection.ids.includes(x.id))).join('');
  }
  function changeSource(id) {
    selection = write('draft', {...selection, source: id});
    renderFragments();
    updateSelection();
    $('#tab-' + selection.source).focus({preventScroll: true});
  }
  function updateSelection() {
    const {chosen, chars, names} = engine.describe(selection.ids);
    const count = chosen.length;
    const allSelected = activeParts().every(x => selection.ids.includes(x.id));
    $('#select-group').textContent = allSelected ? '取消本组全选' : '全选本组';
    $$('#fragments input', view).forEach(box => { box.checked = selection.ids.includes(box.value); });
    engine.sources.forEach(s => {
      const tab = $('#tab-' + s.id);
      const n = chosen.filter(item => item.source === s.id).length;
      $('.tag-count', tab).hidden = !n;
      $('.tag-count', tab).innerHTML = `${icon('check', 14)}${n}`;
      tab.setAttribute('aria-label', `${s.name}，${s.type}，已选 ${n} 段`);
    });
    $('#review').disabled = count === 0;
    $('#clear').hidden = !count;
    $('#selected-count').textContent = count;
    $('#mobile-count').innerHTML = `${icon('stack', 19)}<span>已选 <b>${count}</b> 段</span>${count ? '<button type="button" class="text-btn" data-act="clear" aria-label="清空已选片段">清空</button>' : ''}`;
    $('#picked').classList.toggle('filled', !!count);
    $('#picked').innerHTML = !count ? `
      <div class="empty">
        ${$('#art-empty').innerHTML}
        <h3>还没有选中片段</h3>
        <p>勾选左侧片段，在这里查看原文</p>
      </div>` : `
      <ol class="picked-list">${chosen.map(x => `
        <li>
          <div>${miniSource(x)}<p>${excerpt(x.text)}</p></div>
          <button type="button" class="square-btn" data-act="remove" data-id="${x.id}" aria-label="移除${x.name}片段 ${x.number}">${icon('close', 18)}</button>
        </li>`).join('')}</ol>
      <div class="picked-meta">${names.length} 个来源<span>·</span>${chars} 字</div>`;
  }
  function choose(ids) {
    selection = write('draft', {...selection, ids});
    updateSelection();
    announce(`共选中 ${selection.ids.length} 段`);
  }
  function toggleGroup() {
    const group = activeParts().map(x => x.id);
    const ids = selection.ids;
    choose(group.every(id => ids.includes(id)) ? ids.filter(id => !group.includes(id)) : ids.concat(group));
  }
  function removePart(id) {
    const idx = selection.ids.indexOf(id);
    choose(selection.ids.filter(x => x !== id));
    const buttons = $$('[data-act="remove"]', view);
    (buttons[Math.min(idx, buttons.length - 1)] || $('#tab-' + selection.source)).focus();
  }
  function showReview() {
    if (!selection.ids.length || sheet.open) return;
    preview = [...selection.ids];
    const {chosen, names, chars} = engine.describe(preview);
    step(1);
    showDialog(sheet, 'review', '确认整理范围', `
      <p class="intro">请核对原文，未勾选的内容不会参与整理。</p>
      <p class="metadata">${names.length} 个来源<span>·</span>${chosen.length} 段<span>·</span>${chars} 字</p>
      <ol class="review-list">${chosen.map(x =>
        `<li>${miniSource(x)}<p>${excerpt(x.text)}</p></li>`).join('')}</ol>
      <div class="callout">${icon('rule', 19)}<div><strong>本地规则</strong><p>首句作为要点，第二句去掉开头的“请”或“记得”和末尾句号，列为待办。不上传、不调用模型。</p></div></div>`,
      `<button type="button" class="btn secondary" data-act="close">返回修改</button>
       <button type="button" class="btn primary" data-act="organize">${icon('sparkle')}确认并整理</button>`);
  }
  function begin() {
    if (sheet.dataset.type !== 'review' || !preview?.length || timer !== null) return;
    const snapshot = [...preview];
    // 短暂的撤销期使停止操作可用。规则本身是同步的，无推理、网络或后台任务。
    showDialog(sheet, 'working', '准备整理', `
      <div class="center-body">
        <div class="status-icon">${icon('rule', 32)}</div>
        <h3>即将整理 ${snapshot.length} 段原文</h3>
        <p>现在可以停止，选中的片段会保留。</p>
        <div class="waiting" aria-hidden="true"></div>
      </div>`,
      `<button type="button" class="btn secondary" data-act="close">停止整理</button>`);
    timer = setTimeout(() => {
      timer = null;
      if (sheet.dataset.type !== 'working' || !sheet.open) return;
      const at = Date.now();
      const record = {
        key: `${at.toString(36)}-${Math.random().toString(36).slice(2, 9)}`,
        at, ids: snapshot, notes: null, todo: null
      };
      const saved = write('records', [record, ...read('records')]);
      sheet.dataset.type = 'finished';
      dismiss(sheet);
      renderResult(saved[0]);
    }, 2000);
  }

  function renderResult(record, focus = true) {
    if (!record) return renderSelection(focus);
    result = record;
    document.title = '整理结果 · OmniFlow AI';
    const {chosen, names, title} = engine.describe(record.ids);
    const lines = engine.organize(record.ids);
    const section = (kind, label, key) => `
      <section class="result-section ${kind}">
        <h2>${icon(kind, 21)}${label}<span class="count">${lines.length}</span></h2>
        <ol class="output-list">
          ${lines.map((line, i) => `<li>
            <span class="order">${String(i+1).padStart(2, '0')}</span>
            <span>${line[key]}</span>
            <button type="button" class="ref" data-act="original" data-id="${line.id}" aria-label="查看原文，${chosen[i].name}片段 ${chosen[i].number}" aria-haspopup="dialog">${chosen[i].name} ${chosen[i].number}${icon('right', 13)}</button>
          </li>`).join('')}
        </ol>
      </section>`;
    view.innerHTML = `
      <button type="button" class="back text-btn" data-act="back">${icon('back', 18)}返回选材</button>
      ${sectionHeader('整理结果', `${title} · ${names.length} 个来源 · ${chosen.length} 段`, 2)}
      <div class="workspace results">
        <div>
          ${section('list', '要点', 'fact')}
          ${section('todo', '待办建议', 'task')}
          <div class="result-info">
            <span>${icon('clock', 15)}${time(record.at)}</span>
            <button type="button" class="text-btn" data-act="rules">${icon('info', 16)}查看规则</button>
          </div>
        </div>
        <aside class="send-card" aria-label="转存操作">
          <h2>转存预览</h2>
          <p class="muted description">分别预览和确认，内容只保存在本演示的记录中。</p>
          <div class="send-actions">
            ${Object.keys(targets).map((type) => `<button type="button" class="destination ${type}" data-act="transfer" data-id="${type}" aria-haspopup="dialog"></button>`).join('')}
          </div>
          <button type="button" class="text-btn" data-act="settings">${icon('sliders', 17)}模拟目标可用性</button>
        </aside>
      </div>`;
    refreshTargets();
    if (focus) focusStart();
  }
  function refreshTargets() {
    if (!result) return;
    const state = read('targets');
    Object.entries(targets).forEach(([type, dest]) => {
      const btn = $('.destination.' + type);
      const existing = result[type];
      const action = (existing ? '查看' : '预览') + dest.label;
      const status = existing ? '已模拟保存' : !state[type] ? '目标不可用' : type === 'notes' ? '1 篇笔记' : `${result.ids.length} 条待办`;
      btn.classList.toggle('offline', !state[type] && !existing);
      btn.classList.toggle('existing', !!existing);
      btn.setAttribute('aria-label', `${action}，${status}`);
      btn.innerHTML = `
        <span class="dest-icon">${icon(existing ? 'saved' : dest.icon, 23)}</span>
        <span class="dest-copy"><strong>${action}</strong><small>${status}</small></span>
        ${icon('right', 18)}`;
    });
  }
  function original(id) {
    if (!result?.ids.includes(id)) return;
    const item = engine.parts([id])[0];
    showDialog(sheet, 'original', '片段原文', `
      <div class="original-copy">${miniSource(item)}<p>${excerpt(item.text)}</p></div>
      <p class="muted">${item.type}示例 · 此处仅显示你确认过的片段。</p>`,
      `<button type="button" class="btn secondary" data-act="close">返回结果</button>`);
  }
  function rules() {
    showDialog(sheet, 'rules', '整理规则', `
      <ol class="rule-list">
        <li><strong>按勾选顺序排列</strong><p>只处理确认页展示的示例原文，保留片段与出处的对应关系。</p></li>
        <li><strong>按句号分成两句</strong><p>每段首句列入要点。第二句去掉开头的“请”或“记得”和末尾句号，列为待办建议。</p></li>
        <li><strong>预览后单独确认</strong><p>笔记包含标题、要点和待办。待办可逐条选择，不会自动设置提醒。</p></li>
      </ol>
      <div class="callout">${icon('shield')}本地规则模拟，不调用模型，不连接真实应用。</div>`,
      `<button type="button" class="btn secondary" data-act="close">知道了</button>`);
  }
  function previewContent(record, type, saved) {
    if (type === 'notes') {
      const note = engine.note(record.ids);
      return `<article class="note-preview"><h3>${note.title}</h3><p>${note.body}</p></article>`;
    }
    const ids = saved ? record.todo.ids : record.ids;
    return `<div class="todo-preview">
      <div class="line-title"><h3>${saved ? '已保存待办' : '选择要创建的待办'}</h3><span id="todo-count"></span></div>
      ${engine.organize(ids).map(x => saved ? `<p class="task-line">${icon('todo', 18)}${x.task}</p>` : checkMarkup(x.id, x.task, transfer.ids.includes(x.id), 'todo')).join('')}
      <p class="muted small">仅保存待办标题，不创建系统提醒。</p>
    </div>`;
  }
  function openTransfer(type) {
    if (!result || !Object.hasOwn(targets, type)) return;
    const current = read('records').find(x => x.key === result.key);
    if (!current) return missing();
    result = current;
    refreshTargets();
    const dest = targets[type];
    const saved = result[type];
    transfer = {key: result.key, type, ids: [...(saved?.ids || result.ids)]};
    const status = saved ? `<span class="good">${icon('saved', 16)}已模拟保存</span>` :
      `<button type="button" class="text-btn" data-act="settings" aria-haspopup="dialog">${icon('sliders', 16)}演示设置</button>`;
    showDialog(sheet, saved ? 'stored' : 'transfer', (saved ? '已保存的' : '预览转为') + dest.label, `
      <div class="target-line">
        <span class="target-app">${icon(dest.icon, 20)}${dest.label} <span>${dest.app}</span></span>
        ${status}
      </div>
      <p class="warning" id="blocked" role="alert" hidden></p>
      ${previewContent(result, type, !!saved)}
      <p class="hint">${icon('lock', 16)}${saved ? `${time(saved.at)} · 仅本演示可见` : '确认后仅写入本地演示记录，不会打开真实应用。'}</p>`,
      saved ? `<button type="button" class="btn secondary" data-act="close">返回结果</button>` :
      `<button type="button" class="btn secondary" data-act="close">取消</button>
       <button type="button" class="btn primary" id="commit" data-act="commit"></button>`);
    refreshTransfer();
  }
  function refreshTransfer() {
    if (!transfer) return;
    const {key, type, ids} = transfer;
    const count = $('#todo-count', sheet);
    if (count) count.textContent = `${sheet.dataset.type === 'stored' ? '' : '已选 '}${ids.length} 条`;
    if (sheet.dataset.type !== 'transfer') return;
    const record = read('records').find(x => x.key === key);
    const available = read('targets')[type];
    const warning = $('#blocked', sheet);
    const confirm = $('#commit', sheet);
    const empty = type === 'todo' && !ids.length;
    const reason = !record ? '整理记录已被移除，请重新选材。' :
      record[type] ? '此记录已在另一个页面保存，无需重复写入。' :
      !available ? `${targets[type].label}目标不可用，未写入任何内容。可在“演示设置”中恢复。` :
      empty ? '至少选择一条待办后才能创建。' : '';
    warning.hidden = !reason;
    warning.textContent = reason;
    confirm.disabled = !!reason;
    confirm.textContent = type === 'notes' ? '确认保存笔记' : `确认创建 ${ids.length} 条`;
  }
  function commit() {
    if (sheet.dataset.type !== 'transfer' || !transfer) return;
    const {key, type, ids} = transfer;
    const items = read('records');
    const index = items.findIndex(x => x.key === key);
    const ordered = type === 'todo' && index !== -1 ? items[index].ids.filter(id => ids.includes(id)) : [];
    const update = engine.prepareTransfer(items[index], type, ordered, read('targets'), Date.now());
    if (!update.value) return refreshTransfer();
    items[index] = update.value;
    result = write('records', items)[index];
    refreshTargets();
    const summary = type === 'notes' ? '已保存 1 篇笔记' : `已创建 ${ordered.length} 条待办`;
    showDialog(sheet, 'receipt', '模拟转存完成', `
      <div class="center-body">
        <div class="status-icon">${icon('saved', 34)}</div>
        <h3>${summary}</h3>
        <p>${volatile ? '仅本页可见，刷新后可能丢失。' : '可在整理记录中查看本次保存的内容。'}</p>
        <p>未写入真实的 ${targets[type].app} 应用。</p>
      </div>`,
      `<button type="button" class="btn secondary" data-act="show-saved">查看${targets[type].label}</button>
       <button type="button" class="btn primary" data-act="close">完成</button>`);
  }

  function settings() {
    if (aux.open) return;
    const state = read('targets');
    showDialog(aux, 'settings', '演示设置', `
      <h3>模拟目标可用性</h3>
      <p class="intro">关闭后仍可预览，确认写入会被阻止。已保存的内容不受影响。</p>
      <div class="switches">
        ${Object.entries(targets).map(([type, dest]) => `
          <label class="switch-row">
            <span class="dest-icon">${icon(dest.icon, 21)}</span>
            <span class="switch-copy">${dest.label} ${dest.app}<small>${state[type] ? '可用' : '不可用'}</small></span>
            <input type="checkbox" role="switch" aria-label="${dest.label}目标可用" value="${type}" data-check="target" ${state[type] ? 'checked' : ''}>
            <span class="toggle"></span>
          </label>`).join('')}
      </div>
      <div class="callout">${icon('shield', 20)}<div><strong>数据范围</strong>
        <p>仅使用内置示例，不调用模型、不读取个人文件，也不连接其他应用。</p>
        <p id="save-mode">${volatile ? '浏览器存储受限。新操作只在本页有效，刷新后可能丢失。' : '勾选、设置和整理记录保存在当前浏览器，可在“整理记录”中清除记录。'}</p>
      </div></div>`,
      `<button type="button" class="btn primary" data-act="close">完成</button>`);
  }
  function toggleAvailability(input) {
    const type = input.value;
    if (!Object.hasOwn(targets, type)) return;
    const state = read('targets');
    state[type] = input.checked;
    write('targets', state);
    $('small', input.closest('label')).textContent = state[type] ? '可用' : '不可用';
    if (volatile) $('#save-mode').textContent = '浏览器存储受限。新操作只在本页有效，刷新后可能丢失。';
    refreshTransfer();
  }
  function showHistory() {
    const entries = read('records');
    showDialog(sheet, 'history', '整理记录', entries.length ? `
      <p class="intro">共 ${entries.length} 次整理${volatile ? ' · 新记录仅在本页有效' : ' · 保存在当前浏览器'}</p>
      <ol class="record-list">
        ${entries.map(x => {
          const info = engine.describe(x.ids);
          const saved = [x.notes ? '1 篇笔记' : '', x.todo ? `${x.todo.ids.length} 条待办` : ''].filter(Boolean);
          return `<li>
            <button type="button" class="record" data-act="open-record" data-id="${x.key}">
              <span class="dest-icon">${icon('rule', 21)}</span>
              <span class="record-copy">
                <strong>${info.title} · ${x.ids.length} 段</strong>
                <small>${time(x.at)}</small>
                ${saved.length ? `<span class="good">${icon('saved', 14)}${saved.join(' · ')}</span>` : ''}
              </span>
              ${icon('right', 18)}
            </button>
          </li>`;
        }).join('')}
      </ol>` : `
      <div class="center-body">
        <div class="status-icon">${icon('history', 31)}</div>
        <h3>还没有整理记录</h3>
        <p>确认片段并完成整理后，结果会出现在这里。</p>
      </div>`, entries.length ?
      `<button type="button" class="btn danger-quiet" data-act="confirm-clear">${icon('trash', 17)}清空记录</button>
       <button type="button" class="btn secondary" data-act="close">关闭</button>` :
      `<button type="button" class="btn secondary" data-act="close">返回</button>`);
  }
  function confirmClear() {
    showDialog(aux, 'confirm-clear', '清空整理记录？', `
      <p class="intro">这会删除本演示的全部整理结果及对应的模拟笔记和待办，无法恢复。当前勾选和演示设置会保留。</p>`,
      `<button type="button" class="btn secondary" data-act="close">取消</button>
       <button type="button" class="btn danger" data-act="delete-all">确认清空</button>`);
  }
  function clearHistory() {
    write('records', []);
    dismiss(aux);
    dismiss(sheet);
    if (result) renderSelection();
    toast(volatile ? '已清除本页记录，浏览器存储受限' : '已清空演示记录');
  }
  function missing() {
    dismiss(aux);
    dismiss(sheet);
    renderSelection();
    toast('记录已移除，当前勾选已保留');
  }
  function openRecord(id) {
    const record = read('records').find(r => r.key === id);
    if (!record) return missing();
    dismiss(sheet);
    renderResult(record);
  }
  function watchChange(event) {
    if (event.key !== null && !event.key.startsWith(storePrefix)) return;
    if (volatile) return;
    if (event.key === null || event.key === storePrefix + 'targets') {
      const state = read('targets');
      $$('#aux [data-check="target"]').forEach(input => {
        input.checked = state[input.value];
        $('small', input.closest('label')).textContent = input.checked ? '可用' : '不可用';
      });
      refreshTargets();
      refreshTransfer();
    }
    if (event.key === null || event.key === storePrefix + 'records') {
      if (result) {
        const current = read('records').find(r => r.key === result.key);
        if (current) {
          result = current;
          refreshTargets();
        } else if (!sheet.open && !aux.open) missing();
        refreshTransfer();
      }
      if (sheet.dataset.type === 'history' && !aux.open) showHistory();
    }
  }

  document.addEventListener('change', e => {
    const input = e.target;
    if (!input.matches('input[data-check]')) return;
    const update = list => input.checked ? list.concat(input.value) : list.filter(id => id !== input.value);
    switch (input.dataset.check) {
      case 'fragment':
        choose(update(selection.ids));
        break;
      case 'target':
        toggleAvailability(input);
        break;
      case 'todo':
        if (transfer && transfer.type === 'todo') {
          transfer.ids = engine.clean(update(transfer.ids));
          refreshTransfer();
        }
        break;
    }
  });
  document.addEventListener('click', e => {
    const button = e.target.closest('button[data-act]');
    if (!button || button.disabled) return;
    const {act, id} = button.dataset;
    switch (act) {
      case 'history': showHistory(); break;
      case 'settings': settings(); break;
      case 'close': dismiss(button.closest('dialog')); break;
      case 'source': changeSource(id); break;
      case 'select-group': toggleGroup(); break;
      case 'remove': removePart(id); break;
      case 'clear': choose([]); $('#tab-' + selection.source).focus(); break;
      case 'review': showReview(); break;
      case 'organize': begin(); break;
      case 'original': original(id); break;
      case 'rules': rules(); break;
      case 'back': renderSelection(); break;
      case 'transfer': openTransfer(id); break;
      case 'commit': commit(); break;
      case 'show-saved': if (transfer) openTransfer(transfer.type); break;
      case 'open-record': openRecord(id); break;
      case 'confirm-clear': confirmClear(); break;
      case 'delete-all': if (aux.dataset.type === 'confirm-clear') clearHistory(); break;
    }
  });
  document.addEventListener('keydown', e => {
    if (e.altKey || e.ctrlKey || e.metaKey || !e.target.matches('[role="tab"]')) return;
    const tabs = $$('.source-card', view);
    const current = tabs.indexOf(e.target);
    const next = {
      ArrowLeft: (current - 1 + tabs.length) % tabs.length,
      ArrowRight: (current + 1) % tabs.length,
      Home: 0, End: tabs.length - 1
    };
    if (!Object.hasOwn(next, e.key)) return;
    e.preventDefault();
    changeSource(tabs[next[e.key]].dataset.id);
  });
  window.addEventListener('storage', watchChange);
  window.addEventListener('pagehide', () => {
    if (sheet.dataset.type === 'working') dismiss(sheet);
  });
  $$('[data-icon]').forEach(node => { node.innerHTML = icon(node.dataset.icon); });
  renderSelection(false);
}
