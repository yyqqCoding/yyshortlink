const app=document.querySelector('#app'),modal=document.querySelector('#modal'),form=document.querySelector('#modal-form');
const state={user:null,tab:'links',groups:[],group:null,links:[],selected:new Set(),page:1,total:0,keyword:'',status:'',range:'LAST_7_DAYS',scopeType:'GROUP',scopeId:null,csrf:null};
const esc=x=>String(x??'').replace(/[&<>"']/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));
const businessToday=()=>{const parts=new Intl.DateTimeFormat('en-US',{timeZone:'Asia/Shanghai',year:'numeric',month:'2-digit',day:'2-digit'}).formatToParts(new Date());const get=t=>parts.find(p=>p.type===t).value;return `${get('year')}-${get('month')}-${get('day')}`;};
const date=x=>x?new Date(x).toLocaleString('zh-CN',{hour12:false}):'永久';
const statusNames={ACTIVE:'生效中',DISABLED:'已停用',EXPIRED:'已过期',DELETED:'已删除',PENDING:'排队中',RUNNING:'导出中',SUCCESS:'已完成',FAILED:'失败',REVOKED:'已撤销'};
let toastTimer;function toast(message){const el=document.querySelector('#toast');el.textContent=message;el.classList.add('show');clearTimeout(toastTimer);toastTimer=setTimeout(()=>el.classList.remove('show'),3500);}
async function api(path,options={}){const headers={'Content-Type':'application/json',...options.headers};if(options.method&&options.method!=='GET'){if(!state.csrf)state.csrf=await api('/api/auth/csrf');headers[state.csrf.headerName]=state.csrf.token;}const r=await fetch(path,{credentials:'same-origin',...options,headers});if(r.status===204)return null;let body;try{body=await r.json();}catch{}if(!r.ok){if(r.status===401&&state.user){state.chosen=null;state.links=[];state.scopeId=null;state.scopeType="GROUP";state.user=null;await login();}throw Error(body?.message||({401:'请先登录',403:'操作被拒绝，请刷新页面后重试',503:'服务暂不可用，请稍后重试'}[r.status]??`请求失败 (${r.status})`));}return body?.data??body;}
const send=(path,method,body)=>api(path,{method,body:JSON.stringify(body)});
function on(id,event,fn){document.getElementById(id)?.addEventListener(event,async e=>{try{await fn(e);}catch(error){toast(error.message);}});}
function open(title,html,submit,label='保存'){document.querySelector('#modal-body').innerHTML=`<h2>${esc(title)}</h2>${html}<div class="footer"><button type="button" id="cancel">取消</button><button class="primary" id="submit">${label}</button></div>`;document.querySelector('#cancel').onclick=()=>modal.close();form.onsubmit=async e=>{e.preventDefault();const btn=document.querySelector('#submit');btn.disabled=true;try{await submit(new FormData(form));modal.close();}catch(err){toast(err.message);}finally{btn.disabled=false;}};modal.showModal();}
const field=(label,name,value='',type='text',required=false)=>`<label>${label}<input name="${name}" type="${type}" value="${esc(value)}" ${required?'required':''}></label>`;
const options=(rows,current)=>rows.map(x=>`<option value="${esc(x.id)}" ${String(x.id)===String(current)?'selected':''}>${esc(x.name)}</option>`).join('');
const icons={
  arrow:'M4 12h16m-7-7 7 7-7 7',
  calendar:'M3 5h18v16H3zM3 10h18M8 3v4m8-4v4M8 15h2m4 0h2',
  copy:'M9 9h12v12H9zM5 15H3V3h12v2',
  edit:'M4 16L16 4a2.8 2.8 0 014 4L8 20l-5 1zM14 6l4 4',
  done:'M4 12l5 5L20 6',
  folder:'M3 6h7l2 3h9v11H3z',
  search:'M17 10a7 7 0 11-14 0 7 7 0 0114 0M15 15l6 6',
  nodes:'M9 5h6v6H9zM2 16h6v6H2zM16 16h6v6h-6zM12 11v2H5v3m7-3h7v3',
  refresh:'M20 11a8 8 0 10-2 7M20 4v7h-7',
  brand:'M9 14l6-6M6 10l-2 2a5 5 0 007 7l3-3M18 14l2-2a5 5 0 00-7-7l-3 3',
  user:'M16 8a4 4 0 11-8 0 4 4 0 018 0M4 21a8 7 0 0116 0',
  lock:'M5 10h14v11H5zM8 10V7a4 4 0 018 0v3M12 15v2',
  eye:'M2 12Q12 -3 22 12Q12 27 2 12ZM15 12a3 3 0 11-6 0 3 3 0 016 0',
  analytics:'M4 20v-7m8 7V4m8 16V9',
  exports:'M5 3h9l5 5v13H5zM14 3v6h5M9 13h6M9 17h4',
  keys:'M14 6l6 6-6 6M9 6l-6 6 6 6'
};
const glyph=id=>`<svg aria-hidden="true" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="${icons[id]||icons.brand}"/></svg>`;
const logo=`<div class="brand"><img src="${document.querySelector('link[rel=icon]').href}" alt="">JOBB</div>`;

function landscape(){
  const stars=Array.from({length:90},(_,i)=>
    `<circle cx="${i*137%800}" cy="${i*i*73%510}" r="${i%4*.45+.5}"/>`).join('');
  return `<svg class="sky" viewBox="0 0 800 1000" preserveAspectRatio="none" aria-hidden="true">
    <defs>
      <linearGradient id="dusk" x2="0" y2="1">
        <stop stop-color="#111642"/><stop offset=".38" stop-color="#5148ad"/>
        <stop offset=".56" stop-color="#ae82db"/><stop offset=".69" stop-color="#ffad99"/>
        <stop offset=".78" stop-color="#ffdbab"/><stop offset="1" stop-color="#6652bc"/>
      </linearGradient>
      <radialGradient id="halo"><stop stop-color="#ffe798"/><stop offset="1" stop-color="#ff9862" stop-opacity="0"/></radialGradient>
    </defs>
    <path fill="url(#dusk)" d="M0 0h800v1000H0z"/>
    <g fill="white" class="stars">${stars}</g>
    <circle cx="475" cy="702" r="283" fill="url(#halo)"/>
    <circle cx="475" cy="702" r="86" fill="#fff3cc"/>
    <path fill="#c07ba3" d="M0 710L132 621 229 686 293 658 428 729 604 664 645 673 800 605V1000H0Z"/>
    <path fill="#8660ad" d="M0 603L62 633 102 629 277 723 357 706 494 769 691 675 800 662V1000H0Z"/>
    <path fill="#514293" d="M0 701L105 694 313 792 434 806 574 745 624 742 800 616V1000H0Z"/>
    <path fill="#302c71" d="M0 710Q170 825 322 820T800 710V1000H0Z"/>
    <path fill="#191c4c" d="M0 784Q310 935 535 858T800 792V1000H0Z"/>
    <path fill="#101437" d="M0 856Q370 1000 800 847V1000H0Z"/>
    <path class="trail" d="M-20 670C310 681 457 506 338 491S287 694 575 450" fill="none" stroke="white" stroke-width="2.5" stroke-dasharray="8 10"/>
    <g transform="translate(527 385) rotate(-8)">
      <g class="plane"><path fill="#fff" d="M0 38L159 0 61 62Z"/>
      <path fill="#847ac7" d="M61 62L159 0 72 108Z"/>
      <path fill="#554998" d="M72 108L81 70 109 78Z"/>
      <path fill="#edeaff" d="M79 67L159 0 142 101Z"/></g>
    </g>
  </svg>`;
}

async function login(){
  if(location.hash!=="#workspace")return;
  modal.close();
  app.innerHTML=`<main class="login">
    <section class="hero">${landscape()}<a href="#home" aria-label="返回官网">${logo}</a>
      <h1>短一点，<br>去更远的地方。</h1>

    </section>
    <section class="signin"><form id="login-form">
      <h2>欢迎回来</h2>
      <label for="username">管理员账号</label>
      <div class="entry">${glyph('user')}<input id="username" name="username" placeholder="请输入账号" autocomplete="username" required maxlength="64"></div>
      <label for="secret">密码</label>
      <div class="entry">${glyph('lock')}<input id="secret" name="password" placeholder="请输入密码" type="password" autocomplete="current-password" required>
      <button id="reveal" type="button" aria-label="显示密码" aria-pressed="false">${glyph('eye')}</button></div>
      <button class="primary" type="submit">登录工作台</button>
      <a id="github-login" class="oauth-login" href="/api/auth/github" hidden>使用 GitHub 登录</a>
      <p id="login-error" class="error" role="alert"></p>
    </form></section></main>`;
  api('/api/auth/github/status').then(status=>{if(status.enabled)document.querySelector('#github-login').hidden=false;}).catch(()=>{});
  on('reveal','click',()=>{
    const input=document.querySelector('#secret');
    input.type=input.type==='password'?'text':'password';
    document.querySelector('#reveal').setAttribute('aria-pressed',input.type==='text');
  });
  document.querySelector('#login-form').onsubmit=async e=>{e.preventDefault();const b=e.target.querySelector('.primary');b.disabled=true;try{await send('/api/auth/login','POST',Object.fromEntries(new FormData(e.target)));state.user=await api('/api/auth/me');await loadGroups();if(location.hash==="#workspace")await render();}catch(err){if(document.querySelector("#login-error"))document.querySelector('#login-error').textContent=err.message;}finally{b.disabled=false;}};}
async function loadGroups(){state.groups=await api('/api/groups');if(!state.groups.some(g=>String(g.id)===String(state.group)))state.group=state.groups[0]?.id;if(!state.scopeId)state.scopeId=state.group;}

const portrait=`<svg class="portrait" viewBox="0 0 64 64" aria-hidden="true">
  <circle cx="32" cy="32" r="32" fill="#ffcf96"/>
  <path fill="#322481" d="M5 64Q8 43 32 43T59 64"/>
  <rect x="25" y="35" width="14" height="16" rx="7" fill="#ef966d"/>
  <rect x="15" y="10" width="34" height="36" rx="16" fill="#ffbc9a"/>
  <path fill="#231f45" d="M14 32Q4 5 27 6Q42 0 49 12Q57 18 49 33L43 19Q21 27 18 21Z"/>
  <g fill="none" stroke="#272046" stroke-width="2"><circle cx="24" cy="29" r="6"/><circle cx="40" cy="29" r="6"/><path d="M30 29h4M28 38q4 4 8 0"/></g>
</svg>`;

function shell(){
  const previous=app.querySelector('nav [aria-pressed=true]')?.getBoundingClientRect();
  const tabs={links:'短链接',analytics:'数据洞察',exports:'导出中心',keys:'API 密钥'};
  app.innerHTML=`<div class="studio">
    <header class="mast"><a href="#home" aria-label="官网">${logo}</a>
      <nav>${Object.entries(tabs).map(([id,label])=>`<button data-tab="${id}" aria-pressed="${state.tab===id}">${glyph(id)}${label}</button>`).join('')}</nav>
      <details class="account"><summary>${portrait}${state.user.avatarUrl?`<img src="${esc(state.user.avatarUrl)}" alt="" referrerpolicy="no-referrer">`:''}${esc(state.user.nickname||'管理员')}</summary>
        <div><a href="#home">返回官网</a><a id="github-bind" href="/api/auth/github" hidden>绑定 GitHub</a><button id="password">修改密码</button><button id="logout">退出登录</button></div>
      </details>
    </header>
    <main class="workspace"><h1>${tabs[state.tab]}</h1><section id="content"><div class="loading">正在载入…</div></section></main>
  </div>`;
  const active=app.querySelector('nav [aria-pressed=true]');
  if(previous&&!reducedMotion.matches&&active.animate){
    const delta=previous.left-active.getBoundingClientRect().left;
    active.animate([{transform:`translateX(${delta}px)`},{transform:'none'}],
      {pseudoElement:'::before',duration:410,easing:'cubic-bezier(.2,.85,.25,1)'});
  }
  const avatar=app.querySelector('summary img');
  if(avatar)avatar.onerror=()=>avatar.remove();
  api('/api/auth/github/status').then(status=>{if(status.enabled)document.querySelector('#github-bind').hidden=false;}).catch(()=>{});
  document.querySelectorAll('[data-tab]').forEach(b=>b.onclick=()=>{if(state.tab===b.dataset.tab)return;state.tab=b.dataset.tab;exportPage=1;state.selected.clear();render();});on('password','click',()=>open('修改管理员密码',field('当前密码','currentPassword','','password',true)+field('新密码，至少16个字符','newPassword','','password',true),async f=>{await send('/api/auth/password','POST',Object.fromEntries(f));state.chosen=null;state.links=[];state.scopeId=null;state.scopeType="GROUP";state.user=null;state.csrf=null;await login();toast('密码已修改，请重新登录');}));on('logout','click',async()=>{await send('/api/auth/logout','POST',{});state.chosen=null;state.links=[];state.scopeId=null;state.scopeType="GROUP";state.user=null;state.csrf=null;await login();});}
async function render(){if(location.hash!=='#workspace')return;shell();const host=document.querySelector('#content');try{await ({links:renderLinks,analytics:renderAnalytics,exports:renderExports,keys:renderKeys}[state.tab])();}catch(e){if(!host.isConnected)return;document.querySelector('#content').innerHTML=`<div class="panel error">${esc(e.message)} <button id="retry">重试</button></div>`;on('retry','click',render);}}
function groupEditor(id){const g=state.groups.find(g=>String(g.id)===String(id));open('管理分组',field('分组名称','name',g.name,'text',true)+(!g.isDefault?'<button type="button" class="danger" id="delete-group">删除分组并迁移全部链接到默认分组</button>':''),async f=>{await send('/api/groups/'+id,'PATCH',{name:f.get('name')});await loadGroups();await render();});on('delete-group','click',async()=>{if(confirm('删除分组并迁移至默认分组？')){await send('/api/groups/'+id,'DELETE',{});modal.close();await loadGroups();await render();}});}
function domainOf(value){
  try{
    const u=new URL(value);
    if(/^https?:$/.test(u.protocol))return u.hostname;
  }catch{}
  return '';
}
const autoName=value=>domainOf(value).replace(/^www[.]/,'').slice(0,100);
function siteIcon(value){
  const host=domainOf(value);
  const remote=/^[a-z0-9.-]+[.][a-z]{2,}$/i.test(host)&&!/[.](local|internal|localhost|test|invalid|example)$/i.test(host);
  return `<span class="site-icon" aria-hidden="true">${glyph('brand')}${remote?`<img src="https://${esc(host)}/favicon.ico" alt="" referrerpolicy="no-referrer" loading="lazy">`:''}</span>`;
}
document.addEventListener('error',e=>{
  if(e.target.matches?.('.site-icon img'))e.target.remove();
},true);
document.addEventListener('load',e=>{
  if(e.target.matches?.('.site-icon img'))e.target.classList.add('ready');
},true);

function linkRow(l){
  const id=esc(l.id), name=esc(l.name), checked=state.selected.has(String(l.id));
  return `<article class="link-row">
    <input type="checkbox" data-select="${id}" ${checked?'checked':''} aria-label="选择${name}">
    ${siteIcon(l.targetUrl)}<div class="link-info">
      <div class="link-title"><strong title="${name}">${name}</strong><span class="tag ${l.status.toLowerCase()}">${statusNames[l.status]}</span></div>
      <div class="address"><a href="${esc(l.shortUrl)}" target="_blank" rel="noopener noreferrer">${esc(l.shortUrl.replace('https://',''))}</a>
        <button data-copy="${id}" aria-live="polite">${glyph('copy')}复制</button>
      </div>

    </div>

    <div class="link-tools">
      <button data-stats="${id}">${glyph('analytics')}统计</button>
      ${l.status==='DELETED'?'':`<button data-edit="${id}">${glyph('edit')}编辑</button>
        <details class="overflow"><summary aria-label="更多操作" title="更多操作">•••</summary><div>
          <button data-status="${id}">${l.status==='DISABLED'?'启用':'停用'}</button>
          <button data-delete="${id}" class="danger">删除</button>
        </div></details>`}
    </div>
  </article>`;
}
document.addEventListener('click',e=>{
  document.querySelectorAll('.overflow[open]').forEach(d=>{
    if(!d.querySelector('summary').contains(e.target))d.open=false;
  });
});
document.addEventListener('keydown',e=>{
  if(e.key!=='Escape')return;
  const d=document.querySelector('.overflow[open]');
  if(d){d.open=false;d.querySelector('summary').focus();}
});
async function copyLink(link,button){
  try{await navigator.clipboard.writeText(link.shortUrl);}
  catch{
    open('复制短链接',`<input id="manual-copy" readonly value="${esc(link.shortUrl)}">`,async()=>{},'完成');
    form.querySelector('#manual-copy').select();
    return;
  }
  button.innerHTML=glyph('done')+'已复制';
  button.classList.add('copied');
  clearTimeout(button.resetTimer);
  button.resetTimer=setTimeout(()=>{
    button.innerHTML=glyph('copy')+'复制';
    button.classList.remove('copied');
  },1800);
}
const pad=n=>String(n).padStart(2,'0');
const localDay=d=>`${d.getFullYear()}-${pad(d.getMonth()+1)}-${pad(d.getDate())}`;

function dateField(id,value,label){

  return `<div class="date-field">
    <input type="hidden" name="${id}" id="${id}" value="${esc(value)}">
    <button type="button" data-calendar="${id}" aria-haspopup="dialog" aria-label="${label}">${glyph('calendar')}<span>${value?esc(value.replace('T',' ')):'永久有效'}</span></button>
  </div>`;
}

function calendar(trigger){
  const input=trigger.previousElementSibling;
  const timed=input.id==='expireAt';
  const now=new Date();
  let day=input.value.slice(0,10)||(timed?localDay(new Date(now.getFullYear(),now.getMonth(),now.getDate()+7)):businessToday());
  let [year,month]=day.split('-').map(Number);
  const picker=document.createElement('dialog');
  picker.className='calendar';
  picker.setAttribute('aria-label',trigger.getAttribute('aria-label'));
  document.body.append(picker);
  picker.onclose=()=>picker.remove();
  const choices=(n,v)=>Array.from({length:n},(_,i)=>`<option ${i===v?'selected':''}>${pad(i)}</option>`).join('');
  const [hour,minute]=(input.value.slice(11)||'23:59').split(':').map(Number);
  picker.innerHTML=`<div class="cal-head"><button data-turn="-1">上月</button><strong aria-live="polite"></strong><button data-turn="1">下月</button></div>
    <div class="days"></div>
    ${timed?`<div class="clock"><b>时间</b><select aria-label="小时">${choices(24,hour)}</select>︰<select aria-label="分钟">${choices(60,minute)}</select></div>`:''}
    <div class="cal-footer"><button data-reset>${timed?'永久':'今天'}</button><button data-cancel>取消</button><button data-save class="primary">确定</button></div>`;
  const grid=picker.querySelector('.days');
  function paint(){
    picker.querySelector('strong').textContent=`${year} 年 ${month} 月`;
    const offset=(new Date(year,month-1,1).getDay()+6)%7;
    const today=timed?localDay(now):businessToday();
    grid.innerHTML=[...'一二三四五六日'].map(x=>`<span>${x}</span>`).join('')+
      Array.from({length:42},(_,i)=>{
        const d=new Date(year,month-1,i-offset+1),key=localDay(d);
        return `<button data-day="${key}" aria-label="${key}" aria-pressed="${key===day}" class="${d.getMonth()===month-1?'':'outside'}" ${key===today?'aria-current="date"':''}>${d.getDate()}</button>`;
      }).join('');
  }
  function save(value){
    input.value=value;
    trigger.querySelector('span').textContent=value.replace('T',' ')||'永久有效';
    picker.close();
  }
  picker.onclick=e=>{
    const b=e.target.closest('button');
    if(!b)return;
    if(b.hasAttribute('data-turn')){
      const next=new Date(year,month-1+Number(b.dataset.turn),1);
      year=next.getFullYear();month=next.getMonth()+1;
      paint();
    }else if(b.dataset.day){
      day=b.dataset.day;
      [year,month]=day.split('-').map(Number);
      paint();
      grid.querySelector('[aria-pressed=true]').focus({preventScroll:true});
    }else if(b.hasAttribute('data-cancel'))picker.close();
    else if(b.hasAttribute('data-reset'))save(timed?'':businessToday());
    else if(b.hasAttribute('data-save'))save(day+(timed?'T'+[...picker.querySelectorAll('select')].map(s=>s.value).join(':'):''));
  };
  paint();
  picker.showModal();
}

document.addEventListener('click',e=>{
  const button=e.target.closest('[data-calendar]');
  if(button)calendar(button);
});
function linkEditor(link=null){open(link?'编辑短链接':'创建短链接',(link?`<div class="editing">${glyph('brand')}${esc(link.shortUrl)}</div>`:'')+`<label>目标网址<div class="destination">${siteIcon(link?.targetUrl)}<input name="targetUrl" type="url" required placeholder="https://" value="${esc(link?.targetUrl)}"></div></label>
<label>链接名称<input name="name" maxlength="100" placeholder="自动使用域名" value="${esc(link?.name)}"></label>`+`<label>分组<select name="groupId">${options(state.groups,link?.groupId??state.group)}</select></label>`+dateField('expireAt',link?.expireAt?new Date(new Date(link.expireAt).getTime()-new Date().getTimezoneOffset()*60000).toISOString().slice(0,16):'','有效期')+`<label>备注<textarea name="remark" maxlength="500">${esc(link?.remark)}</textarea></label>`,async f=>{const p=Object.fromEntries(f);p.name=p.name.trim()||autoName(p.targetUrl);p.expireAt=p.expireAt?new Date(p.expireAt).toISOString():null;await send('/api/links'+(link?'/'+link.id:''),link?'PATCH':'POST',p);toast(link?'链接已更新':'短链接已创建');await loadGroups();await renderLinks();},link?'保存修改':'创建链接');
  const url=form.elements.targetUrl,title=form.elements.namedItem('name');
  let custom=Boolean(link&&link.name!==autoName(link.targetUrl)),timer;
  title.oninput=()=>{custom=!!title.value.trim();};
  url.oninput=()=>{
    if(!custom)title.value=autoName(url.value);
    clearTimeout(timer);
    timer=setTimeout(()=>{
      if(url.isConnected&&modal.open)url.previousElementSibling.outerHTML=siteIcon(url.value);
    },400);
  };
}
async function renderLinks(){const host=document.querySelector('#content');const p=new URLSearchParams({groupId:state.group??'',keyword:state.keyword,status:state.status,page:state.page,pageSize:20});const data=await api('/api/links?'+p);if(!host?.isConnected)return;if(state.page>1&&!data.records.length){state.page=Math.max(1,Math.ceil(data.total/20));return renderLinks();}state.links=data.records;state.total=data.total;document.querySelector('#content').innerHTML=`<div class="links-layout"><aside class="panel groups"><div class="row"><b>我的分组</b><button id="add-group" class="btn-link" aria-label="新建分组">＋</button></div>${state.groups.map(g=>`<div class="group ${String(g.id)===String(state.group)?'active':''}" data-group="${g.id}" draggable="${!g.isDefault}"><button class="select-group">${glyph('folder')}${esc(g.name)}</button><span>${g.linkCount}</span><button class="edit-group" title="管理分组">⋯</button></div>`).join('')}</aside><div class="panel"><div class="toolbar"><label class="find">${glyph("search")}<input type="search" aria-label="搜索短链接" id="search" placeholder="搜索名称、网址或短码" value="${esc(state.keyword)}"></label><select aria-label="链接状态" id="filter"><option value="">全部状态</option>${['ACTIVE','DISABLED','EXPIRED','DELETED'].map(s=>`<option value="${s}" ${s===state.status?'selected':''}>${statusNames[s]}</option>`).join('')}</select><button id="batch-create">批量创建</button><button id="create" class="primary">＋ 创建链接</button></div><div id="selection" class="selection" ${state.selected.size?'':'hidden'}>已选 <span id="selected-count">${state.selected.size}</span> 条 <button data-batch="move">移动</button> <button data-batch="enable">启用</button> <button data-batch="disable">停用</button> <button data-batch="delete" class="danger">删除</button> <button id="compare">对比</button></div>${data.records.length?`
  <div class="list-head"><label><input type="checkbox" id="select-all">全选本页</label><span>共 ${data.total} 条</span></div>
  ${data.records.map(linkRow).join('')}`:`
  <div class="empty">${glyph('brand')}<strong>${state.keyword||state.status?'没有符合条件的链接':'此分组暂无链接'}</strong>
  <button id="empty-action">${state.keyword||state.status?'清除筛选':'创建短链接'}</button></div>`}
  ${data.total>20||state.page>1?`<div class="pager"><button id="prev" ${state.page===1?'disabled':''}>上一页</button><span>${state.page} / ${Math.max(1,Math.ceil(data.total/20))}</span><button id="next" ${state.page*20>=data.total?'disabled':''}>下一页</button></div>`:''}</div></div>`;
 document.querySelectorAll('[data-group]').forEach(el=>{el.querySelector('.select-group').onclick=()=>{state.group=el.dataset.group;state.page=1;state.selected.clear();renderLinks().catch(e=>toast(e.message));};el.querySelector('.edit-group').onclick=()=>groupEditor(el.dataset.group);el.ondragstart=e=>e.dataTransfer.setData('text/plain',el.dataset.group);el.ondragover=e=>e.preventDefault();el.ondrop=async e=>{e.preventDefault();const from=e.dataTransfer.getData('text/plain'),to=el.dataset.group;const ids=state.groups.filter(g=>!g.isDefault).map(g=>String(g.id));if(!ids.includes(from)||!ids.includes(to))return;ids.splice(ids.indexOf(from),1);ids.splice(ids.indexOf(to),0,from);try{await send('/api/groups/order','PUT',{groupIds:ids});await loadGroups();await renderLinks();}catch(err){toast(err.message);await loadGroups();await renderLinks();}};});
 on('empty-action','click',()=>{
   if(!state.keyword&&!state.status)return linkEditor();
   state.keyword=state.status='';state.page=1;return renderLinks();
 });
 on('add-group','click',()=>open('新建分组',field('分组名称','name','','text',true),async f=>{await send('/api/groups','POST',{name:f.get('name')});await loadGroups();await renderLinks();}));on('create','click',()=>linkEditor());on('search','keydown',async e=>{if(e.key==='Enter'&&!e.isComposing){state.keyword=e.target.value;state.page=1;await renderLinks();}});on('search','input',e=>{if(!e.target.value&&state.keyword){state.keyword='';state.page=1;return renderLinks();}});on('filter','change',async e=>{state.status=e.target.value;state.page=1;await renderLinks();});on('prev','click',async()=>{state.page--;await renderLinks();});on('next','click',async()=>{state.page++;await renderLinks();});
 const selectUpdate=()=>{
   const all=document.querySelector('#select-all');
   if(all){
     const count=document.querySelectorAll('[data-select]:checked').length;
     all.checked=count===data.records.length;
     all.indeterminate=count>0&&!all.checked;
   }
   document.querySelector('#selection').hidden=!state.selected.size;document.querySelector('#selected-count').textContent=state.selected.size;};selectUpdate();document.querySelectorAll('[data-select]').forEach(b=>b.onchange=()=>{b.checked?state.selected.add(b.dataset.select):state.selected.delete(b.dataset.select);selectUpdate();});on('select-all','change',e=>{document.querySelectorAll('[data-select]').forEach(b=>{b.checked=e.target.checked;b.checked?state.selected.add(b.dataset.select):state.selected.delete(b.dataset.select);});selectUpdate();});
 for(const [attribute,action]of Object.entries({copy:copyLink,edit:l=>linkEditor(l),stats:async l=>{state.chosen=l;resetScroll();state.tab='analytics';state.scopeType='LINK';state.scopeId=l.id;state.range='LAST_7_DAYS';delete state.startDate;delete state.endDate;await render();},status:async l=>{await send('/api/links/'+l.id+'/status','PATCH',{status:l.status==='DISABLED'?1:0});await renderLinks();},delete:async l=>{open('删除短链接',`<p>${esc(l.name)}</p><p>确认删除？</p>`,async()=>{await send('/api/links/'+l.id,'DELETE',{});await loadGroups();state.selected.delete(String(l.id));await renderLinks();},'确认删除');form.querySelector('#submit').className='danger';}})){document.querySelectorAll(`[data-${attribute}]`).forEach(b=>b.onclick=async()=>{try{await action(state.links.find(l=>String(l.id)===b.dataset[attribute]),b);}catch(e){toast(e.message);}});}
 document.querySelectorAll('[data-batch]').forEach(b=>b.onclick=async()=>{try{const op=b.dataset.batch;if(op==='move'){open('移动链接',`<label>目标分组<select name="groupId">${options(state.groups,state.group)}</select></label>`,async f=>{await send('/api/links/batch/move','POST',{linkIds:[...state.selected],groupId:f.get('groupId')});state.selected.clear();await loadGroups();await renderLinks();});return;}if(op==='delete'&&!confirm('永久删除选中的链接？'))return;await send('/api/links/batch/'+(op==='delete'?'delete':'status'),'POST',{linkIds:[...state.selected],status:op==='enable'?1:0});state.selected.clear();await loadGroups();await renderLinks();}catch(e){toast(e.message);}});
 on('compare','click',async()=>{const result=await send('/api/analytics/compare','POST',{linkIds:[...state.selected],range:state.range});open('渠道对比',`<table><tr><th>链接</th><th>PV</th><th>UV</th></tr>${result.map(r=>`<tr><td>${esc(r.name)}</td><td>${r.overview.pv}</td><td>${r.overview.uv}</td></tr>`).join('')}</table>`,async()=>{},'关闭');});
 on('batch-create','click',()=>open('批量创建链接',`<label>链接列表<textarea name="items" required placeholder="https://example.com"></textarea></label>`,async f=>{const items=f.get('items').trim().split('\n').map(line=>{const parts=line.split('\t'),targetUrl=parts.pop().trim();return {name:parts[0]?.trim()||autoName(targetUrl),targetUrl,groupId:state.group};});await send('/api/links/batch','POST',{items});await loadGroups();await renderLinks();toast(`已创建${items.length}条链接`);},'批量创建'));
}
function scopeParams(){const p={scopeType:state.scopeType,scopeId:state.scopeId||state.group,range:state.range};if(state.range==='CUSTOM'){p.startDate=state.startDate;p.endDate=state.endDate;}return p;}
function chart(rows){if(!rows.length)return '<div class="empty">暂无访问数据</div>';const max=Math.max(1,...rows.map(r=>Number(r.pv))),width=700,height=200;let points=rows.map((r,i)=>`${20+i*(width-40)/Math.max(1,rows.length-1)},${height-15-Number(r.pv)/max*(height-35)}`);return `<svg class="chart" viewBox="0 0 ${width} ${height+30}" role="img" aria-label="访问趋势"><defs><linearGradient id="fade" x2="0" y2="1"><stop stop-color="#807aff" stop-opacity=".45"/><stop offset="1" stop-color="#807aff" stop-opacity="0"/></linearGradient></defs>${[20,75,130,185].map(y=>`<line x1="20" x2="680" y1="${y}" y2="${y}" stroke="#e6e6ef" stroke-dasharray="5 5"/>`).join("")}<path class="area" d="M20,${height} L${points.join(' L')} L${width-20},${height} Z"/><path d="M${points.join(' L')}"/>${points.map((pt,i)=>`<circle cx="${pt.split(',')[0]}" cy="${pt.split(',')[1]}" r="4"><title>${esc(rows[i].bucket)} · ${Number(rows[i].pv)} PV</title></circle>`).join('')}<text x="20" y="225" fill="#7b8d7f" font-size="16">${esc(rows[0].bucket)}</text><text x="680" y="225" text-anchor="end" fill="#7b8d7f" font-size="16">${esc(rows.at(-1).bucket)}</text></svg>`;}
function hourly(items){
  const values=Array(24).fill(0);
  for(const item of items){
    const h=Number(item.value);
    if(Number.isInteger(h)&&h>=0&&h<24)values[h]=Number(item.pv);
  }
  const step=Math.max(1,Math.ceil(Math.max(...values)/4));
  const ticks=Math.max(2,Math.ceil(Math.max(...values)/step));
  const max=ticks*step;
  return `<div class="hour-chart">
    <div class="axis">${Array.from({length:ticks+1},(_,i)=>`<span>${max-step*i}</span>`).join('')}</div>
    <div class="plot" style="--ticks:${ticks}">
      ${values.map((pv,h)=>`<button type="button" class="column" aria-label="${h} 点，${pv} 次访问" style="--level:${pv/max*100}%;--delay:${h*16}ms">
        <i></i><span>${h}</span><output>${String(h).padStart(2,'0')}:00 · ${pv}</output>
      </button>`).join('')}
    </div>
  </div>`;
}

function bars(items){const max=Math.max(1,...items.map(x=>Number(x.pv)));return items.length?items.map(r=>`<div class="bar-row"><span title="${esc(r.value)}">${esc(String(r.value).slice(0,15))}</span><span class="bar"><i style="width:${Number(r.pv)/max*100}%"></i></span><b>${r.pv}</b></div>`).join(''):'<div class="empty">暂无数据</div>';}
function linkLabel(link){
  return link ? esc(link.name)+' · '+esc(link.shortUrl.replace('https://','')) : '选择短链接';
}
function chooseLink(){
  open('选择短链接',`<input id="find-link" type="search" aria-label="搜索短链接" placeholder="搜索名称、网址或短码" autofocus>
    <div id="matches"></div><div class="pager"><button type="button" id="prev-match">上一页</button><button type="button" id="next-match">下一页</button></div>`,async()=>{});
  form.querySelector('#submit').hidden=true;
  form.onsubmit=e=>e.preventDefault();
  const input=form.querySelector('#find-link'),list=form.querySelector('#matches'),more=form.querySelector('#next-match');
  const prev=form.querySelector('#prev-match');
  let page=1,version=0,timer;
  async function search(){
    const ticket=++version;
    prev.disabled=more.disabled=true;
    try{
      const result=await api('/api/links?'+new URLSearchParams({keyword:input.value.trim(),page,pageSize:20}));
      if(ticket!==version||!list.isConnected)return;
      list.scrollTop=0;list.textContent=result.records.length?'':'没有匹配的短链接';
      for(const link of result.records){
        const row=document.createElement('button');
        row.type='button';
        row.innerHTML=glyph('brand')+'<span>'+linkLabel(link)+'</span>';
        row.setAttribute('aria-pressed',String(link.id)===String(state.scopeId));
        row.onclick=()=>{
          modal.close();
          state.scopeType="LINK";
          state.scopeId=link.id;
          state.chosen=link;
          renderAnalytics().catch(e=>toast(e.message));
        };
        list.append(row);
      }
      more.hidden=page*20>=result.total;
      prev.hidden=page===1;
    }catch(e){if(ticket===version){list.textContent=e.message;page=1;prev.hidden=more.hidden=true;}}
    finally{if(ticket===version)prev.disabled=more.disabled=false;}
  }
  input.oninput=()=>{
    version++;
    clearTimeout(timer);
    page=1;
    list.textContent='正在搜索…';
    prev.disabled=more.disabled=true;
    timer=setTimeout(search,230);
  };
  prev.hidden=more.hidden=true;
  more.onclick=()=>{page++;search();};
  prev.onclick=()=>{page--;search();};
  modal.addEventListener('close',()=>{clearTimeout(timer);version++;},{once:true});
  search();
}
let reportVersion=0;
async function renderAnalytics(){
  const version=++reportVersion;
  const selected=[...state.links,state.chosen].find(l=>l&&String(l.id)===String(state.scopeId));
  const host=document.querySelector('#content');const scope=scopeParams(),p=new URLSearchParams(scope),[report,logs]=await Promise.all([api('/api/analytics/report?'+p),api('/api/analytics/logs?'+p)]);if(!host?.isConnected||version!==reportVersion)return;const o=report.overview;document.querySelector('#content').innerHTML=`<div class="toolbar"><select aria-label="统计范围" id="scope-type"><option value="GROUP" ${state.scopeType==='GROUP'?'selected':''}>分组</option><option value="LINK" ${state.scopeType==='LINK'?'selected':''}>短链接</option></select>${state.scopeType==='GROUP'?`<select aria-label="统计对象" id="scope-id">${options(state.groups,state.scopeId)}</select>`:`<button id="scope-id" value="${esc(state.scopeId)}" aria-haspopup="dialog">${glyph("brand")}<span>${linkLabel(selected)}</span></button>`}<select aria-label="时间范围" id="range">${Object.entries({TODAY:'今天',YESTERDAY:'昨天',LAST_7_DAYS:'最近7天',LAST_30_DAYS:'最近30天',ALL:'累计',CUSTOM:'自定义'}).map(([v,n])=>`<option value="${v}" ${v===state.range?'selected':''}>${n}</option>`).join('')}</select>${state.range==='CUSTOM'?`${dateField('start',state.startDate,'开始日期')}${dateField('end',state.endDate,'结束日期')}`:''}<button id="refresh">${glyph("refresh")}刷新</button><button id="export-stats" class="primary">导出统计</button></div><div class="metrics">${[['PV','有效跳转',o.pv],['UV','浏览器访客',o.uv]].map(([n,d,v])=>`<div class="metric">${glyph(n==="PV"?"analytics":"user")}<span>${n} <span>${d}</span></span><strong>${Number(v).toLocaleString()}</strong></div>`).join('')}</div><div class="charts"><div class="panel"><h2>访问趋势 <span>PV</span></h2>${chart(report.trend)}</div><div class="panel"><h2>浏览器分布</h2>${bars(report.distributions.BROWSER.items)}</div></div><div class="charts"><div class="panel"><h2>设备分布</h2>${bars(report.distributions.DEVICE.items)}</div><div class="panel"><h2>访客关系</h2>${bars([{value:'新访客',pv:report.visitors.newUv},{value:'老访客',pv:report.visitors.returningUv}])}</div></div><div class="panel"><div class="toolbar"><h2>多维访问分析</h2><select aria-label="分析维度" id="dimension">${['HOUR','WEEKDAY','OS','SOURCE'].map(d=>`<option value="${d}">${({OS:"操作系统",SOURCE:"来源",HOUR:"24 小时",WEEKDAY:"星期"})[d]}</option>`).join('')}</select></div><div id="dimension-chart"><div class="loading"></div></div></div><div class="panel"><div class="toolbar"><h2>访问明细</h2><button id="export-logs">导出明细</button></div><div class="table-wrap"><table><thead><tr><th>时间</th><th>浏览器</th><th>设备</th><th>来源</th></tr></thead><tbody id="logs-body">${logRows(logs.records)}</tbody></table></div><div id="log-pages"></div></div>`;
 if(state.scopeType==="LINK")on("scope-id","click",chooseLink);
 const apply=async()=>{state.scopeType=document.querySelector('#scope-type').value;state.scopeId=document.querySelector('#scope-id').value;state.range=document.querySelector('#range').value;delete state.startDate;delete state.endDate;if(state.range==='CUSTOM'){state.startDate=document.querySelector('#start')?.value||businessToday();state.endDate=document.querySelector('#end')?.value||state.startDate;}await renderAnalytics();};on('scope-type','change',async e=>{delete state.startDate;delete state.endDate;state.range='LAST_7_DAYS';state.scopeType=e.target.value;state.scopeId=state.scopeType==='GROUP'?state.group:state.links[0]?.id??state.chosen?.id;if(!state.scopeId){e.target.value='GROUP';state.scopeType='GROUP';state.scopeId=state.group;chooseLink();return;}await renderAnalytics();});on('range','change',apply);on('scope-id','change',apply);on('refresh','click',apply);const dimension=document.querySelector('#dimension');
 const chartHost=document.querySelector('#dimension-chart');
 let query=0;
 async function draw(){
   const ticket=++query,kind=dimension.value;
   chartHost.setAttribute('aria-busy','true');
   try{
     const result=await api('/api/analytics/distribution?'+new URLSearchParams({...scope,dimensionType:kind,topN:kind==='HOUR'?24:10}));
     if(ticket!==query||!chartHost.isConnected)return;
     if(kind==='HOUR')chartHost.innerHTML=hourly(result.items);
     else if(kind==='WEEKDAY'){
       const counts=new Map(result.items.map(r=>[Number(r.value),r.pv]));
       chartHost.innerHTML=bars([...('一二三四五六日')].map((day,i)=>({value:'周'+day,pv:counts.get(i+1)||0})));
     }else chartHost.innerHTML=bars(result.items);
   }catch(err){
     if(ticket!==query)return;
     chartHost.innerHTML='<button type="button">重试</button>';
     chartHost.firstChild.onclick=draw;
     toast(err.message);
   }finally{if(ticket===query)chartHost.removeAttribute('aria-busy');}
 }
 dimension.onchange=draw;
 draw();
  for(const [id,type]of [['export-stats','STATISTICS'],['export-logs','ACCESS_LOGS']])on(id,'click',async()=>{await send('/api/exports','POST',{...scopeParams(),exportType:type});toast('已提交导出任务');if(state.tab==='exports')await renderExports();});
 const pages=[logs],body=host.querySelector('#logs-body'),pager=host.querySelector('#log-pages');
 function showPage(index){
   const current=pages[index];
   body.innerHTML=logRows(current.records)||'<tr><td colspan="4" class="empty">暂无访问</td></tr>';
   pager.innerHTML=index||current.hasMore?`<div class="pager">
     <button id="older-back" ${index?'':'disabled'}>上一页</button><span>${index+1}</span>
     <button id="older-next" ${current.hasMore?'':'disabled'}>下一页</button></div>`:'';
   on('older-back','click',()=>showPage(index-1));
   on('older-next','click',async e=>{
     if(!pages[index+1]){
       const btn=e.currentTarget;
       btn.disabled=true;
       try{
         pages[index+1]=await api('/api/analytics/logs?'+new URLSearchParams({...scope,cursor:current.nextCursor}));
         if(!btn.isConnected)return;
       }finally{btn.disabled=false;}
     }
     showPage(index+1);
   });
 }
 showPage(0);
}
function logRows(rows){return rows.map(r=>`<tr><td>${date(r.accessTime)}</td><td>${esc(r.browser)}</td><td>${esc(({Desktop:"电脑",Mobile:"手机",Tablet:"平板"})[r.device]||r.device)}</td><td>${esc(!r.sourceDomain||r.sourceDomain==="UNKNOWN"?"—":r.sourceDomain)}</td></tr>`).join('');}
let exportTimer,exportPage=1;async function renderExports(){clearTimeout(exportTimer);const host=document.querySelector('#content'),page=exportPage;const data=await api('/api/exports?page='+page+'&pageSize=20');if(!host?.isConnected||page!==exportPage)return;document.querySelector('#content').innerHTML=`<div class="panel"><div class="toolbar"><h2>${glyph("exports")} 导出任务</h2><button id="refresh-exports">刷新任务</button></div><div class="table-wrap"><table><tr><th>任务</th><th>状态</th><th>已处理行数</th><th>创建时间</th><th>文件有效期</th><th>操作</th></tr>${data.records.map(r=>`<tr><td>#${r.id}<div class="detail">${r.exportType==='ACCESS_LOGS'?'访问明细':'统计报表'}</div></td><td><span class="tag">${statusNames[r.status]??r.status}</span>${r.errorMessage?`<div class="detail">${esc(r.errorMessage)}</div>`:''}</td><td>${r.exportedRows}</td><td>${date(r.createdAt)}</td><td>${r.expireAt?date(r.expireAt):'—'}</td><td>${r.status==='SUCCESS'?`<a href="/api/exports/${r.id}/download">下载 XLSX</a>`:'—'}</td></tr>`).join('')}</table></div>${!data.records.length?'<div class="empty"><strong>暂无导出任务</strong></div>':''}<div class="toolbar"><button id="export-prev" ${page<=1?'disabled':''}>上一页</button><span>第 ${page} 页 · 共 ${data.total} 条</span><button id="export-next" ${page*20>=data.total?'disabled':''}>下一页</button></div></div>`;on('export-prev','click',()=>{exportPage--;return renderExports()});on('export-next','click',()=>{exportPage++;return renderExports()});on('refresh-exports','click',renderExports);if(data.records.some(r=>['RUNNING','PENDING'].includes(r.status)))exportTimer=setTimeout(()=>{if(state.tab==='exports')renderExports().catch(e=>toast(e.message));},4000);}
async function renderKeys(){const host=document.querySelector('#content'),data=await api('/api/api-keys');if(!host?.isConnected)return;document.querySelector('#content').innerHTML=`<div class="panel"><div class="toolbar"><h2>${glyph("keys")} API Keys</h2><button id="create-key" class="primary">＋ 创建 API Key</button></div><div class="table-wrap"><table><tr><th>名称 / Key 前缀</th><th>权限</th><th>状态</th><th>到期时间</th><th>操作</th></tr>${data.records.map(k=>`<tr><td>${esc(k.name)}<div class="detail">${esc(k.keyPrefix)}••••</div></td><td>${k.permission==='READ_WRITE'?'读写':'只读'}</td><td><span class="tag">${statusNames[k.effectiveStatus]??k.effectiveStatus}</span></td><td>${date(k.expireAt)}</td><td>${k.effectiveStatus==='ACTIVE'?`<button class="danger" data-revoke="${k.id}">撤销</button>`:'—'}</td></tr>`).join('')}</table></div></div><div class="panel"><h2>连接你的 Agent</h2><p>MCP 服务地址 <code>https://jobb.lol/mcp</code></p><h3>Claude Code</h3><pre>claude mcp add --transport http jobb https://jobb.lol/mcp \
  --header "Authorization: Bearer YOUR_API_KEY"</pre><h3>Codex</h3><pre>[mcp_servers.jobb]
url = "https://jobb.lol/mcp"
bearer_token_env_var = "JOBB_API_KEY"</pre></div>`;
 on('create-key','click',()=>open('创建 API Key',field('名称','name','','text',true)+`<label>权限<select name="permission"><option value="READ_ONLY">只读，推荐</option><option value="READ_WRITE">读写，可创建和修改链接</option></select></label>`+dateField('expireAt','','有效期'),async f=>{const p=Object.fromEntries(f);p.expireAt=p.expireAt?new Date(p.expireAt).toISOString():null;const key=await send('/api/api-keys','POST',p);modal.close();await renderKeys();setTimeout(()=>{open('保存 API 密钥',`<pre id="new-key">${esc(key.key)}</pre><button type="button" id="copy-key">复制密钥</button>`,async()=>{},'我已保存');on('copy-key','click',async()=>{await navigator.clipboard.writeText(key.key);toast('密钥已复制，请安全保存');});},0);},'生成密钥'));
 document.querySelectorAll('[data-revoke]').forEach(b=>b.onclick=async()=>{if(confirm('撤销此 Key？'))try{await send('/api/api-keys/'+b.dataset.revoke+'/revoke','POST',{});await renderKeys();}catch(e){toast(e.message);}});}

// 闭合曲线沿切线扫出扭转的椭圆截面，两个方向的索引在接缝处循环。
function infinityMesh(){
  const {sin,cos,PI,hypot}=Math;
  const rings=320,sides=48,count=rings*sides;
  const vertices=new Float32Array(count*6),indices=new Uint16Array(count*6);
  const cross=([a,b,c],[d,e,f])=>[b*f-c*e,c*d-a*f,a*e-b*d];
  const unit=v=>{const length=hypot(...v);return v.map(x=>x/length);};
  for(let i=0;i<rings;i++){
    const t=2*PI*i/rings;
    const center=[350*sin(t),148*sin(2*t),126*cos(t)];
    const tangent=unit([350*cos(t),296*cos(2*t),-126*sin(t)]);
    const side=unit(cross([0,0,1],tangent)),up=cross(tangent,side);
    const twist=.83*sin(2*t+.55)+.24;
    for(let j=0;j<sides;j++){
      const index=i*sides+j,angle=2*PI*j/sides;
      const w=74*cos(angle),h=47*sin(angle);
      const u=w*cos(twist)-h*sin(twist),v=w*sin(twist)+h*cos(twist);
      for(let k=0;k<3;k++)vertices[6*index+k]=center[k]+side[k]*u+up[k]*v;
      const right=i*sides+(j+1)%sides;
      const next=(index+sides)%count,diagonal=(right+sides)%count;
      indices.set([index,right,next,right,diagonal,next],6*index);
    }
  }
  // 截面随路径扭转，用曲面两条切线求真实法线。
  const delta=(a,b)=>[0,1,2].map(k=>vertices[6*a+k]-vertices[6*b+k]);
  for(let i=0;i<count;i++){
    const row=i-i%sides;
    const across=delta(row+(i+1)%sides,row+(i+sides-1)%sides);
    const along=delta((i+sides)%count,(i+count-sides)%count);
    vertices.set(unit(cross(across,along)),6*i+3);
  }
  return {vertices,indices};
}

function renderRing(gl){
  const program=gl.createProgram();
  function attach(type,source){
    const shader=gl.createShader(type);
    gl.shaderSource(shader,source);
    gl.compileShader(shader);
    gl.attachShader(program,shader);
    gl.deleteShader(shader);
  }
  attach(gl.VERTEX_SHADER,`
    attribute vec3 position,normal;
    uniform vec3 angles;
    uniform float lift;
    varying vec3 p,n;
    varying float shade;
    vec2 rotate2d(vec2 v,float angle){
      float c=cos(angle),s=sin(angle);
      return mat2(c,s,-s,c)*v;
    }
    vec3 rotate3d(vec3 v){
      v.yz=rotate2d(v.yz,angles.x);
      v.xz=rotate2d(v.xz,angles.y);
      v.xy=rotate2d(v.xy,angles.z);
      return v;
    }
    void main(){
      p=rotate3d(position);
      n=rotate3d(normal);
      shade=1.-.62*exp(-dot(position.xy,position.xy)/19000.)*smoothstep(0.,140.,-position.z);
      float w=1.-p.z/1340.;
      gl_Position=vec4(p.x/520.,(p.y+lift)/360.,-p.z/750.,w);
    }
  `);
  attach(gl.FRAGMENT_SHADER,`
    precision highp float;
    varying vec3 p,n;
    varying float shade;
    uniform float time;
    float band(float d,float width){return exp(-d*d/(width*width));}
    void main(){
      vec3 N=normalize(n),V=normalize(vec3(0.,0.,1340.)-p);
      vec3 R=reflect(-V,N);
      float rim=pow(1.-clamp(dot(N,V),0.,1.),3.);
      float tint=.5+.5*sin(p.x*.005+R.x*1.8+time*.42);
      vec3 dye=mix(vec3(.10,.23,.86),vec3(.49,.21,.98),tint);
      float light=dot(N,normalize(vec3(-.42,.85,.42)))*.5+.5;
      vec3 color=mix(vec3(.058,.045,.29),dye,smoothstep(.13,.97,light));
      // 模拟摄影棚弧形柔光箱与两侧冷暖轮廓光。
      float key=R.y-.32*R.x+.15*R.z-.54+.1*sin(time);
      color+=vec3(.41,.52,.65)*band(key,.27);
      color+=vec3(.64,.64,.56)*band(key,.112);
      color+=vec3(.24,.61,.84)*band(R.x+.38*R.z+.78,.18);
      color+=vec3(.65,.47,.66)*band(R.y+.24*R.x+.84,.157);
      color+=vec3(.24,.26,.39)*band(R.y+R.x*.21+.62,.045);
      color=mix(color,vec3(.86,.89,1.),rim*.93);
      gl_FragColor=vec4(color*shade,1.);
    }
  `);
  gl.linkProgram(program);
  if(!gl.getProgramParameter(program,gl.LINK_STATUS)){
    gl.deleteProgram(program);
    return null;
  }
  gl.useProgram(program);
  const {vertices,indices}=infinityMesh();
  function upload(target,data){
    const buffer=gl.createBuffer();
    gl.bindBuffer(target,buffer);
    gl.bufferData(target,data,gl.STATIC_DRAW);
    return buffer;
  }
  const mesh=upload(gl.ARRAY_BUFFER,vertices),faces=upload(gl.ELEMENT_ARRAY_BUFFER,indices);
  for(const [name,offset] of [['position',0],['normal',12]]){
    const id=gl.getAttribLocation(program,name);
    gl.enableVertexAttribArray(id);
    gl.vertexAttribPointer(id,3,gl.FLOAT,false,24,offset);
  }
  gl.enable(gl.DEPTH_TEST);
  gl.enable(gl.CULL_FACE);
  const angles=gl.getUniformLocation(program,'angles'),time=gl.getUniformLocation(program,'time'),lift=gl.getUniformLocation(program,'lift');
  return {
    draw(a,b,c,t){
      gl.viewport(0,0,gl.drawingBufferWidth,gl.drawingBufferHeight);
      gl.clear(gl.COLOR_BUFFER_BIT|gl.DEPTH_BUFFER_BIT);
      gl.uniform3f(angles,a,b,c);
      gl.uniform1f(time,t);
      gl.uniform1f(lift,12+10*Math.sin(t*1.45));
      gl.drawElements(gl.TRIANGLES,indices.length,gl.UNSIGNED_SHORT,0);
    },
    dispose(){
      gl.deleteBuffer(mesh);gl.deleteBuffer(faces);gl.deleteProgram(program);
    }
  };
}

// 无 WebGL 时保留平滑的矢量轮廓和点击动效。
function ringFallback(stage){
  stage.innerHTML=`<svg viewBox="0 0 1040 720" aria-hidden="true">
    <defs>
      <linearGradient id="glaze" x2=".32" y2="1">
        <stop stop-color="#3326c5"/><stop offset=".19" stop-color="#90cbff"/>
        <stop offset=".37" stop-color="#5859fb"/><stop offset=".68" stop-color="#301395"/>
        <stop offset=".89" stop-color="#ac74ff"/><stop offset="1" stop-color="#4932ed"/>
      </linearGradient>
      <linearGradient id="shine" gradientUnits="userSpaceOnUse" x1="482" y1="306" x2="558" y2="394">
        <stop stop-color="#4825d7"/><stop offset=".19" stop-color="#9fbaff"/>
        <stop offset=".28" stop-color="#f3ffff"/><stop offset=".46" stop-color="#7755ff"/>
        <stop offset=".82" stop-color="#211677"/><stop offset="1" stop-color="#ae80ff"/>
      </linearGradient>
      <radialGradient id="fade"><stop offset=".46" stop-color="white"/><stop offset="1" stop-color="white" stop-opacity="0"/></radialGradient>
      <mask id="crossing"><circle cx="520" cy="350" r="164" fill="url(#fade)"/></mask>
    </defs>
    <g transform="rotate(-12 520 350)" fill="none" stroke-width="116">
      <path stroke="url(#glaze)" d="M520 350C340 174 160 112 160 350S340 526 520 350 880 112 880 350 700 526 520 350Z"/>
      <path stroke="url(#shine)" mask="url(#crossing)" d="M160 350C160 588 340 526 520 350S880 112 880 350"/>
    </g></svg>`;
  stage.onclick=()=>{
    if(!reducedMotion.matches)stage.firstElementChild.animate(
      [{transform:'rotate(0)'},{transform:'rotate(360deg)'}],{duration:1300,easing:'ease-in-out'});
  };
  const sync=()=>{stage.disabled=reducedMotion.matches;};
  sync();
  reducedMotion.addEventListener('change',sync);
  return ()=>{
    reducedMotion.removeEventListener('change',sync);
    stage.onclick=null;
  };
}

function sculpture(stage){
  const canvas=stage.querySelector('canvas');
  const gl=canvas.getContext('webgl',{antialias:true,alpha:true});
  const ring=gl&&renderRing(gl);
  if(!ring)return ringFallback(stage);
  const {sin,cos,PI}=Math;
  const start=performance.now();
  let x=0,y=0,tx=0,ty=0,spin=-3000,last=0,frame,visible=true;
  function draw(now){
    const still=reducedMotion.matches;
    const progress=Math.min(1,Math.max(0,(now-spin)/1900));
    const t=still?0:(now-start)*.00065;
    const ease=1-Math.exp(-Math.max(0,now-last)/125);
    x=still?0:x+(tx-x)*ease;
    y=still?0:y+(ty-y)*ease;
    const turn=still?0:PI*(1-cos(PI*progress));
    const entrance=still?0:Math.pow(Math.max(0,1-t/.9),3);
    ring.draw(.16+.12*sin(t)+y*.46+turn-.84*entrance,
      -.15+.18*cos(t*.77)+x*.59+.65*entrance,.19+.07*sin(t*.62),t);
    last=now;
  }
  function loop(now){
    if(!stage.isConnected||!visible||reducedMotion.matches)return;
    if(now-last>15)draw(now);
    frame=requestAnimationFrame(loop);
  }
  function resize(){
    const width=Math.min(1800,Math.round(stage.clientWidth*Math.min(2,devicePixelRatio)));
    if(canvas.width!==width){canvas.width=width;canvas.height=Math.round(width*720/1040);}
    draw(performance.now());
  }
  const restart=()=>{
    cancelAnimationFrame(frame);
    spin=-3000;
    stage.disabled=reducedMotion.matches;
    resize();
    if(!stage.disabled&&visible)frame=requestAnimationFrame(loop);
  };
  const observer=new IntersectionObserver(([entry])=>{
    visible=entry.isIntersecting;
    cancelAnimationFrame(frame);
    if(visible)loop(performance.now());
  });
  const size=new ResizeObserver(resize);
  observer.observe(stage);
  size.observe(stage);
  stage.onpointermove=e=>{
    if(reducedMotion.matches||e.pointerType==='touch')return;
    const box=stage.getBoundingClientRect();
    tx=(e.clientX-box.left)/box.width-.5;ty=(e.clientY-box.top)/box.height-.5;
  };
  stage.onpointerleave=()=>{tx=ty=0;};
  stage.onclick=()=>{if(performance.now()-spin>1900)spin=performance.now();};
  reducedMotion.addEventListener('change',restart);
  function dispose(){
    cancelAnimationFrame(frame);observer.disconnect();size.disconnect();
    reducedMotion.removeEventListener('change',restart);
    stage.onpointermove=stage.onpointerleave=stage.onclick=null;
    canvas.removeEventListener('webglcontextlost',fallback);
    ring.dispose();
  }
  function fallback(){dispose();releaseScene=ringFallback(stage);}
  canvas.addEventListener('webglcontextlost',fallback);
  restart();
  return dispose;
}
// 官网示例只在浏览器中演示，三屏共用同一个活动和访问序列。
function bindDemo(id,render){
  const group=app.querySelector('#'+id+' .segments');
  const controls=[...group.children];
  group.style.setProperty('--count',controls.length);
  function select(index){
    group.style.setProperty('--choice',index);
    controls.forEach((button,i)=>button.setAttribute('aria-pressed',i===index));
    render(index);
  }
  controls.forEach((button,i)=>button.onclick=()=>select(i));
  select(0);
}

function linkDemo(campaign){
  const from=app.querySelector('.source-demo'),to=app.querySelector('.result-demo');
  const prism=app.querySelector('.prism');
  const entries=[campaign,{path:'poster',code:'Poster26'},{path:'lookbook',code:'LookBook'}];
  const chip=(icon,label,i=0)=>`<div style="--i:${i}">${glyph(icon)}<span>${label}</span></div>`;
  const links=entries.map(({code},i)=>chip('brand','jobb.lol/'+code,i)).join('');
  bindDemo('product',mode=>{
    const replay=()=>{
      if(mode===0){
        from.innerHTML=chip('brand',campaign.path);
        to.innerHTML=chip('brand','jobb.lol/'+campaign.code);
      }else if(mode===1){
        from.innerHTML=links;
        to.innerHTML=chip('folder',campaign.name+' · 3 条');
      }else{
        from.innerHTML=entries.map(({path},i)=>chip('brand',i?'example.com/'+path:path,i)).join('');
        to.innerHTML=links;
      }
      if(!reducedMotion.matches&&prism.closest('.in-view')){
        prism.querySelector('span').animate([
          {transform:'translateY(0)'},{transform:'translateY(-16%) rotateY(180deg)'},{transform:'rotateY(360deg)'}
        ],{duration:860,easing:'cubic-bezier(.3,.65,.25,1)'});
      }
    };
    replay();
    prism.onclick=replay;
  });
}

function trendDemo(hours,week,days){
  const plot=app.querySelector('.plot'),slider=plot.querySelector('input');
  const probe=plot.querySelector('.probe'),caption=probe.querySelector('b');
  bindDemo('insight',weekly=>{
    const values=weekly?week:hours;
    const labels=weekly?days:hours.map((_,i)=>String(i).padStart(2,'0')+':00');
    const max=Math.max(...values),last=values.length-1;
    const step=1000/last;
    const points=values.map((value,i)=>[step*i,278-194*value/max]);
    // 用相邻斜率的调和平均值平滑折线，峰谷处取水平切线，避免过冲。
    const slopes=points.map(([,y],i)=>{
      if(i===0)return points[1][1]-y;
      if(i===last)return y-points[i-1][1];
      const a=y-points[i-1][1],b=points[i+1][1]-y;
      return a*b>0?2*a*b/(a+b):0;
    });
    let path=`M${points[0]}`;
    for(let i=1;i<=last;i++){
      const [x,y]=points[i],prev=points[i-1][1];
      path+=` C${x-2*step/3} ${prev+slopes[i-1]/3} ${x-step/3} ${y-slopes[i]/3} ${x} ${y}`;
    }
    plot.querySelector('.plot-ink').innerHTML=`
      <svg viewBox="0 0 1000 300" preserveAspectRatio="none">
        <defs>
          <linearGradient id="line"><stop stop-color="#3475f7"/><stop offset=".6" stop-color="#5541ed"/><stop offset="1" stop-color="#b33ee3"/></linearGradient>
          <linearGradient id="tide" x2="0" y2="1"><stop stop-color="#6352fc" stop-opacity=".42"/><stop offset="1" stop-color="#6b8bff" stop-opacity=".02"/></linearGradient>
        </defs>
        <path fill="url(#tide)" d="${path} V300 H0Z"/>
        <path fill="none" stroke="url(#line)" stroke-width="4" vector-effect="non-scaling-stroke" d="${path}"/>
      </svg>`;
    app.querySelector('.ticks').innerHTML=labels.map((label,i)=>
      weekly||[0,6,12,18,23].includes(i)?`<span style="left:${i/last*100}%">${label}</span>`:'').join('');
    function show(i){
      i=Math.min(last,Math.max(0,i));
      slider.value=i;
      const label=labels[i]+' · '+values[i].toLocaleString('zh-CN')+' 次';
      slider.setAttribute('aria-valuetext',label);
      probe.style.left=i/last*100+'%';
      probe.style.top=points[i][1]/3+'%';
      caption.textContent=label;
      caption.style.setProperty('--shift',(0.5-i/last)*100+'%');
    }
    slider.max=last;
    slider.oninput=()=>show(slider.valueAsNumber);
    slider.onpointermove=e=>{
      if(e.pointerType==='mouse'&&!e.buttons)show(Math.round(e.offsetX/slider.clientWidth*last));
    };
    show(values.indexOf(max));
  });
}

function integrationDemo(campaign,week,days){
  const body=app.querySelector('.console-body');
  const peak=Math.max(...week),day=days[week.indexOf(peak)];
  const payload={name:campaign.name,targetUrl:'https://'+campaign.path};
  const request=JSON.stringify(payload,null,2);
  const formatted=Object.entries(payload).map(([key,value])=>
    `  "${key}": <em>${esc(JSON.stringify(value))}</em>`).join(',\n');
  bindDemo('connect',mcp=>{
    body.innerHTML=mcp?`
      <div class="exchange">
        <div class="question">${campaign.name}这周哪天访问最多？</div>
        <div class="answer">${glyph('nodes')}<span>${day}最高，共 <strong>${peak.toLocaleString('zh-CN')}</strong> 次访问。</span></div>
        <div class="mini-week">${week.map((v,i)=>`<i style="height:${v/peak*100}%;--i:${i}" class="${v===peak?'peak':''}"></i>`).join('')}</div>
      </div>
      <div class="console-foot">https://jobb.lol/mcp<button aria-label="复制 MCP 地址">${glyph('copy')}</button></div>`:`
      <div class="api-demo">
        <div><strong>POST</strong> /api/links</div>
        <pre>{\n${formatted}\n}</pre>
      </div>
      <div class="console-foot"><span>${glyph('done')}jobb.lol/${campaign.code}</span><button aria-label="复制请求体 JSON">${glyph('copy')}JSON</button></div>`;
    const copy=body.querySelector('button');
    let resetCopy;
    copy.onclick=async()=>{
      try{
        await navigator.clipboard.writeText(mcp?'https://jobb.lol/mcp':request);
        copy.innerHTML=glyph('done')+'已复制';
        clearTimeout(resetCopy);
        resetCopy=setTimeout(()=>{copy.innerHTML=glyph('copy')+(mcp?'':'JSON');},1700);
      }catch{toast('复制失败，请检查剪贴板权限');}
    };
  });
}

function setupDemos(campaign){
  const hours=[104,80,51,34,56,112,149,332,410,306,482,542,731,623,380,416,538,685,845,1028,878,734,461,239];
  const week=[5123,8376,6052,9403,12461,8980,hours.reduce((a,b)=>a+b,0)];
  const days=Array.from('一二三四五六日',d=>'周'+d);
  linkDemo(campaign);
  trendDemo(hours,week,days);
  integrationDemo(campaign,week,days);
}

let releaseScene;
function home(){
  const campaign={name:'夏季发布会',path:'example.com/summer?from=poster',code:'Summer26'};
  document.title='JOBB · 短链接平台';
  app.innerHTML=`<div class="site">
    <header class="mast"><a href="#home">${logo}</a>
      <nav><a href="#product">${glyph("brand")}链接管理</a><a href="#insight">${glyph("analytics")}访问分析</a><a href="#connect">${glyph("keys")}开发接入</a></nav>
      <a class="cta" href="#workspace">${state.user?'进入工作台':'登录'}</a>
    </header>
    <main>
      <section class="showcase">
        <div class="intro"><h1>短链接，<br><span>无限可能。</span></h1>
        <div class="choices"><a class="cta" href="#workspace">进入工作台${glyph("arrow")}</a><a href="#product">探索功能</a></div></div>
        <button class="cosmos" aria-label="旋转无限环"><canvas aria-hidden="true"></canvas></button>
      </section>
      <section id="product" class="feature" aria-labelledby="product-title">
        <h2 id="product-title">长网址，<span>短着发。</span></h2>
        <div class="segments" role="group" aria-label="链接管理演示">
          <button>缩短网址</button><button>分组管理</button><button>批量创建</button>
        </div>
        <div class="converter">
          <svg class="streams" viewBox="0 0 1200 400" preserveAspectRatio="none" aria-hidden="true">
            <defs><linearGradient id="current"><stop stop-color="#6ea1ff" stop-opacity="0"/><stop offset=".32" stop-color="#69baff"/><stop offset=".55" stop-color="#7252ff"/><stop offset=".76" stop-color="#b05afb"/><stop offset="1" stop-color="#b05afb" stop-opacity="0"/></linearGradient></defs>
            ${Array.from({length:11},(_,i)=>{
              const y=(i-5)*35;
              const path=`M0 ${200+y*.46} C290 ${200+y*1.85} 355 ${200+y*.14} 600 200 S945 ${200-y*1.85} 1200 ${200-y*.46}`;
              return `<path d="${path}"/><path class="spark" pathLength="100" d="${path}" style="animation-delay:-${i*.73}s"/>`;
            }).join('')}
          </svg>
          <div class="source-demo"></div>
          <button class="prism" aria-label="重播链接演示"><span><img src="${document.querySelector('link[rel=icon]').href}" alt=""></span></button>
          <div class="result-demo" aria-live="polite"></div>
        </div>
      </section>
      <section id="insight" class="feature" aria-labelledby="insight-title">
        <h2 id="insight-title">看见每一次<span>跳转。</span></h2>
        <div class="trend-demo">
          <div class="trend-head">
            <div>${glyph('brand')}${campaign.code} · 访问示例</div>
            <div class="segments" role="group" aria-label="访问周期"><button>24 小时</button><button>7 天</button></div>
          </div>
          <div class="plot">
            <div class="plot-ink" aria-hidden="true"></div>
            <div class="probe" aria-hidden="true"><b></b></div>
            <input type="range" min="0" step="1" aria-label="查看分时访问量">
          </div>
          <div class="ticks" aria-hidden="true"></div>
        </div>
      </section>
      <section id="connect" class="feature" aria-labelledby="connect-title">
        <div class="dev-scene">
          <div class="dev-title">
            <h2 id="connect-title">用代码创建，<br><span>向 AI 提问。</span></h2>
            <a class="cta" href="#workspace">进入工作台${glyph("arrow")}</a>
          </div>
          <div class="console-demo">
            <div class="segments" role="group" aria-label="接入示例">
              <button>${glyph('keys')}REST API</button><button>${glyph('nodes')}MCP</button>
            </div>
            <div class="console-body"></div>
          </div>
        </div>
      </section>
    </main>
    <footer><a href="#home">${logo}</a><a href="#home">回到顶部</a></footer>
  </div>`;
  setupDemos(campaign);
  releaseScene=sculpture(app.querySelector('.cosmos'));
  trackSections();
}

const reducedMotion=matchMedia('(prefers-reduced-motion: reduce)');
let travel=0;
function cancelTravel(){
  if(travel)requestAnimationFrame(trackSections);
  cancelAnimationFrame(travel);
  travel=0;
}
function highlight(id){
  const nav=document.querySelector('.site nav');
  if(!nav)return;
  nav.querySelectorAll('a').forEach(link=>{
    if(link.hash==='#'+id){
      link.setAttribute('aria-current','location');
      nav.style.setProperty('--left',link.offsetLeft+'px');
      nav.style.setProperty('--width',link.offsetWidth+'px');
    }else link.removeAttribute('aria-current');
  });
}
function trackSections(){
  if(!document.querySelector('.site'))return;
  const sections=document.querySelectorAll('.feature');
  let active;
  for(const section of sections){
    const rect=section.getBoundingClientRect();
    section.classList.toggle('in-view',rect.top<innerHeight&&rect.bottom>0);
    if(rect.top<Math.max(innerHeight*.47,150))active=section;
  }
  if(!travel)highlight(scrollY+innerHeight>=document.documentElement.scrollHeight-2?'connect':active?.id);
}
function glide(id){
  cancelTravel();
  const section=['product','insight','connect'].includes(id)?document.getElementById(id):null;
  const from=scrollY;
  const top=section?from+section.getBoundingClientRect().top-document.querySelector('.mast').offsetHeight:0;
  const distance=Math.min(document.documentElement.scrollHeight-innerHeight,top)-from;
  const duration=Math.min(1100,500+Math.abs(distance)*.26);
  const start=performance.now();
  highlight(id);
  if(!section&&!distance)return;
  function frame(now){
    const t=reducedMotion.matches?1:Math.max(0,Math.min(1,(now-start)/duration));
    scrollTo({top:from+distance*t*t*(3-2*t),behavior:'instant'});
    if(t<1){travel=requestAnimationFrame(frame);return;}
    travel=0;
    trackSections();
    if(!section)return;
    section.tabIndex=-1;
    section.focus({preventScroll:true});
  }
  travel=requestAnimationFrame(frame);
}
for(const event of ['wheel','touchstart','pointerdown','keydown'])window.addEventListener(event,cancelTravel,{passive:true});
for(const event of ['scroll','resize'])window.addEventListener(event,trackSections,{passive:true});
document.addEventListener('click',e=>{
  const account=document.querySelector('.account[open]');
  if(account&&!account.contains(e.target.closest('summary')))account.open=false;
  const link=e.target.closest('.site a[href^="#"]');
  if(!link||link.hash==='#workspace'||e.ctrlKey||e.metaKey||e.shiftKey||e.altKey)return;
  e.preventDefault();
  if(location.hash!==link.hash)history.pushState(null,'',link.hash);
  glide(link.hash.slice(1));
});
document.addEventListener('keydown',e=>{
  const account=document.querySelector('.account[open]');
  if(e.key==='Escape'&&account){
    account.open=false;
    account.querySelector('summary').focus();
  }
});
function resetScroll(){
  cancelTravel();
  scrollTo({top:0,behavior:'instant'});
}

async function route(){
  document.querySelector('.calendar')?.close();
  modal.close();
  clearTimeout(exportTimer);
  const hash=location.hash.slice(1);
  if(hash!=='workspace'){
    if(!document.querySelector('.site')||!releaseScene)home();
    glide(hash);
    return;
  }
  releaseScene?.();releaseScene=null;
  resetScroll();
  document.title='JOBB · 工作台';
  try{
    state.user=await api('/api/auth/me');
    await loadGroups();
    if(location.hash==='#workspace')await render();
  }catch(e){
    if(location.hash==='#workspace')await login();
  }
}
document.addEventListener('click',e=>{
  const button=e.target.closest('button,.cta');
  if(!button||reducedMotion.matches)return;
  const box=button.getBoundingClientRect();
  if(button.closest('.calendar'))return;
  const ring=document.createElement('i');
  ring.className='tap';
  ring.style.left=(e.detail?e.clientX:box.left+box.width/2)+'px';
  ring.style.top=(e.detail?e.clientY:box.top+box.height/2)+'px';
  (modal.open?modal:document.body).append(ring);
  setTimeout(()=>ring.remove(),540);
},true);
window.addEventListener('hashchange',route);
route();
