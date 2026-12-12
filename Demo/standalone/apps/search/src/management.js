/* Local settings views. The host owns persistence and reads these values for every query. */
(() => {
  'use strict';

  const escape = value => String(value ?? '').replace(/[&<>"']/g, char => ({
    '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;'
  })[char]);

  const kinds = { web: '网页搜索', app: '应用内搜索', open: '快捷入口' };
  const marks = { bing: 'B', wiki: 'W', bili: '哔', network: '⌁' };
  const scopes = [
    { id: 'contacts', name: '联系人', mark: '人', sample: '示例联系人甲', query: '联系人' },
    { id: 'calendar', name: '日程', mark: '日', sample: '周五阅读整理', query: '阅读' }
  ];

  function button(action, id, label, content, className, attrs = '') {
    return `<button type="button" class="${className}" data-manage="${action}"
      data-id="${escape(id)}" aria-label="${escape(label)}" ${attrs}>${content}</button>`;
  }

  function toggle(action, id, label, checked) {
    return button(action, id, label, '<span aria-hidden="true"></span>', 'manage-switch',
      `role="switch" aria-checked="${Boolean(checked)}"`);
  }

  function option(title, detail, control) {
    return `<div class="manage-option"><div class="manage-item"><strong>${escape(title)}</strong>
      <small class="manage-meta">${escape(detail)}</small></div>${control}</div>`;
  }

  function formView(source) {
    const field = (name, label, value, placeholder, max, mode) =>
      `<label class="manage-field">${label}<input name="${name}" type="text" required
        autocomplete="off" inputmode="${mode}" maxlength="${max}" value="${escape(value)}"
        placeholder="${placeholder}"></label>`;
    return `<form class="manage-editor" data-source-form novalidate>
      <h3>${source ? '编辑网页来源' : '新增网页来源'}</h3>
      ${field('name', '来源名称', source?.name, '例如：我的词典', 30, 'text')}
      ${field('alias', '唯一别名', source?.alias, '例如：dict', 20, 'text')}
      ${field('template', 'HTTPS 网址模板', source?.template, 'https://example.org/search?q={query}', 400, 'url')}
      <p class="manage-note">用 {query} 标记关键词在网址中的位置。</p>
      <p class="manage-error" data-field-error role="alert" id="source-field-error" hidden></p>
      <div class="manage-form-actions">
        ${button('cancel-editor', '', '取消编辑', '取消', 'manage-action')}
        <button type="submit" class="manage-action">保存来源</button>
      </div></form>`;
  }

  function deleteView(source, isDefault) {
    return `<div class="manage-editor"><h3>删除「${escape(source.name)}」？</h3>
      <p class="manage-intro">这个自定义网页来源将从列表和底栏中移除。${isDefault ? '删除后，请重新指定默认来源。' : ''}</p>
      <div class="manage-form-actions">
        ${button('cancel-delete', source.id, '取消删除', '取消', 'manage-action')}
        ${button('confirm-delete', source.id, '确认删除来源', '确认删除', 'manage-action manage-danger')}
      </div></div>`;
  }

  function invalidField(draft, sources, editingId) {
    const fold = value => value.normalize('NFKC').trim().toLowerCase();
    const used = new Set(sources.filter(item => item.id !== editingId)
      .flatMap(item => [fold(item.name), fold(item.alias)]));
    if (!draft.name || draft.name.length > 30) return ['name', '请输入 1 至 30 个字符的来源名称。'];
    if (used.has(fold(draft.name))) return ['name', '这个名称已被其他来源或别名使用。'];
    if (!/^[a-zA-Z0-9_-]{1,20}$/.test(draft.alias)) {
      return ['alias', '请输入 1 至 20 位英文字母、数字、下划线或连字符作为别名。'];
    }
    if (used.has(fold(draft.alias))) return ['alias', '这个别名已被其他来源或名称使用。'];
    if (draft.template.length > 400 || !globalThis.SearchEngine.validTemplate(draft.template)) {
      return ['template', '请输入完整的 HTTPS 网址，并在路径或参数中包含 {query}。'];
    }
    return null;
  }

  function sourceOptions(source, settings) {
    if (source.kind === 'open') {
      return `<p class="manage-meta">搜索名称可找到这个入口。点选后预览打开${escape(source.target)}。</p>`;
    }
    const id = source.id;
    const isDefault = settings.defaultId === id;
    const canSelect = source.enabled && source.available && !isDefault;
    const defaultButton = button('default', id, `将${source.name}设为默认`,
      isDefault ? '当前默认' : '设为默认', 'manage-action',
      canSelect ? '' : 'disabled');
    const dock = toggle('dock', id, `${source.dock ? '从底栏隐藏' : '在底栏显示'}${source.name}`, source.dock);
    const parts = [
      option('默认来源', !source.enabled || !source.available ? '启用来源并恢复目标后可用' : '默认提交时使用', defaultButton),
      option('在搜索底栏显示', '轻点底栏来源即可提交当前关键词', dock)
    ];
    if (source.kind === 'app') {
      const available = toggle('available', id, `模拟${source.name}${source.available ? '不可用' : '可用'}`, source.available);
      parts.push(option('模拟目标可用', '关闭后，用 @ 别名提交可查看失败提示', available));
    }
    if (source.custom && source.kind === 'web') {
      parts.push(`<div class="manage-tools">
        ${button('edit', id, `编辑${source.name}`, '编辑来源', 'manage-action')}
        ${button('delete', id, `删除${source.name}`, '删除来源', 'manage-action manage-danger')}
        </div>`);
    }
    return parts.join('');
  }

  function sourceRow(source, settings, expandedId) {
    const { id, name, kind, enabled, available } = source;
    const expanded = expandedId === id;
    const current = settings.defaultId === id ? '<span class="manage-tag">默认</span>' : '';
    const status = !enabled ? '已停用' : !available ? '目标不可用' :
      kind === 'open' ? '仅打开' : source.dock ? '已在底栏' : '已隐藏底栏入口';
    const detailId = `source-options-${escape(id)}`;
    const disclosure = button('expand', id, `${expanded ? '收起' : '展开'} ${name}`,
      `<span class="manage-symbol" aria-hidden="true">${escape(marks[id] || name.slice(0, 1))}</span>
      <span class="manage-item"><strong class="manage-name">${escape(name)} ${current}</strong>
      <small class="manage-meta">${escape(kinds[kind])} · ${kind === 'open' ? '别名 ' : '@'}${escape(source.alias)} · ${status}</small></span>
      <span class="manage-chevron" aria-hidden="true">${expanded ? '⌃' : '⌄'}</span>`,
      'manage-expand', `aria-expanded="${expanded}" aria-controls="${detailId}"`);
    return `<div class="manage-section"><div class="manage-row">${disclosure}
      ${toggle('enabled', id, `${enabled ? '停用' : '启用'} ${name}`, enabled)}</div>
      <div class="manage-details" id="${detailId}" ${expanded ? '' : 'hidden'}>${expanded ? sourceOptions(source, settings) : ''}</div></div>`;
  }

  function permissionRow(scope, settings) {
    const { id, name, sample, query } = scope;
    const permitted = settings.permissions[id];
    const included = settings.ranges[id];
    const effective = permitted && included;
    const auth = toggle('permission', id, `${permitted ? '撤销' : '授权'}${name}`, permitted);
    const range = toggle('range', id, `${included ? '停用' : '启用'}${name}搜索范围`, included);
    return `<div class="manage-section"><div class="manage-row">
      <span class="manage-symbol" aria-hidden="true">${scope.mark}</span><div class="manage-item">
      <strong class="manage-name">${name}</strong><small class="manage-meta">${sample}</small></div>
      <span class="manage-tag">${effective ? '可检索' : '未参与检索'}</span></div>
      <div class="manage-details">
      ${option('模拟授权', permitted ? '已授权' : '未授权', auth)}
      ${option('纳入搜索范围', included ? '已开启' : '已关闭', range)}
      ${effective ? `<p class="manage-note">返回搜索，输入「${query}」可找到此样例。</p>` : ''}
      </div></div>`;
  }

  function sourceView(settings, expanded) {
    const selected = settings.sources.find(source => source.id === settings.defaultId);
    const invalid = !selected || !selected.enabled || !selected.available || selected.kind === 'open';
    const notice = invalid
      ? `<p class="manage-note manage-warning" role="status">默认来源${selected ? `「${escape(selected.name)}」` : ''}不可用。请恢复该来源，或展开其他来源设为默认。</p>`
      : '';
    return `<div class="manage-toolbar"><p class="manage-intro">展开来源可设为默认，或调整底栏入口。</p>
      ${button('add', '', '新增网页来源', '新增网页来源', 'manage-action')}</div>${notice}
      <div class="manage-list">${settings.sources.map(source => sourceRow(source, settings, expanded)).join('')}</div>`;
  }

  function mount(host, { page, getSettings, onChange, onBack }) {
    const isSources = page === 'sources';
    const view = document.createElement('section');
    view.className = 'manage-page';
    const title = isSources ? '来源管理' : '权限与范围';
    view.setAttribute('aria-label', title);
    view.innerHTML = `<header class="manage-heading">${button('back', '', '返回搜索',
      '<span aria-hidden="true">‹</span> 返回搜索', 'manage-back', 'data-manage-back')}<h2>${title}</h2></header>
      <div data-manage-body></div>`;
    host.replaceChildren(view);
    const body = view.querySelector('[data-manage-body]');
    let expanded = null;
    let editor = null;

    function draw(previous) {
      const settings = getSettings();
      if (editor) {
        const source = settings.sources.find(item => item.id === editor.id);
        body.innerHTML = editor.mode === 'delete' ? deleteView(source, settings.defaultId === source.id) : formView(source);
        const first = body.querySelector('input, [data-manage="cancel-delete"]');
        first?.focus();
        return;
      } else if (isSources) {
        body.innerHTML = sourceView(settings, expanded);
      } else {
        body.innerHTML = `<p class="manage-intro">这里使用虚构样例。模拟授权和搜索范围同时开启后，样例会出现在搜索结果中。</p>
          <div class="manage-list">${scopes.map(scope => permissionRow(scope, settings)).join('')}</div>`;
      }
      if (!previous) return;
      const options = [...body.querySelectorAll('button[data-manage]')];
      const matches = action => options.find(item =>
        item.dataset.manage === action && item.dataset.id === previous.id);
      const candidate = matches(previous.manage);
      const focus = candidate && !candidate.disabled ? candidate : matches('expand');
      focus?.focus({preventScroll: true});
    }

    function cancelEditor() {
      const { id, mode } = editor;
      editor = null;
      draw({ id, manage: mode });
    }

    view.addEventListener('keydown', event => {
      if (event.key === 'Escape' && editor && !event.isComposing) {
        event.preventDefault();
        event.stopPropagation();
        cancelEditor();
      }
    });

    view.addEventListener('submit', event => {
      const form = event.target;
      if (!form.matches('[data-source-form]') || !editor) return;
      event.preventDefault();
      const settings = getSettings();
      const old = settings.sources.find(source => source.id === editor.id);
      const draft = Object.fromEntries([...new FormData(form)].map(([key, value]) => [key, value.trim()]));
      const error = invalidField(draft, settings.sources, editor.id);
      for (const input of form.querySelectorAll('input')) {
        input.removeAttribute('aria-invalid');
        input.removeAttribute('aria-describedby');
      }
      if (error) {
        const [field, message] = error;
        const input = form.elements.namedItem(field);
        const feedback = form.querySelector('[data-field-error]');
        feedback.textContent = message;
        feedback.hidden = false;
        input.setAttribute('aria-invalid', 'true');
        input.setAttribute('aria-describedby', feedback.id);
        input.focus();
        return;
      }
      const saved = old ? {...old, ...draft} : {
        ...draft, id: 'custom-' + crypto.randomUUID(), custom: true, kind: 'web', icon: 'globe',
        enabled: true, dock: true, available: true, target: '系统默认浏览器'
      };
      const sources = old ? settings.sources.map(item => item.id === old.id ? saved : item) : [...settings.sources, saved];
      onChange({ ...settings, sources });
      expanded = saved.id;
      editor = null;
      draw({ id: saved.id, manage: 'expand' });
    });

    view.addEventListener('click', event => {
      const control = event.target.closest('button[data-manage]');
      if (!control || !view.contains(control) || control.disabled) return;
      const { manage, id } = control.dataset;
      if (manage === 'back') { onBack(); return; }
      if (manage === 'cancel-editor' || manage === 'cancel-delete') { cancelEditor(); return; }
      const settings = getSettings();
      if (manage === 'add' || manage === 'edit' || manage === 'delete') {
        const source = settings.sources.find(item => item.id === id);
        if (manage !== 'add' && (!source?.custom || source.kind !== 'web')) return;
        editor = { mode: manage, id };
        draw();
        return;
      }
      if (manage === 'confirm-delete') {
        if (editor?.mode !== 'delete' || editor.id !== id) return;
        onChange({ ...settings, sources: settings.sources.filter(item => item.id !== id) });
        expanded = null;
        editor = null;
        draw({ id: '', manage: 'add' });
        return;
      }
      if (manage === 'expand') {
        expanded = expanded === id ? null : id;
        draw(control.dataset);
        return;
      }

      let next;
      if (manage === 'permission' || manage === 'range') {
        if (!scopes.some(scope => scope.id === id)) return;
        const key = manage === 'permission' ? 'permissions' : 'ranges';
        next = { ...settings, [key]: { ...settings[key], [id]: !settings[key][id] } };
      } else {
        const source = settings.sources.find(item => item.id === id);
        if (!source) return;
        if (manage === 'default') {
          if (source.kind === 'open' || !source.enabled || !source.available) return;
          next = { ...settings, defaultId: id };
        } else {
          const allowed = manage === 'enabled' || (manage === 'dock' && source.kind !== 'open') ||
            (manage === 'available' && source.kind === 'app');
          if (!allowed) return;
          const sources = settings.sources.map(item =>
            item.id === id ? { ...item, [manage]: !item[manage] } : item);
          next = { ...settings, sources };
        }
      }
      onChange(next);
      draw(control.dataset);
    });
    draw();
  }

  globalThis.SearchManagement = Object.freeze({ mount });
})();
