// All SVGs are drawn locally. Symbols are shared by thumbnails, the article and the reading preview.
const icons = {
  rss:'<circle cx="5.5" cy="18.5" r="2" stroke="none" fill="currentColor"/><path d="M4.5 4.5a15 15 0 0 1 15 15M4.5 11a8.5 8.5 0 0 1 8.5 8.5" stroke-width="2.5"/>',
  inbox:'<rect x="3" y="4" width="18" height="16" rx="3"/><path d="M3 13h5l1.8 2.5h4.4L16 13h5M8 8.5h8"/>',
  sources:'<rect x="3.5" y="3.5" width="6.5" height="6.5" rx="1.5"/><rect x="14" y="3.5" width="6.5" height="6.5" rx="1.5"/><rect x="3.5" y="14" width="6.5" height="6.5" rx="1.5"/><path d="M14 14h6.5M14 19.5h6.5"/>',
  bookmark:'<path d="M5.5 5a2 2 0 0 1 2-2h9a2 2 0 0 1 2 2v16L12 17l-6.5 4z"/>',
  notes:'<path d="M6.5 3.5h11A2.5 2.5 0 0 1 20 6v9l-5 5.5H6.5A2.5 2.5 0 0 1 4 18V6a2.5 2.5 0 0 1 2.5-2.5z"/><path d="M14.5 20v-3.5a2 2 0 0 1 2-2H20M8.5 8h7M8.5 12h3"/>',
  quote:'<path d="M10 6H4v6h5c0 2-1.6 4-4 5.5M20 6h-6v6h5c0 2-1.6 4-4 5.5"/>',
  waves:'<path d="M2 9c3 0 3-3 6-3s3 3 6 3 3-3 8-3M2 14c3 0 3-3 6-3s3 3 6 3 3-3 8-3M2 19c3 0 3-3 6-3s3 3 6 3 3-3 8-3"/>',
  city:'<path d="M2 20h20M4 20V9h6m0 11V4l9 2v14M13 9h2m-2 4h2m-2 4h2m-8-4v3"/>',
  mount:'<path d="m2 19 8-14 8 14H2Zm13-6 3-4 5 10h-5M7 11l3 2 2.8-2"/><circle cx="18" cy="4.8" r="1.7" fill="currentColor" stroke="none"/>',
  orbit:'<circle cx="12" cy="12" r="8"/><ellipse cx="12" cy="12" rx="11" ry="3.5" transform="rotate(-36 12 12)"/>',
  book:'<path d="M12 6Q8 3 2.5 5v14q5.5-2 9.5 1 4-3 9.5-1V5Q16 3 12 6v14"/>',
  settings:'<path d="M3 7h3m6 0h9M3 17h9m6 0h3"/><circle cx="9" cy="7" r="3"/><circle cx="15" cy="17" r="3"/>',
  offline:'<path d="M3 3l18 18M5 9a5.3 5.3 0 0 0 1.3 10H15m5-2a5 5 0 0 0-1.5-8.8A7.2 7.2 0 0 0 8 5"/>',
  refresh:'<path d="M20 5v5h-5M4 19v-5h5M4.5 9a8 8 0 0 1 14-2l1.5 3M19.5 15a8 8 0 0 1-14 2L4 14"/>',
  search:'<circle cx="10.4" cy="10.4" r="6.8"/><path d="m15.5 15.5 5 5"/>',
  sort:'<path d="M3 6h11M3 11h8M3 16h5M18 5v14m-3.5-3.5L18 19l3.5-3.5"/>',
  x:'<path d="m6 6 12 12M18 6 6 18"/>',
  check:'<path d="m5 12 4.5 4.5L19 7"/>',
  read:'<circle cx="12" cy="12" r="9"/><path d="m8 12 3 3 5-6"/>',
  unread:'<circle cx="12" cy="12" r="9"/><circle cx="12" cy="12" r="3" fill="currentColor" stroke="none"/>',
  batch:'<path d="m2 13 4 4 10-10M10.5 15.5l1.5 1.5 10-10"/>',
  external:'<path d="M13 4h7v7M20 4 10 14m-1-9H6a2 2 0 0 0-2 2v11a2 2 0 0 0 2 2h11a2 2 0 0 0 2-2v-3"/>',
  back:'<path d="m14.5 5-7 7 7 7"/>',
  next:'<path d="m9.5 5 7 7-7 7"/>',
  tuner:'<path d="M4 6h16M4 12h10M4 18h6"/>',
  alert:'<circle cx="12" cy="12" r="9"/><path d="M12 7v6m0 3v.2"/>',
  clock:'<circle cx="12" cy="12" r="9"/><path d="M12 7v5l3.5 2"/>',
  trash:'<path d="M3 6h18M6 6l1 14h10l1-14M9 5V3h6v2m-5 5v6m4-6v6"/>',
  down:'<path d="m6 9 6 6 6-6"/>',
  globe:'<circle cx="12" cy="12" r="9"/><ellipse cx="12" cy="12" rx="4.5" ry="9"/><path d="M3 12h18"/>'
};
function icon(name, size=20) {
  return `<svg class="ico i-${name}" width="${size}" height="${size}" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-linecap="round" stroke-linejoin="round" stroke-width="1.8" aria-hidden="true"><use href="#i-${name}"/></svg>`;
}
function badge(id,small=false){
  const src=sourceBy[id];
  return `<span class="badge${small?' mini':''}" style="color:${src.color};background:${src.tint}">${icon(src.glyph,small?15:19)}</span>`;
}
const times = (n,fn)=> Array.from({length:n},(_,i)=>fn(i)).join('');
function noise(i){const v=Math.sin(i*91.32+122.1)*43821.199;return v-Math.floor(v)}
const tree = (x,y,s=1,ink='#123e37') => `<use href="#fir" transform="translate(${x} ${y}) scale(${s})" fill="${ink}"/>`;
const grove = (x,y,n,dx,s,ink,dy=0) => times(n,i=>tree(x+i*dx,y+dy*i,s*(.5+noise(i+x)),ink));
const birds = (x,y,s=1,col='#203e3a')=> `<g fill="none" transform="translate(${x} ${y}) scale(${s})" stroke="${col}" stroke-width="3" stroke-linecap="round"><path d="M0 0q9-2 15 5 3-10 16-13M49 18q6-2 10 2 2-7 12-8M17 37q8 1 13 8 4-7 14-9"/></g>`;
const boat = (x,y,s=1) => `<g transform="translate(${x} ${y}) scale(${s})"><path fill="#113f44" d="M-31 2H32l-10 9h-43z"/><path fill="#fdf0cf" d="m-28-2 28-67v67z"/><path fill="#ffcc82" d="M4-54 25-4H4z"/><path d="M1 2V-73" stroke="#2a4540" stroke-width="2"/><path d="M-35 14h68m-44 7H8" stroke="#e2e9cc" stroke-width="2"/></g>`;
function ripples(n, y0, y1, color='#fff4d5'){
  return `<g fill="${color}">${times(n,i=>{
    const x=Math.floor(noise(i)*960), y=Math.floor(y0+noise(i-82)*(y1-y0)), w=Math.floor(4+noise(i+14)*68);
    return `<path opacity="${(.16+noise(i-5)*.6).toFixed(2)}" d="M${x} ${y}l${w} -1 -${w-3} ${1+Math.floor(noise(i+1)*4)}z"/>`;
  })}</g>`
}

