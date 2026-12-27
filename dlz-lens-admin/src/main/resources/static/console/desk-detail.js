'use strict';

function example() {
    const startTime=Date.now()-320;
    const caller=(file,line)=>({className:'demo.'+file,methodName:'create',fileName:file+'.java',lineNumber:line});
    const records=[
        {type:'TX',operationType:'BEGIN'},
        {type:'SELECT',sql:'SELECT name FROM users WHERE id = ?',caller:caller('UserDao',31)},
        {type:'INSERT',sql:'INSERT INTO orders(user_id, total) VALUES (?, ?)',caller:caller('OrderDao',58)},
        {type:'METHOD',sql:'OrderService.create',errorType:'NullPointerException',success:false,caller:caller('OrderService',87)},
        {type:'TX',operationType:'ROLLBACK'}
    ].map((r,i)=>({id:'e'+i,timestamp:startTime+[5,8,210,298,305][i],success:true,...r,callStack:[r.caller,caller('OrderController',26)].filter(Boolean)}));
    return {instance:{storyInstanceId:'example',appName:'示例应用',requestMethod:'POST',requestUrl:'/order/create',
        startTime,totalCostMs:320,httpStatus:500,records,completed:true,sqlCount:2},
        kind:'ERROR',facts:['事务回滚','NullPointerException'],location:'OrderService.java:87',focusEventId:'e3',
        rolledBackEventIds:['e2'],caseSql:{e1:{sql:'SELECT name FROM users WHERE id = 1042'},
            e2:{sql:'INSERT INTO orders(user_id, total) VALUES (1042, 99.00)'}}};
}
const fileLine=f=>f ? (f.fileName||f.className||'')+(f.lineNumber>0?':'+f.lineNumber:'') : '';
const stackLines=frames=>(frames||[]).map(f=>`    at ${f.className||''}.${f.methodName||''}(${fileLine(f)})`).join('\n');
function exceptionText(list) {
    return (list||[]).map(e=>[e.relation,e.type,e.message,stackLines(e.stack),e.truncated?'（堆栈已截断）':''].filter(Boolean).join('\n')).join('\n');
}
function locationButton(r) {
    const label=fileLine(r.caller || r.exceptionDetails?.[0]?.stack?.[0] || r.callStack?.[0]) || r.location;
    const lines=exceptionText(r.exceptionDetails) || stackLines(r.callStack);
    if(!label&&!lines) return '';
    return `<button class="loc" data-stack="${esc(lines||'未采集更多堆栈')}" ${action('stack')}>${esc(label||'调用位置')}</button>`;
}
const transaction={BEGIN:'事务开始',COMMIT:'事务提交',ROLLBACK:'事务回滚',ROLLBACK_SAVEPOINT:'回滚到保存点',SAVEPOINT:'创建保存点'};
function describeEvent(r,statement) {
    if(r.type==='TX') return transaction[r.operationType]||r.operationType||r.sql||'事务';
    return statement?.sql || r.sql || r.operationType || r.type;
}
function groupEvents(data) {
    const groups=[];
    for(const r of data.instance.records||[]) {
        const key=r.success!==false && data.caseSql?.[r.id] && r.sql
            ? JSON.stringify([r.sql,r.dataSourceName,fileLine(r.caller),r.transactionId]) : '';
        const last=groups.at(-1);
        if(key && last?.key===key) last.rows.push(r);
        else groups.push({key,rows:[r]});
    }
    return groups;
}
function eventRow(data,r,focus) {
    const t=data.instance, statement=data.caseSql?.[r.id], rolled=data.rolledBackEventIds?.includes(r.id);
    const current=r.id===focus;
    const error=r.success===false || r.operationType==='ROLLBACK';
    const cls=error?'bad':(current&&data.kind==='SLOW'||r.slowSql)?'warn':'';
    const text=describeEvent(r,templates?null:statement);
    const wide=canSplit(), rollback=r.operationType==='ROLLBACK';
    const caption=join([r.errorType,r.errorMessage]);
    const writes=rollback&&r.transactionId?(t.records||[]).filter(w=>w.transactionId===r.transactionId &&
        w.timestamp<=r.timestamp && data.rolledBackEventIds?.includes(w.id)):[];
    const outcome=writes.length?join([writes.length===1?'上面的 '+(writes[0].operationType||'写入')+' 未生效':writes.length+' 条写入未生效']):'';
    const description=wide&&rollback?`<b>事务回滚</b> <span class="rollbackResult">${outcome}</span>`:
        wide&&caption?`<strong>${esc(r.errorType||r.errorMessage)}</strong><div class="failureMessage">${join([r.errorType?r.errorMessage:'',r.end?text:''])}</div>`:
        `${caption?`<strong>${caption}</strong><br>`:''}<code>${esc(text)}</code>`;
    const metadata=join([r.dataSourceName,r.costMs>0?duration(r.costMs):'',rolled?'此写入已回滚':'',statement?.unavailable]);
    const raw=r.end||wide?'':`<details><summary class="muted">原始记录</summary><pre>${esc(json(r))}</pre></details>`;
    const elapsed=Number(r.timestamp)-t.startTime;
    const marker=(rollback||rolled&&!wide)?`<span class="dot bad">${icon('rollback',14)}</span>`:cls?dot(cls==='warn'?'SLOW':'ERROR'):'<i></i>';
    return `<div class="step ${cls} ${current?'focus':''} ${rollback?'rollback':''}" data-event="${esc(r.id)}">
        <div class="time">${elapsed>=0?duration(elapsed):'—'}</div><div class="rail">${marker}</div>
        <div title="${metadata}">${description}
        ${metadata&&(!wide||statement?.unavailable)?`<div class="muted">${metadata}</div>`:''}
        ${raw?`<div hidden class="raw">${raw}</div>`:''}</div>
        <div>${locationButton(r)}</div><div class="right">
        ${statement?btn('copyText',templates||!statement.sql?'复制模板':'复制 SQL','copy',[text]):''}
        ${raw?btn('raw','','dots',[],'muted','title="查看原始记录" aria-label="查看原始记录"'):''}</div></div>`;
}
function timeline(data) {
    const t=data.instance;
    const focus=(!chain&&s.event) || data.focusEventId || (data.kind?'response':'');
    const rows=groupEvents(data).map((g,index)=>{
        if(g.rows.length<2) return eventRow(data,g.rows[0],focus);
        const open=!canSplit()&&g.rows.some(r=>r.id===s.event||r.slowSql&&r.id===focus);
        const hit=g.rows.some(r=>r.id===focus);
        const marked=g.rows.some(r=>data.rolledBackEventIds?.includes(r.id));
        const first=g.rows[0];
        const cls=marked?'bad':data.kind==='SLOW'&&hit?'warn':'';
        return `<div class="group"><div class="step ${cls} ${hit&&!open?'focus':''}">
            <div class="time">${duration(Math.max(0,first.timestamp-t.startTime))}</div><div class="rail">${cls?dot(marked?'ERROR':'SLOW'):'<i></i>'}</div>
            <div>${canSplit()&&!cls?`同类 ${esc(first.operationType||'SQL')} × ${g.rows.length}`:
                `<b>同一 SQL 模板执行 ${g.rows.length} 次${marked?' · 包含已回滚写入':''}</b><br><code>${esc(first.sql)}</code>`}</div>
            <div>${locationButton(first)}</div><div class="right">${btn('fold',open?'折叠':'展开',open?'down':'chevron',[index])}</div></div>
            ${canSplit()?'':`<div class="children" ${open?'':'hidden'}>${g.rows.map(r=>eventRow(data,r,focus)).join('')}</div>`}</div>`;
    }).join('');
    const reported=t.requestErrorType && t.records?.some(r=>r.success===false &&
        r.errorType===t.requestErrorType && r.errorMessage===t.requestErrorMessage);
    const end={id:'response',timestamp:t.endTime||t.startTime+t.totalCostMs,success:reported||(!t.requestErrorType && t.httpStatus<400),
        sql:t.completed?(t.httpStatus?'返回 HTTP '+t.httpStatus:'执行结束'):'执行中',end:true,
        errorType:reported?'':t.requestErrorType,errorMessage:reported?'':t.requestErrorMessage,
        exceptionDetails:t.requestExceptionDetails,location:focus==='response'?data.location:''};
    return canSplit()&&reported&&focus!=='response'?rows:rows+eventRow(data,end,focus);
}
function paneDetail(data) {
    const t=data.instance, id=t.storyInstanceId, target={...t,...data};
    const focus=t.records?.find(r=>r.id===data.focusEventId);
    const msg=(data.facts||[]).slice(0,data.kind==='BUSINESS_FAILURE'?3:2);
    if(msg[0]==='事务回滚'&&data.rolledBackEventIds?.length) msg[0]+='，写入未生效';
    const where=locationButton({...focus,location:data.location,exceptionDetails:t.requestExceptionDetails?.length?t.requestExceptionDetails:focus?.exceptionDetails});
    return `<section class="summary">
        <div class="between"><h1 class="row">${route(t)}<small><b>${duration(t.totalCostMs)}</b> · ${t.sqlCount} SQL</small></h1>
        <div class="actions">${fav(target)}${btn('share','复制链接','link')}${btn('ai','复制给 AI','ai',[],'primary')}${paneControls()}</div></div>
        <div class="traceMeta"><span>${date(t.startTime)}</span><i class="sep"></i>
        <span>${icon('server',13)} ${join([!s.appName||chain?t.appName:'',t.instanceId])}</span>
        <i class="sep"></i><span>${icon('branch',13)} ${esc(version(t))}</span>
        <i class="sep"></i>${t.httpStatus?'HTTP '+t.httpStatus:esc(triggers[t.triggerType]||t.triggerType)}
        <i class="sep"></i>${btn('copyText','现场 ID '+id,'',[id],'copyId','title="复制现场 ID"')}
        ${t.distributedTraceId?.trim()?btn('related','查看关联执行','link',[],'push','aria-expanded="false" aria-controls="chainPanel"'):''}</div>
        ${msg.length?`<div class="symptomBar ${tone(data.kind)}">${data.kind?dot(data.kind):''}<strong>${join(msg)}</strong>${where}</div>`:''}
        </section>
        <div class="bar traceTools"><h3>${icon('sequence',16)} 执行过程</h3><div class="actions">
        ${Object.keys(data.caseSql||{}).length?btn('templates',templates?'显示实参':'显示模板','code')+'<i class="sep"></i>':''}
        ${data.storyId?`<a href="${esc(storyLink(target,data.eventSteps?.[(!chain&&s.event)||data.focusEventId]))}">${icon('branch',14)} 查看所属故事</a><i class="sep"></i>`:''}
        ${btn('compare','验证修改','compare')}</div></div>
        <div class="timeline">${timeline(data)}</div>
        ${dockMarkup()}<section id="chainPanel" hidden></section>`;
}
function detailPage(data) {
    if(canSplit()) return paneDetail(data);
    const t=data.instance, demo=page==='example', target={...t,...data};
    return `<div class="head"><div class="row">${canSplit()?btn('closeRun','收起','close',[],'','aria-label="收起详情"'):btn('back','返回','back')}<i class="sep"></i><b>${esc(t.appName)}</b>
        <span class="muted">${demo?'示例现场 · 不写入执行记录':join([date(t.startTime),t.instanceId,version(t)])}</span></div>
        <div class="actions">${demo?'':fav(target)+btn('share','复制链接','link',[],'btn')}
        ${btn('ai','复制给 AI','ai',[],'primary')}</div></div>
        <section class="card summary"><div class="between"><h1>${route(t)}</h1>
        <span>${duration(t.totalCostMs)}　·　${t.sqlCount} SQL</span></div>
        ${data.facts?.length?`<p class="${tone(data.kind)}">${join([...data.facts,data.location])}</p>`:''}
        <div class="muted break">现场 ID ${esc(t.storyInstanceId)} ${demo?'':btn('copyText','','copy',[t.storyInstanceId],'','title="复制现场 ID"')}
        ${t.distributedTraceId?.trim()?btn('related','查看关联执行','link',[],'','aria-expanded="false" aria-controls="chainPanel"'):''}</div></section>
        <section class="card"><div class="bar"><h3>${icon('capture')}　执行过程</h3>
        <div class="actions">${data.storyId?`<a href="${esc(storyLink(target,data.eventSteps?.[(!chain&&s.event)||data.focusEventId]))}">${icon('branch',15)} 查看所属故事</a>`:''}
        ${demo?'':btn('compare','验证修改','compare')}</div></div>
        <div class="timeline">${timeline(data)}</div><div class="foot between"><div class="actions">${btn('request','请求数据','code')}
        </div>
        ${Object.keys(data.caseSql||{}).length?btn('templates',templates?'显示实参':'显示模板','code'):''}</div></section>
        <section id="chainPanel" class="card" hidden></section>
        <div class="note between"><span>${join([t.buildEnvironment,t.entryClassName,t.entryMethodName,t.completeness])}</span>
        <span>${t.httpStatus?'HTTP '+t.httpStatus:''}</span></div>`;
}
function aiText(data) {
    const t=data.instance;
    return [`${t.appName}  ${t.requestMethod||t.triggerType} ${t.routeTemplate||t.requestUrl||t.entryMethodName}`,
        [t.instanceId,version(t),date(t.startTime),duration(t.totalCostMs),t.httpStatus?'HTTP '+t.httpStatus:''].filter(Boolean).join(' · '),
        '现场 ID '+t.storyInstanceId,t.distributedTraceId?'链路 ID '+t.distributedTraceId:'',[...data.facts||[],data.location].filter(Boolean).join(' · '),
        ...(t.records||[]).map(r=>{
            const statement=data.caseSql?.[r.id];
            return ['+'+(r.timestamp-t.startTime)+' ms',describeEvent(r,statement),statement?.unavailable,
                fileLine(r.caller),r.errorType,r.errorMessage,exceptionText(r.exceptionDetails),
                data.rolledBackEventIds?.includes(r.id)?'此写入已回滚':''].filter(Boolean).join('  ');
        }),t.requestErrorMessage,exceptionText(t.requestExceptionDetails)].filter(Boolean).join('\n');
}
actions.ai=()=>openDetailTool('复制给 AI',`<p>包含当前现场可还原的 SQL 和实际参数。请先检查并移除敏感信息。</p>
    <textarea id="ai" rows="16" class="mono" aria-label="复制内容">${esc(aiText(detail))}</textarea>
    <div class="end">${btn(canSplit()?'returnDetail':'close','取消')}${btn('copyAI','复制内容','copy',[],'primary')}</div>`,true);
