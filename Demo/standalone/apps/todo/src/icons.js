// Compact line icons, including labels supplied by each containing control.
const glyphs = {
  plus:'M12 5v14M5 12h14',
  x:'M6 6l12 12M18 6 6 18',
  check:'m5 12 5 5L20 7',
  sun:'M12 2v2m0 16v2M2 12h2m16 0h2M5 5l1.5 1.5m11 11L19 19M5 19l1.5-1.5m11-11L19 5M17 12a5 5 0 1 1-10 0 5 5 0 0 1 10 0',
  calendar:'M4 10h16M8 3v4m8-4v4M6 5h12a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2V7a2 2 0 0 1 2-2m2 10h4',
  layers:'M3 7l9-4 9 4-9 4-9-4Zm0 5 9 4 9-4M3 17l9 4 9-4',
  complete:'M21 12a9 9 0 1 1-9.01-9 9 9 0 0 1 9.01 9Zm-13 0 3 3 5-6',
  tray:'M8 4H6a1.8 1.8 0 0 0-1.8 1.5L2 14v4a2 2 0 0 0 2 2h16a2 2 0 0 0 2-2v-4l-2.2-8.5A1.8 1.8 0 0 0 18 4h-2M2 14h6l1.6 2h4.8l1.6-2h6M12 2v9m-3-3 3 3 3-3',
  folder:'M3 6a2 2 0 0 1 2-2h5l2 3h7a2 2 0 0 1 2 2v9a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2Z',
  device:'M4 5h16v12H4zM8 21h8m-4-4v4M8.9 11l2.2 2L15 9',
  info:'M21 12a9 9 0 1 1-9-9 9 9 0 0 1 9 9Zm-9 4v-5m0-3v.1',
  search:'M18 10.5a7.5 7.5 0 1 1-15 0 7.5 7.5 0 1 1 15 0ZM16 16l5 5',
  down:'m6 9 6 6 6-6',right:'m9 6 6 6-6 6',back:'m15 5-7 7 7 7',
  sort:'M7 20V4m-4 4 4-4 4 4M17 4v16m-4-4 4 4 4-4',
  child:'M5 4v10a3 3 0 0 0 3 3h4M5 7h7m1-2h6a1 1 0 0 1 1 1v3h-8V6a1 1 0 0 1 1-1Zm-1 10h8v4h-8Z',
  star:'m12 2.6 2.97 6 6.64.96-4.81 4.69 1.14 6.61L12 17.74l-5.94 3.12 1.14-6.61-4.81-4.69 6.64-.96Z',
  edit:'M14 5 5 14l-1 5 5-1 10-10a2.8 2.8 0 0 0-4-4Zm-1 1 4 4M13 20h8',
  trash:'M3.5 6h17m-11-3h5M6 6l1 14h10l1-14m-8 4v6m4-6v6',
  spark:'M10 3c1 6 2 8 8 9-6 1-7 3-8 9-1-6-2-8-8-9 6-1 7-3 8-9ZM19 2v6m-3-3h6',
  bolt:'M13 2 4 14h7l-1 8 10-13h-8Z',
  note:'M5 3h14v13l-5 5H5Zm9 18v-5h5M9 8h6m-6 4h4',
  arrow:'M4 12h16m-6-6 6 6-6 6',
  clock:'M21 12a9 9 0 1 1-9-9 9 9 0 0 1 9 9Zm-9-5v5l4 2'
};
function icon(name, size = 20) {
  return '<svg aria-hidden="true" class="ico" width="'+size+'" height="'+size+'" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="'+glyphs[name]+'"/></svg>';
}
