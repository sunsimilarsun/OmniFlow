// Hand-built, self-contained vector artwork. No web fonts, bitmaps, or URLs.
function tree(x,y,h,lean=0) {
  const w=h*.155;
  return `<path transform="translate(${x} ${y}) scale(${w.toFixed(2)} ${h.toFixed(2)}) skewX(${lean})" d="M0-1 .26-.74 .14-.77 .5-.56 .25-.61 .7-.39 .43-.44 .88-.25 .63-.29 1-.11 .07-.14 .06 0H-.08L-.09-.13-1-.09-.52-.3-.9-.26-.37-.47-.66-.41-.23-.6-.46-.57-.09-.79-.25-.73Z"/>`;
}
function grove(start,end,step,base,height) {
  let group='';
  for (let x=start; x<end; x+=step) {
    const jitter=(Math.sin(x*76.18)+1)*.5;
    group+=tree(x,Math.round(base(x)),Math.round(height(x)*(.42+.6*jitter)),Math.round(7*Math.cos(x/17)));
  }
  return group;
}
const coast = grove(544,814,6,x=>217-(x-544)*.23, x=>7+(x-544)*.137);
const edge = grove(639,825,10,x=>281-(x-639)*.36,x=>15+(x-639)*.39);
const pine = [[632,297,58],[667,296,115],[684,290,79],[722,291,137],[756,270,174],[783,265,134],[803,260,208]].map(([x,y,h])=>tree(x,y,h)).join('');
const landscape = `<span class="scenery" aria-hidden="true">
  <span class="orb"></span>
  <svg viewBox="0 0 800 300" preserveAspectRatio="none">
    <g fill="var(--cloud)" opacity=".65">
      <path d="M196 88Q233 86 246 79T307 75Q334 61 359 72T430 80L348 85Z"/>
      <path d="M609 56Q645 46 664 49T698 43Q713 36 751 38L800 41V48Z"/>
      <path d="M420 122Q435 119 449 116T492 115Q541 104 552 111T609 111L515 122Z"/>
    </g>
    <path fill="var(--far)" d="M0 207V133Q45 128 92 141T170 161L226 145Q252 137 277 142L302 146Q322 149 355 134L391 120Q409 113 423 124L459 145Q480 157 498 149L536 133Q548 127 557 128L601 108Q608 102 615 104Q622 106 632 99Q652 83 671 92Q686 98 700 91L765 62 800 48V217Z"/>
    <path fill="var(--ridge)" d="M0 172Q101 167 151 176L232 194Q295 198 330 176Q356 159 384 166L421 178Q434 182 466 169L495 154Q512 149 522 155L567 164Q594 169 631 142L665 123Q690 117 700 106Q737 76 742 90L800 71V220H0Z"/>
    <path fill="var(--hill)" d="M352 210Q389 206 424 192T485 184Q521 176 552 177Q592 179 648 145L673 136Q694 130 717 111Q736 103 756 108L800 91V211Z"/>
    <path fill="var(--water)" d="M0 206H800V300H0Z"/>
    <path fill="var(--cloud)" opacity=".77" d="M150 210H571L390 215H298ZM428 220H621L549 222ZM313 231H431L343 234ZM292 272H459L328 275ZM439 283H490L458 285Z"/>
    <g stroke="var(--light)" stroke-width="2.7" stroke-linecap="round" fill="none" opacity=".86">
      <path d="M489 209h46m-65 6h78m-48 5h29m-48 7h50m-5 4h18m-86 4h34m8 6h40m-72 5h37m8 6h46m-80 6h52m-79 8h38m18 3h35m-40 8h19m-39 8h54m-48 9h36"/>
    </g>
    <path fill="var(--near)" d="M0 188 115 164Q164 160 218 185Q247 202 293 207L361 219 394 223H0ZM530 217Q598 207 624 193T695 163Q758 155 800 117V219Z"/>
    <g fill="var(--near)">${coast}</g>
    <g fill="var(--inkPine)">
      <path d="M800 187V300H512Q529 295 547 294L584 283 617 281 676 253Q696 236 712 239L759 207Z"/>
      ${edge}${pine}
    </g>
    <g stroke="var(--bird)" fill="none" stroke-width="2.6" stroke-linecap="round">
      <path d="M395 77q9-2 15 5 3-8 12-9M429 61q7 0 11 5 4-6 11-6M454 86q5-1 9 3 1-5 7-7"/>
    </g>
    <g transform="translate(420 218)">
      <path stroke="var(--bird)" stroke-width="1.4" d="M11-21V24"/>
      <path fill="var(--sail)" d="M8-19Q-1 8-18 20L8 17ZM14-8Q22 10 32 18L14 17Z"/>
      <path fill="var(--bird)" d="M-25 22h62l-8 6h-46Z"/>
      <path fill="var(--near)" opacity=".5" d="M-16 30h44l-20 2Z"/>
    </g>
  </svg>
  <span class="fade"></span>
</span>`;

