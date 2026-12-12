// Rendering, persistence and interaction. Only read this demo's two private storage keys.
const $ = id => document.getElementById(id);
const mobile = window.matchMedia('(max-width: 799px)');
const ns = 'http://www.w3.org/2000/svg';
const element = (tag, cls = '', text = '') => {
  const el = document.createElement(tag);
  if (cls) el.className = cls;
  if (text !== '') el.textContent = text;
  return el;
};
function svgUse(name, viewBox, className) {
  const svg = document.createElementNS(ns, 'svg');
  svg.setAttribute('aria-hidden','true');
  svg.setAttribute('class',className);
  if (viewBox) svg.setAttribute('viewBox', viewBox);
  const use = document.createElementNS(ns, 'use');
  use.setAttribute('href','#' + name);
  use.setAttribute('width','100%');
  use.setAttribute('height','100%');
  svg.append(use);
  return svg;
}
const icon = name => svgUse('i-' + name,'0 0 24 24','icon');
const coverImage = name => svgUse(name, '', 'cover-image');
const button = (name, cls, handler, glyph) => {
  const b = element('button', 'btn ' + cls, name);
  b.type = 'button';
  if (glyph) b.prepend(icon(glyph));
  b.addEventListener('click',handler);
  return b;
};
document.querySelectorAll('[data-icon]').forEach(el => el.replaceWith(icon(el.dataset.icon)));

let orderData, beforeRaw, persistent = true;
let group = 'all', selected = '', view = 'list', edit = null, showingPreview = false;
let lastUndo, toastTimer, modalOnClose = null, closingPanel = false;
const getNote = id => orderData.notes.find(n => n.id === id);
const current = () => getNote(selected);
const query = () => $('query').value.trim();
const scopes = () => partition(orderData.notes,query(),orderData.order);
const records = () => scopes()[group];
const uid = () => 'n' + Date.now().toString(36) + Math.random().toString(36).slice(2,12);
const captions = { all:'全部', pinned:'已固定', archive:'归档' };