actions.copyAI=()=>copy($('#ai').value);
actions.request=()=>{
    const {records,requestExceptionDetails,...info}=detail.instance;
    openDialog('请求数据',`<pre>${esc(json(info))}</pre>`,true);
};
// The parent list keeps its app and filter while inspecting another service in this trace.
let chain, chainRequest=0;
// When the lower pane opens, keep the failing step and its immediate outcome together.
function positionTimeline() {
    const box=$('.deskDetail .timeline'), focus=box?.querySelector('.focus');
    if(!focus) return;
    const next=focus.nextElementSibling;
    const bounds=box.getBoundingClientRect(), top=focus.getBoundingClientRect().top-bounds.top;
    const bottom=(next?.matches('.step')?next:focus).getBoundingClientRect().bottom-bounds.bottom;
    if(top<0||bottom>0) box.scrollTop+=Math.min(top,Math.max(0,bottom+4));
}
function replaceDetail() {
    const target=$('.deskDetail')||main;
    target.innerHTML=detailPage(detail);
    if(chain) renderChain();
    else { initDock(); positionTimeline(); }
}
function renderChain(){
    const id=detail.instance.storyInstanceId;
    const rows=chain.executions.map(t=>`<tr class="${t.storyInstanceId===id?'selected':''}">
        <td>${date(t.startTime)}.${String(t.startTime%1000).padStart(3,'0')}</td>
        <td class="wrap"><b>${esc(t.appName)}</b><br>${route(t)}</td>
        <td>${esc(t.instanceId)}</td><td>${esc(version(t))}</td><td>${duration(t.totalCostMs)}</td>
        <td>${esc(t.storyInstanceId)}</td>
        <td>${t.storyInstanceId===id?'当前执行':btn('chainPick','查看详情','chevron',[t.storyInstanceId])}</td></tr>`).join('');
    const panel=$('#chainPanel');
    panel.hidden=false;
    if($('#runDock')) $('#runDock').hidden=true;
    panel.innerHTML=`${canSplit()?splitter('dock'):''}<div class="between pad"><h3>关联执行 <span class="badge">${chain.total}</span></h3>
        <div class="actions">链路 ID　${esc(chain.trace)}${btn('copyText','','copy',[chain.trace],'','aria-label="复制链路 ID"')}
        ${btn('related','','close',[],'','aria-label="关闭关联执行"')}</div></div>
        ${chain.total>500?'<small>展示最近 500 条，按执行时间排列</small>':''}
        ${table(['执行时间 ↑','应用 / 接口','客户端','版本','耗时','现场 ID','操作'],rows)}`;
    const trigger=$('[data-act=related]');
    trigger.setAttribute('aria-expanded','true');
    trigger.innerHTML=icon('link',16)+'收起关联执行';
    panel.querySelector('.selected')?.scrollIntoView({block:'nearest'});
    positionTimeline();
}
actions.related=async ()=>{
    const seq=++chainRequest,gen=generation;
    if(chain) {
        detail=chain.source;
        chain=null;
        replaceDetail();
        return;
    }
    const trace=detail.instance.distributedTraceId;
    if(!trace?.trim()) return;
    const r=await api('traces/search',{distributedTraceId:trace,limit:500});
    if(gen!==generation||seq!==chainRequest) return;
    chain={source:detail,trace,executions:r.traces.reverse(),total:r.total};
    renderChain();
    $('#chainPanel').scrollIntoView({block:'nearest'});
};
actions.chainPick=async (el,id)=>{
    const seq=++chainRequest,gen=generation;
    const data=await loadExecution(id);
    if(!chain||seq!==chainRequest||generation!==gen||data.instance.distributedTraceId!==chain.trace) return;
    detail=data;
    templates=false;
    replaceDetail();
    ($('.deskDetail .summary')||$('.summary'))?.scrollIntoView({block:'nearest'});
};
actions.templates=()=>{
    templates=!templates;
    if(!canSplit()) return replaceDetail();
    $('.deskDetail .timeline').innerHTML=timeline(detail);
    $('[data-act=templates]').innerHTML=icon('code',16)+(templates?'显示实参':'显示模板');
    if($('#runDock').dock?.active==='sql') showDock($('#runDock'));
    positionTimeline();
};
actions.raw=el=>{
    const raw=el.closest('.step').querySelector('.raw');
    raw.hidden=!raw.hidden;
    raw.querySelector('details').open=true;
};
actions.fold=(el,index)=>{
    if(canSplit()) {
        if(chain) {
            const container=el.closest('.group'), existing=container.querySelector('.children');
            if(existing) existing.remove();
            else container.insertAdjacentHTML('beforeend','<div class="children">'+
                groupEvents(detail)[index].rows.map(r=>eventRow(detail,r,s.event)).join('')+'</div>');
            el.innerHTML=existing?icon('chevron')+'展开':icon('down')+'折叠';
            return;
        }
        const dock=$('#runDock').dock;
        dock.group=groupEvents(detail)[index].rows;
        dock.choices.sql='SQL 明细 · '+dock.group.length;
        return actions.dock(null,'sql');
    }
    const items=el.closest('.group').querySelector('.children');
    items.hidden=!items.hidden;
    el.innerHTML=items.hidden?icon('chevron')+'展开':icon('down')+'折叠';
};
actions.stack=el=>openDialog('调用堆栈',`<pre>${esc(el.dataset.stack)}</pre>`,true);
function showStack(e) {
    const el=e.target.closest('[data-stack]');
    if(!el || modal.open) return;
    const rect=el.getBoundingClientRect();
    popup(esc(el.dataset.stack),rect.left,rect.bottom+6,stack);
}
document.addEventListener('mouseover',showStack);
document.addEventListener('focusin',showStack);
for(const name of ['mouseout','focusout']) document.addEventListener(name,e=>{
    if(e.target.closest('[data-stack]')) stack.hidden=true;
});
actions.compare=async ()=>{
    const t=detail.instance;
    const r=await api('traces/search',{appName:t.appName,entryId:detail.entryId,limit:500});
    const other=r.traces.filter(v=>v.storyInstanceId!==t.storyInstanceId);
    openDetailTool('验证修改',`<p>选择同一入口的另一次执行，对照异常、耗时和 SQL 次数。</p>
        ${other.length?table(['执行时间','客户端','版本','耗时','SQL',''],other.map(v=>
        `<tr><td>${date(v.startTime)}</td><td>${esc(v.instanceId)}</td>${buildCell(v)}<td>${duration(v.totalCostMs)}</td>
            <td>${v.sqlCount}</td><td>${btn('compareTo','对比','compare',[v.storyInstanceId],'btn')}</td></tr>`).join('')):'<p class="muted">此入口暂无其他执行。请重新运行后再对比。</p>'}`,true);
};
actions.compareTo=async (el,id)=>{
    const t=detail.instance;
    const [r,other]=await Promise.all([write('investigation/compare',{beforeStoryInstanceId:t.storyInstanceId,afterStoryInstanceId:id}),
        api('v2/story-instances/'+enc(id))]);
    const diff=r.firstDivergence;
    const difference=diff?'首处分歧在第 '+(diff.index+1)+' 步，'+
        [diff.before,diff.after].map(x=>x?[x.type,x.operation].filter(Boolean).join(' '):'结束').join(' → '):'未观察到步骤差异';
    openDetailTool('验证修改',table(['','执行时间','版本','耗时','SQL','现场结果'],[detail,other].map((d,i)=>
        `<tr><td>${i?'对照':'当前'}</td><td>${date(d.instance.startTime)}</td>${buildCell(d.instance)}
            <td>${duration(d.instance.totalCostMs)}</td><td>${d.instance.sqlCount}</td><td class="wrap">
            <a href="${esc(runLink(d.instance))}">${join(d.facts)||'查看现场'}</a></td></tr>`).join(''),'scroller')+
        `<h3>${esc(difference)}</h3>
        ${table(['指标','当前','对照','差值'],r.metrics.map(m=>`<tr><td>${esc(m.label)}</td><td>${m.before}</td><td>${m.after}</td><td>${m.delta>0?'+':''}${m.delta}</td></tr>`).join(''),'scroller')}
        <p>${r.canCompare?'两次执行的观察结果':'证据不完整或条件不同'}</p><div class="muted">${r.notes.map(esc).join('<br>')}</div>`,true);
};
