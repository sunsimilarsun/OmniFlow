const esc=s=>String(s??'').replace(/[&<>"']/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));
const action=(id,val='')=>'data-action="'+id+'" data-value="'+esc(val)+'"';
const tag=(id,label,symbol,value='',opts='')=>'<button type="button" class="tool" '+action(id,value)+' aria-label="'+esc(label)+'" title="'+esc(label)+'" '+opts+'>'+icon(symbol)+'</button>';
const btn=(id,label,cls='',symbol='',value='',extra='')=>'<button type="button" class="button '+cls+'" '+action(id,value)+' '+extra+'>'+(symbol?icon(symbol,18):'')+esc(label)+'</button>';
const picture=(id,cls='',alt='')=>'<img width="1750" height="875" class="'+cls+'" data-picture="'+id+'" alt="'+esc(alt)+'">';
const visualCount=n=>'<span class="counter" aria-hidden="true">'+n+'</span>';
function setPictures(scope){
  scope.querySelectorAll('img[data-picture]').forEach(el=>{el.src=plates[el.dataset.picture]})
}
function markedButton(){
  if(!activeArticle())return '';
  return '<button type="button" class="tool save" '+action('bookmark')+'></button>'
}
function syncMarks(){
  const saved=state.marks.includes(step().id),label=saved?'移除书签':'添加书签';
  document.querySelectorAll('button.save').forEach(el=>{
    el.setAttribute('aria-label',label);el.title=label;
    el.setAttribute('aria-pressed',String(saved));
    el.innerHTML=icon('star',21,saved)
  })
}
const reader=()=>!!step().reader;
const minute=a=>Math.max(1,Math.ceil(a.body.flat().join('').length/230))+' 分钟';
let toastTimer,scrollTimer,focusBefore,sheetName='',sheetTrail='',transferBusy=false;
function clearToast(){clearTimeout(toastTimer);$('toast').hidden=true;$('toast').innerHTML=''}
function toast(message,label='',id=''){
  clearToast();const el=$('toast');el.hidden=false;
  el.innerHTML='<span>'+esc(message)+'</span>'+(id?btn(id,label,'toast-link'):'');
  toastTimer=setTimeout(clearToast,label?4300:2600)
}
function announce(text){$('live').textContent=text}
function tellLimit(){
  const msg='最多打开 '+LIMIT.tabs+' 个标签页，请先关闭一个。';
  if($('sheet').open){const t=$('panel-alert');if(t){t.textContent=msg;t.hidden=false}}
  else toast(msg,'管理标签','tabs')
}
function toolbar(){
  const s=step(),a=activeArticle(),reading=reader(),t=tab();
  const previous=t.at===0?'disabled':'',next=t.at===t.route.length-1?'disabled':'';
  const marks=markedButton();
  const tabs=state.tabs.map((x,i)=>{
    const z=step(x),label=titleOf(z),active=state.active===i;
    return '<div class="tab '+(active?'current':'')+'" data-tab="'+i+'"><button '+action('select-tab',i)+' title="'+esc(label)+'" aria-label="切换到'+esc(label)+'" '+(active?'aria-current="page"':'')+'>'+(article(z.id)?mountain():icon(z.id==='search'?'search':'house',16))+'<span>'+esc(label)+'</span></button>'+tag('close-tab','关闭标签「'+label+'」','close',i)+'</div>'
  }).join('');
  const info='<button class="local" '+action('info')+' aria-label="离线示例说明"><i></i>离线示例</button>';
  const top='<div class="top"><button class="brand" '+action('home')+' aria-label="Browser 起始页">'+logo+'<span>Browser</span></button>'+
    '<div class="wide tab-strip" aria-label="标签页">'+tabs+'</div>'+
    '<div class="wide add">'+tag('new-tab','新建标签页','add')+'</div>'+info+
    '<div class="top-tools"><button class="top-action wide" '+action('marks')+'>'+icon('mark',18)+'书签</button>'+
    '<button class="top-action" '+action('history')+' aria-label="历史记录" title="历史记录">'+icon('history',20)+'<span class="wide">历史</span></button>'+
    '<div class="compact">'+marks+'</div>'+tag('menu','更多选项','more')+'</div></div>';
  const address='<div id="entry" class="address"><div class="location-icon">'+icon(a||s.id==='list'?'globe':'search',19)+'</div>'+
    '<input type="text" id="address" aria-label="搜索或输入示例地址" autocomplete="off" autocapitalize="off" autocorrect="off" spellcheck="false" inputmode="search" enterkeyhint="go" placeholder="搜索或输入示例地址" maxlength="'+LIMIT.term+'" value="'+esc(addressOf(s))+'" aria-expanded="false" aria-controls="suggestions" role="combobox" aria-autocomplete="list" aria-haspopup="listbox">'+
    '<div class="address-end wide">'+marks+'</div><button class="tool address-end compact" '+action('reload')+' aria-label="刷新页面">'+icon('reload',18)+'</button>'+
    '<div class="entry-go" hidden>'+tag('clear-input','清空输入','close')+tag('go','前往','next')+'</div>'+
    '<div id="suggestions" hidden role="listbox" aria-label="本地地址和搜索建议"></div></div>';
  const readButton=a?'<button class="read-button" '+action('reader')+' aria-pressed="'+reading+'" title="'+(reading?'退出阅读模式':'阅读模式')+' (Alt+R)">'+icon(reading?'close':'book',19)+'<span>'+(reading?'退出阅读':'阅读模式')+'</span></button>':'';
  const nav='<div class="wide tools">'+tag('back','返回','back','',previous)+tag('next','前进','next','',next)+tag('reload','刷新页面','reload')+tag('home','起始页','house')+'</div>';
  $('chrome').innerHTML=top+'<div class="bar">'+nav+address+readButton+'</div><div id="progress" aria-hidden="true"></div>';
  const mnav=(act,label,svg,attrs='')=>'<button '+action(act)+' '+attrs+'>'+svg+'<span>'+label+'</span></button>';
  $('foot').innerHTML=mnav('back','返回',icon('left',24),previous)+mnav('next','前进',icon('right',24),next)+
    mnav('home','主页',icon('house',21),s.id==='home'?'aria-current="page"':'')+mnav('marks','书签',icon('mark',21))+
    mnav('tabs','标签',visualCount(state.tabs.length),'aria-label="标签页，共 '+state.tabs.length+' 个"');
  $('foot').hidden=reading;
  const node=document.querySelector('.tab.current');
  if(node)node.parentElement.scrollLeft=node.offsetLeft-(node.parentElement.clientWidth-node.offsetWidth)/2;
  syncMarks();
  bindAddress()
}
function masthead(category=''){
  return '<div class="mast"><button class="mast-logo" '+action('catalogue','全部')+' aria-label="山屿志 · 全部文章">'+mountain()+'<strong>山屿志</strong><span>SHANYU</span></button>'+
    '<nav aria-label="文章分类" class="sections">'+categories.map(c=>'<button '+action('catalogue',c)+' '+(category===c?'aria-current="page"':'')+'>'+(c==='全部'?'全部文章':c)+'</button>').join('')+'</nav>'+
    '<button class="see-all" '+action('catalogue','全部')+'>全部文章 '+icon('next',17)+'</button></div>'
}
function byline(a){
  return '<div class="byline"><span class="stamp">'+a.author.at(0)+'</span><span class="author">'+a.author+'</span><i></i><time datetime="'+a.date.replaceAll('.','-')+'">'+a.date+'</time><i></i><span>'+icon('clock',14)+minute(a)+'</span></div>'
}
function related(a){
  const others=articles.filter(x=>x.id!==a.id).slice(0,3);
  return '<div class="related"><div class="side-heading"><h2>延伸阅读</h2><button class="text-link" '+action('catalogue','全部')+'>全部 '+icon('right',15)+'</button></div>'+
    others.map(x=>'<button class="recommend" '+action('open',x.id)+'>'+picture(x.id)+'<span><strong>'+esc(x.title)+'</strong><small>'+x.section+' · '+minute(x)+'</small></span></button>').join('')+'</div>'
}
function toc(a){
  return '<div class="contents"><div class="side-heading"><h2>文章目录</h2>'+icon('list',18)+'</div><nav aria-label="文章目录">'+a.body.map(([h],i)=>'<button '+action('jump',i)+' '+(i===0?'aria-current="location"':'')+'>'+esc(h||'开篇')+'</button>').join('')+'</nav></div>'
}
function bodyText(a,reading){
  let i=0;
  const sentence=text=>{
    const j=i++;
    return '<span class="sentence" role="button" '+action('sentence',j)+' tabindex="0" aria-pressed="'+(!step().custom&&step().choice===j)+'">'+esc(text)+'</span>'
  };
  return '<div id="prose" class="prose">'+a.body.map(([h,...ps],section)=>
    '<section id="chapter-'+section+'">'+(h?'<h2>'+esc(h)+'</h2>':'')+ps.map((p,k)=>'<p data-paragraph="'+section+'-'+k+'">'+(reading?parts(p).map(sentence).join(''):esc(p))+'</p>').join('')+'</section>').join('')+'</div>'
}
function webArticle(a){
  return '<div class="publication">'+masthead(a.section)+'<div class="article-grid">'+
    '<article class="story"><header class="headline"><button class="eyebrow" '+action('catalogue',a.section)+'>'+a.section+'札记</button><h1>'+a.title+'</h1>'+byline(a)+'</header>'+
    '<figure>'+picture(a.id,'hero',a.alt)+'<figcaption>'+a.caption+'</figcaption></figure>'+bodyText(a,false)+
    '<div class="article-end">'+btn('reader','阅读模式','soft','book')+btn('jump','返回顶部','outline','up',0)+'</div></article>'+
    '<aside class="aside">'+toc(a)+related(a)+'</aside></div></div>'
}
function readView(a){
  return '<div class="read-tools"><div class="reader-row"><button class="type-action" '+action('settings')+' aria-label="阅读排版"><b>Aa</b><span>排版</span></button>'+
    '<span class="percent">已读 <span id="pct">0%</span></span>'+
    '<div class="clip-actions">'+btn('excerpt','模拟发送','plain mock-only','','','title="仅在本页模拟 Notes 接收"')+
    btn('export','导出给 Notes','primary send-action','download')+'</div></div></div>'+
    '<article class="reading"><header class="headline"><div class="source">'+mountain()+' 山屿志<span>·</span>'+a.section+'</div>'+
    '<h1>'+a.title+'</h1>'+byline(a)+'</header>'+
    '<div class="reader-help" id="choice-hint">'+icon('quote',16)+'<span>点按句子或划选正文，再点「导出给 Notes」。</span>'+
    '<button type="button" class="clear-choice" '+action('clear-clip')+' aria-label="清除选区" hidden>清除</button></div>'+
    bodyText(a,true)+'<div class="article-end">'+btn('reader','退出阅读','outline','book')+btn('jump','返回顶部','outline','up',0)+'</div></article>'
}
function listItem(a,kind='open',sub=''){
  return '<button class="article-item" '+action(kind,a.id)+'>'+picture(a.id)+'<span><strong>'+esc(a.title)+'</strong><small>'+esc(sub||a.section+' · '+minute(a)+' · '+url(a.id))+'</small></span></button>'
}
function blankState(symbol,title,subtitle){
  return '<div class="empty">'+icon(symbol,33)+'<h3>'+esc(title)+'</h3><p>'+esc(subtitle)+'</p></div>'
}
function card(a){
  return '<button class="story-card" '+action('open',a.id)+'>'+picture(a.id)+'<small>'+a.section+' · '+minute(a)+'</small><strong>'+a.title+'</strong></button>'
}
function startView(){
  return '<div class="home wrap"><div class="home-brand">'+logo+'<h1>Browser</h1></div>'+
    '<button class="home-search" '+action('focus-address')+'>'+icon('search',20)+'搜索文章或输入示例地址'+icon('diagonal',18)+'</button>'+
    '<div class="shortcuts">'+btn('marks','我的书签','soft','mark')+btn('history','历史记录','soft','history')+btn('receipts','交接记录','soft','notes')+'</div>'+
    '<div class="section-head"><h2>精选文章</h2><button class="text-link" '+action('catalogue','全部')+'>全部文章 '+icon('next',16)+'</button></div>'+
    '<div class="cards">'+articles.slice(0,3).map(card).join('')+'</div>'+
    '<p class="footnote">'+icon('shield',16)+'仅浏览本地示例，不会访问外部网站。</p></div>'
}
function indexView(s){
  const list=articles.filter(a=>s.term==='全部'||a.section===s.term);
  return '<div class="publication">'+masthead(s.term)+'<div class="wrap catalogue"><h1>'+esc(titleOf(s))+'</h1><div class="filters">'+categories.map(c=>btn('catalogue',c,'chip','',''+c,'aria-pressed="'+(s.term===c)+'"')).join('')+'</div><div class="cards">'+list.map(card).join('')+'</div></div>'
}
function searchView(s){
  const results=matches(s.term);
  return '<div class="wrap results"><p class="kicker">本地搜索 · '+results.length+' 篇文章</p><h1>“'+esc(s.term)+'”</h1>'+
    (results.length?results.map(a=>'<div class="result-row">'+listItem(a)+tag('open-new','在新标签页打开「'+a.title+'」','diagonal',a.id)+'</div>').join(''):blankState('search','没有找到匹配的文章','试试「松林」「观鸟」或「海边」。'))+
    '<div class="shortcuts">'+btn('focus-address','重新搜索','soft','search')+btn('catalogue','全部文章','outline','list','全部')+'</div></div>'
}
function applyTheme(){
  document.body.dataset.theme=reader()?state.theme:'web';
  document.body.dataset.font=state.font;
  document.body.style.setProperty('--reading-size',state.size+'px')
}
let chapterJump=null;
function syncScroll(){
  const view=$('view'),max=view.scrollHeight-view.clientHeight;
  const percent=max<=0?100:Math.round(Math.max(0,Math.min(1,view.scrollTop/max))*100);
  $('progress').style.width=activeArticle()?percent+'%':'0%';
  if($('pct'))$('pct').textContent=percent+'%';
  if(!reader()&&activeArticle()){
    const bar=view.getBoundingClientRect().top;
    let current=0;
    activeArticle().body.forEach((_,i)=>{
      if($('chapter-'+i).getBoundingClientRect().top<=bar+view.clientHeight*.25)current=i
    });
    if(view.scrollTop>=max-1&&max>0)current=activeArticle().body.length-1;
    if(chapterJump&&Math.abs(view.scrollTop-chapterJump.top)<1.5){
      current=chapterJump.index;chapterJump.arrived=true
    }else if(chapterJump?.arrived)chapterJump=null;
    document.querySelectorAll('.contents [data-action=jump]').forEach(el=>{
      if(Number(el.dataset.value)===current)el.setAttribute('aria-current','location');
      else el.removeAttribute('aria-current')
    })
  }
}
function render(focus=false){
  chapterJump=null;invalidSelection='';clearTimeout(scrollTimer);clearToast();applyTheme();toolbar();
  const s=step(),main=$('view'),a=activeArticle();
  main.innerHTML=a?(s.reader?readView(a):webArticle(a)):s.id==='search'?searchView(s):s.id==='list'?indexView(s):startView();
  setPictures(main);
  if(reader())updateChoice(false);
  else window.CSS?.highlights?.delete('excerpt');
  document.title=titleOf(s)+(reader()?' · 阅读模式':'')+' · OmniFlow Browser';
  main.setAttribute('aria-label',titleOf(s)+(reader()?'，阅读模式':''));
  main.scrollTop=s.reader?s.ry:s.y;
  syncScroll();store();
  if(focus){main.focus({preventScroll:true});announce(main.getAttribute('aria-label'))}
}
const field=()=>$('address');
function startEditing(){field().focus();field().select()}
function endEditing(reset=true){
  const box=$('entry');if(!box)return;
  box.classList.remove('editing');$('suggestions').hidden=true;
  field().setAttribute('aria-expanded','false');field().removeAttribute('aria-activedescendant');
  box.querySelector('.entry-go').hidden=true;
  if(reset)field().value=addressOf(step());
}
let selection=-1;
function suggest(blocked=false){
  const panel=$('suggestions'),input=field();
  const q=input.value.trim(),val=interpret(q);
  const options=article(val.id)?[article(val.id),...articles.filter(a=>a.id!==val.id).slice(0,2)]:
     q&&val.id==='search'?matches(q).slice(0,4):articles.slice(0,3);
  selection=-1;input.removeAttribute('aria-activedescendant');
  $('entry').classList.add('editing');$('entry').querySelector('.entry-go').hidden=false;
  input.setAttribute('aria-expanded','true');panel.hidden=false;
  const headline=blocked?'<div class="warn" role="alert">'+icon('alert',19)+'<span>仅支持本地示例地址，没有访问外部网站。请试试下方的文章。</span></div>':
    '<div class="suggest-head">'+icon('shield',16)+'仅搜索本地文章和 shanyu.example 示例地址</div>';
  const option=(id,value,glyph,title,meta)=>'<button type="button" role="option" aria-selected="false" tabindex="-1" '+action(id,value)+'>'+glyph+'<span><strong>'+esc(title)+'</strong><small>'+esc(meta)+'</small></span>'+icon('diagonal',17)+'</button>';
  const first=q&&val.id==='search'?option('go','',icon('search',19),'搜索「'+q+'」','本地 · '+matches(q).length+' 个结果'):'';
  panel.innerHTML=headline+first+options.map(a=>option('suggest',a.id,mountain(),a.title,url(a.id))).join('')+
    option('catalogue','全部',icon('list',19),'全部文章','shanyu.example');
  panel.querySelectorAll('[role=option]').forEach((el,i)=>el.id='option-'+i)
}
function submitAddress(newOne=false){
  const dest=interpret(field().value);
  if(dest.id==='blocked'){
    field().focus();field().select();suggest(true);announce('仅支持本地示例地址，未访问外部网站。');return
  }
  if(dest.id==='home'&&!newOne){field().focus();suggest();return}
  endEditing();travel(dest,{newOne})
}
function bindAddress(){
  const input=field(),box=$('entry');
  input.addEventListener('focus',()=>{suggest();input.select()});
  input.addEventListener('input',()=>suggest());
  input.addEventListener('keydown',e=>{
    if(e.isComposing||e.keyCode===229)return;
    if(e.key==='Escape'){e.preventDefault();endEditing();input.blur();$('view').focus({preventScroll:true});return}
    const options=[...$('suggestions').querySelectorAll('[role=option]')];
    if(e.key==='ArrowUp'||e.key==='ArrowDown'){
      e.preventDefault();if(!options.length)return;
      selection=selection<0?(e.key==='ArrowDown'?0:options.length-1):
            (selection+(e.key==='ArrowDown'?1:-1)+options.length)%options.length;
      options.forEach((x,i)=>x.setAttribute('aria-selected',String(i===selection)));
      input.setAttribute('aria-activedescendant',options[selection].id);
      options[selection].scrollIntoView({block:'nearest'});return
    }
    if(e.key==='Enter'){
      e.preventDefault();
      const opt=options[selection];
      if(opt&&opt.dataset.action==='suggest')travel({id:opt.dataset.value},{newOne:e.ctrlKey||e.metaKey});
      else if(opt&&opt.dataset.action==='catalogue')travel({id:'list',term:'全部'},{newOne:e.ctrlKey||e.metaKey});
      else submitAddress(e.ctrlKey||e.metaKey)
    }
  });
  box.addEventListener('focusout',e=>{
    if(!box.contains(e.relatedTarget))endEditing()
  });
  box.addEventListener('pointerdown',e=>{if(e.target.closest('button'))e.preventDefault()})
}
function panel(title,body,back=''){
  return '<header class="panel-head">'+(back?tag('return-panel','返回上一层','left',back):'')+
    '<h2 id="sheet-title" tabindex="-1">'+esc(title)+'</h2>'+tag('cancel','关闭','close')+'</header>'+
    '<div class="panel-body">'+body+'<p class="warn" id="panel-alert" role="status" hidden></p></div>'
}
function entry(id,symbol,label,description='',val=''){
  return '<button class="menu-entry" '+action(id,val)+'>'+icon(symbol,21)+'<span><strong>'+label+
    '</strong>'+(description?'<small>'+description+'</small>':'')+'</span>'+icon('right',16)+'</button>'
}
function notesSwitch(){
  const live=hasAdapter();
  if(live)return '<p class="panel-note">'+icon('notes',18)+'使用已接入的本地 Notes 接收端。</p>';
  return '<div class="toggle-line"><span><strong>模拟 Notes 可用</strong><small>仅影响模拟发送，手动导出仍可使用</small></span>'+
    '<button type="button" role="switch" aria-label="模拟 Notes 可用" aria-checked="'+state.notes+'" class="switch" '+action('notes-switch')+'><i></i></button></div>'
}
function menuPanel(){
  return panel('更多选项','<div class="menu-entries">'+entry('new-tab','add','新建标签页')+entry('tabs','tab','标签页','共 '+state.tabs.length+' 个')+
    entry('marks','mark','书签')+entry('history','history','历史记录')+entry('receipts','notes','交接记录')+
    (activeArticle()?entry('reader','book',reader()?'退出阅读模式':'阅读模式'):'')+
    entry('info','info','关于 Browser','本地示例和键盘快捷键')+'</div>'+notesSwitch())
}
function aboutPanel(){
  return panel('关于 Browser','<div class="about"><div class="home-brand">'+logo+'<b>OmniFlow Browser</b></div>'+
    '<p>这是一个独立的离线浏览器演示。文章、作者和地址均为虚构，只能打开内置的六篇文章。</p>'+
    '<p>搜索和历史记录仅限此演示，不读取真实浏览记录或登录信息。标签、书签、阅读设置和模拟交接记录保存在当前浏览器的本地存储中。</p>'+
    '<p>进入阅读模式后，点按一句话或划选一段正文。通过「导出给 Notes」核对并下载 UTF-8 JSON 文件，再到 Notes 手动导入。每份文件只包含你选中的文字、标题、来源、格式和稳定编号。「模拟发送」另行演示接收状态，不会下载文件。</p>'+
    '<h3>键盘操作</h3>'+[['/','聚焦地址栏'],['↑ / ↓','选择地址建议'],['Ctrl + Enter','在新标签页打开'],['Alt + ← / →','返回或前进'],['Alt + R','切换阅读模式'],['Esc','取消或关闭面板']].map(([k,v])=>'<div><kbd>'+k+'</kbd><span>'+v+'</span></div>').join('')+'</div>',sheetTrail)
}
function tabsPanel(){
  const rows=state.tabs.map((t,i)=>{
    const s=step(t),a=article(s.id),current=i===state.active;
    return '<div class="tab-row '+(current?'active':'')+'"><button '+action('select-tab',i)+' '+(current?'aria-current="page"':'')+'>'+
      (a?picture(a.id):'<span class="tile-icon">'+icon(s.id==='search'?'search':'house')+'</span>')+
      '<span><strong>'+esc(titleOf(s))+'</strong><small>'+(current?'当前 · ':'')+(s.reader?'阅读模式':a?url(s.id):'本地页面')+'</small></span></button>'+
      tag('close-tab','关闭标签「'+titleOf(s)+'」','close',i)+'</div>'
  }).join('');
  return panel('标签页 ('+state.tabs.length+')','<div class="tab-actions">'+btn('new-tab','新建标签页','soft','add')+
    (closed&&state.tabs.length<LIMIT.tabs?btn('undo','恢复上次关闭','outline','turn'):'')+'</div><div class="tab-list">'+rows+'</div>',sheetTrail)
}
function localDate(ts){
  const d=new Date(ts);
  return (d.getMonth()+1)+'月'+d.getDate()+'日 '+String(d.getHours()).padStart(2,'0')+':'+String(d.getMinutes()).padStart(2,'0')
}
function listPanel(marks){
  const list=marks?state.marks.map(id=>({id})):state.history;
  const empty=marks?blankState('mark','还没有书签','打开文章后，点地址栏旁的星标即可收藏。'):blankState('history','暂无浏览记录','访问示例文章后，最近一次浏览会显示在这里。');
  return panel(marks?'书签':'历史记录',
   '<div class="small-head"><span>'+(marks?'已收藏 '+list.length+' 篇文章':'仅显示本演示内的最近访问')+'</span>'+
    (!marks&&list.length?btn('clear-history','清空历史','plain danger'):'')+'</div>'+
    (list.length?'<div class="panel-list">'+list.map(({id,at})=>'<div class="result-row">'+listItem(article(id),'open',marks?url(id):localDate(at))+
      tag(marks?'drop-mark':'drop-history',(marks?'移除书签':'删除历史')+'「'+article(id).title+'」',marks?'star':'trash',id)+'</div>').join('')+'</div>':empty),sheetTrail)
}
function clearPanel(what){
  const isHistory=what==='history';
  return panel(isHistory?'清空历史记录？':'清空交接记录？','<p class="description">'+(isHistory?'仅清空这份演示的历史列表。已打开的标签页、前进与返回路径、书签都会保留。':'只清空 Browser 内的交接记录，不会影响已接收的内容。')+'</p><div class="actions">'+btn('return-panel','取消','outline','',what)+btn(isHistory?'accept-clear-history':'accept-clear-receipts','确认清空','danger-fill','trash')+'</div>')
}
function receiptsPanel(){
  const items=state.receipts;
  return panel('交接记录','<div class="small-head"><span>仅保留最近 '+LIMIT.receipts+' 条成功记录</span>'+(items.length?btn('clear-receipts','清空记录','plain danger'):'')+'</div>'+
    (items.length?items.map(({id,text,at,simulated},index)=>'<button class="receipt" '+action('reopen',index)+'><small>'+esc(localDate(at))+' · '+(simulated?'模拟 Notes':'Notes')+' 已接收</small><strong>'+article(id).title+'</strong><span>'+esc(text)+'</span></button>').join(''):blankState('notes','暂无交接记录','在阅读模式中选择一句话，确认发送后会在这里显示。')),sheetTrail)
}
function settingsPanel(){
  const opt=(actionName,v,l,current,extra='')=>btn(actionName,l,'choice '+extra,'',v,'aria-pressed="'+(v===current)+'"');
  return panel('阅读排版','<div class="settings"><h3>字号</h3><div class="size-row">'+
    tag('size-down','减小字号','remove','',state.size<=16?'disabled':'')+'<output>'+state.size+' px</output>'+tag('size-up','增大字号','add','',state.size>=26?'disabled':'')+'</div>'+
    '<h3>字体</h3><div class="choices">'+opt('font','serif','宋体',state.font,'serif')+opt('font','sans','黑体',state.font)+'</div>'+
    '<h3>纸张</h3><div class="choices">'+opt('theme','white','明亮',state.theme,'paper-white')+opt('theme','cream','米色',state.theme,'paper-cream')+opt('theme','ink','夜间',state.theme,'paper-ink')+'</div>'+
    '<div class="sample paper-'+state.theme+' '+state.font+'">'+activeArticle().title+'</div></div>'+
    '<div class="actions">'+btn('default-type','恢复默认','outline')+btn('cancel','完成','primary','check')+'</div>')
}
/* Browser v2: preview a frozen envelope. No receiver, storage bridge, network
 * or file object is touched by the preview. The confirmed action is a download. */
let clipDraft=null,downloading=false;
function openExport(){
  if(!reader()||$('sheet').open)return;
  captureSelection();
  const a=activeArticle(),text=excerpt();
  const issue=invalidSelection||clipIssue(text,a);
  if(issue){window.getSelection()?.removeAllRanges();toast(issue);return}
  try{
    clipDraft=ClipFile.create(a.title,text,'山屿志');
    showSheet('export');
  }catch(error){clipDraft=null;toast(error.message)}
}
function exportPanel(){
  const {clip,json,bytes}=clipDraft;
  return panel('导出给 Notes',
    '<p class="description">文件只下载到本机。请在 Notes 中手动导入。</p>'+
    '<div class="clip-preview"><div class="clip-source">'+mountain()+'<span>'+esc(clip.source.label)+'</span></div>'+
    '<h3>'+esc(clip.title)+'</h3><div class="clip-rule"></div>'+
    '<div class="clip-length">所选正文 · '+ClipFile.size(clip.text)+' 字</div>'+
    '<blockquote>'+esc(clip.text)+'</blockquote></div>'+
    '<p class="private-note">'+icon('shield',18)+'<span>只包含所选文字、标题、来源、格式和去重编号。不会上传文件，也不包含网址、历史或账号。</span></p>'+
    '<details class="json-detail"><summary>查看 JSON <span>UTF-8 · '+bytes+' 字节</span></summary>'+
    '<pre tabindex="0" aria-label="待导出的 JSON 内容">'+esc(json)+'</pre></details>')+
    '<footer class="actions download-actions">'+btn('cancel','取消','outline')+btn('download','确认导出','primary','download')+'</footer>'
}
function downloadResult(ok){
  const title=ok?'已请求下载':'未能启动下载';
  return panel(title,'<div class="outcome '+(ok?'':'failed')+'">'+icon(ok?'download':'alert',30)+'</div>'+
    '<div class="filename">'+icon('file',19)+'<code>'+esc(clipDraft.filename)+'</code></div>'+
    '<p class="description">'+(ok?'请在浏览器的下载列表中找到该文件，再到 Notes 手动选择并导入。此处未向 Notes 发送内容。':'浏览器无法创建本地下载。摘录仍保留在原文中，请检查下载权限后再试。')+'</p>'+
    '<div class="actions">'+btn('cancel','返回阅读','primary')+'</div>')
}
function confirmExport(){
  if(downloading||sheetName!=='export'||!clipDraft||!reader())return;
  const {clip,json,filename}=clipDraft;
  const current=activeArticle();
  if(clip.title!==current.title||clip.text!==excerpt()||invalidSelection||clipIssue(clip.text,current)){
    closeSheet();toast('选区已更改，请重新预览。');return
  }
  downloading=true;
  let link,objectURL,started=false;
  try{
    // Only the reviewed JSON can be downloaded, never the DOM or tab state.
    if(ClipFile.serialize(clip).json!==json)throw new Error('预览已更改');
    link=document.createElement('a');
    if(!('download' in link)||!URL.createObjectURL)throw new Error('下载不可用');
    const file=new Blob([json],{type:'application/json;charset=utf-8'});
    if(file.size>ClipFile.maxBytes||file.size!==clipDraft.bytes)throw new Error('文件大小有误');
    objectURL=URL.createObjectURL(file);
    link.href=objectURL;link.download=filename;link.hidden=true;link.rel='noopener';
    $('sheet').append(link);
    link.click();
    started=true
  }catch{
    // A browser download request is not a Notes import acknowledgement.
    started=false
  }finally{
    link?.remove();
    if(objectURL){const disposable=objectURL;setTimeout(()=>URL.revokeObjectURL(disposable),30000)}
    downloading=false
  }
  showSheet(started?'downloaded':'download-failed')
}
function clearClip(){
  if(!reader())return;
  window.getSelection()?.removeAllRanges();invalidSelection='';
  step().choice=-1;delete step().custom;clearToast();updateChoice();
  document.querySelector('.read-tools [data-action=export]')?.focus({preventScroll:true})
}

/* Optional, explicitly local, synchronous fixture. No lookup across frames,
 * redirects, host dependency, retry queue or fallback to another target. */
const hasAdapter=()=>Object.hasOwn(window,'OmniFlowNotesFixture');
let draft;
function receiveDemoExcerpt({title,text}){
  // Match the exact same minimum envelope as the optional local adapter.
  if(!state.notes||hasAdapter())return false;
  const source=articles.find(a=>a.title===title);
  return source?.id===step().id&&isExcerpt(text,source)
}
function preview(){
  if(!reader())return;
  captureSelection();
  if(invalidSelection||!isExcerpt(excerpt(),activeArticle())){
    window.getSelection()?.removeAllRanges();
    toast(!invalidSelection&&!excerpt()?'请先选择正文。':'模拟发送仅支持 '+LIMIT.excerpt+' 字以内的正文片段。');return
  }
  draft={id:step().id,text:excerpt(),simulated:!hasAdapter()};
  showSheet('excerpt')
}
function excerptPanel(){
  const a=article(draft.id);
  const off=draft.simulated&&!state.notes;
  const type=draft.simulated?'只在本页模拟接收，不会打开真实应用。':'目标为已接入的本地 Notes。';
  return panel('发送到 Notes','<p class="description">仅发送以下标题和摘录。'+type+'</p>'+
    '<div class="preview"><small>标题</small><strong>'+a.title+'</strong><div class="small-head"><small>摘录</small><small>'+Array.from(draft.text).length+' / '+LIMIT.excerpt+' 字</small></div><blockquote>'+esc(draft.text)+'</blockquote></div>'+
    (draft.simulated?notesSwitch():'')+(off?'<p class="warn" role="status">'+icon('alert',18)+'Notes 不可用。摘录保留在 Browser，未发送给任何应用。</p>':'')+
    '<div class="actions">'+btn('cancel',off?'返回阅读':'取消','outline')+btn('confirm-send','确认发送','primary','send','',''+(off?'disabled':''))+'</div>')
}
function resultPanel(ok,uncertain=false){
  const title=ok?(draft.simulated?'模拟 Notes 已接收':'Notes 已接收'):uncertain?'未收到接收确认':'Notes 不可用';
  const detail=ok?(draft.simulated?'这是一条本地模拟记录，未调用真实应用。':'本地 Notes 已确认接收标题和摘录。'):
    uncertain?'摘录仍保留在 Browser。没有自动重试，也没有更换目标。':'摘录留在 Browser，没有发送到其他应用。';
  return panel(title,'<div class="outcome '+(ok?'':'failed')+'">'+icon(ok?'check':'alert',32)+'</div><p class="description">'+detail+'</p><blockquote class="sent-text">'+esc(draft.text)+'</blockquote>'+
    '<div class="actions">'+(ok?btn('receipts','查看记录','outline'):'')+btn('cancel','返回阅读','primary')+'</div>')
}
function confirmSend(){
  if(transferBusy||sheetName!=='excerpt'||!reader()||!draft||draft.id!==step().id||!isExcerpt(draft.text,activeArticle()))return;
  transferBusy=true;
  try{
    const payload=Object.freeze({title:activeArticle().title,text:draft.text});
    let accepted=false,uncertain=false;
    if(draft.simulated){
      accepted=receiveDemoExcerpt(payload)
    }else{
      try{
        const receiver=window.OmniFlowNotesFixture;
        if(receiver&&receiver.available===true&&typeof receiver.receiveExcerpt==='function'){
          const result=receiver.receiveExcerpt(payload);
          accepted=result===true; uncertain=result!==true&&result!==false
        }
      }catch{uncertain=true}
    }
    if(!accepted){showSheet(uncertain?'unknown':'unavailable');return}
    state.receipts.unshift({...draft,at:Date.now()});
    state.receipts.length=Math.min(LIMIT.receipts,state.receipts.length);store();
    showSheet('success')
  }finally{transferBusy=false}
}
function showSheet(name,source='',focusAct='',focusValue){
  clearToast();endEditing();
  const modal=$('sheet');
  if(!modal.open){focusBefore=document.activeElement;sheetTrail=''}
  if(source==='menu')sheetTrail='menu';
  const panels={menu:menuPanel,tabs:tabsPanel,info:aboutPanel,marks:()=>listPanel(true),history:()=>listPanel(false),
    'clear-history':()=>clearPanel('history'),'clear-receipts':()=>clearPanel('receipts'),receipts:receiptsPanel,
    settings:settingsPanel,export:exportPanel,downloaded:()=>downloadResult(true),'download-failed':()=>downloadResult(false),excerpt:excerptPanel,success:()=>resultPanel(true),unavailable:()=>resultPanel(false),unknown:()=>resultPanel(false,true)};
  if(!panels[name])return;
  sheetName=name;
  modal.dataset.panel=name;modal.innerHTML=panels[name]();setPictures(modal);
  if(!modal.open)modal.showModal();
  const target=focusAct&&[...modal.querySelectorAll('button:not(:disabled)')].find(el=>el.dataset.action===focusAct&&(focusValue===undefined||el.dataset.value===focusValue));
  (target||$('sheet-title')).focus({preventScroll:true});
}
function closeSheet(restore=true){
  if(!$('sheet').open)return;
  $('sheet').close();$('sheet').innerHTML='';sheetName='';sheetTrail='';draft=null;clipDraft=null;
  if(restore)(focusBefore?.isConnected?focusBefore:$('view')).focus({preventScroll:true});
  focusBefore=null
}
function editStyle(act,val){
  if(!reader())return;
  const s=step(),main=$('view');
  const pos=main.getBoundingClientRect().top+55;
  const anchor=[...main.querySelectorAll('[data-paragraph]')].find(p=>p.getBoundingClientRect().bottom>pos);
  const delta=anchor?anchor.getBoundingClientRect().top-pos:0;
  if(act==='size-up'||act==='size-down')state.size=clamp(state.size+(act==='size-up'?1:-1),16,26,19);
  if(act==='font')state.font=val;
  if(act==='theme')state.theme=val;
  if(act==='default-type')Object.assign(state,{size:19,font:'serif',theme:'cream'});
  applyTheme();
  if(anchor&&main.scrollTop>50)main.scrollTop+=anchor.getBoundingClientRect().top-pos-delta;
  s.ry=Math.round(main.scrollTop);
  syncScroll();store();showSheet('settings','',act,val)
}
function markCustom(){
  if(!window.CSS?.highlights||!window.Highlight)return;
  CSS.highlights.delete('excerpt');
  if(!step().custom)return;
  const plain=inlineText(step().custom);
  const nodes=[...document.querySelectorAll('#prose .sentence,#prose h2')].map(el=>el.firstChild);
  const at=nodes.map(n=>n.textContent).join('').indexOf(plain);
  if(at<0)return;
  const end=at+plain.length;
  const marks=new Highlight();
  let offset=0;
  for(const node of nodes){
    const next=offset+node.length;
    if(at<next&&end>offset){
      const range=document.createRange();
      range.setStart(node,Math.max(0,at-offset));
      range.setEnd(node,Math.min(node.length,end-offset));marks.add(range)
    }
    offset=next
  }
  CSS.highlights.set('excerpt',marks)
}
function updateChoice(persist=true){
  const s=step(),text=excerpt();
  document.querySelectorAll('.sentence').forEach(el=>{
    el.setAttribute('aria-pressed',String(!s.custom&&Number(el.dataset.value)===s.choice))
  });
  if($('choice-hint')){
    const n=ClipFile.size(text);
    const snippet=s.custom?'「'+Array.from(s.custom).slice(0,15).join('')+(n>15?'…':'')+'」':'';
    const msg=invalidSelection||(n?'已选 '+n+' 字'+snippet+'，点「导出给 Notes」预览。':'点按句子或划选正文，再点「导出给 Notes」。');
    $('choice-hint').querySelector('span').textContent=msg;
    $('choice-hint').querySelector('button').hidden=!text&&!invalidSelection;
    $('choice-hint').classList.toggle('invalid',!!invalidSelection);
    if(persist)announce(msg)
  }
  markCustom();if(persist)store()
}
let invalidSelection='',priorRange=null;
function captureSelection(){
  if(!reader()||$('sheet').open)return;
  const selected=window.getSelection();
  if(!selected||selected.isCollapsed||!selected.rangeCount)return;
  const prose=$('prose');
  if(!prose)return;
  const inside=prose.contains(selected.anchorNode)&&prose.contains(selected.focusNode);
  if(!inside&&!selected.containsNode(prose.closest('article'),true))return;
  const text=inside?selected.toString():'';
  const issue=inside?clipIssue(text,activeArticle()):'选区包含正文以外的内容，请重新选择。';
  if(issue){
    // Never fall back to a previously selected valid passage.
    if(invalidSelection===issue&&!excerpt())return;
    invalidSelection=issue;
    step().choice=-1;delete step().custom;updateChoice();return
  }
  invalidSelection='';
  if(step().custom!==text){step().choice=-1;step().custom=text;updateChoice()}
}
function chooseSentence(n){
  if(!reader())return;
  const selection=window.getSelection();
  if(selection&&!selection.isCollapsed){
    // A tap inside an existing native selection collapses it *after* click.
    // A fresh drag, however, should keep its exact range.
    if(selection.toString()!==priorRange){captureSelection();return}
    selection.removeAllRanges()
  }
  invalidSelection='';clearToast();
  step().choice=n;delete step().custom;updateChoice()
}
function jump(i){
  if(!activeArticle())return;
  const view=$('view');
  const top=i===0?0:$('chapter-'+i).getBoundingClientRect().top-view.getBoundingClientRect().top+view.scrollTop-20;
  chapterJump={index:i,top:Math.min(Math.max(0,top),view.scrollHeight-view.clientHeight),arrived:false};
  view.scrollTo({top:chapterJump.top,behavior:matchMedia('(prefers-reduced-motion: reduce)').matches?'instant':'smooth'});
  syncScroll();announce(activeArticle().body[i][0]||'开篇')
}
function perform(act,val){
  const n=Number(val);
  switch(act){
    case 'back':return historyMove(-1);
    case 'next':return historyMove(1);
    case 'home':return travel({id:'home'});
    case 'reload':savePosition();render(true);return toast('已刷新本地页面');
    case 'go':return submitAddress();
    case 'focus-address':return startEditing();
    case 'clear-input':field().value='';field().focus();return suggest();
    case 'open':case 'suggest':return travel({id:val});
    case 'open-new':return travel({id:val},{newOne:true});
    case 'catalogue':return travel({id:'list',term:val});
    case 'new-tab':if(state.tabs.length>=LIMIT.tabs){tellLimit();return}travel({id:'home'},{newOne:true});return;
    case 'close-tab':return closeTab(n);
    case 'select-tab':return chooseTab(n);
    case 'undo':return undoTab();
    case 'menu':case 'tabs':case 'history':case 'marks':case 'info':case 'receipts':
    case 'settings':case 'clear-history':case 'clear-receipts':return showSheet(act,sheetName);
    case 'return-panel':return showSheet(val);
    case 'cancel':return closeSheet();
    case 'bookmark':return toggleMark(step().id);
    case 'drop-mark':toggleMark(val);return showSheet('marks','','drop-mark');
    case 'drop-history':state.history=state.history.filter(h=>h.id!==val);store();return showSheet('history','','drop-history');
    case 'accept-clear-history':state.history=[];store();return showSheet('history');
    case 'accept-clear-receipts':state.receipts=[];store();return showSheet('receipts');
    case 'reader':closeSheet(false);return toggleReading();
    case 'size-up':case 'size-down':case 'theme':case 'font':case 'default-type':return editStyle(act,val);
    case 'jump':return jump(n);
    case 'sentence':return chooseSentence(n);
    case 'export':return openExport();
    case 'download':return confirmExport();
    case 'clear-clip':return clearClip();
    case 'excerpt':return preview();
    case 'notes-switch':state.notes=!state.notes;store();return showSheet(sheetName,'','notes-switch');
    case 'confirm-send':return confirmSend();
    case 'reopen':{
      const h=state.receipts[n];if(!h)return;
      const idx=sentences(article(h.id)).indexOf(h.text);
      travel({id:h.id,choice:Math.max(0,idx)},{reader:true,custom:idx<0?h.text:''});
      if(idx>=0)document.querySelector('.sentence[aria-pressed=true]')?.scrollIntoView({block:'center'});
      else updateChoice();
      return
    }
  }
}
document.addEventListener('click',e=>{
  const hit=e.target.closest('[data-action]');
  if(!hit||hit.disabled)return;
  perform(hit.dataset.action,hit.dataset.value)
});
document.addEventListener('pointerdown',e=>{
  if(!$('entry').contains(e.target))endEditing();
  priorRange=null;
  if(e.target.closest('.sentence')){
    const selection=window.getSelection();
    if(selection&&!selection.isCollapsed&&$('prose')?.contains(selection.anchorNode))priorRange=selection.toString()
  }
  if(e.target.closest('[data-action="excerpt"],[data-action="export"]'))captureSelection()
});
document.addEventListener('keydown',e=>{
  if(e.isComposing||e.keyCode===229||$('sheet').open||e.target===field())return;
  const k=e.key.toLowerCase();
  const current=e.target.closest('[data-action=sentence]');
  if(current&&(k==='enter'||k===' ')){
    e.preventDefault();window.getSelection()?.removeAllRanges();chooseSentence(Number(current.dataset.value));return
  }
  if(!e.ctrlKey&&!e.metaKey&&!e.altKey&&k==='/'){e.preventDefault();startEditing();return}
  if(e.altKey&&['arrowleft','arrowright','r'].includes(k)){
    e.preventDefault();if(k==='r')toggleReading();else historyMove(k==='arrowleft'?-1:1)
  }
});
$('sheet').addEventListener('cancel',e=>{e.preventDefault();closeSheet()});
$('sheet').addEventListener('click',e=>{
  if(e.target!==$('sheet'))return;
  const r=$('sheet').getBoundingClientRect();
  if(e.clientX<r.left||e.clientX>r.right||e.clientY<r.top||e.clientY>r.bottom)closeSheet()
});
$('view').addEventListener('wheel',()=>{chapterJump=null},{passive:true});
$('view').addEventListener('touchstart',()=>{chapterJump=null},{passive:true});
$('view').addEventListener('scroll',()=>{
  syncScroll();clearTimeout(scrollTimer);scrollTimer=setTimeout(()=>{savePosition();store()},150)
},{passive:true});
document.addEventListener('selectionchange',()=>{if(reader()&&!$('sheet').open)captureSelection()});
window.addEventListener('pagehide',e=>{savePosition();store(!e.persisted)});
window.addEventListener('resize',syncScroll);
document.addEventListener('visibilitychange',()=>{if(document.hidden){savePosition();store()}});
render();
