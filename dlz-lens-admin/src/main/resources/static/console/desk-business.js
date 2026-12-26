'use strict';

async function businessPage(gen) {
    const scopeQuery={appName:s.appName,buildId:s.buildId};
    const [paths,catalog]=await Promise.all([
        api('catalog',{...scopeQuery,view:'stories'}),
        api('catalog',{...scopeQuery,view:'entries',limit:100,query:s.query})
    ]);
    const entries=new Map();
    for(const p of paths.items) if(!entries.has(p.entryId)) entries.set(p.entryId,{...p,title:''});
    for(const item of catalog.items) {
        const old=entries.get(item.entryId);
        const v=item.versions.find(x=>x.buildId===old?.buildId)||item.versions[0];
        entries.set(item.entryId,{...v,versions:item.versions});
    }
    const current=entries.get(s.entryId)||entries.values().next().value;
    if(!current) return scope()+`<section class="card">${!apps.length?intro():empty('暂无业务入口','完整执行归档后可在这里查看故事。',btn('clearBusiness','全部版本','back'))}</section>`;
    const stories=paths.items.filter(x=>x.entryId===current.entryId);
    const selected=stories.find(x=>x.storyId===s.storyId)||stories[0];
    const appName=current.appName, entryId=current.entryId;
    const builds=unique([s.buildId,...(current.versions||[]).map(v=>v.buildId),...stories.flatMap(x=>x.builds)]);
    const [info,path]=await Promise.all([
        api('catalog',{view:'detail',entryId,appName,buildId:s.buildId||selected?.buildId||current.buildId}),
        selected?api('stories/'+enc(selected.storyId),{buildId:s.buildId}):null
    ]);
    if(gen!==generation) return '';
    entry=info.items[0]||current;
    story=path;
    const head=`<div class="actions">${btn('versions','版本管理','branch',[appName,entryId])}
        <select class="flat" data-change="buildId" aria-label="故事版本">${opt('','所有版本',s.buildId)}
        ${builds.map(b=>opt(b,b,s.buildId)).join('')}</select></div>`;
    const side=[...entries.values()].map(e=>`<a class="entry ${e.entryId===entryId?'active':''}"
        href="${esc(link('business',{entryId:e.entryId,buildId:s.buildId}))}"><span><b>${esc(e.title || e.route || e.handler)}</b>
        <small>${join([!s.appName?e.appName:'',e.method,e.title===e.route?'':e.route])}</small></span>${icon('chevron',14)}</a>`).join('');
    const body=`<section class="card story"><div class="space pad">
        <div class="between"><h1>${entry.knowledge?.title?esc(entry.knowledge.title)+'　':''}${route(entry)}</h1>
        ${btn('editEntry',entry.knowledge?'编辑入口说明':'补充入口说明','pencil',[],'muted',info.items.length?'':'disabled')}</div>
        <p>${esc(entry.knowledge?.description||entry.handler||'暂无入口说明')}</p>
        <div class="between muted"><span class="break">入口说明版本　${esc(entry.buildId)}</span>
        <span>${stories.length} 个故事 · ${stories.reduce((a,v)=>a+v.executionCount,0)} 次执行</span></div></div>
        ${stories.map((item,i)=>{
            const on=item.storyId===path.storyId;
            const title=item.title||'故事 '+(i+1);
            return `<div class="split pad between" ${context('STORY',appName,item.storyId)}>
                <a class="break" href="${esc(link('business',{entryId,buildId:s.buildId,storyId:item.storyId}))}">
                ${icon(on?'down':'chevron',15)} <b>${esc(title)}</b></a>
                <div class="actions"><span class="muted">${item.pendingCount?item.pendingCount+' 条建议 · ':''}${item.builds.length} 个版本</span>
                ${btn('storyRuns',item.executionCount+' 次执行','clock',[item.storyId],'btn')}
                ${more('STORY',appName,item.storyId)}</div></div>
                ${on?storySteps(path):''}`;
        }).join('')||empty('尚未观察到完整执行','入口已登记，采集到完整执行后会生成故事。')}</section>`;
    return scope(head)+`<div class="columns"><aside class="card"><div class="row filters">
        ${input('findEntry','筛选入口',s.query,'class="grow" type="search"')}</div>${side}
        ${catalog.hasMore?btn('lookupEntry','搜索更多入口','search'):''}</aside>
        <div>${body}<div class="note">按入口和步骤归并故事，跨版本复用相同步骤序列的标注。执行参数仅在现场显示。</div></div></div>`;
}
function storySteps(path) {
    const n=path.annotation, a=n.content;
    return `<div class="foot">
        <div class="between"><b>故事说明</b><div class="actions">${source(n)}
        ${btn('editNote',a.title?'编辑说明':'补充故事信息','pencil',[''])}</div></div>
        ${['when','result','tip'].map((k,i)=>a[k]?`<p>${['触发条件','执行结果','注意事项'][i]}　${esc(a[k])}</p>`:'').join('')}
        ${suggestion(n)}</div><div class="timeline">
        ${path.steps.map((step,i)=>{
            const note=step.annotation, value=note.content;
            return `<div class="step ${s.step===step.stepId?'focus':''}"><div class="time">${i+1}</div>
                <div class="rail"><i></i></div><div>
                ${value.label?`<b>${esc(value.label)}</b> ${source(note)}<br>`:''}
                <code>${esc(step.kind==='TX'?transaction[step.template]||step.template:step.template||step.kind)}</code>
                ${value.why?`<p class="muted">${esc(value.why)}</p>`:''}${suggestion(note)}</div>
                <div><span class="loc">${esc(step.location)}</span></div>
                <div class="right">${btn('editNote',value.label?'编辑':'标注','pencil',[step.stepId])}</div></div>`;
        }).join('')||'<div class="pad muted">未采集到中间步骤</div>'}</div>`;
}
const source=n=>`<small>${n.locked?icon('padlock',12):''} ${n.source==='manual'?'人工标注':n.source==='accepted'?'已采纳建议':''}</small>`;
function suggestion(n) {
    if(!n.suggestionId) return '';
    return `<div class="inset"><b>待审核建议</b><p>${join(Object.values(n.suggestion))}</p>
        ${btn('review','采纳','check',[n.stepId,'ACCEPT'],'btn',n.locked?'disabled':'')}
        ${btn('review','忽略','close',[n.stepId,'IGNORE'])}</div>`;
}
actions.storyRuns=async (el,storyId)=>{
    const r=await api('traces/search',{storyId,buildId:s.buildId,limit:500});
    openDialog('执行记录 · '+r.total,`<span class="muted">按时间倒序显示，最多 500 条</span>
        ${r.total?rowsFor(r.traces,true):'<p>该故事目前没有执行记录。</p>'}`,true);
};
actions.clearBusiness=()=>go('business');
actions.lookupEntry=()=>change({query:$('[name=findEntry]').value});
actions.versions=async (el,appName,entryId)=>{
    const r=await api('catalog',{view:'builds',appName,limit:15});
    while(r.hasMore && r.items.length<r.total) {
        const next=await api('catalog',{view:'builds',appName,limit:15,offset:r.items.length});
        if(!next.items.length) break;
        r.items.push(...next.items);
        r.hasMore=next.hasMore;
    }
    openDialog('应用版本 · '+appName,`<p class="muted">版本清理影响该应用在相应版本中的全部入口。</p>
        ${r.items.map(b=>`<div class="between split" ${context('BUILD',appName,b.buildId)}>
            <a href="${esc(link('business',{appName,buildId:b.buildId,entryId}))}">${esc(b.buildId)}</a>
            ${btn('remove','删除版本','trash',['BUILD',appName,b.buildId])}</div>`).join('')||'暂无登记版本'}`);
};
actions.editEntry=()=>openDialog('入口说明',`<form class="space" id="entry">
    <small>${join([entry.appName,entry.route,entry.buildId])}</small>
    <label>标题${input('title','入口标题',entry.knowledge?.title||entry.route,'required maxlength="200"')}</label>
    <label>说明<textarea name="description" rows="5" required maxlength="3000">${esc(entry.knowledge?.description)}</textarea></label>
    ${entry.knowledge?.origin==='MANUAL'?btn('unlockEntry','解除人工锁定','padlock'):''}${footer('保存')}</form>`);
