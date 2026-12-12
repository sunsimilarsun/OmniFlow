// Pure model shared by the reader, editor and offline tests. No DOM or I/O.
const MODEL_KEY = 'omniflow.notes.local-demo.v2';
const DRAFT_KEY = 'omniflow.notes.session-draft.v2';
const COVERS = Object.freeze({ none: '无题图', mountain: '松岭晨光', sea: '海岸灯塔' });
const SOURCES = Object.freeze(['Browser · 搜索体验观察', 'RSS · 每周阅读', 'RSS · 设计手札']);
const EXCERPTS = Object.freeze([
  { source: SOURCES[0], title: '为什么同一个词需要多个搜索入口',
    body: '为不同类型的查询保留不同目标。先展示本机结果，再让用户选择去哪里。' },
  { source: SOURCES[1], title: '阅读摘要：让信息筛选更轻',
    body: '先看标题、刊物、摘要，再决定打开原文或保存摘录。' }
]);
const ORDERS = ['recent', 'created', 'title'];
const FIELDS = ['title', 'body', 'tag', 'cover'];
function seed(now) {
  const minute = 60000, hour = 60 * minute, day = 24 * hour;
  return [
    ['forest', '周末去松岭徒步',
      '周六从青溪桥出发，沿杉林小径走到望云台。下山去老街吃碗汤面，在河边晒晒太阳。\n\n## 出发前的清单\n- [x] 下载步道的离线地图\n- [ ] 装好水壶、饭团和坚果\n- [ ] 带上相机和轻便的防风外套\n\n## 路线与时间\n**08:30** 在青溪桥的木牌旁集合。\n**10:00** 抵达望云台，沿山脊往西走。\n**12:30** 从南坡下山，回到老街。\n\n> 过桥时慢一点。清晨的光穿过杉树林，刚好落在水面上。',
      '出行', 'mountain', 12 * minute, true],
    ['brew', '手冲咖啡配方',
      '浅烘豆 15 g，水温 92°C，粉水比 1:16。\n\n## 分三段注水\n- 先注入 30 g 水，等待 30 秒。\n- 缓慢绕圈，将总水量加到 150 g。\n- 最后一段注至 240 g，在两分半左右结束。\n\n> 明天把研磨调粗一格，记下酸甜感的变化。',
      '生活', 'none', 3 * hour, true],
    ['space', '留白也是设计的一部分',
      '留白给眼睛一个停下来的地方，也让相邻的内容建立起关系。\n\n> 排版时，先看页面里最重要的一句话有没有足够的呼吸空间。',
      '摘录', 'none', 6 * hour, false, false, SOURCES[2]],
    ['exhibit', '小型摄影展的想法',
      '给每一张照片配一段环境声。观展的人可以沿着声音走过一整天。\n\n## 三个章节\n- 早晨的菜场\n- 午后的车站\n- 入夜的河堤',
      '灵感', 'none', 23 * hour, false],
    ['studio', '工作室周会记录',
      '本周重点是整理访谈记录和确认下次工作坊的场地。\n\n## 跟进事项\n- [x] 按主题归类访谈\n- [ ] 核对展架尺寸\n- [ ] 整理志愿者手册',
      '工作', 'none', 2 * day, false],
    ['herbs', '阳台上的香草',
      '罗勒喜欢朝南的窗台，薄荷单独种在陶盆里。等新叶再多一点，试试做一杯柠檬薄荷水。',
      '生活', 'none', 4 * day, false],
    ['lighthouse', '沿海骑行日记',
      '风向从东转到西，沿着堤岸骑了十七公里，在白色灯塔下看到第一艘出海的帆船。\n\n## 下次再来\n- 从旧港口出发\n- 留一点时间去看日落',
      '出行', 'sea', 7 * day, false, true]
  ].map(([id,title,body,tag,cover,age,pinned,archived=false,source=''], i) => ({
    id, title, body, tag, cover, pinned, archived, source,
    created: now - age - (12 - i) * day, updated: now - age
  }));
}

