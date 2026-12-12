// UTF-8, exact field sets, strict Unicode and literal-only file notes.
const CLIP_SCHEMA = 'omniflow.clip/v1';
const CLIP_BYTES = 32 * 1024;
const idOfClip = v => typeof v === 'string' && /^clip_[0-9a-f]{12,64}$/.test(v);
const scalarString = v => typeof v === 'string' && !/[\uD800-\uDFFF]/u.test(v);
const hasText = v => scalarString(v) && /[^\p{White_Space}\uFEFF]/u.test(v);
const inRange = (v,n) => hasText(v) && Array.from(v).length <= n;
function hasExactKeys(value,names) {
  return value !== null && typeof value === 'object' && !Array.isArray(value) &&
    Object.keys(value).length === names.length && names.every(k => Object.hasOwn(value,k));
}
function clipFail(code, explanation) {
  const error = new Error(explanation);
  error.code = code;
  throw error;
}
function checkClipSize(size) {
  if (size > CLIP_BYTES) clipFail('SIZE', '文件超过 32 KiB，请选择更小的摘录。');
  if (!Number.isInteger(size) || size < 1) clipFail('EMPTY', '文件为空，请重新选择。');
}
// JSON.parse keeps the last duplicate field. Valid JSON with this shape has exactly
// six object members. Count only structural colons after successful parsing.
function objectMembers(json) {
  let quoted = false, count = 0;
  for (let i=0; i<json.length; i++) {
    if (quoted && json[i] === '\\') i++;
    else if (json[i] === '"') quoted = !quoted;
    else if (!quoted && json[i] === ':') count++;
  }
  return count;
}
function parseClip(bytes) {
  checkClipSize(bytes.byteLength);
  let raw, value;
  try { raw = new TextDecoder('utf-8',{fatal:true}).decode(bytes); }
  catch { clipFail('ENCODING','无法按 UTF-8 读取，请重新导出 JSON 文件。'); }
  try { value = JSON.parse(raw); }
  catch { clipFail('JSON','JSON 内容不完整或格式有误，请重新导出。'); }
  if (!hasExactKeys(value,['schema','id','title','text','source']) || !hasExactKeys(value.source,['label'])) {
    clipFail('FIELDS','字段不符合摘录格式。请使用 Browser 导出的原始 JSON 文件。');
  }
  if (objectMembers(raw) !== 6) clipFail('DUPLICATE_KEY','文件包含重复字段，请重新导出。');
  if (value.schema !== CLIP_SCHEMA) clipFail('VERSION','不支持此摘录版本。需要 omniflow.clip/v1。');
  if (!idOfClip(value.id)) clipFail('ID','摘录 ID 格式不正确，请重新导出。');
  for (const [field, label, limit, code] of [[value.title,'标题',120,'TITLE'],
      [value.text,'正文',4000,'TEXT'],[value.source.label,'来源',120,'LABEL']]) {
    if (!inRange(field,limit)) clipFail(code, label + '应为 1–' + limit + ' 个字符的文本，不能全是空白。');
  }
  return value;
}
function fileNote(clip,id,now) {
  return { ...newNote(id,now), title:clip.title, body:clip.text, tag:'摘录', plain:true,
    source:clip.source.label, clipId:clip.id };
}
function sourceIsValid(note) {
  if (note.plain === true) return inRange(note.source,120) &&
    (!Object.hasOwn(note,'clipId') || idOfClip(note.clipId));
  return !Object.hasOwn(note,'plain') && !Object.hasOwn(note,'clipId') &&
    (note.source === '' || SOURCES.includes(note.source));
}
function uniqueClipIds(notes) {
  const ids = notes.filter(note => note.clipId).map(note => note.clipId);
  return new Set(ids).size === ids.length;
}
