(() => {
  'use strict';
  const E = globalThis.SearchEngine;
  const { icon } = SearchIcons;
  const byId = id => document.getElementById(id);
  const input = byId('query');
  const dialog = byId('overlay');
  const esc = value => String(value ?? '').replace(/[&<>"']/g, ch => ({
    '&':'&amp;', '<':'&lt;', '>':'&gt;', '"':'&quot;', "'":'&#39;'
  })[ch]);
  const scopes = {all:'全部', app:'应用', shortcut:'快捷方式', contact:'联系人', calendar:'日程', setting:'设置'};
  const kindName = {...scopes, calculator:'计算', url:'网址'};
  const examples = [
    {query:'xj', name:'拼音首字母', hint:'查找相机和它的快捷方式', icon:'pinyin'},
    {query:'相机 录像', name:'多词找入口', hint:'查找相机的录像入口', icon:'video'},
    {query:'蓝色纸飞机', name:'在应用中搜索', hint:'选择一个示例应用接收关键词', icon:'grid'},
    {query:'@wiki 圆锥曲线', name:'指定来源', hint:'交给维基百科搜索', icon:'at'},
    {query:'(12+8)/4', name:'即时计算', hint:'在本机查看计算结果', icon:'calculator'}
  ];
  const storageKey = 'omniflow.search.standalone.v1';
  let settings, storageFailed = false, scope = 'all', page = 'search', snapshot, pending = null;
  const resultPane = byId('result-scroll');
  const resultBody = byId('results');
  let activeButton = null;
  let retryTerm = '';
  let lastResultMarkup = null;
  let lastQuery = null;
  let lastSettings = null;
  let composing = false, focusAfterClose = null, managerOpener = null;

  function readSettings() {
    const base = E.fresh();
    let saved;
    try { saved = JSON.parse(localStorage.getItem(storageKey)); } catch { return base; }
    if (!saved || typeof saved !== 'object') return base;
    if (Array.isArray(saved.customSources)) {
      const identities = new Set(base.sources.flatMap(s=>[s.alias.toLowerCase(), s.name.toLowerCase()]));
      const ids = new Set(base.sources.map(s=>s.id));
      for (const entry of saved.customSources) {
        if (!entry || typeof entry.id!=='string' || !/^custom-[a-zA-Z0-9-]+$/.test(entry.id) || ids.has(entry.id)) continue;
        const name = typeof entry.name==='string' ? entry.name.normalize('NFKC').trim() : '';
        const alias = typeof entry.alias==='string' ? entry.alias.normalize('NFKC').trim() : '';
        if (!name || name.length>60 || !/^[a-z0-9_-]{1,20}$/i.test(alias) || !E.validTemplate(entry.template)) continue;
        if ([name,alias].some(v=>identities.has(v.toLowerCase()))) continue;
        base.sources.push({id:entry.id, name, alias, template:entry.template, icon:'globe', kind:'web',
          target:'系统默认浏览器', custom:true, enabled:true, available:true, dock:true});
        for (const v of [name,alias]) identities.add(v.toLowerCase());
        ids.add(entry.id);
      }
    }
    // An explicitly selected source keeps its identity even after deletion.
    if (typeof saved.defaultId==='string' && (base.sources.some(source=>source.id===saved.defaultId && source.kind!=='open') ||
        /^custom-[a-zA-Z0-9-]+$/.test(saved.defaultId))) base.defaultId=saved.defaultId;
    for (const group of ['permissions', 'ranges']) {
      for (const key of Object.keys(base[group])) {
        if (typeof saved[group]?.[key] === 'boolean') base[group][key] = saved[group][key];
      }
    }
    for (const source of base.sources) {
      const flags = saved.sources?.[source.id];
      for (const key of ['enabled','available','dock']) {
        if (typeof flags?.[key] === 'boolean') source[key] = flags[key];
      }
    }
    return base;
  }

  function saveSettings(next) {
    settings = next;
    const sources = Object.fromEntries(next.sources.map(({id,enabled,available,dock}) => [id,{enabled,available,dock}]));
    const customSources = next.sources.filter(s=>s.custom).map(({id,name,alias,template})=>({id,name,alias,template}));
    try {
      localStorage.setItem(storageKey, JSON.stringify({sources,customSources,permissions:next.permissions,ranges:next.ranges,defaultId:next.defaultId}));
      storageFailed = false;
    } catch { storageFailed = true; announce('浏览器未能保存，本次会话已应用设置'); }
    drawControls();
    drawResults();
  }

  function announce(message) {
    const status = byId('announcer');
    if (status.textContent !== message) status.textContent = message;
  }
  function findSource(id) { return settings.sources.find(source => source.id === id); }
  function defaultSource() { return findSource(settings.defaultId); }
  function usable(source) { return source && source.enabled && source.available && source.kind !== 'open'; }
  function chip(key, size=18) { return '<span class="symbol symbol-'+esc(key)+'">'+icon(key,size)+'</span>'; }
  function buttonsForExamples(){
    return examples.map(({query,name,hint,icon:key}, index) =>
      '<button type="button" class="example-row" data-example="'+index+'" title="'+esc(hint)+'"><span class="example-glyph">'+icon(key,19)+'</span><span class="example-text"><small>'+name+'</small><code>'+esc(query)+'</code></span>'+icon('upRight',16)+'</button>').join('');
  }
  function drawControls() {
    const source = defaultSource(), healthy = usable(source);
    const sourceLabel = source?.name || '来源已移除';
    const button = byId('default-run');
    button.innerHTML = icon(source?.icon || 'search',24);
    button.title = '默认来源 · '+sourceLabel+'（空输入时可更换）';
    button.setAttribute('aria-label',button.title);
    button.classList.toggle('unavailable', !healthy);
    const label = byId('current-default');
    label.innerHTML = '<span>默认 · ' + esc(sourceLabel) + (healthy ? '' : '（不可用）') + '</span>' + icon('down',14);
    label.classList.toggle('unavailable', !healthy);
    label.title = '更换默认来源';
    const dock = byId('dock-sources');
    dock.innerHTML = E.dock(settings).map(s => {
      const status = s.available ? '' : '，目标不可用';
      const mark = s.available ? '' : '<span class="status-dot" aria-hidden="true">!</span>';
      return '<button class="source-btn" type="button" data-source="'+esc(s.id)+'" '+
        'title="'+esc(s.name+status)+'" aria-label="'+esc(s.name+status)+'">'+chip(s.icon,18)+
        '<span class="source-name">'+esc(s.name)+'</span>'+mark+'</button>';
    }).join('') || '<span class="dock-empty">可在管理中添加来源</span>';
    byId('manage-sources').innerHTML = icon('sliders',17)+'<span>管理</span>';
    byId('scopes').innerHTML = Object.entries(scopes).map(([id,label]) =>
      '<button type="button" data-scope="'+id+'" aria-pressed="'+(id===scope)+'">'+label+'</button>').join('');
    byId('access-summary').innerHTML = [['contacts','联系人'],['calendar','日程']].map(([id,title]) => {
      const yes = settings.permissions[id] && settings.ranges[id];
      const label = !settings.permissions[id] ? '未授权' : yes ? '可检索' : '范围已关闭';
      return '<div class="status-line"><span>'+icon(id==='contacts'?'user':'calendar',16)+title+'</span><span class="status-tag '+(yes?'on':'')+'"><i></i>'+label+'</span></div>';
    }).join('')+'<p class="sample-note">使用虚构样例，授权仅在此演示生效。</p>'+(storageFailed?'<p role="status">设置仅在本次会话有效。</p>':'');
  }

  function groupHead(title) {
    return '<div class="group-title"><h2>'+esc(title)+'</h2></div>';
  }

  function resultSection(title) {
    return '<div class="group-title"><h2>'+esc(title)+'</h2><span data-match-count></span></div>'+
      '<div class="result-list" data-local-list></div>';
  }

  function updateRows(list, rows) {
    const count = resultBody.querySelector('[data-match-count]');
    const label = rows.length+' 条匹配';
    if (count.textContent !== label) count.textContent = label;

    // Keep unchanged buttons in place as the query narrows. A changed label,
    // permission state or highlighted substring gets a fresh rendering.
    const existing = new Map(Array.from(list.children, node => [node.dataset.result, node]));
    rows.forEach((row, index) => {
      const markup = resultRow(row);
      let node = existing.get(row.id);
      if (!node || node.renderedMarkup !== markup) {
        const template = document.createElement('template');
        template.innerHTML = markup;
        node = template.content.firstElementChild;
        node.renderedMarkup = markup;
      } else {
        existing.delete(row.id);
      }
      if (node !== list.children[index]) list.insertBefore(node, list.children[index] || null);
    });
    for (const stale of existing.values()) stale.remove();
  }

  function appTile(row) {
    const unavailable = row.appTargetId && !findSource(row.appTargetId)?.available;
    return '<button type="button" class="app-tile" data-result="'+esc(row.id)+'">'+
      chip(row.icon, 24)+'<span>'+esc(row.title)+'</span>'+
      (unavailable ? '<small class="unavailable">不可用</small>' : '')+'</button>';
  }

  // Keep saved actions grouped by their owning application, even in the shortcut-only tab.
  function landing(rows) {
    const apps = rows.filter(row => row.kind === 'app');
    const shortcuts = rows.filter(row => row.kind === 'shortcut');
    let html = '';
    if (apps.length) {
      html += '<section class="landing-group">'+groupHead('置顶应用')+
        '<div class="app-grid">'+apps.map(appTile).join('')+'</div></section>';
    }
    if (shortcuts.length) {
      const groups = new Map();
      for (const item of shortcuts) {
        const key = item.parentId || item.id;
        if (!groups.has(key)) groups.set(key, []);
        groups.get(key).push(item);
      }
      html += '<section class="landing-group">'+groupHead('快捷入口')+'<div class="shortcut-grid">';
      for (const [key, actions] of groups) {
        const owner = snapshot.rows.find(row => row.id===key && row.kind==='app');
        const label = owner?.title || actions[0].target.split(' · ')[0];
        html += '<div class="shortcut-group"><div class="shortcut-owner">'+
          chip(owner?.icon || actions[0].icon,19)+'<strong>'+esc(label)+'</strong></div><div class="action-strip">';
        for (const action of actions) {
          html += '<button type="button" data-result="'+esc(action.id)+'" aria-label="'+esc(label+' · '+action.title)+'">'+
            icon(action.icon,17)+'<span>'+esc(action.title)+'</span></button>';
        }
        html += '</div></div>';
      }
      html += '</div></section>';
    }
    return html;
  }

  function highlight(title) {
    const term = snapshot.query.trim();
    const index = term ? title.indexOf(term) : -1;
    if (index < 0) return esc(title);
    return esc(title.slice(0,index))+'<mark>'+esc(term)+'</mark>'+esc(title.slice(index+term.length));
  }

  function resultRow(row) {
    const unavailable = row.appTargetId && !findSource(row.appTargetId)?.available;
    const detail = row.kind === 'shortcut' ? row.target : row.subtitle;
    const reason = row.kind === 'app' ? row.reason : '';
    const context = unavailable ? '目标应用不可用' : [detail, reason].filter(Boolean).join(' · ');
    const label = kindName[row.kind] || '结果';
    return '<button type="button" data-result="'+esc(row.id)+'" class="result-row">'+chip(row.icon,21)+
      '<span class="result-main"><strong>'+highlight(row.title)+'</strong><small class="'+(unavailable?'unavailable':'')+'">'+
      esc(context)+'</small></span><span class="kind-tag">'+esc(label)+'</span>'+icon('chevron',15)+'</button>';
  }

  function renderEmpty(title, message, key='search', action='') {
    return '<div class="empty-state"><span class="empty-glyph">'+icon(key,23)+'</span><strong>'+esc(title)+'</strong><p>'+esc(message)+'</p>'+action+'</div>';
  }
  function searchAction(selected, query) {
    const invalid = !usable(selected) && selected?.kind !== 'open';
    const name = selected?.name || '默认来源';
    const title = invalid ? name+'不可用' : selected.kind === 'open' ? '打开'+name : '用 '+name+' 搜索';
    const detail = invalid ? '查看原因或改用其他来源' : selected.kind === 'open' ? selected.target : query;
    const subtitle = !invalid && snapshot.kind === 'text'
      ? '<small data-search-term></small>' : '<small>'+esc(detail)+'</small>';
    return '<button type="button" data-current-route class="route-card'+(invalid?' invalid':'')+'">'+
      chip(invalid?'alert':selected.icon,20)+'<span><strong>'+esc(title)+'</strong>'+subtitle+'</span>'+
      icon(invalid?'chevron':'upRight',18)+'</button>';
  }

  function unresolvedKeywords() {
    if (snapshot.kind !== 'selector' || snapshot.sourceId) return '';
    return input.value.trim().match(/^@\S+\s+(.+)$/u)?.[1] || '';
  }

  function sourceSelector() {
    const {message, sourceId} = snapshot;
    const keywords = unresolvedKeywords();
    const choices = keywords ? settings.sources.filter(usable) : snapshot.choices;
    const source = findSource(sourceId);
    if (source && !usable(source)) {
      return renderEmpty(source.name+'不可用', '可在来源管理中检查状态，或重新输入 @ 选择。', 'alert',
        '<button type="button" class="text-link" data-repair>管理来源 →</button>');
    }
    if (!choices.length) {
      return renderEmpty(message, '检查 @ 后的名称或别名。', 'alert',
        '<button type="button" class="text-link" data-reselect>重新选择来源 →</button>');
    }
    if (source && /\s$/.test(input.value)) {
      return renderEmpty('用 '+source.name+' 搜索','继续输入关键词，按搜索键预览交接。','at',
        '<button type="button" class="text-link" data-reselect>更换来源 →</button>');
    }
    const heading = keywords ? '来源未识别，选择后保留关键词' : source ? '补全来源' : '指定本次来源';
    return groupHead(heading)+'<div class="result-list">'+choices.map(s=>{
      const hint = usable(s) ? (s.kind==='app'?'应用内搜索':'网页搜索') : '目标不可用';
      return '<button type="button" class="result-row" data-choose="'+esc(s.id)+'">'+chip(s.icon,20)+
        '<span class="result-main"><strong>'+esc(s.name)+'</strong><small>'+hint+'</small></span>'+
        '<span class="alias">@'+esc(s.alias)+'</span>'+icon('chevron',15)+'</button>';
    }).join('')+'</div>';
  }

  function externalActions() {
    const endpoints = ['app','all'].includes(scope) ? E.endpoints(settings) : [];
    let html = '<div class="external-actions">';
    if (endpoints.length) {
      html += '<button type="button" class="route-card app-search" data-app-search>'+chip('grid',19)+
        '<span><strong>在应用中搜索</strong><small>'+esc(endpoints.map(item=>item.name).join('、'))+
        '</small></span>'+icon('chevron',16)+'</button>';
    }
    return html+searchAction(defaultSource(),snapshot.query)+'</div>';
  }

  function localResults(rows) {
    const {kind, query, message} = snapshot;
    if (kind === 'selector') return sourceSelector();
    if (kind === 'error') return renderEmpty(message,'请检查输入的内容。','alert');
    if (kind === 'named') {
      let html = groupHead('指定来源') + searchAction(findSource(snapshot.sourceId), query);
      if (rows.length) html += resultSection('本机匹配');
      return html;
    }
    const permission = {contact:'contacts', calendar:'calendar'}[scope];
    if (permission && (!settings.permissions[permission] || !settings.ranges[permission])) {
      const title = settings.permissions[permission] ? '搜索范围已关闭' : '需要'+scopes[scope]+'权限';
      return renderEmpty(title,'开启模拟授权和搜索范围后，可检索'+scopes[scope]+'样例。','lock',
        '<button type="button" class="text-link" data-open-access>管理权限与范围 →</button>');
    }
    if (kind === 'empty') {
      if (['all','app','shortcut'].includes(scope)) return landing(rows);
      const hint = {setting:'wifi',calendar:'阅读',contact:'联系人'}[scope];
      return renderEmpty('查找'+scopes[scope], '试试输入「'+hint+'」。');
    }
    if (kind === 'formula' && !snapshot.rows.length) return renderEmpty(message,'试试 (12+8)/4。','calculator');
    const title = {formula:'即时计算',url:'网址'}[kind] || '本机结果';
    let html = '';
    if (rows.length) {
      html = resultSection(title);
    } else if (snapshot.rows.length) {
      html = renderEmpty('当前分类没有匹配','其他分类有 '+snapshot.rows.length+' 条结果。','layers',
        '<button type="button" class="text-link" data-show-all>查看全部结果 →</button>');
    } else {
      html = '<p class="empty-line">'+icon('search',18)+esc(message || '本机暂无匹配，试试其他来源')+'</p>';
    }
    if (kind === 'text' && query) html += externalActions();
    return html;
  }

  function drawResults() {
    resetSelection();
    if (lastQuery !== input.value || lastSettings !== settings) {
      lastQuery = input.value;
      lastSettings = settings;
      snapshot = E.search(lastQuery,settings);
    }
    const {kind, rows, message} = snapshot;
    const filtered = rows.filter(row => scope==='all' || row.kind===scope || (scope==='setting' && row.kind==='calculator'));
    byId('clear-query').hidden = !input.value;
    byId('pick-source').hidden = Boolean(input.value);
    const dockTitle = byId('dock-title');
    const dockLabel = ['named','selector'].includes(kind) ? '底栏搜索完整原文' : '即时搜索';
    if (dockTitle.textContent !== dockLabel) dockTitle.textContent = dockLabel;

    // Consecutive pinyin letters often produce exactly the same list. Keep those
    // buttons mounted and update only the text sent to the default search.
    const markup = localResults(filtered);
    if (markup !== lastResultMarkup) {
      resultBody.innerHTML = markup;
      lastResultMarkup = markup;
    }
    const list = resultBody.querySelector('[data-local-list]');
    if (list) updateRows(list, filtered);
    const term = resultBody.querySelector('[data-search-term]');
    if (term && term.textContent !== snapshot.query) term.textContent = snapshot.query;
    announce(kind==='empty' ? scopes[scope] : message || '本机匹配 '+filtered.length+' 条');
  }

  function setQuery(value) {
    scopePositions.clear();
    input.value = value;
    drawResults(); byId('result-scroll').scrollTop = 0;
  }
  function showSearch(focus) {
    if (page!=='search') {
      byId('workspace').hidden = false; byId('management').hidden = true;
      byId('management').replaceChildren(); page='search';
      drawControls(); drawResults();
    }
    if (focus?.isConnected && !focus.closest('[hidden]')) focus.focus({preventScroll:true});
  }
  function showManagement(nextPage, opener) {
    closeDialog(); managerOpener = opener?.id || (nextPage==='sources'?'manage-sources':'manage-permissions');
    page=nextPage; byId('workspace').hidden=true; byId('management').hidden=false;
    globalThis.SearchManagement.mount(byId('management'),{
      page:nextPage, getSettings:()=>settings, onChange:saveSettings,
      onBack:()=>{ showSearch(); (byId(managerOpener)||input).focus({preventScroll:true}); }
    });
    byId('management').scrollTop=0;
    byId('management').querySelector('[data-manage-back]').focus({preventScroll:true});
  }
  function chooseExample(index) {
    const example=examples[index];
    if (!example) return;
    closeDialog(); showSearch(); scope='all'; drawControls(); setQuery(example.query);
    input.focus(); input.setSelectionRange(input.value.length,input.value.length);
  }
  function dialogMarkup(title,body,opts={}) {
    if (!dialog.open) focusAfterClose=document.activeElement;
    byId('dialog-body').innerHTML='<div class="dialog-top">'+chip(opts.icon||'handoff',23)+
      '<button type="button" id="close-overlay" class="icon-button" aria-label="关闭">'+icon('close',18)+'</button></div>'+
      '<h2 id="dialog-title">'+esc(title)+'</h2>'+body;
    if (!dialog.open) dialog.showModal();
    dialog.scrollTop = 0;
    byId('close-overlay').focus({preventScroll:true});
  }
  function closeDialog() { if (dialog.open) dialog.close(); }
  function dialogFields(rows) {
    return '<dl class="receipt-fields">'+rows.filter(([,v])=>v).map(([k,v])=>'<div><dt>'+esc(k)+'</dt><dd>'+esc(v)+'</dd></div>').join('')+'</dl>';
  }

  function appPicker() {
    const choices = E.endpoints(settings).map(item =>
      '<button type="button" data-endpoint="'+esc(item.id)+'">'+chip(item.icon,20)+
      '<span>'+esc(item.name)+'</span>'+icon('chevron',17)+'</button>').join('');
    dialogMarkup('在应用中搜索',
      '<p class="dialog-note">选择一个示例应用，本次关键词只交给它。</p>'+
      dialogFields([['关键词',snapshot.query]])+'<div class="picker-list">'+choices+'</div>',{icon:'grid'});
  }

  function failureView(receipt, canRetry) {
    pending = null;
    let html = '<p class="dialog-note">'+esc(receipt.detail)+'</p>'+
      dialogFields([['指定来源', receipt.target],['输入',receipt.query]]);
    const alternatives = settings.sources.filter(s => usable(s) && s.id !== receipt.sourceId);
    if (canRetry && receipt.query && alternatives.length) {
      retryTerm = receipt.query;
      html += '<h3 class="retry-heading">改用其他来源搜索</h3><div class="retry-list">'+
        alternatives.map(source => '<button type="button" data-retry-source="'+esc(source.id)+'">'+
          chip(source.icon,17)+esc(source.name)+'</button>').join('')+'</div>';
    }
    html += '<div class="dialog-actions"><button type="button" data-dismiss>返回搜索</button>'+
      '<button type="button" class="primary" data-repair>管理来源</button></div>';
    dialogMarkup('交接未执行', html, {icon:'alert'});
  }

  function showReceipt(receipt, confirmed=false, canRetry=false) {
    if (!receipt.ok) {
      failureView(receipt, canRetry);
      return;
    }
    if (receipt.kind==='calculator') {
      pending=null;
      dialogMarkup('计算结果','<div class="calculation"><small>'+esc(receipt.query)+'</small><strong>'+esc(receipt.title)+'</strong></div><div class="dialog-actions"><button type="button" data-dismiss>返回搜索</button></div>',{icon:'calculator'});
      return;
    }
    const endpoint = receipt.kind === 'endpoint';
    const targeted = endpoint || (['web','app'].includes(receipt.kind) && receipt.sourceId);
    const fields = targeted ? [['来源',receipt.title],['接收目标',endpoint?'应用内搜索':receipt.target],['关键词',receipt.query]] :
      [['选中结果',receipt.title],['接收目标',receipt.target]];
    const note = confirmed ? '模拟完成，返回可继续使用原输入。' : '核对接收目标后，确认本次模拟交接。';
    let content = '<p class="dialog-note">'+note+'</p>'+dialogFields(fields);
    if (targeted && receipt.detail) {
      const label = endpoint ? '查看 Android 搜索请求' : '查看请求地址';
      content += '<details class="request-detail"><summary>'+label+'</summary><code>'+esc(receipt.detail)+'</code></details>';
    }
    content += confirmed?'<div class="dialog-actions"><button type="button" class="primary" data-dismiss>返回搜索</button></div>':
      '<div class="dialog-actions"><button type="button" data-dismiss>取消</button><button type="button" class="primary" id="confirm-handoff">'+icon('arrow',16)+'确认模拟交接</button></div>';
    dialogMarkup(confirmed?'模拟交接完成':'交接预览',content,{icon:confirmed?'check':'handoff'});
  }
  function startReceipt(makeReceipt, canRetry=false) {
    resetSelection();
    pending = makeReceipt;
    showReceipt(makeReceipt(), false, canRetry);
  }

  function submit(sourceId, raw=input.value) {
    if (!raw.trim()) {
      byId('dock-title').textContent = '请先输入关键词';
      announce('请先输入关键词');
      input.focus();
      return;
    }
    const canRetry = ['named','text'].includes(snapshot.kind) && raw.length <= 4096;
    startReceipt(()=>E.route(raw, settings, sourceId), canRetry);
  }

  function defaultPicker() {
    const options=settings.sources.filter(usable);
    const hint = options.length ? '普通关键词按回车时使用这个来源。' : '暂时没有可用的搜索来源。';
    let content='<p class="dialog-note">'+hint+'</p><div class="picker-list">';
    content+=options.map(s=>'<button type="button" data-set-default="'+esc(s.id)+'">'+chip(s.icon,20)+'<span>'+esc(s.name)+'</span>'+(s.id===settings.defaultId?icon('check',18):'')+'</button>').join('');
    content+='</div><button type="button" data-repair class="text-link">管理来源 →</button>';
    dialogMarkup('默认搜索来源',content,{icon:'layers'});
  }

  function resetSelection() {
    activeButton?.classList.remove('selected-result');
    activeButton = null;
  }

  function navigateResults(direction) {
    const buttons = Array.from(resultBody.querySelectorAll('button:not([disabled])'));
    const index = buttons.indexOf(activeButton);
    const next = index === -1 && direction === -1 ? buttons.length - 1 : index + direction;
    resetSelection();
    activeButton = buttons[next] || null;
    if (!activeButton) {
      announce('已返回搜索框');
      resultPane.scrollTop = 0;
      return;
    }
    activeButton.classList.add('selected-result');
    activeButton.scrollIntoView({block:'nearest', inline:'nearest'});
    announce(activeButton.getAttribute('aria-label') || activeButton.innerText);
  }

  const scopePositions = new Map();
  function selectScope(id) {
    if (!Object.hasOwn(scopes, id) || scope === id) return;
    scopePositions.set(scope, resultPane.scrollTop);
    scope = id;
    for (const tab of byId('scopes').children) {
      const selected = tab.dataset.scope === scope;
      tab.setAttribute('aria-pressed',String(selected));
      if (selected) tab.scrollIntoView({block:'nearest',inline:'nearest'});
    }
    drawResults();
    resultPane.scrollTop = scopePositions.get(scope) || 0;
  }

  // Android Chrome can resize only the visual viewport while the keyboard is open.
  function fitViewport() {
    const viewport = window.visualViewport;
    if (viewport && Math.abs(viewport.scale - 1) > .01) return;
    const height = Math.floor(viewport?.height || window.innerHeight);
    document.documentElement.style.setProperty('--visible-height', height+'px');
    document.body.classList.toggle('compact', height <= 600);
    document.body.classList.toggle('short', height <= 420);
  }
  window.visualViewport?.addEventListener('resize', fitViewport);
  window.addEventListener('resize', fitViewport);
  fitViewport();

  let gesture = null;
  resultPane.addEventListener('touchstart', event=>{
    const touch = event.touches[0];
    gesture = event.touches.length === 1 && touch.clientX > 24 && touch.clientX < innerWidth - 24
      ? {x:touch.clientX, y:touch.clientY} : null;
  }, {passive:true});
  resultPane.addEventListener('touchcancel', ()=>{ gesture = null; });
  resultPane.addEventListener('touchend', event=>{
    if (!gesture || event.touches.length) return;
    const dx = event.changedTouches[0].clientX - gesture.x;
    const dy = event.changedTouches[0].clientY - gesture.y;
    gesture = null;
    if (Math.abs(dx) < 54 || Math.abs(dx) < Math.abs(dy)*2) return;
    if (event.cancelable) event.preventDefault();
    const keys = Object.keys(scopes);
    const offset = dx < 0 ? 1 : -1;
    selectScope(keys[keys.indexOf(scope)+offset]);
  }, {passive:false});

  settings=readSettings();
  byId('pick-source').innerHTML = icon('at',19);
  byId('show-examples').innerHTML=icon('book',19);
  byId('manage-permissions').innerHTML=icon('sliders',19);
  byId('example-icon').innerHTML=icon('book',19);
  byId('access-icon').innerHTML=icon('shield',19);
  byId('examples').innerHTML=buttonsForExamples();
  byId('clear-query').innerHTML=icon('close',16);
  byId('submit-query').innerHTML=icon('search',20);
  drawControls(); drawResults();
  let suppressEnterSubmit = false;
  input.addEventListener('compositionstart',()=>{ composing=true; });
  input.addEventListener('compositionend',()=>{
    composing = false;
    if (input.value !== lastQuery) setQuery(input.value);
  });
  input.addEventListener('keydown',e=>{
    if (e.isComposing || composing || e.keyCode === 229) {
      if (e.key === 'Enter') {
        suppressEnterSubmit = true;
        setTimeout(()=>{ suppressEnterSubmit = false; }, 0);
      }
      return;
    }
    if (e.altKey || e.ctrlKey || e.metaKey || e.shiftKey) return;
    if (e.key === 'ArrowDown' || e.key === 'ArrowUp') {
      e.preventDefault();
      navigateResults(e.key === 'ArrowDown' ? 1 : -1);
    } else if (e.key === 'Enter' && activeButton) {
      e.preventDefault();
      activeButton.click();
    } else if (e.key === 'Escape' && activeButton) {
      e.preventDefault();
      resetSelection();
    }
  });
  input.addEventListener('blur',resetSelection);
  input.addEventListener('input',()=>{
    if (lastQuery === input.value) return;
    scopePositions.clear();
    drawResults();
    resultPane.scrollTop = 0;
  });
  byId('query-form').addEventListener('submit',e=>{
    e.preventDefault();
    if (!composing && !suppressEnterSubmit) submit();
  });
  document.addEventListener('keydown',e=>{
    if ((e.metaKey||e.ctrlKey) && e.key.toLowerCase()==='k') {
      e.preventDefault(); closeDialog(); showSearch(input); input.select();
    }
    if (e.key==='Escape' && page!=='search' && !dialog.open) showSearch(input);
  });
  document.addEventListener('click',e=>{
    const button=e.target.closest('button');
    if (!button || button.disabled) return;
    const d=button.dataset;
    if ('example' in d) { chooseExample(Number(d.example)); return; }
    if ('scope' in d) { selectScope(d.scope); return; }
    if ('showAll' in d) { selectScope('all'); return; }
    if ('appSearch' in d) { appPicker(); return; }
    if ('endpoint' in d) {
      const raw = input.value;
      startReceipt(()=>E.openEndpoint(d.endpoint,raw,settings));
      return;
    }
    if ('retrySource' in d) {
      if (retryTerm && usable(findSource(d.retrySource))) submit(d.retrySource, retryTerm);
      return;
    }
    if (button.id === 'current-default') { defaultPicker(); return; }
    if (button.id === 'pick-source' || 'reselect' in d) {
      setQuery('@');
      input.focus();
      return;
    }
    if ('source' in d) { submit(d.source); return; }
    if ('result' in d) {
      const row=snapshot.rows.find(r=>r.id===d.result);
      if (row) startReceipt(()=>E.open(row,settings)); return;
    }
    if ('currentRoute' in d) { submit(); return; }
    if ('choose' in d) {
      const source = findSource(d.choose);
      if (source) {
        const value = '@'+source.alias+' '+unresolvedKeywords();
        setQuery(value);
        input.focus();
        input.setSelectionRange(value.length, value.length);
      }
      return;
    }
    if ('setDefault' in d) {
      const s=findSource(d.setDefault);
      if (usable(s)) saveSettings({...settings,defaultId:s.id});
      closeDialog(); input.focus(); return;
    }
    if ('openAccess' in d || ['open-permissions','manage-permissions'].includes(button.id)) { showManagement('permissions',button); return; }
    if ('repair' in d || button.id==='manage-sources') { showManagement('sources',button); return; }
    if ('dismiss' in d || button.id==='close-overlay') { closeDialog(); return; }
    if (button.id==='clear-query') {setQuery(''); input.focus(); return;}
    if (button.id==='confirm-handoff' && pending) {
      const receipt=pending(); pending=null; showReceipt(receipt,true); return;
    }
    if (button.id==='default-run') {
      if (input.value.trim()) submit(settings.defaultId); else defaultPicker();
    }
    if (button.id==='show-examples') dialogMarkup('搜索示例','<div class="mobile-example-list">'+buttonsForExamples()+'</div>',{icon:'book'});
  });
  dialog.addEventListener('click',e=>{
    if(e.target!==dialog) return;
    const box=dialog.getBoundingClientRect();
    if(e.clientX<box.left || e.clientX>box.right || e.clientY<box.top || e.clientY>box.bottom) closeDialog();
  });
  dialog.addEventListener('close',()=>{
    if (dialog.open) return;
    pending=null;
    retryTerm='';
    if (focusAfterClose?.isConnected && !focusAfterClose.closest('[hidden]') && document.activeElement===document.body) focusAfterClose.focus({preventScroll:true});
    focusAfterClose=null;
  });
  if (matchMedia('(min-width: 780px) and (pointer: fine)').matches) input.focus({preventScroll:true});
})();
