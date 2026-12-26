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
    const error=r.success===false || rolled || r.operationType==='ROLLBACK';
    const cls=error?'bad':current&&data.kind==='SLOW'||r.slowSql?'warn':'';
    const text=describeEvent(r,templates?null:statement);
    const caption=join([r.errorType,r.errorMessage]);
    const metadata=join([r.dataSourceName,r.costMs>0?duration(r.costMs):'',rolled?'此写入已回滚':'',statement?.unavailable]);
    const raw=r.end?'':`<details><summary class="muted">原始记录</summary><pre>${esc(json(r))}</pre></details>`;
    const elapsed=Number(r.timestamp)-t.startTime;
    const marker=rolled?`<span class="dot bad">${icon('rollback',14)}</span>`:cls?dot(cls==='warn'?'SLOW':'ERROR'):'<i></i>';
    return `<div class="step ${cls} ${current?'focus':''}" data-event="${esc(r.id)}">
        <div class="time">${elapsed>=0?duration(elapsed):'—'}</div><div class="rail">${marker}</div>
        <div>${caption?`<strong>${caption}</strong><br>`:''}<code>${esc(text)}</code>
        ${metadata?`<div class="muted">${metadata}</div>`:''}
        ${!statement&&r.end?'':`<div hidden class="raw">${raw}</div>`}</div>
        <div>${locationButton(r)}</div><div class="right">
        ${statement?btn('copyText',templates||!statement.sql?'复制模板':'复制 SQL','copy',[text]):''}
        ${!r.end?btn('raw','','dots',[],'muted','title="查看原始记录" aria-label="查看原始记录"'):''}</div></div>`;
}
function timeline(data) {
    const t=data.instance;
    const focus=s.event || data.focusEventId || (data.kind?'response':'');
    const rows=groupEvents(data).map(g=>{
        if(g.rows.length<2) return eventRow(data,g.rows[0],focus);
        const open=g.rows.some(r=>r.id===s.event||r.slowSql&&r.id===focus);
        const hit=g.rows.some(r=>r.id===focus);
        const marked=g.rows.some(r=>data.rolledBackEventIds?.includes(r.id));
        const first=g.rows[0];
        const cls=marked?'bad':data.kind==='SLOW'&&hit?'warn':'';
        return `<div class="group"><div class="step ${cls} ${hit&&!open?'focus':''}">
            <div class="time">${duration(Math.max(0,first.timestamp-t.startTime))}</div><div class="rail">${cls?dot(marked?'ERROR':'SLOW'):'<i></i>'}</div>
            <div><b>同一 SQL 模板执行 ${g.rows.length} 次${marked?' · 包含已回滚写入':''}</b><br><code>${esc(first.sql)}</code></div>
            <div>${locationButton(first)}</div><div class="right">${btn('fold',open?'折叠':'展开',open?'down':'chevron')}</div></div>
            <div class="children" ${open?'':'hidden'}>${g.rows.map(r=>eventRow(data,r,focus)).join('')}</div></div>`;
    }).join('');
    const end={id:'response',timestamp:t.endTime||t.startTime+t.totalCostMs,success:!t.requestErrorType && t.httpStatus<400,
        sql:t.completed?(t.httpStatus?'返回 HTTP '+t.httpStatus:'执行结束'):'执行中',end:true,
        errorType:t.requestErrorType,errorMessage:t.requestErrorMessage,exceptionDetails:t.requestExceptionDetails,location:data.location};
    return rows+eventRow(data,end,focus);
}
function detailPage(data) {
    const t=data.instance, demo=page==='example', target={...t,...data};
    return `<div class="head"><div class="row">${btn('back','返回','back')}<i class="sep"></i><b>${esc(t.appName)}</b>
        <span class="muted">${demo?'示例现场 · 不写入执行记录':join([date(t.startTime),t.instanceId,version(t)])}</span></div>
        <div class="actions">${demo?'':fav(target)+btn('share','复制链接','link',[],'btn')}
        ${btn('ai','复制给 AI','ai',[],'primary')}</div></div>
        <section class="card summary"><div class="between"><h1>${route(t)}</h1>
        <span>${duration(t.totalCostMs)}　·　${t.sqlCount} SQL</span></div>
        ${data.facts?.length?`<p class="${tone(data.kind)}">${join([...data.facts,data.location])}</p>`:''}
        <div class="muted break">现场 ${esc(t.storyInstanceId)} ${demo?'':btn('copyText','','copy',[t.storyInstanceId],'','title="复制现场 ID"')}</div></section>
        <section class="card"><div class="bar"><h3>${icon('capture')}　执行过程</h3>
        <div class="actions">${data.storyId?`<a href="${esc(storyLink(target,data.eventSteps?.[s.event||data.focusEventId]))}">${icon('branch',15)} 查看所属故事</a>`:''}
        ${demo?'':btn('compare','验证修改','compare')}</div></div>
        <div class="timeline">${timeline(data)}</div><div class="foot between"><div class="actions">${btn('request','请求数据','code')}
        ${t.distributedTraceId?btn('related','同一 Trace 的执行','link'):''}</div>
        ${Object.keys(data.caseSql||{}).length?btn('templates',templates?'显示实参':'显示模板','code'):''}</div></section>
        <div class="note between"><span>${join([t.buildEnvironment,t.entryClassName,t.entryMethodName,t.completeness])}</span>
        <span>${t.httpStatus?'HTTP '+t.httpStatus:''}</span></div>`;
}
function aiText(data) {
    const t=data.instance;
    return [`${t.appName}  ${t.requestMethod||t.triggerType} ${t.routeTemplate||t.requestUrl||t.entryMethodName}`,
        [t.instanceId,version(t),date(t.startTime),duration(t.totalCostMs),t.httpStatus?'HTTP '+t.httpStatus:''].filter(Boolean).join(' · '),
        '现场 '+t.storyInstanceId,[...data.facts||[],data.location].filter(Boolean).join(' · '),
        ...(t.records||[]).map(r=>{
            const statement=data.caseSql?.[r.id];
            return ['+'+(r.timestamp-t.startTime)+' ms',describeEvent(r,statement),statement?.unavailable,
                fileLine(r.caller),r.errorType,r.errorMessage,exceptionText(r.exceptionDetails),
                data.rolledBackEventIds?.includes(r.id)?'此写入已回滚':''].filter(Boolean).join('  ');
        }),t.requestErrorMessage,exceptionText(t.requestExceptionDetails)].filter(Boolean).join('\n');
}
actions.ai=()=>openDialog('复制给 AI',`<p>包含当前现场可还原的 SQL 和实际参数。请先检查并移除敏感信息。</p>
    <textarea id="ai" rows="16" class="mono" aria-label="复制内容">${esc(aiText(detail))}</textarea>
    <div class="end">${btn('close','取消')}${btn('copyAI','复制内容','copy',[],'primary')}</div>`,true);