function lighthouse(night=false) {
  const navy = night?'#0c2739':'#123f40';
  const grass = night?'#216061':'#568565';
  const clear = night?'#fbe6a5':'#fff1cd';
  return `
  <path fill="url(#${night?'inksky':'sunsky'})" d="M0 0h960v480H0z"/>
  <circle cx="324" cy="183" r="102" fill="${night?'#ffe9af':'#f77c42'}"/>
  ${night?times(54,i=>`<circle cx="${Math.floor(noise(i+52)*960)}" cy="${Math.floor(noise(i)*234)}" r="${i%3===0?2:1}" fill="#fff0c8"/>`):`<g fill="#fff2d2" opacity=".72">
    <path d="M0 79h50q19-25 50-6 40-3 53 11l112 3L0 91zM0 117l160 4 39 3 100 2H0z"/>
    <path d="M455 82l88-4 27-8 60 1q25-16 52-11 33-24 81-7 17-16 52-13l145-2v42zM722 108l138-2q32-12 68-9l32-3v17z"/>
    <path d="M385 179l45-2q24-11 70-7l57-4 56 17-227-1zM38 154l42-4 70-1 29 5 100 6-220-1z"/>
  </g>`}
  <path fill="${night?'#355675':'#a8b59c'}" d="M0 157l63 14 46 26 74-3 55 14 31 22 66 4 76-22 47-23 63 5 36 21 65 6 45 39H0z"/>
  <path fill="${night?'#203d56':'#5c9183'}" d="M0 196l37 3 58 19 45 1 45 17 72 18H0zM365 255l53-15 37-16 62-7 66-28 67-15 46 5 63 51v35z"/>
  <path fill="url(#${night?'inkwater':'water'})" d="M0 250h960v230H0z"/>
  <path fill="#fff2cd" opacity=".9" d="M0 251h495l-126 3H0z"/>
  <g fill="${night?'#e4d29c':'#ffd79e'}" opacity=".86">${times(34,i=>{
    const x=Math.floor(322+noise(i+53)*86-60-i*1.4),w=Math.floor(5+noise(i+125)*97);
    return `<path d="M${x} ${255+Math.floor(i*4.8)}l${w} -2 -${w-4} 5z"/>`;
  })}</g>
  ${ripples(80,253,466)}
  <path fill="${navy}" d="M0 225l43-1 54 16 27 1 48 19 28 8H0z"/>
  ${grove(-5,239,20,6,.36,navy,1.2)}
  <path fill="${navy}" d="M415 261l60-27 58-2 51-30 74-6 26-10 276-17v114z"/>
  ${grove(471,246,18,8,.32,navy,-2.3)}
  ${boat(211,304,.83)}${boat(401,284,.35)}
  <path fill="#ebefcf" d="M529 318l81-6 188 52 72 116H380l44-27 107-23-27-40 88-24z"/>
  <path fill="${navy}" d="M460 318l57-19 53-40 31-16 77-26 44-5 76 8 64-31 98-10v301H503l25-26 19-37-40-30 35-10 36-13 21-28-112-6z"/>
  <path fill="${night?'#184853':'#35635a'}" d="M466 318l69-41 45-26 55-31 94-9 39 17-53 22-13 68-59 14-21 45-48 16-60-13 58-24 22-28z"/>
  <path fill="${night?'#477876':'#bd9667'}" d="M466 316l70-40 71-47 95-11 92 8-111 26-23 39-23-12-39 40 4-43-43 29 19-28-38 32z"/>
  <path fill="${grass}" d="M514 289l64-61 72-22 86 5 48-15 82-2 94-32v124l-148-29-126-23-80 9z"/>
  <path d="M804 229Q735 229 700 223T602 242l-44 18 57-14q84-16 137 8z" fill="${night?'#82a285':'#e5c47b'}"/>
  <g transform="translate(678 216)">
    <path d="M-102-9v-25l24-17 36 3 22 17v21z" fill="#f6e9c7"/>
    <path d="M-78-49h39l20 19h-41z" fill="#b44429"/>
    <path d="M-91-25h8v14h-8zm28 2h8v9h-8zm16 0h8v9h-8z" fill="${night?clear:navy}"/>
    <path d="M-36 0l13-127h45L36 0z" fill="${night?'#b3cbc6':'#ffefcc'}"/>
    <path d="M-2 0l4-127h20L36 0z" fill="${night?'#67898b':'#e5af83'}"/>
    <path d="M-27-84l3-24h48l3 24z" fill="#c24a2c"/>
    <path d="M-4-79h7v13h-7zm-1 31h7v12h-7zm-8 48v-19q7-9 14 0V0z" fill="${night?clear:navy}"/>
    <path d="M-32-128h64l-9 9h-46zM-26-153l25-18 27 18z" fill="${navy}"/>
    <path d="M-18-153h36v25h-36z" fill="${clear}" stroke="${navy}" stroke-width="4"/>
    <path stroke="${navy}" fill="none" stroke-width="2.5" d="M-31-127v-11h62v11m-36-2v-24m12 0v24m-7-40v-11"/>
    <circle cx="0" cy="-142" r="6" fill="#ffbe4e"/>
  </g>
  ${night?'<path d="M678 73L124 56l-7 106z" opacity=".22" fill="#ffe5a6"/>':''}
  ${grove(739,217,11,21,.89,'#275846',-1.2)}
  ${grove(801,235,9,23,1.32,navy,-1.5)}
  ${grove(873,286,4,36,1.81,navy)}
  <path fill="${navy}" d="M639 415l78-85 48-39 31-48 82-11 82 17v231H539z"/>
  <path fill="${grass}" d="M562 480l95-68 48-63 74-51 98-32 83-18v232z"/>
  <path fill="${night?'#689481':'#e5bc6f'}" d="M533 480l70-45q51-43 95-44 58-4 97-44 69-52 165-56v5q-79 13-140 64-21 23-88 44-72 19-96 76z"/>
  <path fill="${navy}" d="M0 365l57 22 61-2 70 30 83 6 35 27 112 32H0zM620 480l153-56 64-42 52-23 71-9v130z"/>
  <path d="M0 344l55 35 64-1 66 35 80 11-57 8-86-15-40 12L0 409zM355 338l16-11 26-4 25 14zM404 392l25-16 29-3 29 17z" fill="${night?'#1c4e54':'#27605a'}"/>
  ${grove(-9,391,6,14,.71,navy,3)}${grove(858,427,6,22,1.2,navy,-3)}
  ${birds(429,95,1,night?'#f8e9cb':navy)}${birds(132,161,.56,navy)}
  ${times(30,i=>`<circle cx="${Math.floor(710+noise(i+81)*260)}" cy="${Math.floor(463-noise(i+17)*45-i*1.2)}" r="${1+i%4}" fill="${i%2?'#e3af57':'#ed844c'}"/>`)}
  `;
}