const lighthouse = `<svg class="lighthouse" aria-hidden="true" viewBox="0 0 200 150">
  <circle cx="135" cy="62" r="46" fill="#f8c27e"/>
  <path fill="#fff2d7" d="M54 67q6-7 15-5 6-17 25-7 4-4 11-3 9 2 11 8l17 2ZM135 86q8-9 23-4 12-14 22-5 7-1 11 5Z"/>
  <path fill="#eaa26f" d="M42 116q20-7 34-6 27 1 51-6t73-8v54H40Z"/>
  <path d="M53 81q6-1 9 3 2-6 9-7m-3-8q5-1 8 2 1-4 6-6" fill="none" stroke="#815138" stroke-linecap="round" stroke-width="2.4"/>
  <g transform="rotate(5 118 85)">
    <path fill="#fff9e8" d="M111 48h16l7 62h-30Z"/>
    <path fill="#d6633b" d="M110 59h18l1.3 12h-21ZM107 83h24l1 12h-26ZM105 48h28l-3 6h-22ZM107 36l12-10 12 10Z"/>
    <path d="M112 37h14v10h-14z" fill="#ffd783" stroke="#624737" stroke-width="2"/>
    <path stroke="#624737" stroke-width="2" d="M119 22v6m0 9v10m0 27v6m0 18v7"/>
  </g>
  <path fill="#709685" d="M56 127q16-12 33-13l18-11 19 1 8-9 48-8 18-8v71H43Z"/>
  <path fill="#385f54" d="m72 128 33-4 15-10 14 1 15-14 17-6 17 2 17-9v62H40Z"/>
  <path fill="#f5ce96" d="m0 125 50 7 9-2 32 6 18 5 33 2-62 7H0Z"/>
  <path fill="#fff6df" d="M22 132h40l14 3Zm46 10h22l19 3Z"/>
</svg>`;
const pencil = `<svg class="pencil" aria-hidden="true" viewBox="0 0 122 108">
  <path d="M9 101q42-6 34-9c-3-1-9 1-12-1-3-3 14-9 18-8" fill="none" stroke="#b3955f" stroke-width="2.4" stroke-linecap="round" opacity=".8"/>
  <g transform="rotate(38 70 57)">
    <rect x="60" y="11" width="20" height="70" rx="2" fill="#d39a40"/>
    <path d="M60 21h6v60h-6Z" fill="#efb951"/>
    <path d="M66 21h8v60h-8Z" fill="#ffd27b"/>
    <path d="m60 81 10 18 10-18-5-4-5 4-4-4Z" fill="#e7c697"/>
    <path d="m66 92 4 7 4-7Z" fill="#544535"/>
    <path d="M60 11q0-6 6-6h8q6 0 6 6v6H60Z" fill="#df855b"/>
    <path d="M60 14h20v8H60Z" fill="#614d38"/>
  </g>
</svg>`;
const waveform = `<svg class="wave" viewBox="0 0 220 36" preserveAspectRatio="none" aria-hidden="true">${
  [4,9,15,8,18,27,12,8,16,13,6,10,17,29,34,26,11,14,8,12,22,10,8,15,25,29,19,12,10,6,17,10,14,7,4,16,22,28,15,11,17,8,5,9].map((n,i)=>`<rect x="${i*5}" y="${18-n/2}" width="3" height="${n}" rx="1.5" fill="${i<18?'#f5d38a':'#88b5a8'}"/>`).join('')
}</svg>`;