function storageState(live, reason = '') {
  persistent = live;
  $('storage-status').textContent = live ? '仅存本机' : '仅本次有效';
  $('info').classList.toggle('limited', !live);
  $('info').title = reason || '存储说明和键盘快捷键';
  $('info').setAttribute('aria-label', $('storage-status').textContent + '，查看存储说明和快捷键');
}
function initial() {
  orderData = { v:2, notes:seed(Date.now()), order:'recent' };
  try {
    beforeRaw = localStorage.getItem(MODEL_KEY);
    if (beforeRaw !== null) orderData = decode(beforeRaw);
    else {
      beforeRaw = JSON.stringify(orderData);
      localStorage.setItem(MODEL_KEY,beforeRaw);
    }
    storageState(true);
  } catch {
    storageState(false,'存储不可用或已有记录无法读取。未覆盖原数据，本页修改不会保留。');
  }
}
// If another tab changed the underlying data, show it before accepting a write.
function resync() {
  if (!persistent) return true;
  try {
    const raw = localStorage.getItem(MODEL_KEY);
    if (raw === beforeRaw) return true;
    if (raw === null) throw new Error('Data cleared');
    orderData = decode(raw);
    beforeRaw = raw;
    hideToast();
    render();
    if (edit) showNotice('其他窗口更新了笔记。保存时会检查内容是否冲突。');
    else toast('已载入其他窗口的更改');
    return false;
  } catch {
    storageState(false,'本机数据已清除、无法读取或被限制。当前修改仅在本页有效。');
    return true;
  }
}
function persist(next,requireLocal = false) {
  if (!resync() || (requireLocal && !persistent)) return false;
  if (persistent) {
    try {
      const raw = JSON.stringify(next);
      localStorage.setItem(MODEL_KEY,raw);
      beforeRaw = raw;
    } catch {
      if (requireLocal) return false;
      storageState(false,'浏览器未能写入本机存储。当前修改仅在本页有效。');
    }
  }
  orderData = next;
  return true;
}
function hideToast() {
  clearTimeout(toastTimer);
  $('toast').hidden = true;
  lastUndo = null;
}
function toast(message,undo) {
  hideToast();
  $('toast-text').textContent = message;
  $('undo').hidden = !undo;
  $('toast').hidden = false;
  lastUndo = undo;
  toastTimer = setTimeout(hideToast, undo ? 8000 : 4200);
}
function message(text) {
  return persistent ? text : text + '，刷新后失效';
}
function snapshot() {
  return { notes:orderData.notes, selected, view, group, q:$('query').value,
    listY:$('note-scroll').scrollTop, readY:$('read-scroll').scrollTop };
}
function undoFrom(old) {
  return () => {
    if (!persist({ ...orderData, notes:old.notes })) return;
    selected = old.selected;
    group = old.group;
    $('query').value = old.q;
    setView(old.view);
    render();
    $('note-scroll').scrollTop = old.listY;
    $('read-scroll').scrollTop = old.readY;
    toast(message('已撤销'));
  };
}
function highlight(node,value) {
  const needle = query();
  const index = needle ? value.toLowerCase().indexOf(needle.toLowerCase()) : -1;
  if (index < 0) node.textContent = value;
  else node.append(value.slice(0,index),element('mark','',value.slice(index,index+needle.length)),value.slice(index+needle.length));
}
function tagLabel(label) {
  const types = { '出行':'fern', '灵感':'violet', '生活':'honey', '工作':'blue', '摘录':'rose' };
  const el = element('span','tag ' + (Object.hasOwn(types,label) ? types[label] : 'fern'));
  highlight(el,label);
  return el;
}
function timeLabel(note) {
  const el = element('time','timestamp',stamp(note.updated));
  el.dateTime = new Date(note.updated).toISOString();
  el.title = new Date(note.updated).toLocaleString('zh-CN');
  return el;
}
function noteButton(note, index) {
  const b = element('button','note-item');
  b.type = 'button';
  b.dataset.id = note.id;
  b.setAttribute('aria-label',note.title + (note.pinned && !note.archived ? '，已固定' : ''));
  if (selected === note.id && !edit?.isNew) b.setAttribute('aria-current','true');
  if (note.cover !== 'none' && index === 0) {
    const image = element('span','list-cover');
    image.append(coverImage(note.cover));
    b.append(image);
    b.classList.add('featured');
  }
  const top = element('span','note-heading');
  const name = element('strong','note-title');
  highlight(name,note.title);
  top.append(name);
  if (note.pinned && !note.archived) top.append(icon('pin'));
  const intro = element('span','note-intro');
  highlight(intro,snippet(note.body,query(),note.plain));
  const meta = element('span','note-meta');
  if (note.tag) meta.append(tagLabel(note.tag));
  meta.append(timeLabel(note));
  if (note.source) meta.append(icon(note.plain ? 'file' : note.source.startsWith('RSS') ? 'rss' : 'globe'));
  b.append(top,intro,meta);
  b.addEventListener('click', () => leaveEditor(() => openNote(note.id)));
  b.addEventListener('keydown', e => {
    if (e.key !== 'ArrowDown' && e.key !== 'ArrowUp') return;
    e.preventDefault();
    const next = e.key === 'ArrowDown' ? b.nextElementSibling : b.previousElementSibling;
    next?.focus();
  });
  return b;
}
function empty(title, detail, glyph, controls = []) {
  const box = element('div','empty');
  const sign = element('span','empty-icon');
  sign.append(icon(glyph));
  box.append(sign,element('h3','',title),element('p','',detail),...controls);
  return box;
}
function clearQuery() {
  $('query').value = '';
  updateList();
  $('query').focus();
}
function emptyList(byGroup) {
  if (query()) {
    const other = group === 'archive' || (group === 'pinned' && byGroup.all.length) ? 'all' : 'archive';
    const go = byGroup[other].length ? [button('查看' + captions[other] + '中的 ' + byGroup[other].length + ' 条', 'soft', () => chooseGroup(other))] : [];
    return empty('没有匹配的笔记', '换个关键词，或清空搜索。', 'search',
      [...go,button('清空搜索','plain',clearQuery)]);
  }
  const back = button('查看全部笔记','soft',() => chooseGroup('all'));
  if (group === 'pinned') return empty('还没有固定笔记', '打开笔记，点“固定”就能置顶。','pin',[back]);
  if (group === 'archive') return empty('归档是空的','归档的笔记会放在这里，随时可以恢复。','archive',[back]);
  const controls = byGroup.archive.length ? [button('查看归档','soft',() => chooseGroup('archive'))] : [];
  return empty('还没有笔记','新建笔记，或从一段示例摘录开始。','note',controls);
}