actions.copyAI=()=>copy($('#ai').value);
actions.request=()=>{
    const {records,requestExceptionDetails,...info}=detail.instance;
    openDialog('请求数据',`<pre>${esc(json(info))}</pre>`,true);
};
actions.related=()=>go('records',{appName:'',range:'all',distributedTraceId:detail.instance.distributedTraceId});
actions.templates=()=>{templates=!templates;main.innerHTML=detailPage(detail);};
actions.raw=el=>{
    const raw=el.closest('.step').querySelector('.raw');
    raw.hidden=!raw.hidden;
    raw.querySelector('details').open=true;
};
actions.fold=el=>{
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
    openDialog('验证修改',`<p>选择同一入口的另一次执行，对照异常、耗时和 SQL 次数。</p>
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
    openDialog('验证修改',table(['','执行时间','版本','耗时','SQL','现场结果'],[detail,other].map((d,i)=>
        `<tr><td>${i?'对照':'当前'}</td><td>${date(d.instance.startTime)}</td>${buildCell(d.instance)}
            <td>${duration(d.instance.totalCostMs)}</td><td>${d.instance.sqlCount}</td><td class="wrap">
            <a href="${esc(runLink(d.instance))}">${join(d.facts)||'查看现场'}</a></td></tr>`).join(''),'scroller')+
        `<h3>${esc(difference)}</h3>
        ${table(['指标','当前','对照','差值'],r.metrics.map(m=>`<tr><td>${esc(m.label)}</td><td>${m.before}</td><td>${m.after}</td><td>${m.delta>0?'+':''}${m.delta}</td></tr>`).join(''),'scroller')}
        <p>${r.canCompare?'两次执行的观察结果':'证据不完整或条件不同'}</p><div class="muted">${r.notes.map(esc).join('<br>')}</div>`,true);
};