function countryside(kind){
  const isBirds=kind==='birds',rail=kind==='rail', sea=kind==='sail';
  const far=isBirds?'#86aeb0':'#93b4a0',mid=isBirds?'#4e797b':'#4e8272', close=isBirds?'#2b575f':'#235950';
  const base=`<path fill="url(#${isBirds?'bluesky':'cream'})" d="M0 0h960v480H0z"/>
     <circle cx="${rail?627:395}" cy="136" r="86" fill="${isBirds?'#fff3c7':'#ed9257'}"/>
     <path fill="#fff9e3" d="M0 81l121-7 33-9 87 5 41 11 110 6H0zM551 121l72-6 24-7 46 3 58 8 209-4v12H555z"/>
     <path fill="${far}" d="M0 87l119 44 63 53 52-10 86-51 63 29 93 44 92-81 55-22 91 52 86-48 54 34 106-93v290H0z"/>
     <path fill="#faebcb" opacity=".96" d="M179 181l141-58 64 29-56-12-23 12-11-8-47 33zM502 173l66-58 55-22 86 48-62-25-24 12-12-10-44 25-2-7z"/>
     <path fill="${mid}" d="M0 112l121 35 96 38 109 26 117 17 111-54 117-18 96 1 84-31 109-61v247H0z"/>
     ${grove(585,186,41,9,.32,mid,-1.2)}
     <path fill="${close}" d="M0 129l117 51 81 14 105 44 104 22 83-5 128-28 110-37 119-6 113-49v214H0z"/>
     ${grove(0,190,30,8,.53,close,1.8)}${birds(460,64,.71)}`;
  let foreground = '';
  if(sea||rail||isBirds){
    foreground=`<path fill="url(#water)" d="M0 261h960v219H0z"/><path fill="#f2ecd0" d="M0 260h960v4H0z"/>
      ${ripples(90,265,470)}
      ${sea?boat(518,344,2.13)+boat(267,288,.6)+boat(727,309,.92):''}
      ${isBirds?birds(341,172,1.8)+birds(294,132,1.18)+birds(540,151,.86)+birds(232,97,.67):''}
      <path fill="#1a4945" d="M0 284l151 37 44 32 122 14 34 35 87 21 42 57H0zM643 480l30-47 144-67 53-27 90-14v155z"/>
      ${rail?train():grove(0,393,14,16,1.6,'#143e3c',-3)+grove(764,397,10,23,1.4,'#163f3d',-3)}
      <path d="M0 408l124-13 138 30 86 55H0zM662 480l99-41 84-34 115-23v98z" fill="#647d4e"/>`;
  } else {
    foreground=`<path fill="#d4a349" d="M0 230l218 35 224 16 161-27 159-25 198-20v271H0z"/>
     <path fill="#8e9d52" d="M0 198l220 45 346 61-271-5L0 263zM960 202l-265 38-158 63 190-11 233-20z"/>
     <path d="M393 277q260 9 101 62-164 52 88 141h-90q-213-101-1-158 109-33-98-45" fill="#ffe0a1"/>
     <path d="M594 279v-39l26-22 41 5 24 21v36z" fill="#f9ddb2"/>
     <path d="M580 244l40-32 51 4 29 29h-57l-23-21-27 20z" fill="#bb4d29"/>
     <path d="M613 280v-23h14v23zm33-30h13v15h-13zm18 0h12v15h-12z" fill="#355049"/>
     ${grove(684,287,11,13,.7,'#2c6252',-1.6)}
     <path d="M0 244l103 22 116 41 117 72 28 101H0zM960 211l-84 63-133 49-157 87 53 70h321z" fill="#466f47"/>
     ${grove(-28,376,13,21,1.7,'#143f38',-2)}${grove(724,374,11,22,1.8,'#153f37',-1.1)}
     <path fill="#143f38" d="M0 365l224-37 152 152H0zM634 480l94-117 232-39v156z"/>
     ${grove(202,446,6,24,1.25,'#235346',1.8)}
     ${times(72,i=>`<path fill="${i%3?'#e5a83c':'#ffe3a5'}" d="M${Math.floor(noise(i)*340+(i%2?612:0))} ${Math.floor(421+noise(i+11)*59)}l-4 -10 8 5 4-5 1 7z"/>`)}
    `;
  }
  return base+foreground;
}
function train(){
  return `<g transform="rotate(-5 480 300)">
   <path fill="#ceb58d" fill-rule="evenodd" d="M0 300h960v200H0z${times(6,i=>`M${12+i*160} 493v-97a68 68 0 0 1 136 0v97z`)}"/>
   <path fill="none" stroke="#664e41" stroke-width="8" d="M0 300h960M0 315h960"/>
   <rect x="112" y="245" width="546" height="50" rx="13" fill="#fff6d9"/>
   <path fill="#f4753f" d="M104 277h571v11H104z"/>
   ${times(15,i=>`<rect x="${128+i*35}" y="254" width="24" height="17" rx="4" fill="#275b5a"/>`)}
   <path fill="#f5e7c9" d="M658 245h54q15 1 26 12l37 38H658z"/>
   <path fill="#275b5a" d="M697 252h29l20 20h-49z"/>
   <path fill="#ed6d3b" d="M650 277h101l9 11H650z"/></g>`;
}

