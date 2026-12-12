/*
 * Six original, seeded vector landscapes for OmniFlow Media.
 * The small WebP exports are included in src/art. Only re-rendering art needs sharp.
 * Run from the project folder with: node src/covers.cjs
 */
const sharp = require('sharp');
const path = require('node:path');
const fs = require('node:fs');
const dir = path.join(__dirname,'art');
fs.mkdirSync(dir,{recursive:true});
let seed=1, svg='', uid=0;
function rand(a=0,b=1) {
  seed = (Math.imul(seed,1664525)+1013904223)>>>0;
  return a+(b-a)*seed/4294967296;
}
const v = n => Math.round(n*10)/10;
const rect = (x,y,w,h,fill,a=1,r=0)=> svg+=`<rect x="${v(x)}" y="${v(y)}" width="${v(w)}" height="${v(h)}" rx="${r}" fill="${fill}" opacity="${a}"/>`;
const circ = (x,y,r,fill,o=1)=>svg+=`<circle cx="${v(x)}" cy="${v(y)}" r="${v(r)}" fill="${fill}" opacity="${o}"/>`;
const draw = (d,fill,o=1)=>svg+=`<path d="${d}" fill="${fill}" opacity="${o}"/>`;
const line = (d,color,w=2,o=1)=>svg+=`<path d="${d}" fill="none" stroke="${color}" stroke-width="${v(w)}" stroke-linecap="round" stroke-linejoin="round" opacity="${o}"/>`;
const points = arr=>arr.map(([x,y])=>v(x)+','+v(y)).join(' ');
const poly = (p,c,a=1)=>draw('M'+points(p)+'Z',c,a);
function group(attrs,fn){svg+='<g '+attrs+'>';fn();svg+='</g>'}
const tr=(x,y,s,fn)=>group(`transform="translate(${v(x)} ${v(y)}) scale(${s})"`,fn);
function grad(colors,horizontal=false) {
  const id='grad'+uid++;
  svg+=`<defs><linearGradient id="${id}" x1="0%" y1="0%" x2="${horizontal?100:0}%" y2="${horizontal?0:100}%">`;
  colors.forEach((c,i)=>svg+=`<stop offset="${i*100/(colors.length-1)}%" stop-color="${c}"/>`);
  svg+='</linearGradient></defs>';return 'url(#'+id+')';
}
function bird(x,y,s,c){
  tr(x,y,s,()=>draw('M-26 -10 Q-9 -10 0 0 Q12 -12 26 -11 Q12 -7 0 6 Q-13 -6 -26 -10Z',c));
}
function clouds(count,color,maxY=230){
  for(let i=0;i<count;i++) {
    const x=rand(-100,1170),y=rand(4,maxY),w=rand(60,430),h=rand(3,25);
    draw(`M${v(x)} ${v(y)}q${v(w*.31)} -${v(h)} ${v(w)} -${v(h*.39)} q-${v(w*.4)} ${v(h*.43)} -${v(w)} ${v(h*.39)}Z`,color,v(rand(.08,.32)));
  }
}
function pine(x,y,h,c){
  const w=h*rand(.12,.22),l=rand(-.02,.02)*h;
  let p=[[x+l,y-h]];
  for(let i=1;i<16;i++){
    const k=i/16, tw=(.1+.9*k)*w;
    p.push([x+l*(1-k)+tw*rand(.64,1.14),y-h+h*k],[x+l*(1-k)+tw*rand(.3,.65),y-h+h*k-.052*h]);
  }
  p.push([x+w*.06,y-h*.12],[x+w*.027,y],[x-w*.026,y],[x-w*.055,y-h*.113]);
  for(let i=15;i>=1;i--){
    const k=i/16,tw=(.1+.9*k)*w;
    p.push([x+l*(1-k)-tw*rand(.3,.65),y-h+h*k-.052*h],[x+l*(1-k)-tw*rand(.64,1.14),y-h+h*k]);
  }
  poly(p,c);
}
function ridge(p,c,depth=5,rough=12,trees=0,floor=740){
  const p2=[];
  function between(a,b,d,r){
    if(d<=0){p2.push(b);return}
    const m=[(a[0]+b[0])/2,(a[1]+b[1])/2+rand(-r,r)];
    between(a,m,d-1,r*.57);between(m,b,d-1,r*.57)
  }
  p2.push(p[0]);
  for(let i=1;i<p.length;i++)between(p[i-1],p[i],depth,rough);
  poly(p2.concat([[p[p.length-1][0],floor],[p[0][0],floor]]),c);
  if(trees)for(const [x,y] of p2){
    const h=rand(trees*.24,trees);
    if(h<27)poly([[x-h*.18,y+h*.2],[x,y-h],[x+h*.18,y+h*.2]],c);
    else pine(x,y+h*.24,h,c)
  }
}
function ripples(top,bottom,light,dark,count=320) {
  for(let i=0;i<count;i++){
    const x=rand(-120,1200),y=rand(top,bottom),w=rand(4,113),t=(y-top)/(bottom-top);
    rect(x,y,w,rand(.6,3.9)*(.52+t),i%3===0?dark:light,v(rand(.08,.38)),2)
  }
}
function canoe(x,y,s){
  tr(x,y,s,()=>{
    draw('M-87 -5 Q-8 3 97 -7 L72 9 L-55 11Z','#193c39');
    draw('M-87 -7 Q5 0 97 -9 L86 -2 Q22 8 -78 0Z','#ef632d');
    draw('M-9 -5 L-9 -20 Q-5 -31 3 -31 Q12 -31 16 -7Z','#223530');
    draw('M-6 -5 L-6 -23 Q3 -32 10 -27 L16 -5Z','#d54119');
    circ(3,-35,6.9,'#173732');line('M-6 -38 h20','#173732',3.3);
    line('M10 -22 L-2 -11 L-14 -12','#18362e',4.3);line('M-30 -29 L16 24','#242f2f',2.9);line('M5 11 L18 24','#182f2b',6);
    line('M-47 16 H70 M-36 23 H18 M-1 28 H51','#335344',3,.72)
  });
}
function valley(){
  rect(0,0,1200,720,grad(['#f6c48e','#ffe5ab','#ffe6a6']));
  clouds(32,'#fff5ce',246);
  circ(715,188,105,'#ffeab4',.34);circ(715,188,87,'#fff9d6');
  ridge([[-10,265],[144,184],[237,240],[380,209],[557,256],[662,310],[759,271],[893,222],[1012,217],[1210,93]],'#e7b582',6,13);
  ridge([[-8,156],[90,205],[140,199],[230,261],[339,237],[422,280],[566,318],[695,325],[834,290],[1072,177],[1210,162]],'#a3b19a',6,9);
  ridge([[-12,230],[128,282],[275,279],[420,327],[548,329],[688,354],[791,344],[913,290],[1010,281],[1210,180]],'#7c9d8c',6,10,5);
  ridge([[-10,195],[144,258],[238,302],[335,346],[466,361],[634,394],[778,365],[893,367],[1009,333],[1210,295]],'#507f75',6,7,13);
  rect(0,389,1200,340,grad(['#f9d79c','#8cb2a1','#34776e','#1e5757']));
  draw('M0 389H490L650 401L488 415L315 431L500 463L357 518L0 584Z','#558d83',.63);
  draw('M1200 389L826 389L677 398L799 410L725 429L961 454L888 468L1200 520Z','#54857c',.79);
  for(let i=0;i<117;i++){
    const t=rand(),w=rand(7,72)*(1+t*1.1);
    rect(714+rand(-45,45)*(1+t*.86)-w*.5,389+t*218,w,rand(1,4),'#ffe5a0',v((1-t)*.92),2)
  }
  ripples(392,691,'#f9edca','#18534f',520);
  ridge([[-20,220],[53,284],[110,298],[250,358],[351,390],[523,411]],'#245e55',5,6,36,415);
  ridge([[830,398],[943,375],[986,363],[1075,323],[1121,275],[1220,230]],'#336354',5,6,30,402);
  draw('M0 414H495L382 427L252 429L240 441L112 458L0 476Z','#205b51',.63);
  draw('M842 402H1210L1210 457L1157 438L899 413Z','#295647',.69);
  for(let i=0;i<25;i++)pine(rand(1000,1204),400,rand(28,79),'#335d4f');
  draw('M0 478Q78 426 159 451Q206 456 286 467L329 473L0 481Z','#164539');
  for(let x=0;x<302;x+=rand(6,16))pine(x,472-rand(1,9),rand(37,161)*(1-x/315)+5,'#153f38');
  draw('M1200 464Q1080 446 979 473L910 493L1210 499Z','#133f36');
  for(let x=966;x<1260;x+=rand(7,15))pine(x,483-rand(0,16),rand(39,150)*Math.min(1,(x-960)/228)+18,'#19493b');
  for(let i=0;i<42;i++){
    const y=rand(480,625),left=i%2===0;
    rect(left?rand(-51,167):rand(1000,1179),y,rand(15,145),rand(1,7),'#143e37',.43,4)
  }
  canoe(640,513,.95);
  bird(520,138,.76,'#245748');bird(563,103,.52,'#245748');bird(473,155,.36,'#245748');bird(555,163,.44,'#245748');
  ridge([[-12,520],[135,557],[224,620],[302,647],[466,720]],'#124138',5,12);
  ridge([[778,727],[894,672],[955,658],[1102,598],[1212,570]],'#113f35',5,12);
  for(let x=-10;x<425;x+=rand(14,34))pine(x,580+x*.4,rand(72,265)*Math.max(.18,1-x/391),'#0e3c34');
  for(let x=861;x<1245;x+=rand(12,23))pine(x,691-(x-860)*.4,rand(80,247)*(x-845)/315,'#113f35');
  for(const [x,y,h] of [[-7,660,484],[43,678,339],[99,664,484],[155,657,285],[205,690,229],[284,702,116],[966,703,198],[1025,697,243],[1110,648,331],[1169,664,420],[1210,663,300]])pine(x,y,h,'#0b322e');
  ridge([[-20,573],[156,634],[258,675],[415,703],[505,750],[843,748],[1020,702],[1212,615]],'#0b322e',4,10);
}
function reading() {
  rect(0,0,1200,720,'#b54e37');
  rect(145,0,886,562,grad(['#f5a15d','#ffe3a4']));
  circ(714,194,113,'#fff0be');clouds(20,'#fff2cf',300);
  ridge([[119,340],[300,278],[414,315],[537,286],[700,380],[803,353],[973,355],[1200,274]],'#e4864b',5,9);
  ridge([[96,279],[245,362],[423,378],[584,422],[773,403],[912,352],[1042,345]],'#ab5c47',5,12);
  for(let i=0;i<36;i++){
    const x=rand(165,1000),y=rand(389,490);
    rect(x,y,rand(18,73),208,'#883d38');
    if(i%3===0)rect(x+8,y+8,6,26,'#ffa666')
  }
  for(const x of [125,351,926,1034]){rect(x,0,28,591,'#683330');rect(x,0,6,591,'#f7a464')}
  rect(128,237,913,21,'#8e3a2a');rect(128,256,915,5,'#ffbf6d');
  rect(0,0,159,591,'#783030');rect(1025,0,185,600,'#763632');
  draw('M1200 0H928Q945 181 1041 302Q950 460 943 592H1200Z','#e36c40');
  draw('M1160 0H1054Q1051 122 1081 291Q1047 424 1040 585H1152Z','#b44b35');
  rect(0,527,1200,222,'#e6803f');draw('M177 525H964L1054 720H0Z','#ffc16a');
  draw('M371 532H409L306 720H255Z M859 528H888L941 720H900Z','#e88c48');
  draw('M0 0H273Q286 236 73 351L254 563L0 569Z','#b14532');
  for(const [x,y,w,h,c] of [[158,504,276,46,'#243f38'],[164,461,242,43,'#b93e2b'],[124,423,275,37,'#1b514a']]){
    rect(x,y,w,h,c,1,6);rect(x+36,y+7,w-32,h-14,'#ffd897',1,3);rect(x+17,y+4,4,h-8,'#fca249')
  }
  draw('M366 645L577 601L797 645L907 683L265 683Z','#bd522c',.6);
  draw('M294 642L391 503Q482 503 583 545Q669 506 800 507L881 642Q753 634 589 669Q404 640 294 642Z','#71322b');
  draw('M317 630L394 492Q474 490 582 534L591 652Q441 607 317 630Z','#ffe9b9');
  draw('M590 652L582 534Q689 477 791 494L854 628Q750 609 590 652Z','#fff5cf');
  for(let i=0;i<10;i++){
    line(`M${411-6*i} ${512+i*10}q59 -4 ${143+7*i} 31`,'#cb8150',2,.68);
    line(`M612 ${540+10*i}q82 -36 ${152+i*5} -28`,'#df9f62',2,.71)
  }
  draw('M544 639L531 689L547 681L558 693L565 641Z','#c6442e');
  draw('M810 471H927Q949 583 867 578Q799 578 810 471Z','#13534a');line('M918 491Q987 480 954 530Q940 546 914 543','#13534a',17);
  line('M842 451Q814 427 843 402 Q857 380 838 367 M874 451Q856 432 881 412Q894 394 881 379','#ffdfac',5,.82);
  for(let i=0;i<10;i++){
    const x=rand(61,341),y=rand(143,322);
    line(`M229 348 Q${v(x)} ${v(y+79)} ${v(x)} ${v(y)}`,'#183e34',6);
    draw(`M${x} ${y}q56 -21 29 -64q-61 -2 -29 64Z`,i%2?'#225444':'#14382f')
  }
  draw('M143 335H286L267 423H163Z','#f6ad55');rect(136,324,158,22,'#ffd483')
}
function tide(){
  rect(0,0,1200,720,grad(['#141e46','#325596','#92bdc6']));
  for(let i=0;i<180;i++)circ(rand(0,1200),rand(0,390),rand(.4,2.6),'#ffedb0',v(rand(.3,1)));
  circ(459,192,102,'#ffe6a0');circ(459,192,122,'#ffde9b',.12);
  clouds(16,'#d6d8c6',305);rect(0,420,1200,301,grad(['#4188a2','#17456d','#142340']));
  for(let i=0;i<120;i++){
    const t=rand();
    rect(459+rand(-66,66)*(t+.6)-27,425+256*t,rand(13,101),rand(1,4),'#ffdc95',v(.68-t*.55),3)
  }
  ripples(425,720,'#9ac7cd','#101c3b',466);
  draw('M0 411L56 403L123 407L173 391L243 405L339 421H0Z','#223662');
  draw('M740 243L1220 72V274L740 258Z M732 243L-2 304V371L732 253Z','#fff0c7',.26);
  ridge([[580,542],[639,477],[704,442],[706,420],[759,395],[808,410],[915,395],[1061,460],[1201,411]],'#19244a',4,16);
  draw('M657 424L691 238H747L786 423Z','#ffdfac');
  draw('M747 238L786 423H745L721 238Z','#d57763');
  draw('M674 327H767L774 362H667Z M689 258H751L759 290H681Z','#c54842');
  rect(684,189,69,54,'#171c3c');rect(689,194,57,42,'#ffb154');
  rect(671,238,95,14,'#17203e');line('M684 194L718 164L753 194H684Z','#151c41',10);
  draw('M677 192L718 161L759 192Z','#192040');line('M718 165V137','#152141',4);
  circ(718,215,42,'#ffcc7c',.27);circ(718,215,19,'#fff4b7');
  rect(700,378,20,39,'#171c3d',1,7);rect(707,299,10,19,'#142044');
  rect(781,345,104,65,'#db7d5e');draw('M762 348L805 306L876 310L904 348Z','#162344');rect(815,367,31,26,'#ffc46e');
  ridge([[462,740],[670,636],[787,556],[947,512],[1086,470],[1220,388]],'#0f1834',5,13);
  ridge([[-15,524],[150,566],[250,681],[410,718]],'#111b37',5,13);
  for(let i=0;i<3;i++)bird(285+i*45,323-i*22,.36+i*.11,'#172345');
  for(let i=0;i<8;i++)line(`M${v(rand(600,714))} ${v(rand(510,556))}q34 -17 72 0 t91 0`,'#a2c7c8',rand(.6,3.4),.71)
}
function city(){
  rect(0,0,1200,720,grad(['#c17c99','#f7a179','#ffdc87']));
  circ(670,315,169,'#ffe3a4');clouds(23,'#fdd7ab',318);
  for(let k=0;k<3;k++){
    const c=['#ba726f','#844963','#44334e'][k];
    for(let x=-61;x<1200;){
      const w=rand(36,109),y=rand(197,381)+k*73-Math.abs(x-690)*.12;
      rect(x,y,w,720-y,c);
      if(rand()<.7)rect(x+14,y-rand(13,36),w*.4,42,c);
      if(rand()<.24)line(`M${x+24} ${y}v-74`,c,4);
      for(let i=x+9;i<x+w-11;i+=16)for(let j=y+9;j<598;j+=26)if(rand()<.39)rect(i,j,7,12,'#ffca79',.71);
      x+=w+rand(-4,8)
    }
  }
  draw('M780 484L836 274L843 186L855 276L912 484Z','#68384c');rect(817,274,59,17,'#e69e70');rect(813,330,70,12,'#ef975e');
  line('M844 214V112','#68384c',6);
  rect(0,628,1200,92,'#251e36');
  for(let i=0;i<4;i++)group('transform="translate('+(i*314-127)+' 0)"',()=>{
    rect(0,485,303,134,'#fbb76f',1,12);rect(0,506,303,68,'#d35840');rect(0,584,303,9,'#bb422b');
    for(let j=0;j<6;j++){
      rect(12+48*j,516,36,45,'#34223f',1,4);
      rect(16+48*j,520,28,27,j%3===0?'#ffb456':'#f6d298',1,2)
    }
    rect(0,472,301,16,'#36273e',1,8);
    for(const offset of [40,72,228,260])circ(offset,620,13,'#19162b')
  });
  for(const x of [95,351,982,1196]){
    rect(x,142,15,560,'#281d34');rect(x-66,205,147,11,'#2d2039');rect(x-42,225,112,8,'#211732');
    for(const t of [-58,-26,36,66])rect(x+t,183,9,23,'#20182e')
  }
  for(const y of [181,189,224])line(`M0 ${y+15}L107 ${y} Q244 ${y+74} 358 ${y}Q668 ${y+208} 990 ${y}Q1100 ${y+69} 1210 ${y}`,'#261f36',2.8);
  for(let i=0;i<5;i++)bird(507+rand(-50,160),rand(124,206),rand(.31,.74),'#422a40');
  for(let i=0;i<89;i++)circ(rand(0,1200),rand(663,745),rand(17,57),'#161427')
}
function orbit(){
  rect(0,0,1200,720,grad(['#134d46','#247363','#86bc9c']));
  for(const [r,c] of [[316,'#70b897'],[267,'#8bc6a7'],[219,'#ffdfa4'],[183,'#f4ad68']])circ(609,408,r,c);
  draw('M0 299Q224 205 456 426T850 407Q1115 151 1223 275V746H0Z','#105547');
  draw('M0 601Q264 239 634 444T1211 334V759H0Z','#388975');
  draw('M0 436Q300 662 615 508T1223 465V752H0Z','#93b78a');
  draw('M0 423Q209 366 576 605Q782 697 1223 364V768H0Z','#f6d397');
  draw('M0 544Q357 420 605 644Q1066 541 1220 390V771H0Z','#cf694c');
  draw('M0 566Q279 491 641 679T1218 507V755H0Z','#154338');
  for(let i=0;i<13;i++)line(`M0 ${577+i*13}Q279 ${502+i*13} 641 ${690+i*13}T1218 ${518+i*13}`,'#5eab83',2,.61);
  for(let i=0;i<6;i++)line(`M0 ${357-i*18}Q224 ${218-i*18} 456 ${442-i*18} T850 ${420-i*18} Q1115 ${181-i*18} 1223 ${275-i*18}`,'#ffebbe',2,.69);
  tr(604,325,1.7,()=>{line('M-64 -15v30 M-36 -42v84 M-8 -70v140 M20 -38v76 M48 -16v32 M76 0h.5','#123b34',15)});
  circ(925,146,27,'#ffcb8e');circ(264,232,9,'#ffde91');circ(819,99,8,'#fbe6a4');
}
function snow(){
  rect(0,0,1200,720,grad(['#4476a3','#9ed1dd','#faecd9']));
  circ(791,151,86,'#fff1c8');clouds(21,'#e2f2e8',256);
  ridge([[0,367],[236,194],[442,375],[769,273],[904,339],[1080,236],[1200,317]],'#7494ae',6,19);
  ridge([[-13,488],[218,317],[323,341],[541,139],[623,244],[668,233],[898,435],[1208,237]],'#f8ecd9',6,14);
  draw('M34 472L219 317L133 459L321 341L269 435L434 310L542 140L496 313L535 278L404 442L565 360L632 248L607 353L670 231L738 394L612 499L0 634Z','#527897');
  draw('M550 144L646 328L585 290L612 389L489 457L591 346Z M714 467L866 380L802 466L1096 337L911 517Z','#9aafbf');
  ridge([[-18,421],[136,459],[275,509],[432,523],[696,493],[828,423],[1010,385],[1210,332]],'#295472',6,10,26);
  ridge([[-12,417],[128,510],[411,638],[630,602],[877,498],[1180,448],[1240,422]],'#e6edf0',5,6);
  ridge([[-8,550],[225,616],[446,726],[650,751],[971,639],[1211,569]],'#8ab2c3',6,9);
  for(let i=0;i<35;i++){
    const x=rand(0,1200);
    if(x<457||x>836)pine(x,724-rand(0,42),rand(50,258)*Math.abs(x-640)/523,'#153c59')
  }
  line('M-12 358L1212 14 M-12 369L1212 25','#193945',4);
  for(const [x,y,s] of [[709,161,1.1],[296,274,.57]])tr(x,y,s,()=>{
    line('M-19 7L26 -5M0 4 V72','#182e40',9);rect(-77,73,157,137,'#e35439',1,22);
    rect(-71,90,146,71,'#233846',1,7);rect(-61,98,50,54,'#78a5ba',1,6);rect(-3,98,69,54,'#98c5c9',1,6);
    line('M-48 105l-9 28M11 106l-10 32M36 106l-12 39','#e1f1e8',6,.8);rect(-73,65,149,12,'#1b3645',1,6);
    line('M-58 182H61','#ffe1b7',6)
  });
}
async function exportCover(name,fn,index) {
  seed=304534+index*81923;svg='';uid=0;fn();
  const source=Buffer.from(`<svg xmlns="http://www.w3.org/2000/svg" width="1200" height="720" viewBox="0 0 1200 720">${svg}</svg>`);
  const buf=await sharp(source).removeAlpha().raw().toBuffer();
  // Fine paper grain, identical on each run.
  for(let i=0;i<buf.length;i+=3) {
    const n=rand(-5,5)+rand(-5,5);
    for(let j=0;j<3;j++)buf[i+j]=Math.max(0,Math.min(255,Math.round(buf[i+j]+n)));
  }
  const output=await sharp(buf,{raw:{width:1200,height:720,channels:3}}).webp({quality:87,effort:5}).toFile(path.join(dir,name+'.webp'));
  console.log(name,output.size);
}
(async()=>{let i=0;for(const fn of [valley,reading,tide,city,orbit,snow])await exportCover(fn.name,fn,i++)})().catch(e=>{console.error(e);process.exitCode=1});
