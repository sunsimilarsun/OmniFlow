const glyphs={
  download:'M12 3v11m-4.5-4.5L12 14l4.5-4.5M4 14v5a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2v-5',
  file:'M6 3h8l5 5v12a1 1 0 0 1-1 1H6a1 1 0 0 1-1-1V4a1 1 0 0 1 1-1ZM14 3v5h5M9 13h6M9 17h4',
  left:'M15 5l-7 7 7 7',right:'M9 5l7 7-7 7',
  back:'M19 12H5m7 7-7-7 7-7',next:'M5 12h14m-7-7 7 7-7 7',
  reload:'M20 10a8.4 8.4 0 1 0-.7 6M20 4v6h-6',
  house:'M3.3 9.8 12 3l8.7 6.8V19a1.8 1.8 0 0 1-1.8 1.8h-4.3v-6h-5.2v6H5.1A1.8 1.8 0 0 1 3.3 19Z',
  more:'M4.7 12h.1M11.9 12h.2M19.2 12h.1',
  close:'M6 6l12 12M6 18 18 6',add:'M4.5 12h15M12 4.5v15',remove:'M4.5 12h15',
  tab:'M7 4h10a3 3 0 0 1 3 3v10a3 3 0 0 1-3 3H7a3 3 0 0 1-3-3V7a3 3 0 0 1 3-3z',
  globe:'M21 12a9 9 0 1 1-18 0 9 9 0 1 1 18 0ZM3 12h18M12 3a13 13 0 0 1 0 18 13 13 0 0 1 0-18Z',
  history:'M3 11a9 9 0 1 1 1.35 5.7M3 5v6h5.5M12 7v5l3.5 2.3',
  mark:'M5.5 5A2 2 0 0 1 7.5 3h9a2 2 0 0 1 2 2v16L12 17l-6.5 4Z',
  star:'m12 2.6 2.96 6.03 6.64.98-4.8 4.69 1.14 6.6L12 17.79 6.06 20.9l1.14-6.6-4.8-4.69 6.64-.98Z',
  search:'M18 10.5a7.5 7.5 0 1 1-15 0 7.5 7.5 0 0 1 15 0ZM16 16l5 5',
  book:'M12 6.1Q7.6 3.3 2.5 5v14.1q5.1-1.7 9.5 1 4.4-2.7 9.5-1V5Q16.4 3.3 12 6.1Zm0 0v14',
  notes:'M6 3h12a2 2 0 0 1 2 2v10l-5 6H6a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2Zm8.8 17.8V15H20M8 8h8M8 12h5',
  check:'M4 12.3 9.3 18 20 6.5',
  trash:'M3.5 6h17M9 6V3h6v3M6 6l1 13a2 2 0 0 0 2 2h6a2 2 0 0 0 2-2l1-13M10 10v7m4-7v7',
  list:'M8 5h13M8 12h13M8 19h13M3 5h.4M3 12h.4M3 19h.4',
  alert:'M12 8v5m0 3.1v.3M21 12a9 9 0 1 1-18 0 9 9 0 1 1 18 0Z',
  info:'M12 11v5m0-8.5v.3M21 12a9 9 0 1 1-18 0 9 9 0 1 1 18 0Z',
  send:'M21 3 3 10.2l7.7 3.1 3.1 7.7L21 3Zm0 0L10.8 13.3',
  clock:'M21 12a9 9 0 1 1-18 0 9 9 0 1 1 18 0ZM12 7v5l3.7 2.2',
  up:'M5 11l7-7 7 7M12 4v16', turn:'M9 10 4 5m0 0v10m0-10h10a6.5 6.5 0 0 1 0 13H9',
  diagonal:'M6 18 18 6m0 0H7m11 0v11',
  quote:'M4 13.5A8 8 0 0 1 10 5v3a5.1 5.1 0 0 0-3 4h3v7H4Zm10 0A8 8 0 0 1 20 5v3a5.1 5.1 0 0 0-3 4h3v7h-6Z',
  shield:'M12 2.7A25 25 0 0 0 21 6c0 7-1.7 11.1-9 15.3C4.7 17.1 3 13 3 6a25 25 0 0 0 9-3.3ZM8 12l2.4 2.5L16 9',
  compass:'M21 12a9 9 0 1 1-18 0 9 9 0 1 1 18 0ZM16.5 7.5l-3 6-6 3 3-6Z'
};
function icon(name,size=21,filled=false){
  return '<svg aria-hidden="true" width="'+size+'" height="'+size+'" viewBox="0 0 24 24" fill="'+(filled?'currentColor':'none')+'" stroke="currentColor" stroke-width="'+(name==='more'?3.8:1.85)+'" stroke-linecap="round" stroke-linejoin="round"><path d="'+glyphs[name]+'"/></svg>'
}
function mountain(){
  return '<svg aria-hidden="true" width="36" height="29" viewBox="0 0 41 30"><circle cx="29.4" cy="6.6" r="4" fill="#cf713d"/><g stroke="#1d4e3c" stroke-width="2.7" fill="none" stroke-linejoin="round" stroke-linecap="round"><path d="M2 24 15 5l12.5 19H2ZM21.6 15.4l3.8-5.1L39 24H28M11.1 15.7 15 17.4l4-2.5"/><path d="M12 27.5h20" stroke-width="1.8"/></g></svg>'
}
