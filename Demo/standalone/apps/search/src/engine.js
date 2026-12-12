/* Offline fixtures and deterministic search/dispatch previews. No device or network API. */
(() => {
  "use strict";

  const initialSources = [
    {
      id: "bing", name: "Bing", alias: "b", kind: "web", icon: "bing",
      target: "系统默认浏览器", template: "https://www.bing.com/search?q={query}"
    },
    {
      id: "wiki", name: "维基百科", alias: "wiki", kind: "web", icon: "wiki",
      target: "系统默认浏览器", template: "https://zh.wikipedia.org/w/index.php?search={query}"
    },
    {
      id: "bili", name: "哔哩哔哩", alias: "bl", kind: "app", icon: "bili",
      target: "哔哩哔哩 · tv.danmaku.bili", template: "https://search.bilibili.com/all?keyword={query}"
    },
    {
      id: "network", name: "网络设置", alias: "net", kind: "open", icon: "wifi",
      target: "系统设置 · 网络和互联网", template: ""
    }
  ];

  // Synthetic public ACTION_SEARCH receivers, independent of configured rules.
  const standardEndpoints = [
    { id: "sample-maps", name: "示例地图", icon: "map", target: "dev.example.maps/.SearchActivity" },
    { id: "sample-library", name: "示例书库", icon: "book", target: "dev.example.library/.BookSearchActivity" }
  ];

  function fresh() {
    return {
      sources: initialSources.map(source => ({
        ...source, enabled: true, available: true, dock: source.kind !== "open"
      })),
      defaultId: "bing",
      permissions: { contacts: false, calendar: false },
      ranges: { contacts: true, calendar: true }
    };
  }

  // Readings belong to individual names/parents so multi-term and pinyin reasons
  // use the same piece of evidence as the result. All personal records are invented.
  const fixtures = [
    { id: "camera", title: "相机", reading: "xiang ji", kind: "app", icon: "camera", pinned: true,
      subtitle: "本机应用", target: "相机 · 主界面", aliases: ["camera", "拍照"] },
    { id: "maps", title: "地图", reading: "di tu", kind: "app", icon: "map", pinned: true,
      subtitle: "本机应用", target: "地图 · 主界面", aliases: ["maps", "导航"] },
    { id: "photo", title: "拍照", reading: "pai zhao", kind: "shortcut", icon: "camera",
      subtitle: "相机 · 公开拍照入口", target: "相机 · 拍照模式", parentId: "camera" },
    { id: "selfie", title: "拍摄自拍", reading: "pai she zi pai", kind: "shortcut", icon: "selfie",
      subtitle: "相机 · 快捷方式", target: "相机 · 自拍模式", parentId: "camera",
      aliases: ["自拍"], aliasReadings: ["zi pai"] },
    { id: "video", title: "录制视频", reading: "lu zhi shi pin", kind: "shortcut", icon: "video",
      subtitle: "相机 · 公开录像入口", target: "相机 · 录像模式", parentId: "camera",
      aliases: ["录像"], aliasReadings: ["lu xiang"] },
    { id: "clock", title: "时钟", reading: "shi zhong", kind: "app", icon: "clock", pinned: true,
      subtitle: "本机应用", target: "时钟 · 主界面", aliases: ["clock"] },
    { id: "alarm", title: "添加闹钟", reading: "tian jia nao zhong", kind: "shortcut", icon: "alarm",
      subtitle: "时钟 · 快捷方式", target: "时钟 · 闹钟编辑", parentId: "clock" },
    { id: "bilibili", title: "哔哩哔哩", reading: "bi li bi li", kind: "app", icon: "bili", pinned: true, appTargetId: "bili",
      subtitle: "本机应用", target: "哔哩哔哩 · 主界面", aliases: ["tv.danmaku.bili", "视频"] },
    { id: "wifi", title: "网络和互联网", reading: "wang luo he hu lian wang", kind: "setting", icon: "wifi",
      subtitle: "Android · 系统设置", target: "系统设置 · 网络和互联网", aliases: ["wifi", "wi-fi", "wlan", "无线网络"] },
    { id: "display", title: "显示与亮度", reading: "xian shi yu liang du", kind: "setting", icon: "display",
      subtitle: "Android · 系统设置", target: "系统设置 · 显示", aliases: ["屏幕", "display"] },
    { id: "contact-a", title: "示例联系人甲", reading: "shi li lian xi ren jia", kind: "contact", icon: "contact",
      subtitle: "虚构名片 · 通讯录", target: "联系人 · 示例联系人甲", permission: "contacts" },
    { id: "reading", title: "周五阅读整理", reading: "zhou wu yue du zheng li", kind: "calendar", icon: "calendar",
      subtitle: "示例日程 · 周五 16:00", target: "日历 · 周五阅读整理", permission: "calendar",
      aliases: ["阅读会", "日程", "日历"] }
  ];

  const fold = value => String(value || "").normalize("NFKC").trim().toLowerCase();
  const acceptsKeywords = source => source && ["web", "app"].includes(source.kind);
  const allowed = (item, state) => !item.permission ||
    (state.permissions[item.permission] && state.ranges[item.permission]);
  const isWebInput = text => /^(https?:\/\/|www\.)/i.test(text);

  // Build immutable fixture search fields once. Editable source shortcuts are
  // prepared from the current settings so later edits and revocations are visible.
  function prepareReading(reading) {
    if (!reading) return null;
    const syllables = fold(reading).split(/\s+/);
    return { full: syllables.join(""), initials: syllables.map(part => part[0]).join("") };
  }

  function prepareFields(row) {
    return {
      title: fold(row.title), parent: fold(row.parent), aliases: (row.aliases || []).map(fold),
      titleReading: prepareReading(row.reading), parentReading: prepareReading(row.parentReading),
      aliasReadings: (row.aliasReadings || []).map(prepareReading)
    };
  }

  const fixtureFields = new Map();
  const appsById = new Map(fixtures.filter(row => row.kind === "app").map(row => [row.id, row]));
  for (const row of fixtures) {
    if (row.parentId) {
      const app = appsById.get(row.parentId);
      row.parent = app.title;
      row.parentReading = app.reading;
    }
    fixtureFields.set(row, prepareFields(row));
  }

  function dock(state) {
    // A configured app can disappear after a rule has been enabled. Keep its identity
    // and report that failure on tap, as with package-bound Android dispatch.
    return state.sources.filter(source => acceptsKeywords(source) && source.enabled && source.dock);
  }

  function candidates(state) {
    const saved = state.sources.filter(source => source.kind === "open" && source.enabled).map(source => ({
      id: "source-" + source.id, kind: "shortcut", sourceId: source.id, title: source.name,
      subtitle: "已保存的快捷入口", target: source.target, icon: source.icon, aliases: [source.alias]
    }));
    return [...fixtures.filter(row => allowed(row, state)), ...saved];
  }

  function tokenize(input) {
    const words = [];
    let buffer = "", quote = "", error = "";
    function emit(literal) {
      const value = fold(buffer);
      if (literal && !value) error = "引号内需要有效关键词";
      if (value) words.push({ value, literal });
      buffer = "";
    }
    for (let i = 0; i < input.length; i++) {
      const c = input[i];
      if (c === "\\" && /["“”\\]/.test(input[i + 1] || " ")) buffer += input[++i];
      else if (quote) {
        if (c === quote) { emit(true); quote = ""; } else buffer += c;
      } else if (c === '"' || c === "“") {
        emit(false); quote = c === '"' ? '"' : "”";
      } else if (/[\s,，;；、]/.test(c)) emit(false);
      else buffer += c;
    }
    if (quote) error = "引号尚未闭合，请补齐短语引号";
    emit(false);
    if (words.length > 16) error = "本机查询最多支持 16 个关键词或短语";
    return { words, error };
  }

  function phonetic(needle, reading) {
    if (!reading) return null;
    const { full, initials } = reading;
    if (full === needle) return [3, "拼音匹配"];
    if (full.startsWith(needle)) return [4, "拼音匹配"];
    if (initials === needle) return [5, "首字母匹配"];
    if (initials.startsWith(needle)) return [6, "首字母匹配"];
    if (full.includes(needle)) return [7, "拼音匹配"];
    return null;
  }

  function evidence(fields, word) {
    const { title, parent, aliases } = fields, term = word.value;
    if (title === term) return [0, "名称完全匹配"];
    if (title.startsWith(term)) return [1, "名称前缀匹配"];
    if (title.includes(term)) return [2, "名称包含关键词"];
    if (aliases.includes(term)) return [12, "别名匹配"];
    if (aliases.some(alias => alias.includes(term))) return [13, "别名匹配"];
    if (parent.includes(term)) return [10, "所属应用匹配"];
    if (!word.latin) return null;
    const titleHit = phonetic(word.latin, fields.titleReading);
    if (titleHit) return titleHit;
    const parentHit = phonetic(word.latin, fields.parentReading);
    for (const reading of fields.aliasReadings) {
      const aliasHit = phonetic(word.latin, reading);
      // A parent's prefix ("xiang" in "xiangji") outranks an incidental
      // substring of an action alias ("xiang" in "luxiang").
      if (aliasHit && parentHit && parentHit[0] < aliasHit[0]) continue;
      if (aliasHit) return [aliasHit[0] + 8, "别名 · " + aliasHit[1]];
    }
    return parentHit && [parentHit[0] + 16, "所属应用 · " + parentHit[1]];
  }

  function matchTerms(fields, words) {
    let score = 0, reason = "";
    for (const word of words) {
      const match = evidence(fields, word);
      if (!match) return null;
      score += match[0];
      reason = match[1];
    }
    return { score, reason: words.length === 1 ? reason : "多关键词匹配" };
  }

  function matchRows(input, state) {
    const { words, error } = tokenize(input);
    if (error) return { rows: [], message: error };
    if (!words.length) return { rows: [], message: "请输入关键词" };
    for (const word of words) {
      // Quoted terms may match literal fields only. Phonetics never satisfy them.
      word.latin = !word.literal && /^[a-z]+$/.test(word.value) ? word.value : "";
    }
    const normalized = fold(input);
    const joined = /^[a-z]+(?:\s+[a-z]+)+$/.test(normalized)
      ? { value: normalized, latin: normalized.replace(/\s/g, "") } : null;
    const hits = [];
    for (const row of candidates(state)) {
      const fields = fixtureFields.get(row) || prepareFields(row);
      const whole = joined && evidence(fields, joined);
      const match = whole ? { score: whole[0], reason: whole[1] } : matchTerms(fields, words);
      if (match) hits.push({ score: match.score, row: { ...row, reason: match.reason } });
    }
    return { rows: hits.sort((a, b) => a.score - b.score).map(hit => hit.row), message: "" };
  }

  function arithmetic(input) {
    const expr = fold(input).replaceAll("×", "*").replaceAll("÷", "/").replaceAll("−", "-").replace(/=$/, "").trim();
    if (input.length < 3 || input.length > 80 || !/^[\s\d.+*/%()-]+$/.test(expr) ||
        !/\d/.test(expr) || !/[+*/%-]/.test(expr)) return undefined;
    const tokens = expr.match(/(?:\d+(?:\.\d*)?|\.\d+)|\S/g) || [];
    let index = 0;
    function atom() {
      let value;
      const next = tokens[index++];
      if (next === "(") {
        value = sum();
        if (tokens[index++] !== ")") throw new Error();
      } else if (next === "-" || next === "+") value = (next === "-" ? -1 : 1) * atom();
      else if (next && /\d/.test(next)) value = Number(next);
      else throw new Error();
      if (tokens[index] === "%") { index++; value /= 100; }
      return value;
    }
    function product() {
      let value = atom();
      while (tokens[index] === "*" || tokens[index] === "/") {
        const op = tokens[index++], rhs = atom();
        value = op === "*" ? value * rhs : value / rhs;
      }
      return value;
    }
    function sum() {
      let value = product();
      while (tokens[index] === "+" || tokens[index] === "-") {
        const op = tokens[index++], rhs = product();
        value = op === "+" ? value + rhs : value - rhs;
      }
      return value;
    }
    try {
      const value = sum();
      return index === tokens.length && Number.isFinite(value) ? String(Number(value.toPrecision(15))) : null;
    } catch { return null; }
  }

  function webAddress(raw, httpsOnly = false) {
    if (/[\s\\\u0000-\u001f]/.test(raw)) return null;
    try {
      const url = new URL(/^www\./i.test(raw) ? "https://" + raw : raw);
      const permitted = httpsOnly ? url.protocol === "https:" : ["http:", "https:"].includes(url.protocol);
      return permitted && url.hostname && !url.username && !url.password ? url.href : null;
    } catch { return null; }
  }

  function validTemplate(value) {
    if (typeof value !== "string" || !/^https:\/\//i.test(value) || !value.includes("{query}")) return false;
    const marker = "omniflow-test-value";
    const authority = value.slice(8).split(/[/?#]/, 1)[0];
    return !authority.includes("{query}") && Boolean(webAddress(value.replaceAll("{query}", marker), true));
  }

  function named(input, state) {
    const hasAt = input.startsWith("@");
    const rest = hasAt ? input.slice(1) : input;
    const lower = rest.toLowerCase();
    const matches = [];
    for (const source of state.sources) {
      // Remember an explicitly named disabled source so its failure is actionable.
      if (hasAt && !acceptsKeywords(source)) continue;
      const names = hasAt ? [source.name, source.alias] : [source.alias];
      for (const name of names.filter(Boolean)) {
        if (lower.startsWith(name.toLowerCase()) && (rest.length === name.length || /\s/.test(rest[name.length]))) {
          matches.push({ length: name.length, source });
        }
      }
    }
    if (!hasAt && !matches.length) return null;
    matches.sort((a, b) => b.length - a.length);
    const longest = matches.filter(hit => hit.length === matches[0]?.length);
    const ids = new Set(longest.map(hit => hit.source.id));
    if (ids.size !== 1) {
      const choices = state.sources.filter(source => acceptsKeywords(source) && source.enabled &&
        (!rest || [source.name, source.alias].some(name => fold(name).startsWith(fold(rest)))));
      const message = ids.size > 1 ? "来源名称不唯一，请使用唯一别名" :
        choices.length ? "选择本次搜索来源" : "找不到这个来源，请检查名称或别名";
      return { kind: "selector", sourceId: null, query: "", choices, rows: [], message };
    }
    const { source, length } = longest[0], query = rest.slice(length).trim();
    let message = "";
    if (!source.enabled) message = "此来源已停用";
    else if (!source.available) message = "指定目标「" + source.name + "」当前不可用";
    else if (!query && source.kind !== "open") message = "请输入要交给" + source.name + "的关键词";
    return {
      kind: query || source.kind === "open" ? "named" : "selector",
      sourceId: source.id, query, choices: [source], rows: [], message
    };
  }

  function inspectQuery(raw, state, includeLocal) {
    const input = String(raw ?? "").trim();
    const base = { query: input, sourceId: null, rows: [], choices: [], message: "" };
    if (input.length > 8192 || input.includes("\u0000")) {
      return { ...base, kind: "error", message: "查询过长或含无效字符" };
    }
    if (!input) {
      const rows = includeLocal ? candidates(state).filter(row => row.pinned || row.kind === "shortcut") : [];
      return { ...base, kind: "empty", rows: rows.map(row => ({ ...row, reason: row.pinned ? "已置顶" : "已保存" })) };
    }
    if (isWebInput(input)) {
      const url = webAddress(input);
      return url ? { ...base, kind: "url", rows: [{
        id: "direct-url", kind: "url", title: "打开链接", subtitle: input,
        icon: "globe", target: url, reason: "网址匹配", query: input
      }] } : { ...base, kind: "error", message: "网址格式无效，请检查地址" };
    }
    const result = arithmetic(input);
    if (result !== undefined) return {
      ...base, kind: "formula", message: result === null ? "无法计算，请检查算式" : "",
      rows: result === null ? [] : [{
        id: "calculated", kind: "calculator", title: result, subtitle: input,
        target: "本机计算", icon: "calculator", reason: "计算结果", query: input
      }]
    };
    const selected = named(input, state);
    if (selected) {
      if (includeLocal && selected.kind === "named" && selected.query) {
        selected.rows = matchRows(selected.query, state).rows;
      }
      return selected;
    }
    return { ...base, kind: "text", ...(includeLocal && matchRows(input, state)) };
  }

  function search(raw, state) {
    return inspectQuery(raw, state, true);
  }

  function receipt(ok, kind, title, target, detail, query = "", sourceId = null) {
    return { ok, kind, title, target, detail, query, sourceId };
  }
  function failure(message, query = "", source) {
    return receipt(false, "error", "未能交接", source?.name || "", message, query, source?.id || null);
  }

  // sourceId is supplied for a deliberate tap on a dock/default icon. Such a tap
  // uses the original text; an alias inside it must never override that target.
  function route(raw, state, sourceId) {
    let query = String(raw ?? "").trim();
    let useDefault = false;
    if (query.length > 4096 || query.includes("\u0000")) return failure("查询过长或含无效字符", query);
    if (sourceId === undefined) {
      const parsed = inspectQuery(query, state, false);
      if (parsed.kind === "error") return failure(parsed.message, query);
      if (parsed.kind === "formula") return parsed.rows.length
        ? open(parsed.rows[0], state) : failure(parsed.message, query);
      if (parsed.kind === "selector") return failure(parsed.message, query, parsed.choices.find(s => s.id === parsed.sourceId));
      useDefault = !parsed.sourceId;
      sourceId = parsed.sourceId || state.defaultId;
      if (parsed.kind === "named") query = parsed.query;
    }
    const source = state.sources.find(item => item.id === sourceId);
    if (!source) return failure(sourceId === state.defaultId ? "默认来源不可用，请到来源管理重新指定" : "指定来源已移除", query);
    if (!source.enabled) return failure("「" + source.name + "」已停用，请到来源管理启用", query, source);
    if (!source.available) return failure("指定目标「" + source.name + "」当前不可用，本次交接已停止", query, source);
    if (source.kind === "open") {
      if (useDefault) return failure("默认来源无法接收关键词，请到来源管理重新指定", query, source);
      return receipt(true, "shortcut", source.name, source.target, "模拟打开指定快捷入口", "", source.id);
    }
    if (!acceptsKeywords(source)) return failure("该来源无法接收关键词", query, source);
    if (!query) return failure("请输入关键词", query, source);
    let url;
    if (source.kind === "web" && isWebInput(query)) url = webAddress(query);
    else if (validTemplate(source.template)) {
      try { url = webAddress(source.template.replaceAll("{query}", encodeURIComponent(query)), true); }
      catch { return failure("关键词含无效字符", query, source); }
    }
    if (!url || url.length > 8192) return failure("交接地址无效，请检查网址或来源模板", query, source);
    return receipt(true, source.kind, source.name, source.target, url, query, source.id);
  }

  function open(row, state) {
    if (!row) return failure("未找到该结果");
    if (row.kind === "calculator") {
      const computed = arithmetic(row.query || "");
      return computed != null
        ? receipt(true, "calculator", computed, "本机计算", row.query + " = " + computed, row.query)
        : failure("无法计算，请检查算式");
    }
    if (row.kind === "url") return route(row.query, state, state.defaultId);
    const current = candidates(state).find(item => item.id === row.id);
    if (!current) {
      if (row.permission && !state.permissions[row.permission]) return failure("读取权限已撤销，无法打开该样例");
      return failure("入口已移除、停用或移出搜索范围，请刷新结果");
    }
    if (current.sourceId) {
      if (current.title !== row.title || current.target !== row.target) return failure("快捷入口已修改，请重新搜索");
      return route("", state, current.sourceId);
    }
    const appTarget = current.appTargetId && state.sources.find(source => source.id === current.appTargetId);
    if (appTarget && !appTarget.available) return failure("指定应用「" + current.title + "」当前不可用", current.title, appTarget);
    return receipt(true, current.kind, current.title, current.target, current.subtitle, current.title);
  }

  function endpoints() {
    return standardEndpoints.map(endpoint => ({ ...endpoint }));
  }

  // A one-time public receiver is selected by its stable identity, never by a
  // query match. This preview neither registers a new source nor dispatches an Intent.
  function openEndpoint(id, raw, state) {
    const query = String(raw ?? "").trim();
    if (!query || query.length > 4096 || query.includes("\u0000") ||
        inspectQuery(query, state, false).kind !== "text") {
      return failure("请输入普通关键词后再选择应用", query);
    }
    const endpoint = standardEndpoints.find(item => item.id === id);
    if (!endpoint) return failure("所选公开入口不可用，本次交接已停止", query);
    const detail = "android.intent.action.SEARCH\nquery = " + query + "\n组件 " + endpoint.target;
    return receipt(true, "endpoint", endpoint.name, endpoint.target, detail, query, endpoint.id);
  }

  globalThis.SearchEngine = Object.freeze({ fresh, search, route, open, dock, validTemplate, endpoints, openEndpoint });
})();
