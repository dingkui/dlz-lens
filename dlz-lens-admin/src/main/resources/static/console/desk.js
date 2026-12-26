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
const runLink = (t,eventId) => link('detail',{id:t.storyInstanceId,event:eventId});
const storyLink = (t,step) => link('business',{appName:t.appName,entryId:t.entryId,storyId:t.storyId,step});
const rowGo = url => `tabindex="0" data-go="${esc(url)}"`;
const themeKey = 'dlz-lens-mode';
const media = matchMedia('(prefers-color-scheme:dark)');
function theme() {
    const mode=localStorage.getItem(themeKey) || 'auto';
    document.documentElement.classList.toggle('dark',mode==='dark'||mode==='auto'&&media.matches);
    return mode;
}
theme();
media.addEventListener('change',theme);
let page, s={}, auth, config, clients=[], apps=[], generation=0, detail, story, entry, preview, timer, monitor;
let following = false, watermark, templates=false, cutoff;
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
function nav() {
    const selected=['records','data','favorites','detail'].includes(page)?'records':page;
    header.innerHTML=`<div class="nav"><a class="brand" href="#issues">${logo} DLZ Lens</a>
        <nav class="tabs">${Object.entries({issues:'问题排查',records:'执行跟踪',business:'业务分析'}).map(([k,name])=>
        `<a href="${esc(link(k))}" class="${selected===k?'on':''}">${name}</a>`).join('')}</nav>
        <form class="search" id="search">${icon('search')}${input('keyword',innerWidth<720?'搜索或粘贴 ID':'搜接口、表名、异常或粘贴 ID',s.keyword,'type="search"')}<kbd>/</kbd></form>
        ${btn('settings','','adjust',[],'muted','aria-label="设置" title="设置"')}</div>`;
}
const ranges={'1':'最近 1 小时','6':'最近 6 小时','24':'最近 24 小时','168':'最近 7 天',all:'全部时间'};
const rangeSelect=()=>`<label class="row">${icon('clock',15)}${select('range',s.after||s.before?{...ranges,custom:'自定义时段'}:ranges,s.after||s.before?'custom':s.range,'flat','data-change="range" aria-label="时间范围"')}</label>`;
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
    const nodes=clients.filter(c=>!s.appName||c.appName===s.appName);
    const active=nodes.filter(c=>c.online);
    const modes=unique(active.map(c=>c.applied?.level));
    const mode=active.some(c=>c.state==='PENDING')?'等待采集策略确认':
        active.some(c=>c.state==='CONFLICT')?'客户端 ID 冲突':modes.length===1?({ERROR:'仅错误',WARN:'错误和警告',LOG:'全量日志'})[modes[0]]:modes.length?'按客户端采集':'';
    return `<div class="head"><div class="row">${icon('server',21)}<select class="flat service" data-change="appName" aria-label="应用">
        ${opt('','全部应用',s.appName)}${apps.map(a=>opt(a,a,s.appName)).join('')}</select>
        <i class="sep"></i><span class="muted">${nodes.length?join([active.length+'/'+nodes.length+' 客户端在线',mode]):'暂无客户端心跳'}</span>
        </div>${right||btn('capture','采集设置','adjust',[],'btn')}</div>`;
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
    const list=r.items.map(t=>{
        const facts=t.facts||[];
        const count=t.occurrenceCount;
        return `<div class="issue" ${rowGo(runLink(t))}>${dot(t.kind)}<div>
            <div class="cause">${esc(facts[0]||kinds[t.kind])}</div>
            <div class="facts">${route(t)}${[...facts.slice(1),t.location,!s.appName?t.appName:''].filter(Boolean).map(v=>' · '+esc(v)).join('')}</div>
            </div><div class="right">
            <button class="count ${tone(t.kind)}" ${action('occurrences',t.issueKey)}>${count} 次执行</button>
            <div class="muted">${duration(t.totalCostMs)} · ${t.sqlCount} SQL · ${date(t.lastSeenAt,true)}</div></div>${icon('chevron',18)}</div>`;
    }).join('');
    return scope()+`<section class="card"><div class="bar">${tabs(kinds,kind,'kind',r.counts)}<div class="actions">${rangeSelect()}${btn('refresh','','refresh',[],'muted','aria-label="刷新问题列表"')}</div></div>
        ${list||(!apps.length?intro():empty('当前范围内没有'+(kind==='ALL'?'问题':kinds[kind]),
            '已检查 '+r.retainedCount+' 次执行。可调整时间范围，或查看全部执行记录。',
            btn('tab','查看执行记录','group',['records'],'btn')+btn('example','查看示例现场','play')))}</section>
        <div class="between note"><span>${icon('group',15)}已合并同一入口、同一位置的同类问题</span>
        <span>${r.executionCount} 次执行 · ${r.total} 个问题${r.total>500?' · 仅显示最近 500 个':''}</span></div>`;
}

