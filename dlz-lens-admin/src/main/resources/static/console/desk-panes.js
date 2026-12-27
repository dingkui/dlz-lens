'use strict';

// The upper pane and its lower table share a selection, but never the scroll position of the list.
const paneButton=(name,label,symbol)=>btn(name,'',symbol,[],'paneButton','aria-label="'+label+'" title="'+label+'"');
const paneControls=()=>`<i class="sep"></i>${paneButton('maximize','放大详情','expand')}${paneButton('closeRun','收起详情','close')}`;
const splitter=axis=>`<div role="separator" tabindex="0" data-axis="${axis}" aria-orientation="${axis==='list'?'vertical':'horizontal'}"
    aria-label="${axis==='list'?'调整列表宽度':'调整下方面板高度'}" title="拖动调整大小，双击恢复"></div>`;
function sizePane(axis) {
    const value=Number(localStorage.getItem('dlz-lens-pane-'+axis));
    if(value) main.style.setProperty('--'+axis+'Size',value+'px');
    else main.style.removeProperty('--'+axis+'Size');
}
for(const axis of ['list','dock','sql']) sizePane(axis);
function resizePane(axis,value) {
    const limit=axis==='list'?innerWidth-560:innerHeight-255;
    const size=Math.round(Math.max(axis==='list'?370:132,Math.min(limit,value)));
    main.style.setProperty('--'+axis+'Size',size+'px');
    return size;
}
main.addEventListener('pointerdown',e=>{
    const handle=e.target.closest('[data-axis]');
    if(!handle||e.button!==0) return;
    const axis=handle.dataset.axis;
    handle.setPointerCapture(e.pointerId);
    let last;
    handle.onpointermove=event=>{
        last=resizePane(axis,axis==='list'?event.clientX:innerHeight-event.clientY);
    };
    handle.onlostpointercapture=()=>{
        handle.onpointermove=null;
        if(last) localStorage.setItem('dlz-lens-pane-'+axis,last);
        positionTimeline();
    };
});
main.addEventListener('dblclick',e=>{
    const axis=e.target.dataset.axis;
    if(axis) {localStorage.removeItem('dlz-lens-pane-'+axis);sizePane(axis);positionTimeline();}
});
main.addEventListener('keydown',e=>{
    const axis=e.target.dataset.axis;
    if(!axis||!['ArrowLeft','ArrowRight','ArrowUp','ArrowDown'].includes(e.key)) return;
    e.preventDefault();
    const bounds=e.target.getBoundingClientRect();
    const size=axis==='list'?bounds.left:innerHeight-bounds.top;
    const last=resizePane(axis,size+(['ArrowRight','ArrowUp'].includes(e.key)?20:-20));
    localStorage.setItem('dlz-lens-pane-'+axis,last);
    positionTimeline();
});
actions.maximize=el=>{
    const full=main.classList.toggle('maximized');
    el.innerHTML=icon(full?'restore':'expand',16);
    el.title=full?'还原布局':'放大详情';
    el.setAttribute('aria-label',el.title);
    positionTimeline();
};
function selectedRow() {
    const left=$('.deskList'), t=detail?.instance;
    if(!left||!t) return;
    const match=[...left.querySelectorAll('[data-id]')].find(el=>el.dataset.id===t.storyInstanceId||
        (detail.issueKey&&el.dataset.issue===detail.issueKey));
    if(!match) return;
    left.querySelectorAll('.selected').forEach(el=>el.classList.remove('selected'));
    match.classList.add('selected');
    match.scrollIntoView({block:'nearest'});
}
window.addEventListener('resize',()=>{if($('.deskDetail')) positionTimeline();});
function moveIssue(direction) {
    const list=[...document.querySelectorAll('.issue')];
    if(!list.length) return;
    const index=list.findIndex(el=>el.classList.contains('selected'));
    const next=index<0?0:Math.max(0,Math.min(list.length-1,index+direction));
    if(next!==index) location.hash=list[next].dataset.go;
}

