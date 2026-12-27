'use strict';

const appColumns={appName:'应用',requestCount:'已采集请求',errorCount:'执行异常',
    businessFailureCount:'业务失败',slowCount:'慢请求',interfaceCount:'接口数',latestIssue:'最近问题'};
const appKinds={errorCount:'ERROR',businessFailureCount:'BUSINESS_FAILURE',slowCount:'SLOW'};
const appMetrics=Object.keys(appColumns).slice(1,-1);
const overviewLink=(appName,key,to=cutoff)=>{
    const scope={appName,to,range:s.range};
    if(key==='requestCount') return link('records',{...scope,triggerType:'HTTP'});
    if(key==='interfaceCount') return link('business',{...scope,triggerType:'HTTP'});
    if(key==='history') return link('records',scope);
    return link('issues',{...scope,kind:appKinds[key]});
};

function applicationRow(row) {
    const {appName,latestIssue:last,lastSeenAt}=row;
    const target=overviewLink(appName,last?'issues':'history');
    const identity=`<a class="appLink" href="${esc(target)}" title="${last?'查看问题':'查看执行记录'}">
        <span class="appGlyph">${icon('server',19)}</span><span class="appIdentity">
        <span class="appName"><b>${esc(appName)}</b>${clients.some(c=>c.appName===appName&&c.demo)?'<span class="badge">示例</span>':''}</span>
        <small>${clientStatus(appName)}</small></span></a>`;
    const counts=appMetrics.map(key=>{
        const value=row[key], label=appColumns[key];
        const destination=appKinds[key]?'问题排查 · '+label:key==='requestCount'?'执行跟踪 · HTTP 请求':'业务分析 · HTTP 接口';
        return `<td class="appMetric" data-field="${key}"><span class="metricName">${label}</span>${value?
           `<a class="appNumber ${tone(appKinds[key])||'normal'}" href="${esc(overviewLink(appName,key))}"
             aria-label="${esc(appName)} · ${label} ${value}，查看${destination}" title="${destination}">${value.toLocaleString('zh-CN')}</a>`:
           '<span class="appZero">0</span>'}</td>`;
    }).join('');
    const latest=last&&wideDesk()?link('issues',{appName,run:last.storyInstanceId,to:cutoff}):link('detail',{appName,id:last?.storyInstanceId});
    const fact=last?`<a class="appLatest" href="${esc(latest)}" title="查看最近问题 · ${esc(last.location)}">
        ${dot(last.kind)}<span class="appFact"><span class="appReq">${route(last)}<time>${date(last.startTime,true)}</time></span>
        <span class="appCause">${join(last.facts)||kinds[last.kind]}</span></span>${icon('chevron',15)}</a>`:
        `<a class="appLatest quiet" href="${esc(target)}"><span>${row.executionCount?'未发现问题':'该时段暂无记录'}</span>
        ${lastSeenAt?'<small>最近执行 '+date(lastSeenAt,new Date(lastSeenAt).toDateString()===new Date().toDateString())+'</small>':''}
        ${icon('chevron',15)}</a>`;
    return `<tr data-app="${esc(appName)}"><th scope="row">${identity}</th>${counts}<td class="appRecent">${fact}</td></tr>`;
}

function applicationsPage(rows) {
    if(!apps.length) return '<section class="card">'+intro()+'</section>';
    const problems=rows.filter(row=>row.latestIssue);
    const issueOnly=s.show==='issues';
    const shown=issueOnly?problems:rows;
    const key=Object.hasOwn(appColumns,s.sort)?s.sort:'latestIssue';
    const asc=s.asc==='1';
    const recent=x=>x.latestIssue?.startTime||0;
    const compare=(a,b)=>key==='appName'?a.appName.localeCompare(b.appName):
        key==='latestIssue'?recent(a)-recent(b):a[key]-b[key];
    shown.sort((a,b)=>(asc?1:-1)*compare(a,b)||recent(b)-recent(a)||b.requestCount-a.requestCount||a.appName.localeCompare(b.appName));
    const mode=(v,t,n,on)=>`<button class="appMode" ${action('appMode',v)} aria-pressed="${on}">${t} <span>${n}</span></button>`;
    const heads=Object.entries(appColumns).map(([k,name])=>{
        const on=key===k,order=on?(asc?'ascending':'descending'):'none';
        return `<th scope="col" aria-sort="${order}"><button class="appSort" ${action('appSort',k,on?!asc:k==='appName')}
            title="按${name}排序">${name}${icon(on?(asc?'up':'down'):'sortPair',13)}</button></th>`;
    }).join('');
    const none=s.find?empty('没找到匹配的应用','可以搜索应用名、客户端或接口路径。',btn('clearApps','清空搜索','refresh',[],'btn')):
        empty('这段时间内没有发现问题','可查看全部应用或选择更长的时间范围。',btn('appMode','查看全部应用','',[''],'btn'));
    return `<section class="appsView" aria-label="应用总览">
        <div class="appsToolbar"><h1>应用总览</h1>
        <div class="appModes" role="group" aria-label="筛选应用">${mode('','全部',rows.length,!issueOnly)}${mode('issues','有问题',problems.length,issueOnly)}</div>
        ${searchBar('搜应用、客户端或接口',s.find)}${rangeSelect()}${btn('refresh','','refresh',[],'muted','aria-label="刷新应用总览"')}</div>
        <div class="card appsCard"><div class="appScroll">
        <table class="appsTable" aria-label="各应用的采集情况">
        <colgroup><col class="appIdCol"><col span="5"><col class="appFactCol"></colgroup>
        <thead><tr>${heads}</tr></thead><tbody>${shown.map(applicationRow).join('')}</tbody>
        </table>${shown.length?'':none}</div>
        <footer class="appsNote">${icon('about',15)}<span>点击数字查看明细。请求仅统计已采集的 HTTP 调用，接口按请求方式和路径模板去重，执行异常包含后台任务。</span></footer>
        </div></section>`;
}

actions.appMode=(el,show)=>change({show});
actions.appSort=(el,sort,asc)=>change({sort,asc:asc?'1':''});
actions.clearApps=()=>change({find:'',show:''});
actions.intro=()=>openDialog('接入应用',intro(),true);

// Keep composition, the caret and the selected time window intact during directory searches.
let searchTimer, searchRevision=0;
function filterApps(input) {
    const rev=++searchRevision, gen=generation;
    clearTimeout(searchTimer);
    searchTimer=setTimeout(()=>run(async ()=>{
        if(gen!==generation||!input.isConnected) return;
        const {from,to}=query(), find=input.value.trim();
        const result=await api('applications',{from,to,keyword:find});
        if(gen!==generation||rev!==searchRevision||!input.isConnected) return;
        s.find=find;
        history.replaceState(history.state,'',link('home',s));
        const next=document.createElement('div');
        next.innerHTML=applicationsPage(result.items);
        for(const selector of ['.appModes','.appsCard']) $(selector)?.replaceWith(next.querySelector(selector));
    }),220);
}