function renderList(reveal = false) {
  const byGroup = scopes();
  const entries = byGroup[group];
  if (!entries.some(n => n.id === selected)) selected = entries[0]?.id || '';
  $('clear').hidden = !$('query').value;
  $('search-key').hidden = !!$('query').value;
  $('order').value = orderData.order;
  $('order-label').textContent = $('order').selectedOptions[0].textContent;
  for (const b of $('filters').querySelectorAll('button')) {
    const name = b.dataset.show;
    $(name + '-count').textContent = byGroup[name].length;
    b.setAttribute('aria-pressed',String(group === name));
  }
  $('result-count').textContent = captions[group] + '，' + entries.length + ' 条笔记';
  $('notes').replaceChildren(...(entries.length ? entries.map(noteButton) : [emptyList(byGroup)]));
  if (reveal && selected) {
    $('notes').querySelector('[aria-current]')?.scrollIntoView({ block:'nearest' });
  }
}
function inline(node,text) {
  for (const [kind,value] of inlinePieces(text)) {
    node.append(kind === 'text' ? document.createTextNode(value) : element(kind,'',value));
  }
}
function renderBody(parent,note,preview) {
  const box = element('div','markdown');
  if (note.plain) {
    // Imported data is literal on every surface, even after edits and reloads.
    box.classList.add('plain-note');
    box.append(fileText('p',note.body ? '' : 'blank-body',note.body || '暂无正文'));
    parent.append(box);
    return;
  }
  let groupNode, previousKind;
  const items = blocks(note.body);
  for (const [pos, item] of items.entries()) {
    if (item.kind === 'gap') {
      previousKind = 'gap';
      continue;
    }
    if (item.kind === 'task') {
      if (previousKind !== 'task') {
        groupNode = element('div','task-list');
        box.append(groupNode);
      }
      const row = element('label','task-line');
      const check = element('input');
      check.type = 'checkbox';
      check.checked = item.checked;
      check.disabled = preview || note.archived;
      check.dataset.line = item.index;
      check.setAttribute('aria-label',item.text || '待办事项 ' + (item.index+1));
      const line = element('span');
      inline(line,item.text || '未命名事项');
      check.addEventListener('change',() => changeTask(note.id,item.index));
      row.append(check,line);
      groupNode.append(row);
    } else if (item.kind === 'li') {
      if (previousKind !== 'li') {
        groupNode = element('ul');
        box.append(groupNode);
      }
      const li = element('li');
      inline(li,item.text);
      groupNode.append(li);
    } else {
      const line = element(item.kind);
      inline(line,item.text);
      if (item.kind[0] === 'h') {
        let total = 0, ready = 0, j = pos+1;
        while (items[j]?.kind === 'gap') j++;
        while (items[j]?.kind === 'task') {
          total++;
          if (items[j].checked) ready++;
          j++;
        }
        if (total) {
          line.classList.add('with-count');
          const cnt = element('span','task-count',ready + ' / ' + total);
          cnt.setAttribute('aria-label','已完成 ' + ready + ' 项，共 ' + total + ' 项');
          line.append(cnt);
        }
      }
      if (previousKind === 'gap') line.classList.add('after-gap');
      box.append(line);
    }
    previousKind = item.kind;
  }
  if (!note.body.trim()) box.append(element('p','blank-body',preview ? '正文还是空的。' : '暂无正文'));
  parent.append(box);
}
function paper(parent,note,preview = false) {
  const title = note.plain ? fileText('h2','paper-title literal-title',note.title || '未命名笔记') :
    element('h2','paper-title',note.title.trim() || '未命名笔记');
  title.tabIndex = -1;
  const meta = element('div','paper-meta');
  if (note.tag.trim()) meta.append(tagLabel(note.tag.trim()));
  if (!preview) meta.append(timeLabel(note), element('span','meta-dot','·'));
  meta.append(element('span','',note.plain ? Array.from(note.body).length + ' 字符' : countText(note.body) + ' 字'));
  parent.replaceChildren(title,meta);
  if (note.cover !== 'none') {
    const image = element('div','cover');
    image.append(coverImage(note.cover));
    parent.append(image);
  }
  if (note.plain) {
    const origin = element('div','file-origin');
    const source = element('div','import-source');
    source.append(icon('globe'),fileText('bdi','import-label',note.source));
    origin.append(element('span','file-kind',note.clipId ? 'Browser 摘录 · 纯文本' : '摘录副本 · 纯文本'),source);
    if (note.clipId) origin.append(element('code','file-id',note.clipId));
    parent.append(origin);
  } else if (note.source) {
    const source = element('p','source','摘自 ' + note.source + '（示例）');
    source.prepend(icon(note.source.startsWith('RSS') ? 'rss' : 'globe'));
    parent.append(source);
  }
  renderBody(parent,note,preview);
}
function readNote(resetScroll = true) {
  const note = current();
  $('editor').hidden = !edit;
  $('reader').hidden = !!edit || !note;
  $('no-selection').hidden = !!edit || !!note;
  if (edit) return;
  if (!note) {
    $('article').replaceChildren();
    $('no-selection').replaceChildren(empty('选择一条笔记','从左侧列表打开，或新建一条笔记。','book'));
    if (view === 'read') setView('list');
    return;
  }
  $('read-name').textContent = note.archived ? '已归档' : '阅读笔记';
  $('pin').hidden = $('edit').hidden = $('doc-divider').hidden = note.archived;
  $('pin').replaceChildren(icon('pin'),note.pinned ? '已固定' : '固定');
  $('pin').title = note.pinned ? '取消固定' : '固定笔记';
  $('pin').setAttribute('aria-pressed',String(note.pinned));
  $('archive').replaceChildren(icon(note.archived ? 'restore' : 'archive'),note.archived ? '恢复笔记' : '归档');
  paper($('article'),note);
  if (resetScroll) $('read-scroll').scrollTop = 0;
}
function render(reveal = false, resetScroll = true) {
  renderList(reveal);
  readNote(resetScroll);
}
function setView(mode) {
  view = mode;
  document.body.dataset.view = mode;
  if (mobile.matches && !closingPanel) {
    try {
      if (mode !== 'list' && !history.state?.notesPanel) history.pushState({notesPanel:true},'');
      else if (mode === 'list' && history.state?.notesPanel) {
        // One asynchronous traversal per panel, even if archive also moves focus.
        closingPanel = true;
        history.back();
      }
    } catch {
      closingPanel = false; // In-page controls still work without the History API.
    }
  }
}
function focusNote() {
  $('article').querySelector('.paper-title')?.focus({preventScroll:true});
}
function returnToList() {
  if (view !== 'list') setView('list');
  const row = $('notes').querySelector('[aria-current]');
  if (row) {
    row.focus({preventScroll:true});
    row.scrollIntoView({block:'nearest'});
  }
}
function openNote(id) {
  selected = id;
  setView('read');
  render(true);
  focusNote();
}
function updateList() {
  selected = '';
  render();
  $('note-scroll').scrollTop = 0;
}
function chooseGroup(name) {
  group = name;
  updateList();
}
function changeFlag(action) {
  const n = current();
  if (!n || edit) return;
  const pinning = action === 'pin';
  const changed = pinning ? { ...n, pinned:!n.pinned } : { ...n, archived:!n.archived };
  const previous = snapshot();
  if (!persist({ ...orderData,notes:orderData.notes.map(item => item.id === n.id ? changed : item) })) return;
  if (pinning && group === 'pinned' && !changed.pinned) group = 'all';
  if (!pinning) {
    if (changed.archived) setView('list');
    else {
      group = 'all';
      setView('read');
    }
  }
  render(true,!pinning);
  if (!pinning && changed.archived && mobile.matches) returnToList();
  const hint = pinning ? (changed.pinned ? '已固定笔记' : '已取消固定') :
    (changed.archived ? '已移至归档' : '已恢复到全部笔记');
  toast(message(hint),undoFrom(previous));
}
function changeTask(id,line) {
  const n = current();
  if (!n || n.archived || id !== n.id || edit) return;
  const changed = { ...n, body:toggleLine(n.body,line), updated:Date.now() };
  const old = snapshot();
  const keyboard = document.activeElement?.matches(':focus-visible');
  if (!persist({ ...orderData,notes:orderData.notes.map(item => item.id === id ? changed : item) })) return;
  if (!matches(changed,query())) $('query').value = '';
  render(true,false);
  if (keyboard) $('article').querySelector('[data-line="' + line + '"]')?.focus({preventScroll:true});
  toast(message('清单已更新'),undoFrom(old));
}