// A related trace is independent of the selected issue or story.
const dockMarkup=()=>'<section id="runDock"></section>';
function dockTable(data,id) {
    if(!data.total) return '<div class="pad muted">暂无执行记录</div>';
    return table(['执行时间 ↓','客户端','版本','耗时','现场 ID','操作'],data.traces.map(t=>{
        const on=id===t.storyInstanceId, url=runLink(t);
        return `<tr data-id="${esc(t.storyInstanceId)}" class="${on?'selected':''}" ${on?'':rowGo(url)}
            ${context('EXECUTION',t.appName,t.storyInstanceId,t.favorite)}>
            <td>${date(t.startTime)}</td><td>${esc(t.instanceId||'—')}</td>${buildCell(t)}
            <td>${duration(t.totalCostMs)}</td><td class="mono" title="${esc(t.storyInstanceId)}">${esc(t.storyInstanceId)}</td>
            <td>${on?'当前执行':`<a href="${esc(url)}">查看详情 ${icon('chevron',12)}</a>`}</td></tr>`;
    }).join(''));
}
async function initDock() {
    const box=$('#runDock');
    if(!box) return;
    const isStory=box.closest('.story'), isIssue=page==='issues', t=detail?.instance;
    const storyId=isStory?story?.storyId:detail?.storyId;
    const key=isIssue?detail?.issueKey:storyId;
    const label=isStory?'执行记录':isIssue?'同类执行':'同故事执行';
    const choices=isStory?{peers:label}:{...(key?{peers:label}:{}),request:t?.triggerType==='HTTP'?'请求数据':'任务数据',raw:'原始记录'};
    if(isStory&&!key) {box.hidden=true;return;}
    box.dock={choices,active:!isStory&&key&&innerWidth>1000&&page!=='data'?'peers':'',run:isStory?'':t.storyInstanceId};
    if(!isStory&&page==='data'&&s.event) {
        const hit=groupEvents(detail).find(g=>g.rows.length>1&&g.rows.some(r=>r.id===s.event));
        if(hit) {
            box.dock.group=hit.rows;
            choices.sql='SQL 明细 · '+hit.rows.length;
            box.dock.active='sql';
        }
    }
    showDock(box);
    if(!key) return;
    const scope=isIssue?query({issueKey:key}):isStory&&s.triggerType==='HTTP'?query({storyId}):
        {storyId,buildId:isStory?s.buildId:'',limit:500};
    try {
        const res=await api('traces/search',scope);
        if(!box.isConnected) return;
        box.dock.data=res;
    } catch(e) {
        if(!box.isConnected) return;
        box.dock.error=e.message;
    }
    showDock(box);
}
function showDock(box) {
    const {choices,active,run,data,error,group}=box.dock;
    let body='',tools='';
    if(active==='peers') {
        body=data?dockTable(data,run):`<p class="pad muted">${esc(error||'正在读取执行记录…')}</p>`;
        tools=data?.hasMore?'仅显示最新 500 条':page==='issues'?esc(ranges[s.range]):'';
    } else if(active==='raw'||active==='request') {
        const {records,requestExceptionDetails,...request}=detail.instance;
        const value=active==='raw'?{records,requestExceptionDetails}:request;
        body=`<pre>${esc(json(value))}</pre>`;
        tools=btn('copyDock','复制','copy');
    } else if(active==='sql') {
        body=group.map(r=>{
            const statement=templates?null:detail.caseSql?.[r.id];
            const text=describeEvent(r,statement);
            return `<div class="row sqlItem ${r.id===s.event?'selected':''}"><small>+${duration(r.timestamp-detail.instance.startTime)}</small>
                <code class="grow">${esc(text)}</code>${btn('copyText',statement?.sql?'复制 SQL':'复制模板','copy',[text])}</div>`;
        }).join('');
        tools=btn('copyDock',templates?'复制模板':'复制这组 SQL','copy');
    }
    box.classList.toggle('opened',!!active);
    box.innerHTML=`${active?splitter('dock'):''}<div class="bar">${tabs(choices,active,'dock')}
        <div class="actions"><span class="muted">${tools}</span>${paneButton('toggleDock',active?'收起下方面板':'展开下方面板',active?'down':'up')}</div></div>
        ${active?`<div class="dockBody">${body}</div>`:''}`;
    const count=box.querySelector('.tabs button');
    if(data&&count) count.insertAdjacentHTML('beforeend',`<span class="badge">${data.total}</span>`);
    if(active==='peers'||active==='sql') box.querySelector('.selected')?.scrollIntoView({block:'nearest'});
    positionTimeline();
}
actions.dock=(el,key)=>{
    const box=$('#runDock');
    box.dock.active=key;
    if(key!=='sql') delete box.dock.choices.sql;
    showDock(box);
};
actions.toggleDock=()=>{
    const d=$('#runDock').dock;
    actions.dock(null,d.active?'':Object.keys(d.choices)[0]);
};
actions.copyDock=()=>{
    const pre=$('#runDock pre');
    const lines=[...document.querySelectorAll('#runDock code')].map(el=>el.textContent);
    return copy(pre?pre.textContent:templates?lines[0]:lines.join('\n'));
};
function openDetailTool(title,html) {
    const pane=$('.deskDetail');
    if(!pane) return openDialog(title,html,true);
    pane.querySelector('.detailTool')?.remove();
    pane.insertAdjacentHTML('beforeend',`<section class="detailTool"><div class="bar">
        <div class="row">${btn('returnDetail','返回执行详情','back')}<i class="sep"></i><h3>${esc(title)}</h3></div>
        ${paneButton('returnDetail','关闭','close')}</div><div class="space pad">${html}</div></section>`);
}
actions.returnDetail=()=>$('.detailTool')?.remove();
