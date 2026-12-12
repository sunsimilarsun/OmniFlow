function createEngine() {
  // 每个内置片段是完整的两句原文。整理与转存均只处理用户确认的片段。
  const sources = [
    {
      id: 'notes', name: '徒步计划', type: '笔记', icon: 'note',
      items: [
        '周六 08:30 在青溪站东口集合。提前确认同行人数。',
        '松岭环线全长约 8 公里。出发前下载离线地图。',
        '山顶没有补给点。记得带上饮用水和午餐。'
      ]
    },
    {
      id: 'web', name: '装备清单', type: '网页', icon: 'globe',
      items: [
        '山顶风大，气温偏低。准备一件轻薄防风衣。',
        '林间的石阶容易打滑。带上防滑登山杖。',
        '沿途没有充电站。出发前给头灯和充电宝充电。'
      ]
    },
    {
      id: 'rss', name: '天气简报', type: '订阅', icon: 'rss',
      items: [
        '青溪谷周六清晨有雾。出发前查看步道开放公告。',
        '午后可能有阵雨。备好雨披和背包防雨罩。',
        '当地日落时间为 17:40。请在 16:00 前返回山脚。'
      ]
    }
  ];
  const all = sources.flatMap(({id, name, type, icon, items}) => items.map((text, i) => ({
    id: `${id}-${i + 1}`, source: id, name, type, icon, number: i + 1, text
  })));
  const ids = new Set(all.map(item => item.id));
  const sourceIds = new Set(sources.map(item => item.id));
  const validTime = v => Number.isSafeInteger(v) && v > 0 && v <= 8640000000000000;
  function clean(list) {
    if (!Array.isArray(list)) return [];
    return Array.from(new Set(list.filter(id => ids.has(id))));
  }
  function parts(list) {
    return clean(list).map(id => all.find(x => x.id === id));
  }
  function draft(value) {
    return {
      source: sourceIds.has(value?.source) ? value.source : sources[0].id,
      ids: clean(value?.ids)
    };
  }
  function targets(value) {
    if (value == null) return {notes: true, todo: true};
    return {notes: value.notes === true, todo: value.todo === true};
  }
  function records(value) {
    const result = [];
    if (!Array.isArray(value)) return result;
    for (const record of value) {
      const selected = clean(record?.ids);
      if (!selected.length || !validTime(record?.at) || typeof record?.key !== 'string' ||
          !/^[a-z0-9-]{4,50}$/.test(record.key) || result.some(r => r.key === record.key)) continue;
      const todoIds = clean(record.todo?.ids).filter(id => selected.includes(id));
      result.push({
        key: record.key, at: record.at, ids: selected,
        notes: validTime(record.notes?.at) ? {at: record.notes.at} : null,
        todo: validTime(record.todo?.at) && todoIds.length ? {at: record.todo.at, ids: todoIds} : null
      });
    }
    return result;
  }
  function describe(list) {
    const chosen = parts(list);
    const names = Array.from(new Set(chosen.map(item => item.name)));
    return {
      chosen, names,
      title: names.length === 1 ? names[0] : '周末徒步计划',
      chars: chosen.reduce((sum, x) => sum + [...x.text].length, 0)
    };
  }
  // 首句保留标点，第二句仅移除句号和礼貌前缀，不生成原文没有的日期、人数或地点。
  function organize(list) {
    return parts(list).map(({id, text}) => {
      const [fact, task] = text.split('。');
      return {id, fact: fact + '。', task: task.replace(/^(?:请|记得)/u, '')};
    });
  }
  function note(list) {
    const lines = organize(list);
    return {
      title: describe(list).title,
      body: ['要点', ...lines.map(line => `• ${line.fact}`), '', '待办', ...lines.map(line => `□ ${line.task}`)].join('\n')
    };
  }
  function prepareTransfer(record, type, selectedIds, available, at) {
    if (!record || (type !== 'notes' && type !== 'todo')) return {error: 'missing'};
    if (record[type]) return {error: 'exists'};
    if (available?.[type] !== true) return {error: 'offline'};
    if (!validTime(at)) return {error: 'time'};
    const picked = clean(selectedIds).filter(id => record.ids.includes(id));
    if (type === 'todo' && !picked.length) return {error: 'empty'};
    return {value: {...record, [type]: type === 'notes' ? {at} : {at, ids: picked}}};
  }
  return {sources, all, clean, parts, draft, targets, records, describe, organize, note, prepareTransfer};
}