function bookshop(alt=false){
  const awning=alt?'#406c54':'#bc4f2d', dark='#163f39';
  const shelf=(x,y,seed)=>`<g transform="translate(${x} ${y})"><rect x="0" y="0" width="158" height="7" fill="#a97247"/>
     ${times(13,i=>`<rect x="${3+i*12}" y="-${Math.floor(noise(i+seed)*24+19)}" width="${7+i%5}" height="${Math.floor(noise(i+seed)*24+19)}" fill="${['#f5c173','#d16d46','#efe1ab','#63998a','#ebb79a'][(i+seed)%5]}"/>`)}</g>`;
  const plant=(x,y,s)=>`<g transform="translate(${x} ${y}) scale(${s})"><path fill="#b14e30" d="M-26-54h52L18 0h-36z"/>
    ${times(9,i=>`<ellipse rx="12" ry="48" cy="-88" transform="rotate(${i*18-72} 0 -42)" fill="${['#487453','#1a4f43','#618658'][i%3]}"/>`)}</g>`;
  return `<rect width="960" height="480" fill="${alt?'#d48253':'#efc184'}"/>
   <path d="M0 0h960L123 212 0 248z" fill="#fff1c9" opacity=".3"/>
   <rect y="383" width="960" height="98" fill="#e0a877"/>
   <path d="M0 412h960v68H0zM125 391h662v21H125z" fill="#f5d39c"/>
   <path d="M0 454h960m-702-42-49 68m469-68 78 68m-277-68v68" fill="none" stroke="#cd9467" stroke-width="3"/>
   <rect x="155" y="50" width="650" height="342" fill="#efd9ad"/>
   <rect x="188" y="118" width="584" height="275" fill="#2c6356"/>
   <rect x="208" y="140" width="342" height="186" fill="${dark}"/>
   <rect x="580" y="144" width="168" height="249" fill="#18493f"/>
   <rect x="595" y="174" width="136" height="164" fill="#377164"/>
   <path d="M592 250l100-76h36L593 283zM590 311l140-113v14L590 329z" fill="#fdedaf" opacity=".23"/>
   <circle cx="715" cy="323" r="6" fill="#f4ba59"/>
   ${shelf(220,253,1)+shelf(380,253,2)+shelf(220,306,4)+shelf(380,306,6)}
   <path d="M377 140v185" stroke="#296253" stroke-width="8"/>
   ${times(2,i=>`<g transform="translate(${300+i*153} 0)"><path d="M0 135v45" stroke="#f1cf82" stroke-width="2"/><circle cy="183" r="8" fill="#fff0a2"/><path fill="#f9a849" d="M-22 181l14-17H8l14 17z"/></g>`)}
   <path fill="${awning}" d="M158 57h644l46 74H112z"/>
   ${times(16,i=>`<path d="M${158+i*40.25} 57h40.25L${158+i*46} 131v7a23 19 0 0 1-46 0v-7z" fill="${i%2?awning:'#ffecbf'}"/>`)}
   <rect x="151" y="45" width="658" height="14" rx="3" fill="${dark}"/>
   <path fill="${dark}" d="M0 45h125v305H0zM842 46h118v305H842z"/>
   <path fill="#437668" d="M10 66h100v256H10zM858 66h102v256H858z"/>
   <path d="M35 65v259m51-259v259m796-259v259m45-259v259" stroke="#376153" stroke-width="14"/>
   <path fill="#744937" d="M274 363h224v16H274zm20 14h13v37h-13zm172 0h13v37h-13z"/>
   <path d="M274 357h224v8H274z" fill="#c8874a"/>
   ${plant(175,411,1.4)+plant(784,422,1.24)+plant(721,425,.69)}
   <path d="M0 0h111q41 146 17 320l-49 160H0z" fill="#264a3c"/>
   ${times(46,i=>`<circle cx="${Math.floor(noise(i)*260)}" cy="${Math.floor(noise(i+388)*138)-35}" r="${18+i%33}" fill="${['#24563e','#3e724b','#71934c'][i%3]}"/>`)}
   <path d="M0 450l111-12 218 42H0z" fill="#9e774c" opacity=".65"/>`;
}
function objects(kind){
 const lens=kind==='shapes',desk=kind==='desk',paper=kind==='notes';
 const bg=lens?'#c4b5e2':desk?'#edba73':paper?'#326257':'#e7a18a';
 const rows= (x,y,count=8,w=185)=>times(count,i=>`<rect x="${x}" y="${y+i*18}" width="${w-i%3*13}" height="4" rx="2" fill="#3f6654" opacity=".56"/>`);
 const card=(x,y,rot,bg,accent)=>`<g transform="translate(${x} ${y}) rotate(${rot})"><path fill="#272946" opacity=".24" d="M12 12h283v211H12z"/><rect width="286" height="216" fill="${bg}" rx="10"/><rect x="21" y="25" width="83" height="29" fill="${accent}" rx="4"/>${rows(22,75,7,240)}</g>`;
 return `<rect width="960" height="480" fill="${bg}"/><path d="M0 0h707L172 480H0z" fill="#fff7d7" opacity=".26"/>
   <circle cx="${lens?215:756}" cy="92" r="164" fill="${lens?'#f4c369':'#e67d43'}"/>
   ${desk?`<g transform="translate(443 237) rotate(-12)">
    <rect x="-245" y="-141" width="515" height="329" fill="#744938" opacity=".35" rx="14"/>
    <rect x="-260" y="-157" width="520" height="330" rx="9" fill="#2b5a4c"/>
    <path fill="#ffedc1" d="M-245-152Q-91-181 0-130V160Q-88 124-245 149z"/>
    <path fill="#fff5d4" d="M245-152Q91-181 0-130V160Q88 124 245 149z"/>
    ${rows(-218,-39,9,190)}${rows(32,-99,12,186)}
    <path fill="#d86d40" d="M-216-119h141v51h-141zM180 14h24v188l-12-11-12 11z"/></g>
    <g transform="translate(808 169)"><circle cy="12" r="99" fill="#8d543a" opacity=".44"/><circle r="99" fill="#ffecbc"/><rect x="52" y="-12" width="50" height="24" rx="9" fill="#fffbdf"/><circle r="73" fill="#fffae4"/><circle r="60" fill="#75402a"/><circle cx="-10" cy="-8" r="40" fill="#63351f"/><path d="M-37-29q26-27 53-10" stroke="#e3a16b" stroke-width="5" fill="none"/></g>`:
    card(121,165,-18,'#427c71','#f6c168')+card(507,84,21,'#f6c568','#aa5835')+card(293,111,-6,'#fff2cd','#d46741')}
   ${lens?`<g transform="translate(496 209) rotate(-39)"><rect x="-24" y="103" width="48" height="192" rx="23" fill="#164942"/><circle r="124" fill="#458e84" opacity=".37"/><circle r="133" fill="none" stroke="#164942" stroke-width="24"/><path d="M-95-20Q-75-88-14-94" fill="none" stroke="#fffde3" stroke-width="14" stroke-linecap="round"/></g>`:
   `<g transform="translate(642 424) rotate(-34)"><path fill="#f4cc8f" d="M-43 0L0-15h274v30H0z"/><path d="M-43 0l17-7v14z" fill="#1e3d34"/><path d="M0-15h226v30H0z" fill="#de5839"/><path d="M0-3h226v8H0z" fill="#ffc073"/><path d="M226-15h46v30h-46z" fill="#244942"/></g>`}
   `;
}

