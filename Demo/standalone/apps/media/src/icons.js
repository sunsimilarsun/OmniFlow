'use strict';
// Small inline icons use the current text color, including in high contrast mode.
const icon = (() => {
 const data={
  info:'<circle cx="12" cy="12" r="9.25"/><path d="M12 11v5m0-9v.2"/>',
  music:'<path d="M9 17V5l11-2v12M9 9l11-2"/><ellipse cx="5.8" cy="17.5" rx="3.2" ry="2.7"/><ellipse cx="16.8" cy="15.5" rx="3.2" ry="2.7"/>',
  video:'<rect x="2.5" y="4.5" width="19" height="15" rx="3"/><path d="m10 9 5 3-5 3z" fill="currentColor"/>',
  offline:'<path d="M12 3v12m-5-5 5 5 5-5M4 15v4q0 2 2 2h12q2 0 2-2v-4"/>',
  play:'<path d="M6.5 4.65Q6.5 2.6 8.4 3.7L20 10.9Q21.6 12 20 13.1L8.4 20.3Q6.5 21.4 6.5 19.35Z" fill="currentColor" stroke="none"/>',
  pause:'<g stroke="none" fill="currentColor"><rect x="5.5" y="4" width="4.6" height="16" rx="1.25"/><rect x="13.9" y="4" width="4.6" height="16" rx="1.25"/></g>',
  prev:'<path fill="currentColor" stroke="none" d="M18.8 4.7q1.7-1.1 1.7 1.1v12.4q0 2.2-1.7 1.1L8.6 13.1q-1.8-1.1 0-2.2z"/><path stroke-width="2.7" d="M5 5.8v12.4"/>',
  next:'<path fill="currentColor" stroke="none" d="M5.2 4.7q-1.7-1.1-1.7 1.1v12.4q0 2.2 1.7 1.1l10.2-6.2q1.8-1.1 0-2.2z"/><path stroke-width="2.7" d="M19 5.8v12.4"/>',
  back:'<path stroke-width="1.65" d="M4 4v4h4M4.2 7.7a9.1 9.1 0 1 1-1.1 7"/>',
  forward:'<path stroke-width="1.65" d="M20 4v4h-4m3.8-.3a9.1 9.1 0 1 0 1.1 7"/>',
  sequential:'<path d="M3 5h18M3 12h11M3 19h18m-4-4 4 4-4 4"/>',
  loop:'<path d="M17 2l4 4-4 4M4 13v-3a4 4 0 0 1 4-4h13M7 22l-4-4 4-4m13-3v3a4 4 0 0 1-4 4H3"/>',
  speed:'<path d="M3.5 18a10 10 0 1 1 17 0M12 14l5-6"/><circle cx="12" cy="14" r="1.3" fill="currentColor"/>',
  chevron:'<path d="m6 9 6 6 6-6"/>',
  plus:'<path d="M12 5v14M5 12h14"/>',
  check:'<path d="m5 12 4.5 4.5L20 6"/>',
  checkCircle:'<circle cx="12" cy="12" r="9.2"/><path d="m8 12 2.5 2.5L16.5 9"/>',
  queued:'<path d="M3 5h15M3 11h10M3 17h5m4-1 3 3 6-7"/>',
  add:'<path d="M3 5h15M3 11h10M3 17h5m9-5v9m-4.5-4.5h9"/>',
  playNext:'<path d="M3 5h15M3 11h9M3 17h5m6-6 7 4.5-7 4.5z"/>',
  more:'<circle cx="4.5" cy="12" r="1" fill="currentColor"/><circle cx="12" cy="12" r="1" fill="currentColor"/><circle cx="19.5" cy="12" r="1" fill="currentColor"/>',
  search:'<circle cx="10.5" cy="10.5" r="7.3"/><path d="m16 16 5 5"/>',
  up:'<path d="M12 20V4M5.5 10.5 12 4l6.5 6.5"/>',
  down:'<path d="M12 4v16m-6.5-6.5L12 20l6.5-6.5"/>',
  close:'<path d="M5.5 5.5l13 13m0-13-13 13"/>',
  storage:'<rect x="3" y="10" width="18" height="11" rx="3"/><path d="M7 10V7a5 5 0 0 1 10 0v3m-5 4v3"/>',
  alert:'<circle cx="12" cy="12" r="9.25"/><path d="M12 7v6m0 4v.1"/>',
  restart:'<path d="M3 4v5h5m-5 0a9 9 0 1 1 .5 8"/>',
  list:'<path d="M9 5h12M9 12h12M9 19h12M3 5h1m-1 7h1m-1 7h1"/>'
 };
 data.single=data.loop+'<path d="m10 11 2-1v4"/>';
 const number='<path stroke-width="1.25" d="M7.6 11l1.7-1v5.5m7-5.5H13l-.3 2.5q4.3-1.3 3.6 1.8-.5 2.2-3.6.9"/>';
 data.forward+=number;data.back+=number;
 return name=>`<svg class="icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.85" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true" focusable="false">${data[name]||''}</svg>`
})();