function closeModal() {
  if (!$('modal').open) return;
  $('modal').close();
  const fn = modalOnClose;
  modalOnClose = null;
  if (fn) fn();
}
function dialog(title,content,buttons,afterClose) {
  if ($('modal').open) closeModal();
  modalOnClose = afterClose;
  $('modal-title').textContent = title;
  $('modal-content').replaceChildren(...content);
  $('modal-actions').replaceChildren(...buttons);
  $('modal').showModal();
  $('modal-content').scrollTop = 0;
}
function paragraph(text) {
  return element('p','explain',text);
}
function infoDialog() {
  const head = element('div','info-panel');
  head.append(element('strong','',persistent ? '仅保存在当前浏览器' : '当前为临时模式'),
    paragraph(persistent ?
      '已保存的笔记留在此浏览器的本地存储中。换浏览器、移动文件或清除网站数据后可能无法找回。' :
      $('info').title));
  const shortcuts = element('dl','shortcut-list');
  for (const [label,key] of [['搜索笔记','Ctrl / ⌘ + K'],['保存编辑','Ctrl / ⌘ + S'],['打开首条搜索结果','Enter'],['返回或取消','Esc']]) {
    shortcuts.append(element('dt','',label),element('dd','',key));
  }
  dialog('本地存储与快捷键',[
    head,
    paragraph('所有初始笔记、题图和样例摘录均为合成内容。导入只读取你手动选择的单个文件，不读取设备文件夹或连接其他应用。笔记及草稿保存在此浏览器，请勿填写隐私信息。'),
    element('h3','','键盘快捷键'),shortcuts
  ],[button('知道了','primary',closeModal)]);
}
function formatDialog() {
  const table = element('dl','shortcut-list syntax');
  for (const [label,code] of [['小标题','## 行程安排'],['加粗','**重点**'],['列表','- 轻装出发'],['清单','- [ ] 相机'],['完成项','- [x] 水壶'],['引用','> 今天的摘录'],['行内代码','`示例`']]) {
    table.append(element('dt','',label),element('dd','',code));
  }
  dialog('Markdown 格式',[paragraph('可使用下列格式。链接、图片语法和 HTML 会作为文字显示。已保存的笔记可以直接勾选清单。'),table],
    [button('知道了','primary',closeModal)]);
}
function coverDialog() {
  const grid = element('div','cover-options');
  for (const [name,label] of Object.entries(COVERS)) {
    const card = button('', 'cover-choice', () => {
      edit.value.cover = name;
      closeModal();
      trackDraft();
    });
    const thumb = element('span','cover-thumb');
    thumb.append(name === 'none' ? icon('note') : coverImage(name));
    card.append(thumb,element('span','',label));
    card.setAttribute('aria-pressed',String(edit.value.cover === name));
    if (name === edit.value.cover) card.append(icon('check'));
    grid.append(card);
  }
  dialog('选择题图',[grid],[button('取消','outline',closeModal)]);
}
function openClip() {
  hideToast();
  const tabs = element('div','segments clip-switch');
  tabs.setAttribute('role','group');
  tabs.setAttribute('aria-label','选择示例来源');
  const quote = element('div','clip-preview');
  const actions = [button('取消','outline',closeModal)];
  let index = 0;
  const saveClip = button('保存为笔记','primary',() => {
    const old = snapshot();
    const n = clipNote(index,uid(),Date.now());
    if (!persist({ ...orderData,notes:[n,...orderData.notes] })) {
      refresh(index);
      return;
    }
    closeModal();
    group = 'all';
    $('query').value = '';
    openNote(n.id);
    toast(message('已从摘录新建笔记'),undoFrom(old));
  });
  function refresh(i) {
    index = i;
    const n = EXCERPTS[i];
    Array.from(tabs.children).forEach((b,k) => b.setAttribute('aria-pressed',String(k === i)));
    const source = element('span','source',n.source + '（示例）');
    source.prepend(icon(i ? 'rss' : 'globe'));
    quote.replaceChildren(source,element('h3','',n.title),element('blockquote','',n.body));
    const duplicate = orderData.notes.find(v => !v.plain && v.source === n.source && v.title === n.title && v.body === n.body);
    saveClip.textContent = duplicate ? '另存一份' : '保存为笔记';
    if (duplicate) {
      const jump = button(duplicate.archived ? '已归档，查看原笔记' : '已保存，查看原笔记','plain',() => {
        closeModal();
        group = duplicate.archived ? 'archive' : 'all';
        $('query').value = '';
        openNote(duplicate.id);
      });
      quote.append(jump);
    }
  }
  tabs.append(button('Browser 网页','', () => refresh(0),'globe'),button('RSS 订阅','',() => refresh(1),'rss'));
  refresh(0);
  dialog('预览示例摘录',[tabs,quote,paragraph('确认后将把上方标题、正文和来源保存为一条本地笔记。两个示例都来自本页。')],[...actions,saveClip]);
}
function showNotice(text) {
  $('editor-notice').hidden = !text;
  $('editor-notice').textContent = text;
}
function editorError(text) {
  $('editor-error').hidden = !text;
  $('editor-error').textContent = text;
}
function isDirty() {
  return edit && isChanged(edit.base,edit.value);
}
function forgetDraft() {
  try { sessionStorage.removeItem(DRAFT_KEY); } catch { /* Uses memory only. */ }
}
const titleField = () => edit?.base.plain ? $('plain-title') : $('title');
// A textarea normalizes CR/CRLF to LF. Preserve untouched imported strings exactly.
function originalBreaks(value,base) {
  return base.replace(/\r\n?/g,'\n') === value ? base : value;
}
function trackDraft() {
  if (!edit) return;
  const v = edit.value;
  v.title = v.plain ? originalBreaks(titleField().value,edit.base.title) : titleField().value;
  v.body = v.plain ? originalBreaks($('body').value,edit.base.body) : $('body').value;
  v.tag = $('tag').value;
  $('cover-name').textContent = v.cover === 'none' ? '添加题图' : COVERS[v.cover];
  $('char-count').textContent = v.body.length.toLocaleString('zh-CN') + ' / 30,000';
  if (v.title.trim()) {
    editorError('');
    titleField().removeAttribute('aria-invalid');
  }
  if (isDirty()) {
    try {
      sessionStorage.setItem(DRAFT_KEY,JSON.stringify({ base:edit.base,value:v,isNew:edit.isNew }));
      $('draft-info').textContent = '本页草稿 · 尚未保存';
    } catch { $('draft-info').textContent = '未保存 · 刷新会丢失'; }
  } else {
    forgetDraft();
    $('draft-info').textContent = edit.isNew ? '新建笔记' : '没有新改动';
  }
}
function switchPreview(preview,focus = false) {
  showingPreview = preview;
  $('write-tab').setAttribute('aria-pressed',String(!preview));
  $('preview-tab').setAttribute('aria-pressed',String(preview));
  $('compose').hidden = preview;
  $('preview-scroll').hidden = !preview;
  if (preview) {
    paper($('preview'),edit.value,true);
    $('preview-scroll').scrollTop = 0;
    if (focus) $('preview-scroll').focus();
  } else if (focus) $('body').focus();
}

