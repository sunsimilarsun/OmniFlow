function icon(name, size = 20) {
  const shapes = {
    history: '<path d="M3.2 10A9 9 0 1 1 5 18M3 5v5h5M12 7v5l3.5 2"/>',
    sliders: '<path d="M3 6.5h4m5 0h9M3 17.5h9m5 0h4"/><circle cx="9.5" cy="6.5" r="2.5"/><circle cx="14.5" cy="17.5" r="2.5"/>',
    note: '<path d="M5 3h14a2 2 0 0 1 2 2v10l-6 6H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2Zm10 18v-5a1 1 0 0 1 1-1h5M7.5 8H16m-8.5 4H13"/>',
    globe: '<circle cx="12" cy="12" r="9"/><ellipse cx="12" cy="12" rx="4" ry="9"/><path d="M3 12h18"/>',
    rss: '<circle cx="5.5" cy="18.5" r="1.4" fill="currentColor"/><path d="M4 11a9 9 0 0 1 9 9M4 4a16 16 0 0 1 16 16"/>',
    shield: '<path d="m12 2 8 3v6c0 5-3 8.5-8 11-5-2.5-8-6-8-11V5Z"/><path d="m8.6 11.7 2.2 2.2 4.6-4.6"/>',
    check: '<path stroke-width="2.5" d="m5 12 4.5 4.5L19 7"/>',
    close: '<path d="m6 6 12 12M6 18 18 6"/>',
    stack: '<path d="m12 3 10 5-10 5L2 8Zm-10 9 10 5 10-5M2 16l10 5 10-5"/>',
    arrow: '<path d="M4 12h16m-7-7 7 7-7 7"/>',
    back: '<path d="M20 12H4m7 7-7-7 7-7"/>',
    right: '<path d="m9 5 7 7-7 7"/>',
    down: '<path d="m5 9 7 7 7-7"/>',
    rule: '<rect x="3" y="3" width="18" height="18" rx="4"/><path d="M7 8h10M7 12h10m-10 4h5"/>',
    info: '<circle cx="12" cy="12" r="9"/><path d="M12 16v-4m0-4h.01"/>',
    clock: '<circle cx="12" cy="12" r="9"/><path d="M12 7v5l3.5 2"/>',
    trash: '<path d="M3 6h18M9 6V3h6v3M5 6l1 14q0 1 2 1h8q2 0 2-1l1-14m-9 4v7m4-7v7"/>',
    lock: '<rect x="4" y="10" width="16" height="11" rx="3"/><path d="M7 10V7a5 5 0 0 1 10 0v3m-5 4v3"/>',
    todo: '<rect x="3" y="3" width="18" height="18" rx="5"/><path d="m7 12 3.3 3.3L17 8.5"/>',
    list: '<path d="M9 6h12M9 12h12M9 18h12M4 6h.01M4 12h.01M4 18h.01" stroke-width="2.4"/>',
    sparkle: '<path d="M10 3q.9 8.1 9 9-8.1.9-9 9-.9-8.1-9-9 8.1-.9 9-9ZM19 2v6M16 5h6"/>',
    saved: '<circle cx="12" cy="12" r="9"/><path d="m7.5 12 3 3 6-6"/>',
    plus: '<path d="M12 4v16M4 12h16"/>',
    alert: '<path d="m10 4-8 14q-1 3 2 3h16q3 0 2-3L14 4q-2-3-4 0Zm2 5v5m0 3h.01"/>',
    eye: '<path d="M2 12Q12-3 22 12 12 27 2 12Zm13 0a3 3 0 1 1-6 0 3 3 0 0 1 6 0"/>'
  };
  return `<svg class="icon" aria-hidden="true" width="${size}" height="${size}" viewBox="0 0 24 24" stroke="currentColor" stroke-width="1.85" stroke-linecap="round" stroke-linejoin="round" fill="none">${shapes[name]}</svg>`;
}
