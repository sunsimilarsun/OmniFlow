// Manual file import. The picker is the only route for Browser data into Notes.
// The selected bytes and preview are held by this one dialog, never in a draft.
function downloadPracticeFile() {
  const blob = new Blob([PRACTICE_JSON],{type:'application/json;charset=utf-8'});
  const url = URL.createObjectURL(blob);
  const link = element('a');
  link.href = url;
  link.download = 'browser-sample.clip.json';
  link.hidden = true;
  document.body.append(link);
  link.click();
  link.remove();
  setTimeout(() => URL.revokeObjectURL(url),30000);
}
function fileText(tag,cls,value) {
  const node = element(tag,cls,value);
  node.dir = 'auto';
  return node;
}
function importClipDialog() {
  hideToast();
  let generation = 0, active = true;
  const input = element('input');
  input.id = 'clip-file';
  input.type = 'file';
  input.accept = '.json,application/json';
  input.hidden = true;
  input.setAttribute('aria-label','选择 Browser 摘录文件');
  const panel = element('div','import-panel');
  panel.id = 'import-panel';
  const state = element('p','import-state');
  state.id = 'import-state';
  state.setAttribute('role','status');
  state.setAttribute('aria-live','polite');
  const cancel = button('取消','outline',closeModal);
  const choose = button('选择 JSON 文件','primary',() => input.click(),'folder');
  choose.id = 'choose-file';
  const again = button('重新选择','plain',() => input.click());
  again.id = 'choose-again';
  const demo = button('下载合成样例','plain',downloadPracticeFile,'download');
  demo.id = 'practice-download';
  const hint = paragraph('只读取你选择的文件，内容留在当前浏览器。');
  const duplicate = clip => orderData.notes.find(n => n.clipId === clip.id);
  function screen(name,title,announcement,children,actions) {
    if (!active) return;
    $('modal').dataset.fileStage = name;
    $('modal-title').textContent = title;
    state.textContent = announcement;
    panel.replaceChildren(...children);
    $('modal-actions').replaceChildren(...actions);
    $('modal-content').scrollTop = 0;
  }
  function fileRow(file) {
    const row = element('div','file-row');
    row.append(icon('file'),fileText('span','file-name',file.name),again);
    return row;
  }
  function initialScreen() {
    const hero = element('div','file-hero');
    const badge = element('span','file-badge');
    badge.append(icon('file'));
    hero.append(badge,element('h3','','打开 Browser 摘录'),
      paragraph('在 Browser 手动导出摘录，再选择该文件。确认前可以核对完整内容。'),
      element('p','file-spec','UTF-8 JSON  ·  最大 32 KiB'));
    const tryIt = element('div','practice-row');
    tryIt.append(element('span','','还没有文件？'),demo);
    screen('choose','导入摘录','',[hero,tryIt,hint],[cancel,choose]);
  }
  function failed(file,error) {
    const reason = element('div','import-error');
    reason.append(element('strong','','未导入'),paragraph(error.message));
    screen('error','导入摘录','文件校验失败。' + error.message,
      [fileText('p','file-error-name',file.name),reason,hint],[cancel,choose]);
    $('modal').dataset.error = error.code || 'READ';
    choose.focus({preventScroll:true});
  }
  function existing(file,clip,note) {
    const old = element('div','original-note');
    old.append(element('span','tag',note.archived ? '已归档' : '已保存'),
      fileText('h3','original-title',note.title),
      fileText('p','original-label',note.source),element('code','file-id',clip.id));
    const jump = button('查看原笔记','primary',() => {
      resync();
      const latest = duplicate(clip);
      if (!latest) { preview(file,clip); return; }
      closeModal();
      group = latest.archived ? 'archive' : 'all';
      $('query').value = '';
      openNote(latest.id);
    });
    jump.id = 'open-original';
    screen('duplicate','这条摘录已导入','已找到相同 ID 的笔记，未新增或覆盖内容。',
      [fileRow(file),old,paragraph('摘录 ID 与原笔记相同。没有新增或覆盖内容。')],[cancel,jump]);
    jump.focus({preventScroll:true});
  }
  function preview(file,clip) {
    const match = duplicate(clip);
    if (match) { existing(file,clip,match); return; }
    const details = element('article','import-preview');
    const summary = element('div','import-summary');
    summary.append(icon('check'),element('span','','校验通过'),
      element('span','summary-count','只读预览 · 正文 ' + Array.from(clip.text).length + ' 字符'));
    const source = element('div','import-source');
    source.append(icon('globe'),fileText('bdi','import-label',clip.source.label));
    details.append(summary,fileText('h3','import-title',clip.title),source,
      fileText('p','import-text',clip.text),element('code','file-id',clip.id));
    const note = paragraph('确认后在本机新建一条纯文本笔记。');
    note.setAttribute('role','status');
    note.id = 'import-save-status';
    const confirm = button('确认导入','primary',() => {
      if (!active || confirm.disabled) return;
      confirm.disabled = true;
      resync();
      const oldNote = duplicate(clip);
      if (oldNote) { existing(file,clip,oldNote); return; }
      const old = snapshot();
      const n = fileNote(clip,uid(),Date.now());
      // A blocked write must never create a transient phantom or report success.
      const saved = persist({ ...orderData,notes:[n,...orderData.notes] },true);
      if (!saved) {
        const clash = duplicate(clip);
        if (clash) { existing(file,clip,clash); return; }
        note.classList.add('save-error');
        note.textContent = '未导入。无法写入本机存储，请检查浏览器权限或可用空间后重试。';
        confirm.disabled = !persistent;
        note.scrollIntoView({block:'nearest'});
        return;
      }
      closeModal();
      group = 'all';
      $('query').value = '';
      openNote(n.id);
      toast('已导入 1 条纯文本笔记',undoFrom(old));
    });
    confirm.id = 'confirm-import';
    if (!persistent) {
      note.classList.add('save-error');
      note.textContent = '本机存储不可用。这里只能预览，请允许存储后重新打开。';
      confirm.disabled = true;
    }
    screen('preview','预览摘录','文件校验通过。请核对内容，再确认导入。',
      [fileRow(file),details,note],[cancel,confirm]);
    // Stay at the top. Keyboard users can scroll the whole read-only preview.
    $('modal-content').focus({preventScroll:true});
  }
  input.addEventListener('change',async () => {
    const file = input.files?.[0];
    input.value = '';
    if (!active || !file) return;
    const token = ++generation;
    delete $('modal').dataset.error;
    screen('reading','读取摘录','正在校验文件…',[fileRow(file),paragraph('正在校验文件…')],[cancel]);
    try {
      checkClipSize(file.size);
      const bytes = await file.arrayBuffer();
      if (!active || token !== generation) return;
      const clip = parseClip(bytes);
      resync();
      preview(file,clip);
    } catch (e) {
      if (!active || token !== generation) return;
      failed(file,typeof e.code === 'string' ? e : {code:'READ',message:'文件读取失败，请重新选择本机上的 JSON 文件。'});
    }
  });
  state.classList.add('sr');
  dialog('导入摘录',[input,state,panel],[cancel,choose],() => {
    active = false;
    generation++;
    input.value = '';
    $('modal-content').removeAttribute('tabindex');
    $('modal-content').replaceChildren();
    $('modal-actions').replaceChildren();
    delete $('modal').dataset.fileStage;
    delete $('modal').dataset.error;
  });
  $('modal-content').tabIndex = 0;
  initialScreen();
  choose.focus({preventScroll:true});
}
