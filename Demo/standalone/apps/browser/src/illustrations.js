/* Original paper-cut landscapes for the six offline articles.
 * Drawn during development, cached as WebP plates for fast local startup. */
function illustrate(canvas, name) {
  const W=1000,H=500;
  const c=canvas.getContext("2d",{alpha:false});
  const scale=canvas.width/W;
  c.setTransform(scale,0,0,scale,0,0);
  let state=Array.from(name).reduce((s,t)=>s*37+t.charCodeAt(0),621)>>>0;
  const r=()=>((state=(1664525*state+1013904223)>>>0)/4294967296);
  const ran=(a,b)=>a+(b-a)*r(), pick=a=>a[Math.floor(r()*a.length)];
  const PI=Math.PI;
  function rect(fill,x,y,w,h){c.fillStyle=fill;c.fillRect(x,y,w,h)}
  function grad(top,bot,start=0,end=H){
    const g=c.createLinearGradient(0,start,0,end);
    g.addColorStop(0,top);g.addColorStop(1,bot);return g
  }
  function oval(f,x,y,rx,ry,ang=0){
    c.beginPath();c.ellipse(x,y,rx,ry,ang,0,2*PI);c.fillStyle=f;c.fill()
  }
  function poly(f,pts){
    c.beginPath(); c.moveTo(...pts[0]); for(let i=1;i<pts.length;i++)c.lineTo(...pts[i]);
    c.closePath();c.fillStyle=f;c.fill()
  }
  function line(f,w,pts){
    c.beginPath();c.moveTo(...pts[0]);for(let i=1;i<pts.length;i++)c.lineTo(...pts[i]);
    c.lineCap="round";c.lineJoin="round";c.strokeStyle=f;c.lineWidth=w;c.stroke();
  }
  function path(f,d){c.fillStyle=f;c.fill(new Path2D(d))}
  function sky(t,b,x,y,size,sun){
    rect(grad(t,b,0,284),0,0,W,H);
    oval(sun,x,y,size,size);
    for(let i=0;i<22;i++){
      const px=ran(-100,W+20), py=ran(10,205), len=ran(30,240);
      const d=ran(-3,3);
      for(let j=0;j<12;j++){
        const X=px+ran(-.3,.36)*len;
        oval("rgba(255,250,219,.115)",X,py+ran(-2,2)+(X-px)*d/len,ran(9,.41*len),ran(.5,2.1),.004)
      }
    }
  }
  function bird(x,y,s,ink="#293f37",a=0){
    c.save();c.translate(x,y);c.scale(s,s);c.rotate(a);
    path(ink,"M-13 -5 Q-6 -6 0 -.5 Q7 -8 14 -6 Q5 -4 0 2 Q-5 -3 -13 -5");
    c.restore()
  }
  function rag(pts,t=1){
    const a=[pts[0]];
    for(let i=1;i<pts.length;i++){
      const [x0,y0]=pts[i-1],[x1,y1]=pts[i];
      const n=Math.max(2,Math.abs(Math.round((x1-x0)/2.5)));
      let h=0;for(let j=1;j<n;j++){
        const u=j/n;h=h*.77+ran(-1.6,1.6)*t;
        a.push([x0+(x1-x0)*u,y0+(y1-y0)*u+h*Math.sin(u*PI)])
      }
      a.push(pts[i])
    }
    return a
  }
  function pine(x,y,h,f,mirror=false){
    const w=h*ran(.105,.18);
    c.save(); c.translate(x,y); if(mirror)c.scale(1,-1); c.rotate(ran(-.038,.038));
    poly(f,[[-h*.018,0],[0,-h],[h*.018,0]]);
    if(h<=32){
      poly(f,[[0,-h],[-w*.52,-h*.6],[-w*.23,-h*.62],[-w*.88,-h*.34],[-w*.51,-h*.37],[-w,-h*.12],[0,-h*.18],[w,-h*.11],[w*.48,-h*.38],[w*.85,-h*.32],[w*.2,-h*.64],[w*.55,-h*.58]]);
    }else{
      for(let q=0;q<2;q++){
        const sign=q?1:-1;
        for(let u=.055;u<.865;u+=ran(.021,.057)){
          const b=ran(.67,1.16)*w*(u*.82+.17)*sign,v=h*(u-1),end=v+Math.abs(b)*ran(.42,1.16);
          const p=[[0,v],[.4*b,v+(end-v)*.43],[.8*b,end],[1.11*b,end-ran(.01,.043)*h],[b,end+.016*h]];
          for(let k=1;k>=0;k-=.12)p.push([k*b,v+(end-v)*k+ran(.022,.068)*h]);
          poly(f,p)
        }
      }
    }
    c.restore()
  }
  function ridge(pts,f,base=H,roughness=1,trees=0,reflection=null){
    const a=rag(pts,roughness);
    poly(f,[...a,[a.at(-1)[0],base],[a[0][0],base]]);
    if(reflection)poly(reflection,[...a.map(([x,y])=>[x,base+(base-y)*.68]),[a.at(-1)[0],base],[a[0][0],base]]);
    if(trees) for(const [x,y] of a)if(r()<.72){
      const h=ran(.21,1)*trees;
      pine(x,y+2,h,f); if(reflection)pine(x,base+(base-y)*.68-1,h*.62,reflection,true)
    }
    return a
  }
  function ripples(start,f,xSun,brightness){
    for(let i=0;i<800;i++){
      const y=ran(start,H), x=ran(-20,W+5);
      const length=ran(1,36)*(.5+(y-start)/180);
      rect(f,x,y,length,ran(.25,1.18));
    }
    if(xSun>0) for(let i=0;i<200;i++){
      const y=ran(start,H), x=xSun+(r()+r()-1)*(26+(y-start)*.86);
      rect(brightness,x-ran(1,22),y,ran(2,29),ran(.65,1.8))
    }
  }
  function grass(x,y,h,color,n){
    for(let i=0;i<n;i++){
      const dx=ran(-.6,.6)*h,u=ran(.37,1.2)*h;
      const px=x+ran(-.28,.28)*h;
      poly(color,[[px,y],[px+dx*.35,y-u*.66],[px+dx,y-u],[px+dx*.38+2,y-u*.66],[px+2,y]])
    }
  }
  function birch(x,y,h,palette){
    const base=palette[0];
    line(base,h*.038,[[x,y],[x-3,y-h*.39],[x+2,y-h*.8]]);
    for(let i=0;i<7;i++){
      const a=(i%2?.25:-.25)*ran(.41,1.13)*h;
      const yy=y-h*ran(.58,.82);
      line(base,h*.018,[[x,y-h*.4],[x+a*.78,yy+11],[x+a,yy]]);
    }
    const spots=[];
    for(let i=0;i<40;i++){
      const a=ran(0,2*PI),d=ran(.1,1),s=ran(.04,.145)*h;
      spots.push([x+Math.cos(a)*h*.25*d,y-h*.75+Math.sin(a)*h*.218*d,s])
    }
    spots.sort((a,b)=>b[1]-a[1]);
    for(const [X,Y,S] of spots){
      const t=Math.min(palette.length-1,1+Math.floor(Math.max(0,((y-Y)/h-.54)*6+ran(-.6,.28))));
      oval(palette[t],X,Y,S,S*.78);
      for(let j=0;j<19;j++){
        const a=ran(0,PI*2);
        oval(palette[t],X+Math.cos(a)*S,Y+Math.sin(a)*S*.78,.18*S,.19*S)
      }
    }
  }
  function hiker(x,y,s=1){
    c.save(); c.translate(x,y); c.scale(s,s);
    const black="#163731", dark="#853921",orange="#fa692d";
    line(black,1.8,[[17,-40],[29,2]]);
    line(black,7,[[-4,-31],[5,-20],[11,-5]]);
    line("#233e3b",8,[[-2,-32],[-5,-17],[-11,-3]]);
    line(black,5,[[-13,-3],[-5,-2]]);line(black,5,[[10,-5],[17,-4]]);
    poly("#e3b27a",[[0,-62],[7,-60],[8,-56],[10,-54],[7,-53],[6,-50],[1,-49]]);
    oval(black,1,-60,6.2,6.1);
    poly("#cc4521",[[-7,-60],[-5,-66],[2,-68],[7,-65],[8,-62],[13,-60]]);
    poly(orange,[[-8,-52],[1,-55],[8,-50],[8,-46],[5,-28],[-12,-28]]);
    poly("#c63e19",[[-10,-53],[1,-49],[0,-29],[-13,-28]]);
    line(orange,6,[[4,-49],[10,-38],[17,-40]]);oval("#f5be80",18,-40,2.2,2.4);
    line(dark,2,[[-9,-52],[-2,-53],[2,-46],[-5,-38]]);
    poly("#7e3322",[[-16,-54],[-11,-57],[-4,-55],[-3,-28],[-16,-30],[-18,-35]]);
    rect("#e09b50",-19,-49,14,2);rect("#ce6435",-16,-39,11,7);
    c.restore()
  }
  function lake(){
    sky("#bcd0c1","#ffdfac",644,106,56,"#ffedb6");
    const far=rag([[0,193],[94,168],[165,181],[269,120],[303,122],[417,47],[449,75],[468,67],[540,121],[589,146],[658,165],[731,118],[767,141],[802,109],[923,174],[1000,113]],2);
    poly(grad("#83a49a","#d0ceb0",45,233),[...far,[1000,290],[0,290]]);
    poly("#e9dfc0",[[300,122],...far.filter(p=>p[0]>304&&p[0]<526),[478,100],[474,109],[442,87],[440,98],[412,62],[404,91],[394,86],[378,108],[371,102],[347,128],[349,106]]);
    poly("#74998b",[[420,58],[478,116],[470,111],[540,177],[507,173],[447,220],[378,216],[404,166],[384,182],[402,131],[394,135],[412,86]]);
    poly("#a7b8a4",[[410,77],[370,145],[351,148],[318,178],[331,150],[384,104]]);
    ridge([[0,108],[64,101],[154,163],[252,154],[343,214],[435,205],[529,162],[612,186],[692,193],[780,138],[890,131],[1000,133]],grad("#578d80","#b7c6a9",100,256),272,2,4);
    ridge([[0,130],[80,171],[166,165],[235,188],[288,222],[392,226],[468,253],[537,233],[562,211],[623,206],[673,195],[709,175],[758,162],[823,141],[1000,98]],grad("#2a7468","#86ab93",145,260),281,1.25,11);
    rect(grad("#9bc8aa","#339889",265,482),0,263,W,250);
    ridge([[0,126],[67,163],[118,177],[151,198],[208,203],[274,230],[311,238],[334,254],[426,264],[474,270]],"#3d8274",270,.7,11,"#76afa0");
    ridge([[554,277],[624,257],[687,242],[742,216],[799,204],[876,159],[1000,129]],"#307061",277,1.1,14,"#6aa699");
    ridge([[0,139],[120,181],[211,244],[293,263],[318,277],[383,286]],"#265c50",286,.65,23,"#4a9888");
    ridge([[696,304],[731,288],[800,261],[826,229],[885,192],[1000,174]],"#144d44",304,.94,32,"#368372");
    [349,579,704].forEach((x,i)=>rect("#e3daaa",x,284+7*i,55,1.1));
    ripples(266,"rgba(255,247,201,.17)",642,"rgba(255,238,170,.64)");
    for(let i=0;i<21;i++){
      const x=ran(344,970),y=ran(345,480);
      rect("rgba(0,69,58,.18)",x,y,ran(10,52),1.8)
    }
    for(const [x,y,s,a] of [[547,103,.7,.3],[586,90,.48,-.14],[572,117,.41,-.12],[713,86,.35,.2]])bird(x,y,s,"#375649",a);
    /* The front of the trail runs across the water with varied rock strata. */
    ridge([[0,280],[120,318],[171,340],[222,357],[286,363],[334,390],[381,401],[410,430],[485,442],[508,468],[608,485],[620,500]],"#123f38",500,1.25);
    poly("#968257",[[108,356],[188,360],[229,361],[254,368],[284,372],[315,390],[349,392],[394,412],[352,420],[260,415],[281,410],[203,388],[119,370]]);
    poly("#eac47b",[[128,365],[212,360],[227,364],[267,365],[312,392],[345,392],[370,403],[327,407],[302,400],[260,400],[248,389],[181,374]]);
    poly("#ca9856",[[316,412],[384,414],[432,434],[408,439],[391,434],[353,440],[334,433]]);
    for(const [x,y,h] of [[149,354,137],[124,342,183],[70,386,228],[183,379,131],[208,372,86],[171,371,206],[112,364,261]])pine(x,y,h,"#1c5646");
    for(const [x,y,h] of [[63,411,377],[124,399,209],[34,427,265],[11,322,347],[156,410,108],[211,419,60]])pine(x,y,h,"#0a3935");
    hiker(316,398,1.13);
    for(let i=0;i<36;i++){
      const x=ran(0,488),y=350+x*.23+ran(0,39),h=ran(8,41);
      grass(x,y,h,pick(["#0b3833","#275847","#a3ad59","#548755"]),9)
    }
    ridge([[580,501],[780,470],[855,422],[896,391],[1000,368]],"#073d36",509,.86,11);
    for(const [x,y,h] of [[786,473,94],[851,454,154],[902,446,238],[969,463,398],[1001,493,288]])pine(x,y,h,"#0c443d");
    for(const [x,y,h] of [[839,498,121],[874,516,187],[942,507,314],[982,504,421],[1055,503,542]])pine(x,y,h,"#07332f");
    for(let i=0;i<22;i++)grass(ran(725,1000),ran(470,531),ran(10,50),pick(["#184f3e","#4e7b47","#a5a850"]),10);
  }
  function reeds(){
    sky("#da947d","#ffe1aa",405,192,86,"#fff1bf");
    ridge([[0,202],[180,181],[228,197],[340,221],[416,218],[570,224],[770,135],[900,154],[1000,139]],"#d49676",280,1.7,6);
    rect(grad("#ffda98","#e7835d",243,H),0,243,W,260);
    ridge([[0,205],[210,228],[276,241],[330,248],[485,259]],"#9d6352",259,1,14,"#d39973");
    ridge([[525,253],[651,215],[748,219],[895,172],[1000,145]],"#af715e",253,.8,10,"#dd9a6c");
    ripples(262,"rgba(112,48,32,.19)",404,"rgba(255,241,187,.73)");
    for(const [x,y,s,a] of [[228,195,.7,.28],[269,163,1.4,-.15],[320,143,1,.21],[377,96,2,-.22],[473,86,1.2,.14],[526,131,1.6,.2],[632,137,1.1,-.23],[598,108,.7,-.22],[699,145,1,.19],[810,160,.7,.21]])bird(x,y,s,"#603c36",a);
    for(const [x,y,s] of [[604,235,1],[695,169,.72],[766,202,.53]]){
      c.save();c.translate(x,y);c.scale(s,s);
      path("#543934","M-69 -21 Q-48 -28 -30 -20 L-4 -5 Q20 -32 62 -30 Q34 -24 18 -7 L44 -12 L56 -8 L38 -7 Q10 2 -6 1 L-44 5 L-19 -3 Q-50 -21 -69 -21");c.restore()
    }
    for(let i=0;i<175;i++){
      const x=ran(-12,W+10),h=Math.pow(Math.abs(x-520)/510,2)*ran(60,290)+ran(6,63);
      const d=ran(-.5,.3)*h;
      const col=pick(["#55362c","#7b4531","#995431","#be6b43","#5c3428"]);
      line(col,1.9,[[x,515],[x+d*.4,500-h*.69],[x+d,500-h]]);
      oval(col,x+d,500-h,ran(2,4),ran(8,24),d/h);
      grass(x,520,h*.63,col,4)
    }
  }
  function coast(){
    sky("#70b2c6","#fbe8bf",237,103,58,"#fff4c7");
    ridge([[0,237],[105,214],[215,232],[313,200],[464,229],[545,230],[710,162],[1000,225]],"#81adb2",274,1.4);
    rect(grad("#56a7b2","#226f80",257,H),0,257,W,260);
    ripples(258,"rgba(19,87,100,.31)",239,"rgba(242,245,205,.54)");
    for(let i=0;i<35;i++)rect("#b0d5c8",ran(0,670),ran(317,492),ran(20,95),1.4);
    ridge([[460,446],[512,417],[590,365],[608,274],[664,255],[700,244],[735,255],[835,243],[911,266],[1000,277]],"#404c48",490,2.5);
    poly("#925e41",[[485,445],[594,362],[623,279],[668,263],[661,349],[606,389],[571,404],[552,431]]);
    poly("#b5764c",[[677,347],[677,282],[775,251],[750,300],[725,317],[728,372]]);
    ridge([[577,306],[618,264],[668,242],[708,239],[771,244],[813,227],[911,240],[1000,266]],"#558052",310,.65,4);
    poly("#f7ebc9",[[689,250],[700,115],[733,115],[744,250]]);
    poly("#c5beaa",[[719,117],[733,117],[744,250],[722,250]]);
    poly("#df5532",[[697,154],[736,154],[739,185],[694,185]]);
    rect("#324e4a",707,208,9,17);rect("#314845",695,85,43,36);rect("#f6c872",700,91,31,19);
    rect("#334740",714,86,4,27);rect("#303f3c",686,113,61,6);
    poly("#bd482d",[[690,87],[716,65],[742,87]]);rect("#3b4e45",715,54,2,18);
    rect("#ffe5be",777,200,90,47);poly("#d8643e",[[769,201],[790,178],[849,178],[874,201]]);
    rect("#506765",804,216,14,31);rect("#506765",842,216,12,14);
    poly("#fef4d6",[[313,354],[358,273],[356,354]]);poly("#ffeacf",[[362,296],[385,353],[362,353]]);
    poly("#7c432f",[[311,358],[394,358],[386,366],[322,365]]);
    for(let i=0;i<7;i++)bird(ran(100,550),ran(77,204),ran(.5,1.4),"#275465",ran(-.35,.35));
    ridge([[0,389],[159,446],[300,504],[456,512],[759,399],[883,389],[1000,280]],"#2a4a3c",530,2);
    for(let j=0;j<87;j++){
      const x=ran(0,1000),y=515-(x>400?x-400:400-x)*.29+ran(0,70);
      grass(x,y,ran(8,69),pick(["#876d38","#a1974b","#65783e","#184639"]),9)
    }
  }
  function cabin(){
    sky("#a7c4c4","#fce0a6",233,103,43,"#fff2c7");
    ridge([[0,138],[126,176],[220,145],[344,192],[623,53],[662,67],[723,42],[794,103],[860,89],[1000,175]],"#879d94",299,2.9);
    ridge([[0,171],[113,141],[200,185],[320,187],[388,224],[445,199],[580,196],[762,142],[905,118],[1000,189]],"#698575",306,1.3,21);
    ridge([[0,207],[73,186],[204,235],[360,265],[522,275],[698,208],[839,221],[1000,167]],"#3b644d",387,.6,27);
    rect(grad("#ddbd68","#c47d36",286,H),0,286,W,216);
    ridge([[0,265],[110,279],[224,271],[335,285],[458,264],[655,269],[812,253],[996,264]],"#88a15b",326,1.3);
    for(let i=0;i<72;i++)rect(pick(["#ecca72","#bbb962","#dd9541"]),ran(0,1000),ran(322,498),ran(12,72),1.9);
    const gold=["#4b4633","#a04926","#d4752f","#df943e","#f1b94f"];
    for(const [x,y,h] of [[110,321,146],[246,312,105],[777,339,180],[960,327,235],[360,299,87]])birch(x,y,h,gold);
    for(const [x,y,h] of [[11,375,303],[52,376,194],[301,314,118],[735,328,130],[804,353,208],[870,347,133]])pine(x,y,h,"#264b39");
    poly("#f7e6b3",[[407,331],[407,264],[464,208],[519,265],[519,332]]);
    rect("#cca270",518,265,147,66);
    rect("#97492d",588,207,23,46);
    poly("#923a24",[[394,266],[463,197],[607,197],[679,267],[518,267],[464,218],[413,266]]);
    rect("#463a33",447,282,25,49);rect("#5a4330",543,282,22,22);rect("#4b4136",600,282,22,22);
    path("#fae1a0","M449 329 Q345 365 498 395 T257 526 L544 506 Q667 432 515 392 T470 329Z");
    for(let i=0;i<41;i++){
      const x=ran(-14,1005);
      if(x>310&&x<600)continue;
      grass(x,ran(455,520),ran(24,105),pick(["#b35320","#da913e","#6e642d","#a77a24"]),16)
    }
    for(let i=0;i<5;i++)bird(ran(220,462),ran(80,140),ran(.4,1.1),"#553421")
  }
  function city(){
    sky("#afcfc8","#f7e8bd",779,108,50,"#fff3bf");
    for(let x=0;x<1000;x+=ran(43,79)){
      const w=ran(40,117),y=ran(88,217);
      rect(pick(["#ceb99b","#99b4a6","#adbfaf"]),x,y,w,229);
      for(let j=0;j<4;j++)rect("#e2d6b8",x+8,y+12+j*29,w-18,6)
    }
    rect("#d7bd8b",0,300,W,209);
    for(let x=0;x<1005;x+=147){
      const y=ran(193,240);
      const f=pick(["#fae3bc","#d08d5c","#deb588","#f7d9a5"]);
      rect(f,x,y,146,350-y);
      rect("#996341",x-5,y-8,155,11);rect("#b47749",x-5,y+5,155,4);
      for(let j=0;j<3;j++){
        rect("#5c6653",x+14+j*44,y+19,26,33);
        rect(f,x+25+j*44,y+20,3,34);
        rect("#475a50",x+14+j*42,308,27,43)
      }
    }
    const green=["#51442b","#325d3e","#5f8747","#8da34a","#c6bf54"];
    for(let i=0;i<8;i++)birch(i*145,358,ran(130,235),green);
    rect("#f8d795",0,368,W,16);rect("#725b38",0,384,W,5);
    birch(362,417,353,green);
    birch(212,416,289,green);
    birch(836,410,298,green);
    for(let i=0;i<28;i++)oval("#b0aa64",ran(0,1000),ran(400,467),ran(22,154),ran(3,10),.04);
    for(let j=0;j<300;j++)oval(pick(["#c57d33","#f2d692","#b98835"]),ran(0,1000),ran(391,500),ran(2,6),ran(.9,2.9),r());
    for(let x of [529,626]){
      c.strokeStyle="#193b32";c.lineWidth=4;c.beginPath();c.arc(x,392,33,0,PI*2);c.stroke()
    }
    line("#bf5523",5,[[529,392],[557,357],[606,357],[572,393],[529,392],[557,357],[572,393],[552,342]]);
    line("#243e2f",5,[[627,392],[602,334],[617,333]]);line("#2a3b2b",7,[[541,342],[561,342]]);
    for(let i=0;i<76;i++)grass(ran(0,1000),ran(497,532),ran(20,57),pick(["#70853e","#5d803e","#243e2e"]),7)
  }
  function woods(){
    rect(grad("#83a478","#1e5344"),0,0,W,H);
    for(let i=0;i<220;i++)oval("rgba(253,243,174,.1)",ran(0,1000),ran(-4,354),ran(11,56),ran(11,52));
    for(let i=0;i<24;i++){
      const x=ran(-44,1000),y=ran(183,331),w=ran(8,66);
      poly(pick(["#60845c","#56795a","#446e52","#618455"]),[[x,0],[x+w,0],[x+w*1.5,y],[x-1,y]])
    }
    for(let i=0;i<7;i++){
      const x=ran(-100,790);
      poly("rgba(255,244,183,.09)",[[x,0],[x+ran(19,95),0],[x+414,411],[x+287,411]])
    }
    ridge([[0,261],[113,296],[330,326],[419,363],[598,356],[745,300],[920,297],[1000,264]],"#184338",500,2.6,31);
    for(let i=0;i<80;i++)grass(ran(0,1000),ran(304,401),ran(35,95),pick(["#6d8b48","#34664d","#25513e","#3d7650"]),7);
    for(const [x,y,s] of [[385,387,.67],[658,373,.57],[530,374,1],[640,420,.4]]){
      c.save();c.translate(x,y);c.scale(s,s);
      path("#f7e9b9","M-14 -158 Q-5 -53 -33 -10 L-4 1 L22 -6 Q-3 -67 13 -160Z");
      oval("#dbb47f",0,-158,113,18);
      path("#d75a26","M-118 -159 Q-104 -249 -12 -258 Q84 -263 118 -159 Q-9 -141 -118 -159");
      path("#f6b672","M-101 -188 Q-75 -246 -23 -238 Q-74 -223 -101 -188");
      for(let i=0;i<17;i++){
        const a=ran(-76,76),b=ran(-232,-163);
        if(Math.abs(a)<66||b>-202)oval("#f9d9a1",a,b,ran(1.8,6.6),ran(1.7,3.2))
      }
      c.restore()
    }
    for(let j=0;j<160;j++){
      const x=ran(0,1000),y=ran(382,521)+Math.max(0,145-Math.abs(x-515))*.3;
      grass(x,y,ran(12,72),pick(["#144437","#356244","#2b5b3a","#587937","#a3b35b"]),10)
    }
    for(let i=0;i<48;i++){
      const x=ran(80,910),y=ran(50,350),size=ran(.6,2.9);
      oval("#fff8c4",x,y,size,size)
    }
  }
  ({lake,reeds,coast,cabin,city,woods})[name]();
  const frame=c.getImageData(0,0,canvas.width,canvas.height);
  const d=frame.data;
  for(let i=0;i<d.length;i+=4){
    const k=(r()+r()+r()-1.5)*10;
    d[i]+=k;d[i+1]+=k;d[i+2]+=k
  }
  c.putImageData(frame,0,0)
}