function validFields(note) {
  return !!note && typeof note.title === 'string' && note.title.length <= (note.plain ? 240 : 80) &&
    typeof note.tag === 'string' && note.tag.length <= 16 &&
    typeof note.body === 'string' && note.body.length <= 30000 &&
    typeof note.cover === 'string' && Object.hasOwn(COVERS, note.cover);
}
function isNote(note) {
  const dateOK = n => Number.isSafeInteger(n) && n > 0 && n < 8640000000000000;
  return validFields(note) && (note.plain ? inRange(note.title,120) : !!note.title.trim()) &&
    typeof note.id === 'string' && /^[a-zA-Z0-9_-]{1,72}$/.test(note.id) &&
    typeof note.pinned === 'boolean' && typeof note.archived === 'boolean' &&
    sourceIsValid(note) &&
    dateOK(note.updated) && dateOK(note.created);
}
function decode(raw) {
  const doc = JSON.parse(raw);
  if (!doc || doc.v !== 2 || !Array.isArray(doc.notes) || !doc.notes.every(isNote) || !uniqueClipIds(doc.notes) ||
      new Set(doc.notes.map(n => n.id)).size !== doc.notes.length || !ORDERS.includes(doc.order)) {
    throw new Error('Invalid Notes document');
  }
  return doc;
}
function clipNote(index, id, now) {
  return { ...EXCERPTS[index], id, created: now, updated: now, pinned: false, archived: false,
    tag: '摘录', cover: 'none' };
}
function newNote(id, now) {
  return { id, title: '', body: '', tag: '', cover: 'none', source: '',
    pinned: false, archived: false, created: now, updated: now };
}
function matches(n, q) {
  return !q || [n.title,n.body,n.tag,n.source].some(value => value.toLowerCase().includes(q.toLowerCase()));
}
function partition(notes, query, order) {
  const q = query.trim();
  const list = notes.filter(n => matches(n, q));
  list.sort((a,b) => {
    if (!a.archived && !b.archived && a.pinned !== b.pinned) return a.pinned ? -1 : 1;
    if (a.archived !== b.archived) return a.archived ? 1 : -1;
    if (order === 'title') return a.title.localeCompare(b.title, 'zh-CN');
    return order === 'created' ? b.created - a.created : b.updated - a.updated;
  });
  const all = list.filter(n => !n.archived);
  return { all, pinned: all.filter(n => n.pinned), archive: list.filter(n => n.archived) };
}
function isChanged(a,b) {
  return FIELDS.some(key => a[key] !== b[key]);
}

// Deliberately small Markdown subset. All strings remain text, including HTML and URLs.
function inlinePieces(text) {
  const parts = [];
  const marks = /\*\*([^*\n]+)\*\*|`([^`\n]+)`/g;
  let end = 0;
  for (const match of text.matchAll(marks)) {
    if (match.index > end) parts.push(['text', text.slice(end, match.index)]);
    parts.push(match[1] ? ['strong', match[1]] : ['code', match[2]]);
    end = match.index + match[0].length;
  }
  if (end < text.length) parts.push(['text', text.slice(end)]);
  return parts;
}
function blocks(body) {
  const result = [];
  body.split('\n').forEach((line, index) => {
    const task = /^[-*] \[([ xX])\](?: +(.*)|$)/.exec(line);
    const heading = /^(#{1,3}) +(.+)$/.exec(line);
    const bullet = /^[-*] +(.+)$/.exec(line);
    if (!line.trim()) result.push({ kind: 'gap', text: '' });
    else if (task) result.push({ kind:'task', index, checked: task[1] !== ' ', text: task[2] || '' });
    else if (heading) result.push({ kind:'h' + (heading[1].length+1), text:heading[2] });
    else if (bullet) result.push({ kind:'li', text:bullet[1] });
    else if (line.startsWith('> ')) result.push({ kind:'blockquote', text:line.slice(2) });
    else result.push({ kind:'p', text:line });
  });
  return result;
}
function toggleLine(text, index) {
  const lines = text.split('\n');
  if (lines[index] !== undefined) {
    lines[index] = lines[index].replace(/^([-*] \[)([ xX])(\])(?= |$)/, (_,a,b,c) => a + (b === ' ' ? 'x' : ' ') + c);
  }
  return lines.join('\n');
}
function snippet(body,query,plain = false) {
  const needle = query.trim().toLowerCase();
  const sample = plain ? body.trim() : body.replace(/^(?:#{1,3} |> |[-*] (?:\[[xX ]\] )?)/gm,'').replace(/\*\*|`/g, '').replace(/\s+/g,' ').trim();
  if (!sample) return '暂无正文';
  const match = sample.toLowerCase().indexOf(needle);
  if (needle && match > 10) return '…' + sample.slice(match-7,match+70);
  return sample.slice(0,90);
}
function stamp(ts, now = new Date()) {
  const date = new Date(ts);
  const time = [date.getHours(), date.getMinutes()].map(x => String(x).padStart(2,'0')).join(':');
  const midnight = new Date(now.getFullYear(),now.getMonth(),now.getDate());
  const yesterday = new Date(now.getFullYear(),now.getMonth(),now.getDate()-1);
  if (ts >= midnight.getTime() && date.toDateString() === now.toDateString()) return '今天 ' + time;
  if (ts >= yesterday.getTime() && ts < midnight.getTime()) return '昨天 ' + time;
  return (date.getFullYear() !== now.getFullYear() ? date.getFullYear() + '年' : '') +
    (date.getMonth()+1) + '月' + date.getDate() + '日';
}
function countText(value) {
  return Array.from(value.replace(/\s/g, '')).length;
}
function formatText(body, start, end, kind) {
  const part = body.slice(start,end);
  let text, left, right;
  if (kind === 'bold' || kind === 'code') {
    const mark = kind === 'bold' ? '**' : '`';
    text = mark + part + mark;
    left = start + mark.length;
    right = left + part.length;
  } else {
    const prefix = { heading: '## ', list: '- ', task: '- [ ] ', quote: '> ' }[kind];
    start = start ? body.lastIndexOf('\n',start-1)+1 : 0;
    const lines = body.slice(start,end).split('\n');
    text = lines.map((x,i) => !x && i > 0 && i === lines.length-1 ? '' : prefix + x).join('\n');
    left = right = start + text.length;
  }
  return { body:body.slice(0,start) + text + body.slice(end), left, right, start, end, text };
}