function startEdit(base, isNew = false, draft = null) {
  hideToast();
  const back = isNew ? 'list' : 'read';
  edit = { base,isNew,back,value:draft ? { ...draft } : { ...base },savedY:$('read-scroll').scrollTop };
  if (!isNew && getNote(base.id)) {
    selected = base.id;
    group = getNote(base.id).archived ? 'archive' : group;
  }
  setView('edit');
  render();
  $('edit-mode').textContent = isNew ? '新建笔记' : '编辑笔记';
  const plain = !!base.plain;
  $('title').hidden = $('title').disabled = plain;
  $('plain-title').hidden = $('plain-title').disabled = !plain;
  $('format').hidden = document.querySelector('.format-bar').hidden = plain;
  $('literal-mode').hidden = !plain;
  titleField().value = edit.value.title;
  titleField().removeAttribute('aria-invalid');
  titleField().scrollTop = 0;
  $('tag').value = edit.value.tag;
  $('body').value = edit.value.body;
  $('body').setSelectionRange(0,0);
  $('body').scrollTop = 0;
  editorError('');
  showNotice(draft ? '已恢复本页草稿，保存后才会更新笔记。' : '');
  trackDraft();
  switchPreview(false);
  if (!draft) {
    const input = isNew ? $('title') : $('body');
    input.setSelectionRange(0,0);
    input.focus({preventScroll:true});
    input.scrollTop = 0;
  }
}
function restoreDraft() {
  let data;
  try { data = JSON.parse(sessionStorage.getItem(DRAFT_KEY)); } catch { return; }
  if (!data || typeof data.isNew !== 'boolean' || !validFields(data.value) || !validFields(data.base)) return;
  if (!isNote({...data.base,title:'草稿'}) || data.base.id !== data.value.id || !isChanged(data.base,data.value)) return;
  const safe = { ...data.base };
  FIELDS.forEach(k => { safe[k] = data.value[k]; });
  if (!data.isNew && getNote(safe.id) && !isChanged(getNote(safe.id),safe)) {
    forgetDraft();
    return;
  }
  startEdit(data.base,data.isNew,safe);
}
function quitEditor(after) {
  const original = edit;
  edit = null;
  forgetDraft();
  setView(after ? (mobile.matches ? 'list' : 'read') : original.back);
  render();
  $('read-scroll').scrollTop = original.savedY;
  if (after) { after(); return; }
  if (view === 'read' && current()) $('edit').focus({preventScroll:true});
  else $('notes').querySelector('[aria-current]')?.focus({preventScroll:true});
}
function leaveEditor(after) {
  if (!edit) { if (after) after(); return; }
  if (!isDirty()) { quitEditor(after); return; }
  dialog('放弃未保存的修改？',[
    paragraph(edit.isNew ? '放弃后将清除本页草稿，不会新增笔记。' : '放弃后将清除本页草稿，保留上次保存的内容。')
  ],[
    button('继续编辑','outline',closeModal),
    button('放弃修改','warning',() => { closeModal(); quitEditor(after); })
  ]);
}
function saveEditor(asCopy = false) {
  if (!edit) return;
  const v = edit.value;
  if (v.plain ? !inRange(v.title,120) : !v.title.trim()) {
    switchPreview(false);
    editorError(v.plain ? '摘录笔记标题需有 1–120 个字符，不能全是空白。' : '请填写笔记标题，再保存。');
    titleField().setAttribute('aria-invalid','true');
    titleField().focus();
    return;
  }
  if (!validFields(v)) {
    editorError('标题最多 80 字，标签最多 16 字，正文最多 30,000 字符。');
    return;
  }
  resync();
  const actual = getNote(edit.base.id);
  const copy = edit.isNew || asCopy;
  if (!copy && (!actual || actual.archived || isChanged(actual,edit.base))) {
    dialog('原笔记已变化',[paragraph('另一窗口修改或归档了这条笔记。可以把当前内容另存为新笔记，原笔记保持不变。')],[
      button('继续编辑','outline',closeModal),
      button('另存为新笔记','primary',() => { closeModal(); saveEditor(true); })
    ]);
    return;
  }
  if (!copy && !isDirty()) { quitEditor(); return; }
  const now = Date.now();
  const n = { ...(copy ? newNote(uid(),now) : actual), title:v.plain ? v.title : v.title.trim(),body:v.body,tag:v.tag.trim(),
    cover:v.cover, source:edit.base.source,updated:now };
  if (copy && edit.base.plain) n.plain = true; // A conflict copy has no second claim on the original clip ID.
  const notes = copy ? [n,...orderData.notes] : orderData.notes.map(x => x.id === n.id ? n : x);
  if (!persist({ ...orderData,notes })) return;
  edit = null;
  forgetDraft();
  if (copy || !matches(n, query()) || (group === 'pinned' && !n.pinned)) {
    group = 'all';
    $('query').value = '';
  }
  openNote(n.id);
  toast(message(copy ? '已新建笔记' : '已保存修改'));
}
function insertFormat(kind) {
  if (!edit || edit.base.plain) return;
  const field = $('body');
  const editText = formatText(field.value,field.selectionStart,field.selectionEnd,kind);
  if (editText.body.length > field.maxLength) {
    editorError('正文已达到长度上限，请先缩短内容。');
    return;
  }
  field.setRangeText(editText.text,editText.start,editText.end,'end');
  field.focus();
  field.setSelectionRange(editText.left,editText.right);
  trackDraft();
}

