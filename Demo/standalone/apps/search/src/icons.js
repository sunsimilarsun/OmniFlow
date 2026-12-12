/* Monochrome interface symbols inherit the colour of their buttons. */
const SearchIcons = (() => {
  const paths = {
    search: '<circle cx="10.7" cy="10.7" r="6.6"/><path d="m16 16 4.8 4.8"/>',
    arrow: '<path d="M5 12h14m-6-6 6 6-6 6"/>',
    enter: '<path d="M20 6v8H5m5-5-5 5 5 5"/>',
    upRight: '<path d="M6 18 18 6M7 6h11v11"/>',
    chevron: '<path d="m9 6 6 6-6 6"/>',
    down: '<path d="m7 10 5 5 5-5"/>',
    close: '<path d="m6 6 12 12M18 6 6 18"/>',
    camera: '<path d="M3 8h4l1.7-3h6.6L17 8h4v11H3z"/><circle cx="12" cy="13" r="3.2"/>',
    selfie: '<path d="M3 8h4l1.7-3h6.6L17 8h4v11H3z"/><circle cx="12" cy="11.7" r="1.6"/><path d="M9 16c.6-2.7 5.4-2.7 6 0"/>',
    video: '<rect x="3" y="6" width="12" height="12" rx="2.5"/><path d="m15 10 6-3v10l-6-3"/>',
    map: '<path d="m2.7 6.5 6-3 6.2 3 6-3v14.8l-6 2.7-6.2-3-6 3zM8.7 3.5V18M14.9 6.5v14"/>',
    clock: '<circle cx="12" cy="12" r="8.7"/><path d="M12 6.5v5.8l3.9 2.2"/>',
    wifi: '<path d="M2.5 9.3a15.5 15.5 0 0 1 19 0M5.6 12.9a10.3 10.3 0 0 1 12.8 0m-9.6 3.5a5.5 5.5 0 0 1 6.4 0"/><circle cx="12" cy="19.5" r=".9"/>',
    network: '<path d="M2.5 9.3a15.5 15.5 0 0 1 19 0M5.6 12.9a10.3 10.3 0 0 1 12.8 0m-9.6 3.5a5.5 5.5 0 0 1 6.4 0"/><circle cx="12" cy="19.5" r=".9"/>',
    user: '<circle cx="12" cy="8.5" r="3.5"/><path d="M4.5 20a7.5 7.5 0 0 1 15 0"/>',
    calendar: '<rect x="3" y="5.5" width="18" height="15.5" rx="2.5"/><path d="M7.5 3v5m9-5v5M3 11h18m-14 4h4"/>',
    setting: '<path d="M3 7h18M3 17h18"/><rect x="7" y="4" width="4" height="6" rx="1" fill="currentColor"/><rect x="14" y="14" width="4" height="6" rx="1" fill="currentColor"/>',
    grid: '<rect x="3" y="3" width="7" height="7" rx="1.7"/><rect x="14" y="3" width="7" height="7" rx="1.7"/><rect x="3" y="14" width="7" height="7" rx="1.7"/><rect x="14" y="14" width="7" height="7" rx="1.7"/>',
    key: '<path d="M5 5h14v14H5zM9 10h6m-6 4h3"/>',
    bolt: '<path d="m13.5 2-10 12h7l-1 8 11-13h-7z"/>',
    calculator: '<rect x="5" y="2.8" width="14" height="18.5" rx="2.5"/><path d="M8.7 7.5h6.6M9 12h1m4 0h1m-6 4h1m4 0h1"/>',
    globe: '<circle cx="12" cy="12" r="9"/><ellipse cx="12" cy="12" rx="3.8" ry="9"/><path d="M3 12h18"/>',
    book: '<path d="M3 4c3.2-.8 6.6-.5 9 1.5C14.4 3.5 17.8 3.2 21 4v14.5c-3.2-.8-6.6-.5-9 1.5-2.4-2-5.8-2.3-9-1.5zM12 5.5V20"/>',
    pin: '<path d="m9 3 8 3-3 5 .9 3.4-9-3.4 3-1.7zM10 13l-3.5 8"/>',
    shield: '<path d="m12 2.8 8 3.4V12c0 4-3.5 7.2-8 9.4C7.5 19.2 4 16 4 12V6.2z"/><path d="m8.5 12 2.3 2.3 4.6-5"/>',
    layers: '<path d="m12 3 10 5-10 5L2 8zm-9 9 9 4.5 9-4.5M3 16l9 4.5 9-4.5"/>',
    sliders: '<path d="M5 3v8m0 5v5m7-18v2m0 5v11m7-18v10m0 5v3"/><circle cx="5" cy="13.5" r="2.5"/><circle cx="12" cy="7.5" r="2.5"/><circle cx="19" cy="15.5" r="2.5"/>',
    plus: '<path d="M12 4v16M4 12h16"/>',
    check: '<path d="m4.5 12.5 5 5L20 7"/>',
    alert: '<path d="m10.5 4.5-8 13.8A1.8 1.8 0 0 0 4.1 21H20a1.8 1.8 0 0 0 1.5-2.7l-8-13.8a1.8 1.8 0 0 0-3 0Z"/><path d="M12 9v5m0 3v.1"/>',
    lock: '<rect x="4.5" y="10" width="15" height="11" rx="2"/><path d="M8 10V7a4 4 0 0 1 8 0v3m-4 5v2"/>',
    at: '<circle cx="11" cy="12" r="3.3"/><path d="M14.5 8v5.4c0 3.4 5.8 3.2 5.8-2.4 0-4.8-3.7-8-8.3-8a9.2 9.2 0 1 0 5.3 16.8"/>',
    pinyin: '<path d="m2 17 4.8-11L11.6 17M4 13.4h6m4.2-3c3-2 6-1.2 6 1.6v5m0-4.5h-3c-4.2 0-4.2 5.7.3 4.9l2.7-1.1"/>',
    bing: '<path fill="currentColor" stroke="none" d="M5.2 2 11 4v10.3l5.1-1.8-3.2-1.6-1.1-4.4 7.4 3.8 1.4 4.6-10.8 6.7-4.6-2.9z"/>',
    bili: '<rect x="3" y="7.5" width="18" height="13" rx="3"/><path d="m7 3 4 4m6-4-4 4m-5.5 6 2-.5m5 .5 2-.5"/>',
    handoff: '<path d="M3 8h13m-4-4 4 4-4 4m9 4H8m4 4-4-4 4-4"/>'
  };
  const aliases = {photo:'camera', videocam:'video', contacts:'user', contact:'user', person:'user', settings:'setting', compass:'map', navigation:'map', alarm:'clock', time:'clock', app:'grid', shortcut:'bolt', calc:'calculator', url:'globe', link:'globe', world:'globe', calendar_today:'calendar'};
  function icon(key, size = 20) {
    if (key === 'wiki') return '<span class="wiki-mark" aria-hidden="true">W</span>';
    return '<svg aria-hidden="true" focusable="false" width="'+size+'" height="'+size+'" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.65" stroke-linecap="round" stroke-linejoin="round">'+(paths[key] || paths[aliases[key]] || paths.search)+'</svg>';
  }
  return Object.freeze({icon});
})();
