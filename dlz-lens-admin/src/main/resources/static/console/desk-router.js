'use strict';

const loadExecution=id=>api('v2/story-instances/'+enc(id),{},'GET',null,true);
function arrangeSelectors() {
    const form=$('#filters'), choices=form.querySelector('.logChoices');
    const place=()=>{
        const narrow=form.clientWidth<820;
        const target=form.querySelector(narrow?'#advanced':'.logFind');
        if(choices.parentElement!==target) target.insertBefore(choices,narrow?target.firstChild:target.querySelector('button'));
    };
    place();
    const observer=new ResizeObserver(()=>form.isConnected?place():observer.disconnect());
    observer.observe(form);
}
const resetPane={run:'',event:'',closed:''};
async function render(keep=false) {
    const gen=++generation;
    cutoff=Date.now();
    clearInterval(monitor);
    menu.hidden=stack.hidden=true;
    const [name,queryString]=location.hash.slice(1).split('?');
    const previous=page, prior=s;
    const listTop=$('.deskList .issuesList,.logGrid,.treeScroll,.sqlGroups')?.scrollTop||0;
    page=['home','issues','detail','records','business','data','favorites','example'].includes(name)?name:'home';
    s=Object.fromEntries(new URLSearchParams(queryString));
    if(page==='home') delete s.appName;
    document.body.dataset.page=page;
    if(page==='favorites') s.range='all';
    else if(!Object.hasOwn(ranges,s.range)) s.range='1';
    if(!keep || previous!==page) templates=false;
    if(previous!==page) following=page==='records'&&!s.to&&!s.before;
    if(previous!==page||!s.run&&!keep) main.classList.remove('maximized');
    const top=keep?scrollY:0, inner=keep?$('.scroll')?.scrollTop:0;
    if(!keep) {
        modal.close();
        $('#message').hidden=!$('#message button');
        if(previous!==page) main.innerHTML='<div class="pad muted">读取中…</div>';
    }
    chain=detail=entry=story=null;
    try {
        let content;
        if(page==='home') {
            const {from,to}=query();
            const result=await api('applications',{from,to,keyword:s.find});
            if(gen!==generation) return;
            clients=result.clients;
            apps=result.applications;
            content=applicationsPage(result.items);
            nav();
        } else {
            const [meta,nodes]=await Promise.all([api('traces/search',{limit:1,appName:s.appName,includeOptions:page==='business'}),api('clients')]);
            if(gen!==generation) return;
            clients=nodes.clients;
            favoriteTotal=meta.favoriteCount;
            apps=unique([...meta.applications,...clients.map(c=>c.appName),s.appName]);
            nav();
            if(page==='detail'||page==='example') {
                const data=page==='example'?example():await loadExecution(s.id);
                if(gen!==generation) return;
                detail=data;
                content=detailPage(data);
            } else if(page==='issues') content=await issuesPage();
            else if(page==='business') content=await businessPage(gen,meta.builds);
            else if(page==='data') content=await dataPage();
            else content=await recordsPage();
        }
        if(gen!==generation) return;
        main.innerHTML=content;
        if($('#filters')) arrangeSelectors();
        if($('.treePanel') && s.query) filterStories(s.query);
        const selected=canSplit()&&(s.run||$('.problems')?.dataset.first);
        if(selected) {
            const left=document.createElement('div');
            left.className='deskList';
            if(page==='business'&&$('.treePanel')) left.append($('.treePanel'));
            else left.append(...main.childNodes);
            if(!left.querySelector('[data-axis]')) left.insertAdjacentHTML('beforeend',splitter('list'));
            const right=document.createElement('section');
            right.className='deskDetail';
            right.setAttribute('aria-label','执行详情');
            right.innerHTML='<div class="pad muted">正在读取现场…</div>';
            main.replaceChildren(left,right);
            try {
                const data=await loadExecution(selected);
                if(gen!==generation) return;
                detail=data;
                right.innerHTML=detailPage(data);
                initDock();
            } catch(e) {
                if(gen!==generation) return;
                right.innerHTML=empty('该现场已不可用',e.message,btn('closeRun','关闭详情','close'));
            }
        } else if($('#runDock')) initDock();
        if(previous===page&&s.appName===prior.appName && (s.run||prior.run||keep||page==='business'||page==='data')) {
            const list=$('.deskList .issuesList,.logGrid,.treeScroll,.sqlGroups');
            if(list) list.scrollTop=listTop;
        }
        if(selected) selectedRow();
        else if($('.treeStory.active')) $('.treeStory.active').scrollIntoView({block:'nearest'});
        if($('.sqlGroups .selected')) $('.sqlGroups .selected').scrollIntoView({block:'nearest'});
        window.scrollTo(0,top);
        if(inner&&$('.scroll')) $('.scroll').scrollTop=inner;
        if(!keep&&!selected&&$('.focus')) $('.focus').scrollIntoView({block:'nearest'});
        if(selected) positionTimeline();
        if($('#incoming')&&!s.to&&!s.before) {
            watermark=$('#incoming').dataset.mark;
            monitor=setInterval(()=>run(()=>updateRecords(gen)),3000);
        }
    } catch(e) {
        if(gen!==generation) return;
        main.innerHTML=`<div class="card">${empty('无法读取当前视图',e.message,btn('back','返回','back')+btn('refresh','重试','refresh'))}</div>`;
    }
}
Object.assign(actions,{
    copyText:(el,text)=>copy(text),
    share:()=>copy(detail?new URL(link('detail',{appName:detail.instance.appName,id:detail.instance.storyInstanceId,event:s.event}),location.href).href:location.href),
    closeRun:()=>change({run:'',event:'',closed:page==='business'&&s.run?'':1}),
    refresh:()=>s.to&&!s.digest?change({to:''}):render(),
    close:()=>modal.close(),
    back:()=>history.state?.lens?history.back():go('issues'),
    kind:(el,kind)=>change({kind,...resetPane}),
    occurrences:(el,issueKey,id)=>{
        if(!wideDesk()) return go('records',{issueKey,to:s.to||cutoff});
        if(detail?.issueKey!==issueKey||!$('#runDock')) return change({run:id,closed:''});
        if(chain) actions.related();
        actions.returnDetail();
        actions.dock(null,'peers');
    },
    tab:(el,p)=>go(p,{range:p==='favorites'?'all':s.range}),
    reset:()=>go(page,{range:'all'}),
    quick:(el,finding)=>{ $('#filters [name=finding]').value=finding; $('#filters').requestSubmit(); },
    advanced:el=>{const box=$('#advanced');box.hidden=!box.hidden;el.setAttribute('aria-expanded',String(!box.hidden));},
    follow:()=>{following=!following;return render();},
    resumeLive:()=>{following=true;change({to:'',...resetPane});},
    dataMode:(el,mode)=>change({mode,digest:'',table:'',to:'',tableName:'',...resetPane}),
    resetDigest:()=>change({digest:'',table:'',to:'',...resetPane}),
    example:()=>go('example')
});
forms.savedSearch=(form,v)=>change({...v,...resetPane});
forms.filters=(form,v)=>change({...v,...resetPane,to:v.before?'':s.to,more:$('#advanced').hidden?'0':'1'});
forms.sqlFilter=(form,v)=>change({...v,...resetPane,digest:'',table:'',to:''});
forms.search=async (form,{keyword})=>{
    let key=keyword.trim();
    if(page==='home') return change({find:key});
    if(/^https?:\/\//i.test(key)) {
        try {
            const u=new URL(key);
            if(u.hash.startsWith('#detail?')) key=new URLSearchParams(u.hash.slice(8)).get('id')||key;
        } catch { /* Search the original text. */ }
    }
    if(!key) return change({keyword:'',...resetPane});
    const result=await api('traces/search',{storyInstanceId:key,limit:1});
    if(result.traces.length) {
        const match=result.traces[0];
        if(wideDesk()) return go(match.kind?'issues':'records',{appName:match.appName,range:'all',run:key,keyword:key});
        return go('detail',{appName:match.appName,id:key});
    }
    const related=await api('traces/search',{distributedTraceId:key,limit:1});
    if(related.total) return go('records',{appName:'',distributedTraceId:key,range:'all'});
    change({keyword:key,...resetPane});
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
    if(page==='home'&&el.closest('#search')&&!event.isComposing) filterApps(el);
    if(el.name==='findEntry'&&$('.treePanel')) return filterStories(el.value);
    if(el.name==='findEntry') document.querySelectorAll('aside .entry').forEach(row=>{
        row.classList.toggle('filtered',!row.textContent.toLowerCase().includes(el.value.trim().toLowerCase()));
    });
    if(el.name==='level') {
        el.form.querySelector('.levelHelp').textContent=levelHelp[el.value];
        const start=el.form.querySelector('[value="START_30M"]');
        if(start) start.disabled=el.value==='LOG'||!clients.find(c=>c.clientId===el.form.elements.id.value)?.online;
    }
});
document.addEventListener('change',event=>{
    const el=event.target, key=el.dataset.change;
    if(key==='keep') run(()=>actions.remove(el,preview.target,preview.appName,preview.targetId,el.checked));
    else if(key==='appName') {
        if(page==='home') {
            const app=[...document.querySelectorAll('[data-app]')].find(row=>row.dataset.app===el.value);
            if(app) {location.hash=app.querySelector('.appLink').hash;return;}
        }
        const dest=page==='home'?'issues':['detail','example'].includes(page)?'records':page;
        go(dest,{appName:el.value});
    }
    else if(key==='buildId') change({buildId:el.value,storyId:'',...resetPane});
    else if(key==='range') change({range:el.value,to:'',after:'',before:'',...resetPane});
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
    if(wideDesk()&&page==='issues'&&!modal.open&&menu.hidden&&!e.target.closest('input,textarea,select,[data-axis]')&&
        (e.key==='ArrowUp'||e.key==='ArrowDown')) {
        e.preventDefault();
        moveIssue(e.key==='ArrowUp'?-1:1);
        return;
    }
    if(e.key==='Escape') {
        if(!modal.open&&menu.hidden&&stack.hidden) {
            if($('.detailTool')) return actions.returnDetail();
            if(main.classList.contains('maximized')) return actions.maximize($('[data-act=maximize]'));
            if(page==='data'&&(s.digest||s.table)&&!s.run) return actions.resetDigest();
        }
        if(chain&&!modal.open&&menu.hidden&&stack.hidden) {run(actions.related);return;}
        if(!modal.open && menu.hidden && stack.hidden && ($('.deskDetail')||$('.bizDesk .story'))&&!e.target.closest('input,textarea,select')) actions.closeRun();
        menu.hidden=stack.hidden=true;
    }
    if(e.key==='Enter'&&e.target.matches('[data-go]')) location.hash=e.target.dataset.go;
    const finder=$('#search input,#savedSearch input,#filters [name=keyword],#sqlFilter [name=keyword],aside [name=findEntry]');
    if(e.key==='/'&&!modal.open&&!e.target.closest('input,textarea,select')&&finder) {
        e.preventDefault();
        finder.focus();finder.select();
    }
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