// Accessible buttons and ordinary form controls work without drag, hover or a host app.
document.querySelectorAll('[data-action]').forEach(b => {
  b.addEventListener('click',() => leaveEditor(() => {
    if (b.dataset.action === 'clip') openClip();
    else if (b.dataset.action === 'import') importClipDialog();
    else startEdit(newNote(uid(),Date.now()),true);
  }));
});
$('query').addEventListener('input',updateList);
$('query').addEventListener('keydown',e => {
  if (e.isComposing || e.keyCode === 229) return;
  if (e.key === 'ArrowDown') {
    e.preventDefault();
    $('notes').querySelector('.note-item')?.focus();
  } else if (e.key === 'Enter') {
    e.preventDefault();
    const first = records()[0];
    if (first) leaveEditor(() => openNote(first.id));
    else $('query').blur();
  }
});
$('clear').onclick = clearQuery;
$('order').onchange = () => {
  if (persist({ ...orderData,order:$('order').value })) renderList(true);
};
$('filters').querySelectorAll('button').forEach(b => b.onclick = () => chooseGroup(b.dataset.show));
$('pin').onclick = () => changeFlag('pin');
$('archive').onclick = () => changeFlag('archive');
$('edit').onclick = () => { if (current() && !current().archived) startEdit(current()); };
$('return').onclick = returnToList;
$('cancel').onclick = () => leaveEditor();
$('editor').onsubmit = e => { e.preventDefault(); saveEditor(); };
$('title').onkeydown = e => {
  if (e.key === 'Enter' && !e.isComposing && e.keyCode !== 229) {
    e.preventDefault();
    $('body').focus();
  }
};
['title','plain-title','tag','body'].forEach(id => $(id).addEventListener('input',trackDraft));
$('write-tab').onclick = () => switchPreview(false,true);
$('preview-tab').onclick = () => switchPreview(true,true);
$('cover').onclick = coverDialog;
$('format').onclick = formatDialog;
document.querySelectorAll('[data-insert]').forEach(b => b.onclick = () => insertFormat(b.dataset.insert));
$('info').onclick = infoDialog;
$('modal-close').onclick = closeModal;
$('modal').addEventListener('cancel',e => {
  // Cancelling the native file picker also fires a bubbling cancel on the input.
  if (e.target !== $('modal')) return;
  e.preventDefault();
  closeModal();
});
$('modal').addEventListener('click',e => {
  if (e.target !== $('modal')) return;
  const b = $('modal').getBoundingClientRect();
  if (e.clientX < b.left || e.clientX > b.right || e.clientY < b.top || e.clientY > b.bottom) closeModal();
});
$('toast-close').onclick = hideToast;
$('undo').onclick = () => { const undo = lastUndo; hideToast(); if (undo) undo(); };
$('toast').addEventListener('focusin',() => clearTimeout(toastTimer));
$('toast').addEventListener('focusout',() => {
  clearTimeout(toastTimer);
  toastTimer = setTimeout(hideToast,4000);
});
document.addEventListener('keydown', e => {
  if ($('modal').open || e.isComposing || e.keyCode === 229 || e.altKey) return;
  const cmd = e.ctrlKey || e.metaKey;
  if (cmd && e.key.toLowerCase() === 'k') {
    e.preventDefault();
    leaveEditor(() => { setView('list'); $('query').focus(); $('query').select(); });
  } else if (cmd && e.key.toLowerCase() === 's' && edit) {
    e.preventDefault();
    saveEditor();
  } else if (e.key === 'Escape') {
    // The same Escape must not immediately dismiss the discard dialog we open below.
    e.preventDefault();
    if (e.target === $('query') && $('query').value) clearQuery();
    else if (edit) leaveEditor();
    else if (mobile.matches && view === 'read') returnToList();
    else hideToast();
  }
});
window.addEventListener('popstate',() => {
  if (closingPanel) {
    closingPanel = false;
    if (view !== 'list') setView(view);
    return;
  }
  if (history.state?.notesPanel || !mobile.matches || view === 'list') return;
  if ($('modal').open) {
    closeModal();
    setView(view);
  } else if (edit) {
    if (isDirty()) setView(view);
    leaveEditor();
  } else returnToList();
});
window.addEventListener('storage',e => {
  if (e.key === MODEL_KEY || e.key === null) resync();
});
mobile.addEventListener('change',() => {
  setView(view);
  if (view === 'list') $('notes').querySelector('[aria-current]')?.scrollIntoView({block:'nearest'});
});
if (/Mac|iPhone|iPad/.test(navigator.platform)) $('search-key').textContent = '⌘ K';
initial();
render();
restoreDraft();
if (!persistent && !edit) toast('存储不可用，修改刷新后失效');