forms.entry=async (form,v)=>{
    const r=await write('catalog/description',{...v,entryId:entry.entryId,appName:entry.appName,buildId:entry.buildId,
        expectedRevision:entry.revision,keywords:entry.knowledge?.keywords||''});
    if(r.status==='CONFLICT') throw Error('已有新的说明，请刷新后编辑');
    modal.close();
    await render(true);
};
actions.unlockEntry=()=>forms.entry(null,{unlock:true});
const noteById=step=>step?story.steps.find(v=>v.stepId===step).annotation:story.annotation;
actions.editNote=(el,step)=>{
    const n=noteById(step), v=n.content;
    const fields=step?{label:'步骤名称',why:'说明'}:{title:'故事名称',when:'触发条件',result:'执行结果',tip:'注意事项'};
    openDialog(step?'步骤标注':'故事说明',`<form id="note" class="space">
        <input type="hidden" name="stepId" value="${esc(step)}">
        ${Object.entries(fields).map(([key,title],i)=>`<label>${title}${i?
            `<textarea name="${key}" rows="2" maxlength="3000">${esc(v[key])}</textarea>`:
            input(key,title,v[key],'required maxlength="200"')}</label>`).join('')}
        <label><input type="checkbox" name="locked" ${n.locked||!n.revision?'checked':''}>锁定标注，暂停接收 MCP 建议</label>
        ${n.revision?btn('review',n.locked?'仅解除锁定':'仅锁定','padlock',[step,n.locked?'UNLOCK':'LOCK']):''}
        ${footer('保存')}</form>`);
};
actions.review=async (el,step,action,content,locked)=>{
    const n=noteById(step);
    await write('stories/'+enc(story.storyId)+'/annotations',{stepId:step,target:step?'STEP':'STORY',action,content,locked,
        appName:story.appName,entryId:story.entryId,expectedRevision:n.revision,suggestionId:n.suggestionId,requestId:rid()});
    modal.close();
    await render(true);
};
forms.note=(form,{stepId,locked,...v})=>actions.review(null,stepId,'SAVE',v,!!locked);