function tabBar(favorites) {
    return `<div class="bar">${tabs({records:'执行记录',data:'数据访问',favorites:'已收藏'+(favorites==null?'':` <span class="badge">${favorites}</span>`)},page,'tab')}${rangeSelect()}</div>`;
}
const fav=t=>btn('favorite','',t.favorite?'starOn':'star',[t.storyInstanceId,!t.favorite],'',
    `title="${t.favorite?'取消收藏':'收藏'}" aria-label="${t.favorite?'取消收藏':'收藏'}"`);
const context=(type,app,id,saved=false)=>`data-context="${attr([type,app,id,saved])}"`;
const more=(type,app,id,saved=false)=>btn('more','','dots',[type,app,id,saved],'muted','aria-label="更多操作"');
const buildCell=t=>`<td ${context('BUILD',t.appName,t.buildId)} title="${esc(t.buildId)}">${esc(version(t))}</td>`;
function rowsFor(list,short=false) {
    return table(['执行时间 ↓',...short?[]:['接口 / 任务'],'客户端','版本','耗时',...short?[]:['SQL'],'操作'],
        list.map(t=>`<tr ${rowGo(runLink(t,t.focusEventId))} ${context('EXECUTION',t.appName,t.storyInstanceId,t.favorite)}>
        <td>${date(t.startTime)}</td>${short?'':`<td class="wrap">${route(t)}
        <div class="muted ${tone(t.kind)}">${join([!s.appName?t.appName:'',...t.facts||[],t.location])}</div>
        ${t.template?`<code>${esc(t.template)}</code> · ${t.matchCount} 次`:''}</td>`}
        <td>${esc(t.instanceId || '—')}</td>${buildCell(t)}<td>${duration(t.totalCostMs)}</td>
        ${short?'':`<td>${t.sqlCount}</td>`}<td>${fav(t)}<a href="${esc(runLink(t,t.focusEventId))}">查看详情 ${icon('chevron',13)}</a>
        ${more('EXECUTION',t.appName,t.storyInstanceId,t.favorite)}</td></tr>`).join(''));
}
function filterForm() {
    const advanced=['instanceId','buildId','minDurationMs','maxDurationMs','distributedTraceId','status','method','completeness'];
    const expand=s.more || s.after || s.before || advanced.some(k=>s[k]);
    return `<form class="filters row" id="filters">
        ${input('keyword','接口、表名、异常或 ID',s.keyword,'class="grow" type="search"')}
        ${select('triggerType',{'':'全部触发方式',...triggers},s.triggerType)}
        ${select('finding',{'':'全部结果',FAILED:'请求失败',BUSINESS_FAILURE:'业务失败',ERROR:'事件异常',SLOW:'慢请求 / 慢调用',N_PLUS_ONE:'重复查询'},s.finding)}
        ${btn('advanced','更多条件','adjust')}<button class="primary">查询</button>${btn('reset','重置')}
        <div id="advanced" ${expand?'':'hidden'}><div class="row">
        ${advanced.map((key,i)=>input(key,['客户端 ID','版本 ID','最低耗时 ms','最高耗时 ms','分布式 Trace ID','HTTP 状态码','请求方法','完整性'][i],s[key],key.endsWith('Ms')?'type="number" min="0"':'')).join('')}
        <label>起始 ${input('after','起始时间',s.after,'type="datetime-local" step="1"')}</label>
        <label>截止 ${input('before','截止时间',s.before,'type="datetime-local" step="1"')}</label>
        </div></div></form>`;
}
async function recordsPage() {
    const r=await api('traces/search',query({favoriteOnly:page==='favorites'}));
    const label=s.issueKey?'同一问题的执行记录':s.tableKey?'访问该表的执行记录':s.distributedTraceId?'同一分布式 Trace 下的执行':'';
    return scope()+`<section class="card">${tabBar(r.favoriteCount)}${filterForm()}
        <div class="between pad muted"><span>${label?btn('back','返回','back')+esc(label)+' · ':''}
        ${s.after||s.before?'自定义时段 · ':s.to?'截至 '+date(s.to)+' · ':''}共 ${r.total} 条${r.total>500?'，仅显示最新 500 条，缩小范围可查更早记录':''}</span>
        <div class="actions" ${s.to||s.before?'hidden':''}><span id="incoming" data-mark="${r.watermark}"></span>
        ${btn('follow',following?'暂停跟随':'实时跟随',following?'pause':'play')}${btn('refresh','刷新','refresh')}</div></div>
        ${r.traces.length?rowsFor(r.traces):!apps.length?intro():empty(page==='favorites'?'暂无收藏':'未找到执行记录',
        page==='favorites'?'点击执行记录旁的星标即可收藏。收藏后会保护这条记录。':'可调整筛选条件，或检查客户端是否已连接。',btn('reset','清空筛选','refresh'))}</section>`;
}
async function updateRecords(gen) {
    const scroll=$('.scroll');
    if(gen!==generation || document.hidden || modal.open || !menu.hidden || !$('#incoming')) return;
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
    let content;
    if(s.digest) {
        const r=await api('digests/'+enc(s.digest)+'/executions',q,'GET',null,true);
        const template=r.executions[0]?.template;
        content=`<div class="space pad"><div class="between"><div class="row">
            ${btn('resetDigest','返回热点 SQL','back')}<b>关联现场 <span class="badge">${r.total}</span></b></div>
            <span class="muted">${r.storyCount} 个故事 · SQL 执行 ${r.sqlCount} 次 · 耗时合计 ${duration(r.sqlCostMs)}</span></div>
            ${template?`<div class="row inset"><code class="grow">${esc(template)}</code>${btn('copyText','复制模板','copy',[template])}</div>`:''}</div>
            ${r.total?table(['执行时间 ↓','接口 / 故事','客户端','版本','SQL 次数','SQL 累计耗时','现场耗时','操作'],r.executions.map(t=>{
                const url=runLink(t,t.firstEventId);
                return `<tr ${rowGo(url)} ${context('EXECUTION',t.appName,t.storyInstanceId,t.favorite)}>
                <td>${date(t.startTime)}</td><td class="wrap">${route(t)}<div class="muted">${esc(t.storyTitle)}</div></td>
                <td>${esc(t.instanceId)}</td>${buildCell(t)}<td>${t.matchCount}</td><td>${duration(t.sqlCostMs)}</td>
                <td>${duration(t.totalCostMs)}</td><td>${t.storyId?`<a href="${esc(storyLink(t,t.stepId))}">查看故事</a>`:'<small>未归入故事</small>'}
                <a href="${esc(url)}">查看现场 ${icon('chevron',13)}</a>${more('EXECUTION',t.appName,t.storyInstanceId,t.favorite)}</td></tr>
                <tr class="subrow"><td colspan="8"><div class="row">${sqlLine(t.statement,t.template)}
                ${t.matchCount>1?btn('showSql','全部 '+t.matchCount+' 次','down',[t.storyInstanceId,t.template]):''}
                ${t.statement?.sql?btn('copyText','复制 SQL','copy',[t.statement.sql]):''}</div></td></tr>`;
            }).join('')):empty('暂无关联现场','请调整时间范围。')}${r.hasMore?'<div class="foot">仅显示最近 500 条</div>':''}`;
    } else {
        const r=await api(tables?'sql/tables':'digests',q);
        const items=tables?r.tables:r.digests;
        content=`<div class="pad between">${tabs({hot:'热点 SQL',tables:'按表反查'},tables?'tables':'hot','dataMode')}
            <form class="row" id="sqlFilter">${tables?input('tableName','表名',s.tableName):''}${input('dataSource','数据源',s.dataSource)}
            ${select('operation',{'':'全部操作',SELECT:'SELECT',INSERT:'INSERT',UPDATE:'UPDATE',DELETE:'DELETE'},s.operation)}
            ${tables?'':select('sort',{count:'按执行次数',cost:'按累计耗时',avg:'按平均耗时'},s.sort)}
            <button class="btn">查询</button></form></div>
            ${items.length?table([tables?'表名':'SQL 模板','数据源',tables?'操作类型':'平均耗时','SQL 次数','现场数','累计耗时','最近执行',''],
            items.map(t=>{
                const url=tables?link('records',{tableKey:t.tableKey,operation:s.operation,dataSource:s.dataSource,to:q.to}):link('data',{...s,digest:t.digestId,to:q.to});
                return `<tr ${rowGo(url)}><td class="wrap"><code>${esc(tables?t.tableName:t.template)}</code></td><td>${esc(t.dataSource||'—')}</td>
                <td>${tables?join(t.operations):duration(t.avgCostMs)}</td><td>${t.sqlCount}</td><td>${t.executionCount}</td>
                <td>${duration(t.sqlCostMs)}</td><td>${date(t.lastSeenAt,true)}</td><td>${icon('chevron',14)}</td></tr>`;
            }).join('')):empty('当前条件下没有 SQL','请调整时间范围或数据源。')}`;
    }
    return scope()+`<section class="card">${tabBar()}${content}</section>`;
}
actions.showSql=async (el,storyInstanceId,template)=>{
    const r=await api('investigation/case-sql',{storyInstanceId,digestId:s.digest});
    openDialog('本次执行中的 SQL',r.map((v,i)=>`<div class="row inset"><b>${i+1}</b>${sqlLine(v.statement,template)}
        ${v.statement?.sql?btn('copyText','复制 SQL','copy',[v.statement.sql]):''}
        <a href="${esc(runLink({storyInstanceId},v.eventId))}">定位</a></div>`).join(''),true);
};
