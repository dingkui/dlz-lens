'use strict';

async function render(keep=false) {
    const gen=++generation;
    cutoff=Date.now();
    clearInterval(monitor);
    menu.hidden=stack.hidden=true;
    const [name,queryString]=location.hash.slice(1).split('?');
    const previous=page;
    page=['issues','detail','records','business','data','favorites','example'].includes(name)?name:'issues';
    s=Object.fromEntries(new URLSearchParams(queryString));
    if(!Object.hasOwn(ranges,s.range)) s.range=page==='favorites'?'all':'1';
    if(!keep || previous!==page) templates=false;
    if(previous!==page) following=false;
    const top=keep?scrollY:0, inner=keep?$('.scroll')?.scrollTop:0;
    if(!keep) {
        modal.close();
        $('#message').hidden=!$('#message button');
        main.innerHTML='<div class="pad muted">读取中…</div>';
    }
    detail=entry=story=null;
    try {
        if(!['detail','example'].includes(page)) {
            const [meta,nodes]=await Promise.all([api('traces/search',{limit:1}),api('clients')]);
            if(gen!==generation) return;
            clients=nodes.clients;
            apps=unique([...meta.applications,...clients.map(c=>c.appName),s.appName]);
            if(!s.appName&&apps.length===1) s.appName=apps[0];
        }
        nav();
        let content;
        if(page==='detail'||page==='example') {
            const data=page==='example'?example():await api('v2/story-instances/'+enc(s.id),{},'GET',null,true);
            if(gen!==generation) return;
            detail=data;
            content=detailPage(data);
        } else if(page==='issues') content=await issuesPage();
        else if(page==='business') content=await businessPage(gen);
        else if(page==='data') content=await dataPage();
        else content=await recordsPage();
        if(gen!==generation) return;
        main.innerHTML=content;
        window.scrollTo(0,top);
        if(inner&&$('.scroll')) $('.scroll').scrollTop=inner;
        if(!keep&&$('.focus')) $('.focus').scrollIntoView({block:'center'});
        if($('#incoming')&&!s.to&&!s.before) {
            watermark=$('#incoming').dataset.mark;
            monitor=setInterval(()=>run(()=>updateRecords(gen)),4000);
        }
    } catch(e) {
        if(gen!==generation) return;
        main.innerHTML=`<div class="card">${empty('无法读取当前视图',e.message,btn('back','返回','back')+btn('refresh','重试','refresh'))}</div>`;
    }
}
Object.assign(actions,{
    copyText:(el,text)=>copy(text),
    share:()=>copy(location.href),
    refresh:()=>render(),
    close:()=>modal.close(),
    back:()=>history.state?.lens?history.back():go('issues'),
    kind:(el,kind)=>change({kind}),
    occurrences:(el,issueKey)=>go('records',{issueKey,to:cutoff}),
    tab:(el,p)=>go(p,{range:p==='favorites'?'all':s.range}),
    reset:()=>go(page,{range:'all'}),
    advanced:()=>$('#advanced').hidden=!$('#advanced').hidden,
    follow:()=>{following=!following;return render();},
    dataMode:(el,mode)=>change({mode,digest:''}),
    resetDigest:()=>change({digest:'',to:''}),
    example:()=>go('example')
});
forms.filters=(form,v)=>change({...v,to:v.before?'':s.to,more:$('#advanced').hidden?'':'1'});
forms.sqlFilter=(form,v)=>change(v);
forms.search=async (form,{keyword})=>{
    let key=keyword.trim();
    if(/^https?:\/\//i.test(key)) {
        try {
            const u=new URL(key);
            if(u.hash.startsWith('#detail?')) key=new URLSearchParams(u.hash.slice(8)).get('id')||key;
        } catch { /* Search the original text. */ }
    }
    if(!key) return go('records');
    const result=await api('traces/search',{storyInstanceId:key,limit:1});
    if(result.traces.length) return go('detail',{id:key});
    const related=await api('traces/search',{distributedTraceId:key,limit:1});
    if(related.total) return go('records',{appName:'',distributedTraceId:key,range:'all'});
    go('records',{keyword:key,range:'all'});
};
document.addEventListener('submit',event=>{
    event.preventDefault();
    const f=event.target, handler=forms[f.dataset.form||f.id];
    if(!handler||f.dataset.busy) return;
    f.dataset.busy='1';
    run(()=>handler(f,formValues(f),event.submitter)).finally(()=>delete f.dataset.busy);
});
document.addEventListener('input',event=>{
    const el=event.target;
    if(el.name==='findEntry') document.querySelectorAll('aside .entry').forEach(row=>{
        row.classList.toggle('filtered',!row.textContent.toLowerCase().includes(el.value.trim().toLowerCase()));
    });
    if(el.name==='level') {
        const start=el.form.querySelector('[value="START_30M"]');
        if(start) start.disabled=el.value==='LOG'||!clients.find(c=>c.clientId===el.form.elements.id.value)?.online;
    }
});
document.addEventListener('change',event=>{
    const el=event.target, key=el.dataset.change;
    if(key==='keep') run(()=>actions.remove(el,preview.target,preview.appName,preview.targetId,el.checked));
    else if(key==='appName') go(page,{appName:el.value});
    else if(key==='buildId') change({buildId:el.value});
    else if(key==='range') change({range:el.value,to:'',after:'',before:''});
});
document.addEventListener('click',event=>{
    const el=event.target;
    menu.hidden=true;
    const control=el.closest('[data-act]');
    if(control) {
        const fn=actions[control.dataset.act];
        if(fn) run(()=>fn(control,...JSON.parse(control.dataset.args)));
    } else if(!el.closest('button,a,input,textarea,select,summary,label')) {
        const row=el.closest('[data-go]');
        if(row&&!getSelection().toString()) location.hash=row.dataset.go;
    }
});
document.addEventListener('contextmenu',event=>{
    const el=event.target.closest('[data-context]');
    if(el) {
        event.preventDefault();
        menuFor(event.clientX,event.clientY,...JSON.parse(el.dataset.context));
    }
});
document.addEventListener('keydown',e=>{
    if(e.key==='Escape') menu.hidden=stack.hidden=true;
    if(e.key==='Enter'&&e.target.matches('[data-go]')) location.hash=e.target.dataset.go;
    if(e.key==='/'&&!modal.open&&!e.target.closest('input,textarea,select')&&$('#search input')) {
        e.preventDefault();
        $('#search input').focus();
    }
});
window.addEventListener('resize',()=>{
    const search=$('#search input');
    if(search) search.placeholder=innerWidth<720?'搜索或粘贴 ID':'搜接口、表名、异常或粘贴 ID';
});
window.addEventListener('hashchange',()=>{
    history.replaceState({lens:true},'');
    if(auth) run(()=>render());
});
// Keep bookmarks created by the classic console usable after upgrading.
const legacy=new URLSearchParams(location.hash.slice(1));
if(['saved','baseline','record'].some(k=>legacy.has(k))) location.replace('index.html'+location.hash);
else {
    if(legacy.has('request')) history.replaceState(null,'',link('detail',{id:legacy.get('request')}));
    run(start);
}
