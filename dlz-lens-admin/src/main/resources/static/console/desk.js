'use strict';
// Route state is shareable. Credentials, bound values and trace contents stay out of URLs.
const $ = q => document.querySelector(q);
const main = $('main'), header = $('header'), modal = $('dialog'), menu = $('#menu'), stack = $('#stack');
const esc = v => String(v ?? '').replace(/[&<>"']/g, c => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));
const enc = encodeURIComponent;
const json = v => JSON.stringify(v, null, 2);
const unique = list => [...new Set(list.filter(Boolean))];
const params = data => new URLSearchParams(Object.entries(data).filter(([,v]) => v != null && v !== '')).toString();
const link = (page, data = {}) => '#' + page + '?' + params({appName:s.appName, range:s.range, ...data});
const go = (page, data) => {
    const next = link(page, data);
    if (next === location.hash) return render();
    location.hash = next;
};
const change = data => go(page, {...s,...data});
const pad = n => String(n).padStart(2,'0');
function date(ms,short=false) {
    if (!Number(ms)) return '—';
    const d = new Date(Number(ms));
    return (short ? '' : `${d.getFullYear()}-${pad(d.getMonth()+1)}-${pad(d.getDate())} `) +
        [d.getHours(),d.getMinutes(),d.getSeconds()].map(pad).join(':');
}
const duration = n => n == null ? '—' : n < 1000 ? n+' ms' : Number((n/1000).toFixed(3))+' s';
const attr = value => esc(JSON.stringify(value));
const action = (name,...args) => `data-act="${esc(name)}" data-args="${attr(args)}"`;
const btn = (name,label,ico='',args=[],style='',extra='') =>
    `<button type="button" ${action(name,...args)} class="${style}" ${extra}>${ico?icon(ico,16):''}${esc(label)}</button>`;
const opt = (val,name,current) => `<option value="${esc(val)}" ${String(val)===String(current)?'selected':''}>${esc(name)}</option>`;
const select = (key,options,val,css='',extra='') =>
    `<select name="${key}" class="${css}" ${extra}>${Object.entries(options).map(([k,v])=>opt(k,v,val)).join('')}</select>`;
const input = (name,hint,value='',other='') =>
    `<input name="${name}" placeholder="${esc(hint)}" aria-label="${esc(hint)}" value="${esc(value)}" ${other}>`;
const formValues = form => Object.fromEntries(new FormData(form));
const rid = () => Array.from(crypto.getRandomValues(new Uint32Array(4))).join('-');
const join = parts => parts.filter(Boolean).map(esc).join(' · ');
const kinds = {ALL:'全部',ERROR:'执行异常',BUSINESS_FAILURE:'业务失败',SLOW:'慢请求'};
const triggers = {HTTP:'HTTP',SCHEDULED:'定时',QUEUE:'队列',MESSAGE:'消息',EVENT:'事件',MANUAL:'手动'};
const levels = {ERROR:'错误',WARN:'警告',LOG:'日志'};
const version = t => t.buildVersion || t.buildId || '—';
const route = t => `<span class="route"><span class="method">${esc(t.requestMethod || t.method || triggers[t.triggerType] || '任务')}</span>${esc(t.routeTemplate || t.route || t.requestUrl || t.handler || t.entryMethodName || '未命名入口')}</span>`;
const tone = k => !k ? '' : k==='SLOW'?'warn':'bad';
const dot = k => `<span class="dot ${tone(k)}">${icon(k==='SLOW'?'clock':'close',15)}</span>`;
const table = (cols,rows,cls='scroll') => `<div class="${cls}"><table><thead><tr>${cols.map(c=>`<th>${c}</th>`).join('')}</tr></thead><tbody>${rows}</tbody></table></div>`;
const wideDesk=()=>document.body.classList.contains('wide');
const canSplit=()=>wideDesk()&&['issues','records','favorites','data','business'].includes(page);
const runLink = (t,eventId) => canSplit()?link(page,{...s,run:t.storyInstanceId,event:eventId}):
    link('detail',{appName:t.appName||s.appName,id:t.storyInstanceId,event:eventId});
const storyLink = (t,step) => link('business',{appName:t.appName,entryId:t.entryId,storyId:t.storyId,step});
const rowGo = url => `tabindex="0" data-go="${esc(url)}"`;
const themeKey = 'dlz-lens-mode';
const media = matchMedia('(prefers-color-scheme:dark)');
function theme() {
    const mode=localStorage.getItem(themeKey) || 'auto';
    document.documentElement.classList.toggle('dark',mode==='dark'||mode==='auto'&&media.matches);
    return mode;
}
function appearance() {
    document.body.classList.toggle('wide',localStorage.getItem('dlz-lens-layout')!=='simple');
    const density=localStorage.getItem('dlz-lens-density');
    document.body.dataset.density=['compact','loose'].includes(density)?density:'medium';
    theme();
}
appearance();
media.addEventListener('change',theme);
let page, s={}, auth, config, clients=[], apps=[], generation=0, detail, story, entry, preview, timer, monitor;
let following = false, watermark, templates=false, cutoff, favoriteTotal;
const actions = Object.create(null), forms = Object.create(null);
function message(text,button='',timeout=3600) {
    const el=$('#message');
    clearTimeout(timer);
    el.hidden=false;
    el.innerHTML=esc(text)+button;
    timer=setTimeout(()=>el.hidden=true,timeout);
}
function error(e) {
    if(e.name==='AbortError') return;
    const label=modal.open ? $('dialog .error') : $('.login .error');
    if(label) label.textContent=e.message;
    else message(e.message);
}
const run = fn => Promise.resolve().then(fn).catch(error);
async function api(path,query={},method='GET',body,values=false) {
    const headers={Accept:'application/json'};
    if(body) headers['Content-Type']='application/json';
    if(values) headers['X-Lens-Case-Sql']='true';
    const res=await fetch('api/'+path+'?'+params(query),{
        method,headers,credentials:'same-origin',cache:'no-store',body:body?JSON.stringify(body):undefined
    });
    if(res.status===401 && path!=='login') {
        login();
        throw new DOMException('登录已过期','AbortError');
    }
    const data=await res.json().catch(()=>({}));
    if(!res.ok) {
        const reason={400:'参数无效，请检查输入或筛选范围',401:'用户名或密码错误',403:'当前账号没有此操作权限',
            404:'记录不存在或已过保留期',409:'数据已发生变化，请刷新后重试',410:'操作已过期，请重新打开',429:'操作频繁，请稍后再试'};
        throw Error(reason[res.status] || data.error || '服务暂不可用，请稍后重试');
    }
    return data;
}
const write=(path,body,method='POST')=>api(path,{},method,body);
function login() {
    generation++;
    clearInterval(monitor);
    modal.close();
    menu.hidden=stack.hidden=$('#message').hidden=true;
    detail=story=entry=auth=null;
    clients=[];apps=[];
    header.innerHTML='';
    main.innerHTML=`<form id="login" class="card login space"><div class="brand">${logo} DLZ Lens</div>
        <label>用户名<input name="username" required autocomplete="username" autofocus></label>
        <label>密码<input name="password" type="password" autocomplete="current-password" required></label>
        <div class="bad error"></div><button class="primary">登录工作台</button></form>`;
    $('#login input').focus();
}
async function start() {
    auth=await api('auth-status');
    if(auth.authRequired&&!auth.authenticated) return login();
    config=await api('config');
    await render();
}
forms.login=async (f,values)=>{await write('login',values);await start();};
function openDialog(title,html,wide=false) {
    menu.hidden=stack.hidden=true;
    modal.className=wide?'wide':'';
    modal.innerHTML=`<div class="bar"><h2 id="dialog-title">${esc(title)}</h2>${btn('close','','close',[],'','aria-label="关闭"')}</div>
        <div class="space pad">${html}<div class="error bad" role="alert"></div></div>`;
    if(!modal.open) modal.showModal();
    modal.scrollTop=0;
}
modal.addEventListener('close',()=>{if(!modal.open)modal.innerHTML='';});
function openTray(title,html) {
    openDialog(title,html,true);
    if(wideDesk()) modal.classList.add('tray');
}
function popup(html,x,y,node=menu) {
    node.innerHTML=html;
    node.hidden=false;
    node.style.left=Math.max(6,Math.min(innerWidth-node.offsetWidth-8,x))+'px';
    node.style.top=Math.max(6,Math.min(innerHeight-node.offsetHeight-8,y))+'px';
}
const footer = (label,css='primary',disabled=false) =>
    `<footer>${btn('close','取消')}<button class="${css}" ${disabled?'disabled':''}>${esc(label)}</button></footer>`;
async function copy(value) {
    if(!value) return;
    try {await navigator.clipboard.writeText(value);}
    catch {
        const tmp=document.createElement('textarea');
        (modal.open?modal:document.body).append(tmp);
        tmp.value=value;
        tmp.select();
        const ok=document.execCommand('copy');
        tmp.remove();
        if(!ok) throw Error('浏览器未允许访问剪贴板，请手动复制');
    }
    if(modal.open) modal.close();
    message('已复制');
}
function clientStatus(name) {
    const nodes=clients.filter(c=>!c.demo&&(!name||c.appName===name));
    if(!nodes.length&&clients.some(c=>c.demo&&c.appName===name)) return '示例客户端 · 离线数据';
    const active=nodes.filter(c=>c.online);
    const modes=unique(active.map(c=>c.applied?.fullUntil>Date.now()?'FULL':c.applied?.level));
    const mode=active.some(c=>c.state==='PENDING')?'等待采集策略确认':
        active.some(c=>c.state==='CONFLICT')?'客户端 ID 冲突':modes.length===1?
        ({ERROR:'仅异常和业务失败',WARN:'仅异常和慢请求',LOG:'全量采集',FULL:'临时全量'})[modes[0]]:modes.length?'按客户端采集':'';
    return nodes.length?join([active.length+'/'+nodes.length+' 客户端在线',mode]):'暂无客户端心跳';
}
function searchBar(hint,term='') {
    return `<form class="search" id="search" role="search">${icon('search',16)}${input('keyword',hint,term,'type="search" maxlength="180" autocomplete="off"')}<kbd>/</kbd></form>`;
}
function nav() {
    const selected=['records','data','favorites','detail'].includes(page)?'records':page;
    const app=page==='home'?'':s.appName;
    header.innerHTML=`<div class="nav"><a class="brand" href="${esc(link('home',{appName:''}))}">${logo} DLZ Lens</a>
        <i class="sep"></i><label class="appPicker">${icon(app?'server':'apps',16)}
        <select class="flat service" data-change="appName" aria-label="应用">
        ${opt('','全部应用',app)}${apps.map(a=>opt(a,a,app)).join('')}</select></label>
        <nav class="tabs" aria-label="主导航">${Object.entries({home:'首页',issues:'问题排查',records:'执行跟踪',business:'业务分析'}).map(([k,name])=>
        `<a href="${esc(link(k,{appName:k==='home'?'':app}))}" ${selected===k?'class="on" aria-current="page"':''}>${name}</a>`).join('')}</nav>
        <div class="navTools">${page==='home'?btn('intro','接入应用','plus',[],'connectApp'):
        btn('capture',clientStatus(app),'',[],'clientState','title="采集设置"')}<i class="sep"></i>
        ${btn('settings','设置','settings',[],'gear','aria-label="设置"')}</div></div>`;
}
const ranges={'0.25':'最近 15 分钟','1':'最近 1 小时','6':'最近 6 小时','24':'最近 24 小时','168':'最近 7 天',all:'全部时间'};
function rangeSelect() {
    const custom=s.after||s.before;
    const choices=Object.keys(ranges).sort((a,b)=>(Number(a)||Infinity)-(Number(b)||Infinity));
    return `<label class="row appsRange">${icon('clock',15)}<select class="flat" name="range" data-change="range" aria-label="时间范围">
        ${choices.map(k=>opt(k,ranges[k],custom?'custom':s.range)).join('')}${custom?opt('custom','自定义时段','custom'):''}</select></label>`;
}
function query(extra={}) {
    const end=Number(s.to)||cutoff;
    const q={appName:s.appName,limit:500,from:s.range==='all'?null:end-3600000*Number(s.range || 1),to:end};
    if(s.after) q.from=new Date(s.after).getTime();
    if(s.before) q.to=new Date(s.before).getTime()+999;
    for(const key of ['issueKey','storyId','tableKey','instanceId','buildId','triggerType','keyword','method','endpoint',
        'distributedTraceId','finding','minDurationMs','maxDurationMs','status','completeness','dataSource','operation'])
        if(s[key]) q[key]=s[key];
    return {...q,...extra};
}
const tabs=(choices,current,handler,counts)=>`<div class="tabs">${Object.entries(choices).map(([k,name])=>
    `<button class="${k===current?'on':''}" ${action(handler,k)}>${name}${counts?`<span class="badge">${counts[k]||0}</span>`:''}</button>`).join('')}</div>`;
function scope(right='') {
    return right?'<div class="head moduleScope">'+right+'</div>':'';
}
function intro() {
    return `<div class="empty">${icon('plug',27)}<h2>接入应用，查看第一次执行</h2>
        <p class="muted">在 Spring Boot 3 项目中添加依赖，设置上报地址和令牌，然后发起一次请求。</p>
        <pre>${esc(`<dependency>
    <groupId>top.dlzio</groupId>
    <artifactId>dlz-lens-spring-boot3-starter</artifactId>
    <version>0.9.2</version>
</dependency>

DLZ_LENS_SERVER_URL=${location.origin}
DLZ_LENS_TOKEN=<与 Admin 一致的上报令牌>`)}</pre>
        <div class="row">${btn('example','查看示例现场','play',[],'primary')}${btn('refresh','刷新','refresh',[],'btn')}</div></div>`;
}
const empty=(title,sub,buttons='')=>`<div class="empty"><h2>${esc(title)}</h2><p class="muted">${esc(sub)}</p><div class="row">${buttons}</div></div>`;
async function issuesPage() {
    const kind=s.kind||'ALL';
    const r=await api('issues',query({kind}));
    const first=r.items[0]?.storyInstanceId;
    const selected=s.run||(!s.closed&&canSplit()&&innerWidth>1000?first:'');
    const list=r.items.map(t=>{
        const facts=(t.facts||[]).slice(0,t.kind==='BUSINESS_FAILURE'?3:2);
        const count=t.occurrenceCount;
        return `<div class="issue ${selected===t.storyInstanceId?'selected':''}" data-id="${esc(t.storyInstanceId)}"
            data-issue="${esc(t.issueKey)}" title="${join([...facts,t.location])}" ${rowGo(runLink(t))}>${dot(t.kind)}<div class="issueInfo">
            <div class="cause">${route(t)}</div>
            <div class="facts">${join([...facts,!s.appName?t.appName:''])}</div></div>
            <span class="issueMeta mono">${esc(t.location)}</span><span class="issueMeta">${esc(t.instanceId)}</span>
            <span class="issueMeta">${duration(t.totalCostMs)}</span><span class="issueMeta">${t.sqlCount} SQL</span>
            <div class="right"><time class="muted">${date(t.lastSeenAt,true)}</time>
            <button class="count" ${action('occurrences',t.issueKey,t.storyInstanceId)} title="查看同类执行">${count} 次</button></div></div>`;
    }).join('');
    return `<section class="card problems" data-first="${esc(selected)}">
        <div class="issueFind between">${searchBar('搜接口、异常、表名或现场 ID',s.keyword)}${rangeSelect()}</div>
        <div class="bar">${tabs(kinds,kind,'kind',r.counts)}<div class="actions">${btn('refresh','','refresh',[],'muted','aria-label="刷新问题列表"')}</div></div>
        <div class="issuesList">${list||(!apps.length?intro():empty('当前范围内没有'+(kind==='ALL'?'问题':kinds[kind]),
            '已检查 '+r.retainedCount+' 次执行。可调整时间范围，或查看全部执行记录。',
            btn('tab','查看执行记录','group',['records'],'btn')+btn('example','查看示例现场','play')))}</div></section>
        <footer class="between note issueFoot"><span>${r.executionCount} 次执行 · ${r.total} 个问题${r.total>500?' · 仅显示最近 500 个':''}</span>
        ${list&&wideDesk()?'<span><kbd>↑</kbd> <kbd>↓</kbd>　切换问题</span>':'<span>已合并同一入口、同一位置的同类问题</span>'}</footer>`;
}

function tabBar(favorites=favoriteTotal) {
    const period=page==='favorites'?'<small>全部时间</small>':rangeSelect();
    return `<div class="bar">${tabs({records:'执行记录',data:'数据访问',favorites:'已收藏'+(favorites==null?'':` <span class="badge">${favorites}</span>`)},page,'tab')}${period}</div>`;
}
const fav=t=>btn('favorite','',t.favorite?'starOn':'star',[t.storyInstanceId,!t.favorite],'',
    `title="${t.favorite?'取消收藏':'收藏'}" aria-label="${t.favorite?'取消收藏':'收藏'}"`);
const context=(type,app,id,saved=false)=>`data-context="${attr([type,app,id,saved])}"`;
const more=(type,app,id,saved=false)=>btn('more','','dots',[type,app,id,saved],'muted','aria-label="更多操作"');
const buildCell=t=>`<td class="runBuild" ${context('BUILD',t.appName,t.buildId)} title="${esc(t.buildId)}">${esc(version(t))}</td>`;
function rowsFor(list,short=false) {
    const columns=short?['执行时间 ↓','客户端','版本','耗时','操作']:
        ['','执行时间 ↓','接口 / 任务','执行结果','客户端','版本','耗时','操作'];
    return table(columns,list.map(t=>{
        const url=runLink(t,t.focusEventId);
        const result=join((t.facts||[]).slice(0,t.kind==='BUSINESS_FAILURE'?3:2))||(t.sqlCount?'执行了 '+t.sqlCount+' 条 SQL':t.httpStatus?'HTTP '+t.httpStatus:t.completeness==='OPEN'?'执行中':'执行结束');
        return `<tr data-id="${esc(t.storyInstanceId)}" ${rowGo(url)} ${context('EXECUTION',t.appName,t.storyInstanceId,t.favorite)}>
        ${short?'':`<td class="starCell">${fav(t)}</td>`}<td class="runTime">${date(t.startTime)}</td>
        ${short?'':`<td class="wrap runRoute">${route(t)}${!s.appName?` <small>${esc(t.appName)}</small>`:''}
            ${t.template?`<code>${esc(t.template)}</code> · ${t.matchCount} 次`:''}</td>
        <td class="wrap runResult ${tone(t.kind)}" title="${join([...(t.facts||[]),t.location])}">${t.kind?dot(t.kind):''}<span>${result}</span></td>`}
        <td class="runClient">${esc(t.instanceId || '—')}</td>${buildCell(t)}<td class="runCost">${duration(t.totalCostMs)}</td>
        <td class="runActions">${short?fav(t):''}<a href="${esc(url)}">查看详情 ${icon('chevron',13)}</a>
        ${more('EXECUTION',t.appName,t.storyInstanceId,t.favorite)}</td></tr>`;
    }).join(''),short?'scroll':'scroll logGrid');
}
const quickFilters={'':'全部',EXECUTION_ERROR:'执行失败',BUSINESS_FAILURE:'业务失败',SLOW:'慢调用',N_PLUS_ONE:'N+1'};
function filterForm(r) {
    const advanced=['triggerType','minDurationMs','maxDurationMs','distributedTraceId','status','method','endpoint','completeness','after','before'];
    const n=advanced.filter(key=>s[key]).length;
    const expand=s.more==='1';
    const field=(label,key,hint,attrs='')=>`<label>${label}${input(key,hint,s[key],attrs)}</label>`;
    const choice=(label,key,options)=>`<label>${label}${select(key,options,s[key],'','aria-label="'+label+'"')}</label>`;
    const instances=unique([...(r.instanceIds||[]),...clients.filter(c=>!s.appName||c.appName===s.appName).map(c=>c.instanceId),s.instanceId]);
    const builds=r.builds||{};
    const versions=unique([...Object.keys(builds),s.buildId]);
    const selectors=`${select('instanceId',{'':'全部客户端',...Object.fromEntries(instances.map(v=>[v,v]))},s.instanceId,'','aria-label="客户端"')}
        ${select('buildId',{'':'全部版本',...Object.fromEntries(versions.map(v=>[v,builds[v]&&builds[v]!==v?builds[v]+' · '+v:v]))},s.buildId,'','aria-label="版本"')}`;
    return `<form class="filters" id="filters">
        <div class="logFind">
        <label class="search">${icon('search',15)}${input('keyword','搜现场 ID、接口、客户端、表名或异常，空格组合查询',s.keyword,'class="grow" type="search"')}</label>
        ${btn('advanced','更多筛选'+(n?' ('+n+')':''),'adjust',[],'btn','aria-controls="advanced" aria-expanded="'+expand+'"')}
        <button class="primary">查询</button>${btn('reset','重置')}</div>
        <div id="advanced" ${expand?'':'hidden'}>
        <div class="logChoices">${selectors}</div>
        ${choice('触发来源','triggerType',{'':'全部来源',...triggers})}
        ${choice('请求方式','method',{'':'全部方法',...Object.fromEntries(unique(['GET','POST','PUT','PATCH','DELETE','HEAD','OPTIONS',s.method]).map(v=>[v,v]))})}
        ${field('HTTP 状态','status','如 500 或 5xx','list="logStatuses"')}
        <datalist id="logStatuses"><option>2xx</option><option>3xx</option><option>4xx</option><option>5xx</option></datalist>
        ${choice('采集完整性','completeness',{'':'全部',OPEN:'执行中',COMPLETE:'完整',PARTIAL:'部分',TIMED_OUT:'超时'})}
        ${choice('诊断','finding',{...quickFilters,'':'全部诊断',FAILED:'请求失败',ERROR:'事件异常',SLOW_METHOD:'慢方法',TX_HTTP_RISK:'事务内 HTTP 调用',LARGE_TRANSACTION:'大事务'})}
        ${field('接口 / 任务','endpoint','如 /order/list')}
        ${field('链路 ID（Trace ID）','distributedTraceId','精确匹配','title="完整链路 ID，区分大小写"')}
        <div class="costRange">耗时 (ms) ${input('minDurationMs','最小',s.minDurationMs,'type="number" min="0"')} 至 ${input('maxDurationMs','最大',s.maxDurationMs,'type="number" min="0"')}</div>
        <div class="dateRange">${field('开始时间','after','开始时间','type="datetime-local" step="1"')}
        ${field('截止时间','before','截止时间','type="datetime-local" step="1"')}<small>按执行开始时间筛选，采集仍在继续</small></div>
        </div></form>`;
}
async function recordsPage() {
    const r=await api('traces/search',query({favoriteOnly:page==='favorites',includeOptions:true}));
    if(page==='favorites') {
        return `<section class="card logPage">${tabBar()}
            <form id="savedSearch" class="between">${input('keyword','搜收藏中的接口、表名、客户端或现场 ID',s.keyword,'type="search"')}
            <div class="actions"><small>共 ${r.total} 条${r.total>500?'，仅展示最新 500 条':''}</small>
            <button class="btn">查询</button>${btn('reset','重置')}</div></form>
            ${r.traces.length?rowsFor(r.traces):empty(s.keyword?'没有匹配的收藏':'暂无收藏',
                s.keyword?'试试其他关键词。':'点击执行记录旁的星标即可收藏。',btn('tab','查看执行记录','sequence',['records'],'btn'))}
            <footer class="logFoot">已收藏的记录受保护，取消收藏后才能删除。</footer></section>`;
    }
    const label=s.issueKey?'同一问题的执行记录':s.tableKey?'访问该表的执行记录':s.distributedTraceId?'同一链路的执行':'';
    const fixed=s.to||s.before;
    const monitorTools=`<div class="actions" ${fixed?'hidden':''}><span id="incoming" data-mark="${r.watermark}"></span>
        ${btn('follow',following?'暂停跟随':'实时跟随',following?'pause':'play')}${btn('refresh','刷新','refresh')}</div>`;
    return `<section class="card logPage">${tabBar()}${filterForm(r)}
        <div class="between logShortcuts"><div class="actions">${Object.entries(quickFilters).map(([k,title])=>
            btn('quick',title,'',[k],k===(s.finding||'')?'active':'','aria-pressed="'+(k===(s.finding||''))+'"')).join('')}</div>
            ${s.to&&!s.before?btn('resumeLive','恢复实时','play'):monitorTools}</div>
        ${label?`<div class="scopeLabel">${btn('back','返回','back')}${esc(label)}</div>`:''}
        ${r.traces.length?rowsFor(r.traces):!apps.length?intro():empty('未找到执行记录',
        '可调整筛选条件，或检查客户端是否已连接。',btn('reset','清空筛选','refresh'))}
        <footer class="logFoot">共 ${r.total} 条${r.total>500?'，仅显示最新 500 条，缩小范围可查更早记录':''} ·
        ${s.before?'历史查询':s.to?'截至 '+date(s.to):following&&!s.run?'每 3 秒检查新执行':'已暂停跟随'}</footer></section>`;
}
async function updateRecords(gen) {
    const scroll=$('.logGrid');
    if(detail || gen!==generation || document.hidden || modal.open || !menu.hidden || !$('#incoming')) return;
    const data=await api('traces/search',query({favoriteOnly:page==='favorites',limit:1,sinceWatermark:watermark,to:Date.now()}));
    if(gen!==generation || !data.newCount) return;
    if(following && !scroll?.scrollTop && !document.activeElement.closest('form') && !modal.open && menu.hidden) return render(true);
    $('#incoming').innerHTML=btn('refresh',data.newCount+' 条新执行','up',[],'btn');
}
const sqlLine=(statement,template)=>`<code>${esc(statement?.sql || template)}</code>
    ${statement?.sql?'':`<small>${esc(statement?.unavailable||'仅有模板')}</small>`}`;
async function dataPage() {
    const tables=s.mode==='tables';
    const q=query({workbench:true,sort:s.sort||'count',tableName:s.tableName});
    const split=wideDesk(), key=tables?s.table:s.digest;
    q.sqlKeyword=s.keyword;
    delete q.keyword;
    const [list,related]=await Promise.all([
        (!key||split)?api(tables?'sql/tables':'digests',q):null,
        key?api((tables?'sql/tables/':'digests/')+enc(key)+'/executions',q,'GET',null,true):null
    ]);
    let content='',panel='';
    if(related) {
        const r=related;
        const template=!tables&&r.executions[0]?.template;
        panel=`<div class="space pad"><div class="between"><div class="row">
            ${btn('resetDigest',split?'关闭':'返回热点 SQL',split?'close':'back')}<b>${tables?'访问该表的执行记录':'关联现场'} <span class="badge">${r.total}</span></b></div>
            <span class="muted">${r.storyCount} 个故事 · SQL 执行 ${r.sqlCount} 次 · 耗时合计 ${duration(r.sqlCostMs)}</span></div>
            ${template?`<div class="row inset"><code class="grow">${esc(template)}</code>${btn('copyText','复制模板','copy',[template])}</div>`:''}</div>
            ${r.total?table(['执行时间 ↓','接口 / 故事','客户端','版本','SQL 次数','SQL 累计耗时','现场耗时','操作'],r.executions.map(t=>{
                const url=runLink(t,t.firstEventId);
                return `<tr data-id="${esc(t.storyInstanceId)}" ${rowGo(url)} ${context('EXECUTION',t.appName,t.storyInstanceId,t.favorite)}>
                <td>${date(t.startTime)}</td><td class="wrap">${route(t)}<div class="muted">${join([t.storyTitle,t.location])}</div></td>
                <td>${esc(t.instanceId)}</td>${buildCell(t)}<td>${t.matchCount}</td><td>${duration(t.sqlCostMs)}</td>
                <td>${duration(t.totalCostMs)}</td><td>${t.storyId?`<a href="${esc(storyLink(t,t.stepId))}">查看故事</a>`:'<small>未归入故事</small>'}
                <a href="${esc(url)}">查看现场 ${icon('chevron',13)}</a>${more('EXECUTION',t.appName,t.storyInstanceId,t.favorite)}</td></tr>
                <tr class="subrow"><td colspan="8"><div class="row">${sqlLine(t.statement,t.template)}
                ${!tables&&t.matchCount>1?btn('showSql','展开其余 '+(t.matchCount-1)+' 条','down',[t.storyInstanceId,t.template]):''}
                ${t.statement?.sql?btn('copyText','复制 SQL','copy',[t.statement.sql]):''}
                ${!tables&&t.matchCount>1&&t.statement?.sql?btn('copySqlSet','复制全部','copy',[t.storyInstanceId]):''}</div></td></tr>`;
            }).join('')):empty('暂无关联现场','请调整时间范围。')}${r.hasMore?'<div class="foot">仅显示最近 500 条</div>':''}`;
    }
    if(list) {
        const r=list;
        const items=tables?r.tables:r.digests;
        content=`<div class="sqlHead between">${tabs({hot:'热点 SQL',tables:'按表反查'},tables?'tables':'hot','dataMode')}
            <form class="row" id="sqlFilter">${input('keyword','搜表名、SQL、接口或调用位置',s.keyword,'type="search"')}${tables?input('tableName','表名',s.tableName):''}${input('dataSource','数据源',s.dataSource)}
            ${select('operation',{'':'全部操作',SELECT:'SELECT',INSERT:'INSERT',UPDATE:'UPDATE',DELETE:'DELETE'},s.operation)}
            ${tables?'':select('sort',{count:'按执行次数',cost:'按累计耗时',avg:'按平均耗时'},s.sort)}
            <button class="btn">查询</button></form></div>
            ${split&&items.length?hotRows(items,q,tables):items.length?table([tables?'表名':'SQL 模板','数据源',tables?'操作类型':'平均耗时','SQL 次数','现场数','累计耗时','最近执行',''],
            items.map(t=>{
                const url=tables?link('records',{tableKey:t.tableKey,operation:s.operation,dataSource:s.dataSource,to:q.to}):link('data',{...s,digest:t.digestId,to:q.to});
                return `<tr ${rowGo(url)}><td class="wrap"><code>${esc(tables?t.tableName:t.template)}</code></td><td>${esc(t.dataSource||'—')}</td>
                <td>${tables?join(t.operations):duration(t.avgCostMs)}</td><td>${t.sqlCount}</td><td>${t.executionCount}</td>
                <td>${duration(t.sqlCostMs)}</td><td>${date(t.lastSeenAt,true)}</td><td>${icon('chevron',14)}</td></tr>`;
            }).join('')):empty('当前条件下没有 SQL','请调整时间范围或数据源。')}`;
    }
    return `<section class="card accessPage">${tabBar()}${content}
        ${panel&&split?`<section class="sqlDock">${splitter('sql')}${panel}</section>`:panel}</section>`;
}
function hotRows(items,q,tables) {
    return `<div class="sqlGroups scroll"><table aria-label="${tables?'按表反查':'热点 SQL'}"><tbody>${items.map(t=>{
        const url=link('data',{...s,...resetPane,digest:t.digestId,table:t.tableKey,to:q.to});
        const source=tables?t.operations.join(' · '):t.locationCount>1?t.locationCount+' 个调用位置':t.location||t.dataSource;
        return `<tr ${rowGo(url)} class="${(tables?t.tableKey===s.table:t.digestId===s.digest)?'selected':''}">
            <td>${icon('group',17)}</td><td><code>${esc(tables?t.tableName:t.template)}</code>
            <small>${join([source,'SQL 耗时合计 '+duration(t.sqlCostMs)])}</small></td>
            <td>执行 ${t.sqlCount} 次</td><td><b>${t.executionCount} 个现场</b> ${icon('chevron',14)}</td></tr>`;
    }).join('')}</tbody></table></div>`;
}
const digestRows=storyInstanceId=>api('investigation/case-sql',{storyInstanceId,digestId:s.digest});
actions.showSql=async (el,storyInstanceId,template)=>{
    const cell=el.closest('td');
    const more=cell.querySelector('.moreSql');
    if(more) {more.remove();el.innerHTML=icon('down')+esc(el.dataset.label);return;}
    const r=await digestRows(storyInstanceId);
    if(!el.isConnected||cell.querySelector('.moreSql')) return;
    el.dataset.label=el.textContent;
    el.innerHTML=icon('up')+'收起';
    cell.insertAdjacentHTML('beforeend',`<div class="moreSql">${r.slice(1).map((v,i)=>
        `<div class="row"><small>${i+2}</small>${sqlLine(v.statement,template)}
        ${v.statement?.sql?btn('copyText','复制 SQL','copy',[v.statement.sql]):''}
        <a href="${esc(runLink({storyInstanceId},v.eventId))}">定位</a></div>`).join('')}</div>`);
};
actions.copySqlSet=async (el,id)=>{
    const r=await digestRows(id);
    if(!r.length||r.some(v=>!v.statement?.sql)) return message('部分 SQL 缺少可用参数，请展开后逐条复制。');
    await copy(r.map(v=>v.statement.sql.replace(/;?\s*$/,';')).join('\n'));
};
