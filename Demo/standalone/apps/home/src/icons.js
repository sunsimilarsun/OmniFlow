// Local line icons, sized with the control or the surrounding type.
const paths = {
  home:'<path d="M3 10.5 12 3l9 7.5V20a1 1 0 0 1-1 1h-5.5v-7h-5v7H4a1 1 0 0 1-1-1Z"/>',
  boxes:'<rect x="3" y="3" width="7" height="7" rx="2"/><rect x="3" y="14" width="7" height="7" rx="2"/><rect x="14" y="14" width="7" height="7" rx="2"/><path d="M17.5 3v7M14 6.5h7"/>',
  grid:'<rect x="3" y="3" width="7" height="7" rx="2"/><rect x="14" y="3" width="7" height="7" rx="2"/><rect x="3" y="14" width="7" height="7" rx="2"/><rect x="14" y="14" width="7" height="7" rx="2"/>',
  source:'<path d="M5.9 5.5a9 9 0 0 0 0 13m12.2 0a9 9 0 0 0 0-13m-9.4 3a5 5 0 0 0 0 7m6.6 0a5 5 0 0 0 0-7"/><circle cx="12" cy="12" r="1.6" fill="currentColor" stroke="none"/>',
  history:'<path d="M3 5v5h5M3.5 10a8.6 8.6 0 1 1 1.6 7.4M12 7v5l3.4 2.1"/>',
  layers:'<path d="m12 3 10 5-10 5L2 8ZM2 12l10 5 10-5M2 16l10 5 10-5"/>',
  gear:'<path d="M10 2h4l.8 2.7 2.1 1.2 2.7-.6 2 3.4-1.9 2v2.6l1.9 2-2 3.4-2.7-.6-2.1 1.2L14 22h-4l-.8-2.7-2.1-1.2-2.7.6-2-3.4 1.9-2v-2.6l-1.9-2 2-3.4 2.7.6 2.1-1.2Z"/><circle cx="12" cy="12" r="3.2"/>',
  edit:'<path d="m14.7 5.3 4 4M4 16 16.3 3.7a2 2 0 0 1 2.8 0l1.2 1.2a2 2 0 0 1 0 2.8L8 20l-5 1ZM13 21h8"/>',
  plus:'<path d="M5 12h14M12 5v14"/>',
  minus:'<path d="M5 12h14"/>',
  more:'<path d="M5 12h.01M12 12h.01M19 12h.01" stroke-width="3.6"/>',
  down:'<path d="m6 9 6 6 6-6"/>',
  right:'<path d="m9 6 6 6-6 6"/>',
  left:'<path d="m15 6-6 6 6 6"/>',
  upMove:'<path d="M12 20V4m-7 7 7-7 7 7"/>',
  downMove:'<path d="M12 4v16m-7-7 7 7 7-7"/>',
  close:'<path d="m6 6 12 12M6 18 18 6"/>',
  check:'<path d="m4.5 12.5 5 5 10-11"/>',
  checkBox:'<rect x="3" y="3" width="18" height="18" rx="5"/><path d="m7.5 12 3 3 6-6"/>',
  search:'<circle cx="10.7" cy="10.7" r="7.3"/><path d="m16 16 5 5"/>',
  globe:'<circle cx="12" cy="12" r="9.5"/><path d="M2.5 12h19M12 2.5c5.5 5 5.5 14 0 19-5.5-5-5.5-14 0-19Z"/>',
  note:'<path d="M5 3h14a1 1 0 0 1 1 1v11l-6 6H5a1 1 0 0 1-1-1V4a1 1 0 0 1 1-1ZM8 8h8M8 12h5m1 9v-5a1 1 0 0 1 1-1h5"/>',
  rss:'<path d="M4 4a16 16 0 0 1 16 16M4 10a10 10 0 0 1 10 10" stroke-width="2.3"/><circle cx="5.4" cy="18.6" r="1.9" stroke="none" fill="currentColor"/>',
  headphones:'<path d="M3 17v-5a9 9 0 0 1 18 0v5M5 12h2a1 1 0 0 1 1 1v6a1 1 0 0 1-1 1H5a2 2 0 0 1-2-2v-4a2 2 0 0 1 2-2Zm14 0h-2a1 1 0 0 0-1 1v6a1 1 0 0 0 1 1h2a2 2 0 0 0 2-2v-4a2 2 0 0 0-2-2Z"/>',
  music:'<path d="M9 17V6l11-3v12M9 10l11-3"/><ellipse cx="6" cy="17.5" rx="3" ry="2.6"/><ellipse cx="17" cy="15.5" rx="3" ry="2.6"/>',
  spark:'<path d="m10 4 2.4 6.6L19 13l-6.6 2.4L10 22l-2.4-6.6L1 13l6.6-2.4ZM19 2v6m-3-3h6"/>',
  bolt:'<path d="M13 2 4 14h7l-1 8L20 9h-7Z"/>',
  clock:'<circle cx="12" cy="12" r="9"/><path d="M12 6v6l4 2"/>',
  chart:'<path d="M4 20V12m5 8V5m6 15V9m5 11V3" stroke-width="2.8"/>',
  download:'<path d="M12 3v12m-5-5 5 5 5-5M4 15v4a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2v-4"/>',
  off:'<path d="m3 3 18 18M6.2 6.2a8.4 8.4 0 0 0-.2 12M9 9a4.2 4.2 0 0 0 0 6m9-9a8.4 8.4 0 0 1 2.2 8.5M15 9a4 4 0 0 1 1.3 2.6"/>',
  hide:'<path d="M3 3 21 21M5.5 5.5A17 17 0 0 0 2 12c5 9 11.5 9.2 15 5M9.5 9.5a3.5 3.5 0 0 0 5 5M9 4.5c5.8-1.6 10 1.2 13 7.5a16 16 0 0 1-2.6 4"/>',
  eye:'<path d="M2 12c5-10 15-10 20 0-5 10-15 10-20 0Z"/><circle cx="12" cy="12" r="3"/>',
  shield:'<path d="M12 2 4 5v6c0 4.5 2.6 8.7 8 11 5.4-2.3 8-6.5 8-11V5Z"/><path d="m8.6 11.5 2.5 2.5 4.5-5"/>',
  info:'<circle cx="12" cy="12" r="9.5"/><path d="M12 11v5M12 7v.2"/>',
  help:'<circle cx="12" cy="12" r="9.5"/><path d="M9 9a3 3 0 1 1 4 2.8c-.9.3-1 1-1 2M12 17v.2"/>',
  palette:'<path d="M12 2a10 10 0 1 0 0 20c3 0 1.9-3.1 1.4-4.5s.3-2.6 2.3-2.6H18c6.8 0 4.5-12.9-6-12.9Z"/><path stroke-width="3" d="M7 10h.1M11 6.8h.1M16 8h.1"/>',
  sun:'<circle cx="12" cy="12" r="4"/><path d="M12 2v2m0 16v2M2 12h2m16 0h2M5 5l1.5 1.5m11 11L19 19M5 19l1.5-1.5m11-11L19 5"/>',
  moon:'<path d="M20.5 14.5a9.1 9.1 0 0 1-11-11 9.2 9.2 0 1 0 11 11Z"/>',
  auto:'<circle cx="12" cy="12" r="9"/><path d="M12 3a9 9 0 0 1 0 18Z" fill="currentColor"/>',
  reset:'<path d="M3 5v6h6M3 11a9 9 0 1 1 2 7"/>',
  apps:'<g stroke="none" fill="currentColor">'+[4.5,12,19.5].map(y=>[4.5,12,19.5].map(x=>`<rect x="${x-2.15}" y="${y-2.15}" width="4.3" height="4.3" rx="1.3"/>`).join('')).join('')+'</g>'
};
const icon = (name,size=20) => `<svg class="ico" width="${size}" height="${size}" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.85" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true" focusable="false">${paths[name]||''}</svg>`;
const brand = `<div class="brand"><svg viewBox="0 0 42 42" width="38" height="38" aria-hidden="true">
  <rect width="42" height="42" rx="13" fill="#165640"/>
  <path d="M8 20 20 9a1.5 1.5 0 0 1 2 0l12 11" fill="none" stroke="#fffbed" stroke-width="3.5" stroke-linecap="round"/>
  <path d="M11 22.5 21 14l10 8.5v7a3 3 0 0 1-3 3H14a3 3 0 0 1-3-3Z" fill="#fffbed"/>
  <path d="M18 25a3 3 0 0 1 6 0v7.5h-6Z" fill="#165640"/>
  <circle cx="31" cy="10" r="3" fill="#eec575"/>
</svg><span>OmniFlow <b>Home</b></span></div>`;