function mountGraphics(){
  const gradient=(id,top,bottom)=>`<linearGradient id="${id}" x1="0" y1="0" x2="0" y2="1"><stop stop-color="${top}"/><stop offset="1" stop-color="${bottom}"/></linearGradient>`;
  const defs = [
    gradient('sunsky','#f3bc83','#ffedbc'),gradient('water','#438781','#145460'),
    gradient('inksky','#122b47','#797e93'),gradient('inkwater','#204363','#152e49'),
    gradient('cream','#f4cc96','#fff2ca'),gradient('bluesky','#86b2b5','#e2e9d1'),
    '<path id="fir" d="M0-105L-12-62-7-65-23-34-13-39-30-9-3-15-3 0H3V-15L29-8 14-38 22-34 8-65 13-62Z"/>',
    '<filter id="papergrain" x="0" y="0" width="100%" height="100%"><feTurbulence baseFrequency=".49" type="fractalNoise" numOctaves="3" stitchTiles="stitch"/><feColorMatrix type="saturate" values="0"/></filter>'
  ].join('');
  const scenes={lighthouse:lighthouse(),night:lighthouse(true),bookshop:bookshop(),facade:bookshop(true)};
  for(const kind of ['valley','birds','rail','sail']) scenes[kind]=countryside(kind);
  for(const kind of ['notes','cards','desk','shapes']) scenes[kind]=objects(kind);
  document.getElementById('sprites').innerHTML='<defs>'+defs+
    Object.entries(icons).map(([key,path])=>`<g id="i-${key}">${path}</g>`).join('')+
    Object.entries(scenes).map(([name,svg])=>`<g id="art-${name}">${svg}</g>`).join('')+'</defs>';
  for(const el of document.querySelectorAll('[data-icon]')) el.innerHTML=icon(el.dataset.icon);
  for(const el of document.querySelectorAll('.identity')) el.innerHTML=`<span class="mark">${icon('rss',25)}</span><span>OmniFlow <b>RSS</b></span>`;
}
function cover(item,type='wide'){
  const small=type==='thumb';
  const x=(item.art==='lighthouse'||item.art==='night')?295:209;
  return `<svg class="cover ${type}" ${small?'aria-hidden="true"':'role="img" aria-label="'+item.alt+'"'} viewBox="${small?x+' 0 550 480':'0 0 960 480'}" preserveAspectRatio="xMidYMid slice"><use href="#art-${item.art}"/>${small?'':'<rect width="960" height="480" fill="#fff" filter="url(#papergrain)" opacity=".17" style="mix-blend-mode:soft-light"/>'}</svg>`;
}
