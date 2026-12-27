'use strict';

const states={APPLIED:'已生效',PENDING:'等待心跳确认',OFFLINE:'离线',RESTRICTED:'受本地策略限制',UNSUPPORTED:'旧版客户端',CONFLICT:'实例 ID 冲突'};
const preferenceTabs={capture:'采集设置',appearance:'样式设置',mcp:'MCP 服务',password:'修改密码',
    help:'使用帮助',updates:'版本更新',about:'关于我们'};
const prefIcons={capture:'adjust',appearance:'monitor',mcp:'plug',password:'padlock',help:'book',updates:'refresh',about:'about'};
function settingsTab(key,html) {
    const group=(label,items)=>`<div class="prefGroup"><small>${esc(label)}</small>
        ${items.map(id=>btn(id,preferenceTabs[id],prefIcons[id],[],key===id?'on':'',`aria-pressed="${key===id}"`)).join('')}</div>`;
    modal.className='settingsPane';
    menu.hidden=stack.hidden=true;
    modal.innerHTML=`<div class="prefTop">${btn('close','返回工作台','back')}<i class="sep"></i><h2 id="dialog-title">设置</h2></div>
        <div class="prefLayout">
        <nav class="settingsNav card" aria-label="设置页签">
            ${group('工作台',['capture','appearance','mcp'])}${group('帮助与支持',['help','updates','about'])}
            ${auth.authRequired?group('当前账号 · '+(auth.username||'已登录'),['password'])+btn('logout','退出登录','logout'):''}
        </nav>
        <section class="settingsBody card" data-pref="${key}"><div class="prefHead between">
            <h2>${preferenceTabs[key]}</h2>${key==='capture'?`<span>${esc(s.appName||'全部应用')}</span>`:''}
            ${key==='appearance'?'<p class="muted">更改立即生效，偏好保存在当前浏览器。</p>':''}</div>
            <div class="prefBody space">${html}</div><div class="error bad" role="alert"></div></section></div>`;
    if(!modal.open) modal.showModal();
    modal.scrollTop=0;
}
let activeClient='';
actions.settings=()=>actions.capture();
const choices=(action,options,value)=>`<div class="segments">${options.map(([v,n,i])=>
    btn(action,n,i||'',[v],value===v?'on':'',`aria-pressed="${value===v}"`)).join('')}</div>`;
actions.appearance=()=>{
    const layout=(mode,name,text)=>{
        const active=wideDesk()===(mode==='wide');
        return `<button ${action('layout',mode)} class="layoutOption" aria-label="${name}" aria-pressed="${active}">
            <span class="layoutSketch ${mode}"><span><i></i><i></i></span></span>
            <span class="between"><b>${name}</b><i>${active?icon('check',13):''}</i></span>
            <small>${text}</small></button>`;
    };
    settingsTab('appearance',`<div class="prefSection"><h3>工作台布局</h3><div class="layoutChoices">
        ${layout('wide','宽屏版','列表与详情并排，关联记录从下方展开。')}
        ${layout('simple','简约版','列表居中，点击记录后专注查看详情。')}</div></div>
        <div class="prefSection"><div class="between"><h3>显示密度</h3>
        ${choices('density',[['compact','紧凑'],['medium','中等'],['loose','宽松']],document.body.dataset.density)}</div>
        <div class="densityPreview" aria-label="行间距预览">
        <div><small>14:32:08</small>${route({method:'POST',route:'/order/create'})}<small>order-01</small><span>320 ms</span></div>
        <div><small>14:30:51</small>${route({method:'GET',route:'/order/list'})}<small>order-01</small><span>2.8 s</span></div>
        </div></div>
        <div class="prefSection between"><h3>色彩风格</h3>
        ${choices('theme',[['light','白天模式','sun'],['dark','黑夜模式','moon'],['auto','跟随系统','monitor']],theme())}</div>`);
};
actions.theme=(el,mode)=>{localStorage.setItem(themeKey,mode);theme();actions.appearance();};
actions.density=(el,value)=>{localStorage.setItem('dlz-lens-density',value);appearance();actions.appearance();};
actions.layout=async (el,value)=>{
    if(wideDesk()===(value==='wide')) return;
    localStorage.setItem('dlz-lens-layout',value);
    appearance();
    if(!wideDesk()&&s.run) history.replaceState(history.state,'',link('detail',{id:s.run,event:s.event}));
    actions.appearance();
    await render(true);
};
actions.logout=async ()=>{await write('logout',{});history.replaceState(null,'','#home');login();};
actions.help=()=>settingsTab('help',`<p>首页按应用显示已采集的请求和问题。点击数字进入对应列表，应用间共用的链路 ID 可在执行详情中查看。</p><h3>定位问题</h3><p>在问题列表中点击一行查看最近一次执行。点击执行次数查看全部同类记录。按 / 搜索接口、表名、异常或现场 ID。</p>
    <h3>检查执行细节</h3><p>悬停或点按调用位置查看堆栈。只有采集到完整、安全的绑定参数时才能复制带值 SQL。复制给 AI 前请检查敏感信息。</p>
    <h3>了解系统</h3><p>从执行详情进入所属故事，查看无参数的步骤模板，补充说明，再从执行次数回到具体现场。收藏可以保护执行记录，右键菜单提供清理操作。</p>
    <div class="row">${btn('example','查看示例现场','play',[],'btn')}<a href="index.html">更多接入与诊断工具 ${icon('external')}</a></div>`);
actions.about=()=>settingsTab('about',`<div class="brand">${logo} DLZ Lens</div>
    <p>版本 0.9.2　·　Java 应用执行跟踪与问题排查</p>
    <p class="muted">本机${config.persistent?'已开启持久化':'使用内存存储，重启后数据将丢失'}。列表按已保留的执行记录查询。</p>`);
actions.updates=()=>settingsTab('updates',`<h3>当前版本　0.9.2</h3>
    <p>新增问题排查、执行收藏、热点 SQL 现场、故事标注与客户端采集策略。</p>
    <p class="muted">未配置在线更新源。升级前请备份数据并核对版本说明。</p>`);
actions.password=()=>settingsTab('password',auth.canChangePassword&&config.persistent?
    `<form id="password" class="space"><label>当前密码<input type="password" name="currentPassword" required autocomplete="current-password"></label>
    <label>新密码<input type="password" name="newPassword" minlength="8" maxlength="256" required autocomplete="new-password"></label>
    <label>确认新密码<input type="password" name="repeat" required autocomplete="new-password"></label>
    <small>至少 8 位，修改后需要重新登录。</small>${footer('修改密码')}</form>`:
    '<p>当前账号由部署配置管理或未启用持久化。请检查 Admin 的密码与存储配置。</p>');
forms.password=async (form,{currentPassword,newPassword,repeat})=>{
    if(newPassword!==repeat) throw Error('两次输入的新密码不一致');
    await write('account/password',{currentPassword,newPassword},'PUT');
    login();
    message('密码已修改，请重新登录');
};
actions.mcp=async ()=>{
    const r=await api('settings/mcp');
    settingsTab('mcp',`<div class="between"><h3>只读 MCP</h3><b>${r.enabled?'已开启':'未开启'}</b></div>
        <pre>${esc(new URL('./mcp',location.href).href)}</pre>
        <pre>${esc(json({mcpServers:{lens:{type:'http',url:new URL('./mcp',location.href).href,headers:{Authorization:'Bearer <DLZ_LENS_MCP_READ_TOKEN>'}}}}))}</pre>
        <p>此开关控制只读工具。知识写入通道由部署配置和独立令牌控制，标注建议由外部 AI 提交，在故事中审核。</p>
        ${r.configured?btn('toggleMcp',r.enabled?'关闭只读 MCP':'开启只读 MCP','plug',[!r.enabled,r.revision],'btn'):
            '<p class="muted">请先在 Admin 配置只读 MCP 服务及令牌，然后重启。</p>'}`);
};
actions.toggleMcp=async (el,enabled,expectedRevision)=>{
    await write('settings/mcp',{enabled,expectedRevision},'PUT');
    return actions.mcp();
};
actions.capture=async ()=>{
    const gen=generation;
    const result=await api('clients');
    if(gen!==generation) return;
    clients=result.clients;
    showCapture();
};
actions.selectClient=(el,id)=>{activeClient=id;showCapture();};
const captureInfo=p=>p?join([levels[p.level],p.pushParameters?'参数开':'参数关']):'';
function showCapture() {
    const list=clients.filter(c=>!s.appName||s.appName===c.appName);
    const real=list.filter(c=>!c.demo);
    const selected=list.find(c=>c.clientId===activeClient)||real.find(c=>c.desired)||list[0];
    activeClient=selected?.clientId||'';
    const tabs=list.map(c=>`<button class="clientOption" ${action('selectClient',c.clientId)} aria-pressed="${c===selected}">
        <span class="between"><b>${esc(c.instanceId)}</b><small>${c.demo?'示例':esc(states[c.state]||'未确认')}</small></span>
        <small>${join([!s.appName?c.appName:'',c.demo?'离线数据':captureInfo(c.desired)])}</small></button>`).join('');
    settingsTab('capture',`<div class="prefSection"><div class="between"><h3>客户端</h3>
        <div class="actions"><small>${real.length?real.filter(c=>c.online).length+'/'+real.length+' 在线':''}</small>
            ${btn('capture','刷新','refresh')}</div></div>
        <div class="clientChoices">${tabs||'<p>还没有客户端心跳，请先接入应用。</p>'}</div></div>
        ${selected?captureForm(selected):''}`);
}
function captureForm(c) {
    const p=c.desired, a=c.applied;
    if(c.demo) return '<p class="prefSection muted">示例客户端没有真实心跳，无法下发采集设置。</p>';
    const head=`<div class="prefSection"><div class="between"><b>${esc(c.instanceId)}　<small>${c.online?'在线':'离线'}</small></b>
        <span class="muted">${esc(states[c.state]||'未确认')}</span></div>
        <p class="muted">${join([c.appName,a?.buildVersion||c.buildId,'上次心跳 '+date(c.lastHeartbeatAt),captureInfo(a),a?'配置 v'+a.appliedRevision:''])}</p></div>`;
    if(c.state==='CONFLICT'||!p) return head+`<p class="prefSection">${p?'有多个进程使用相同的实例 ID，请先设置唯一 ID。':'升级到 0.9.2 客户端后可设置。'}</p>`;
    const full=p.fullUntil>Date.now();
    return head+`<form class="captureForm" data-form="capture">
        <input type="hidden" name="id" value="${esc(c.clientId)}">
        <div class="prefField"><b>采集等级</b><div>
            <div class="segments">${Object.entries(levels).map(([id,name])=>
                `<label><input type="radio" name="level" value="${id}" ${p.level===id?'checked':''}>${name}</label>`).join('')}</div>
            <p class="muted levelHelp">${levelHelp[p.level]}</p></div></div>
        <div class="prefField"><b>推送参数</b><div><label class="paramSwitch">
            <input type="checkbox" role="switch" name="pushParameters" ${p.pushParameters?'checked':''}>
            <span></span></label>
            <p class="muted">${a?.parametersAllowed===false?'客户端本地已禁用参数，远程设置不能覆盖本地限制。':'参数完整时可复制带值 SQL。更改只影响后续上报。'}</p></div></div>
        <div class="prefField"><b>临时全量</b><div>
        ${full?`<button class="btn" value="STOP">停止全量</button> <small>全量至 ${date(p.fullUntil,true)}</small>`:
            `<button class="btn" value="START_30M" ${c.online&&p.level!=='LOG'?'':'disabled'}>${icon('capture')} 开启全量 30 分钟</button>`}
        <p class="muted">到期后恢复原等级，参数开关保持不变。</p></div></div>
        <footer class="between"><span class="muted">${icon('refresh',14)} 保存后随该客户端下次心跳下发</span>
        <button class="primary" value="KEEP">保存</button></footer></form>`;
}
const levelHelp={ERROR:'保留执行异常和业务失败。',WARN:'在错误的基础上，记录慢请求和慢 SQL。',LOG:'保留所有采集到的执行。'};
forms.capture=async (form,v,submitter)=>{
    const c=clients.find(c=>c.clientId===v.id);
    await write('clients/'+enc(v.id)+'/capture',{expectedRevision:c.desired.revision,level:v.level,
        pushParameters:!!v.pushParameters,temporaryAction:submitter?.value||'KEEP'},'PUT');
    await actions.capture();
};
const targets={EXECUTION:'执行记录',STORY:'故事',BUILD:'版本'};
function menuFor(x,y,type,app,id,saved) {
    if(!id) return;
    const content=`<div class="muted filters">${targets[type]}</div>
        ${type==='EXECUTION'?btn('favorite',saved?'取消收藏':'收藏',saved?'starOn':'star',[id,!saved]):''}
        ${btn('remove',saved?'已收藏，禁止删除':'删除'+targets[type],'trash',[type,app,id],'',saved?'disabled':'')}`;
    if(modal.open) {
        const savedTitle=$('#dialog-title').textContent;
        openDialog(savedTitle,content);
    } else popup(content,x,y);
}
actions.more=(el,...args)=>{const r=el.getBoundingClientRect();menuFor(r.right-185,r.bottom,...args);};
actions.favorite=async (el,id,on)=>{
    await write('favorites/'+enc(id),undefined,on?'PUT':'DELETE');
    modal.close();
    await render(true);
    message(on?'已收藏，清理时将保护这条记录':'已取消收藏');
};
actions.remove=async (el,target,appName,targetId,keepLatestPerStory=target!=='EXECUTION')=>{
    const t={appName,target,targetId,keepLatestPerStory};
    const r=await write('cleanup/preview',t);
    preview={...t,...r,requestId:rid()};
    openDialog('删除'+targets[target],`<div class="inset break">${join([appName,targetId])}</div>
        ${target==='EXECUTION'?'':`<label><input type="checkbox" data-change="keep" ${keepLatestPerStory?'checked':''}>
            每个故事保留最后一次运行记录</label>`}
        <p>涉及 ${r.affectedStories} 个故事，匹配 ${r.matched} 条执行，保留 ${r.keptTotal} 条，其中 ${r.keptFavorites} 条已收藏。将删除 <b>${r.willDelete}</b> 条。</p>
        ${r.blockedReason?`<p class="bad">${esc(r.blockedReason)}</p>`:''}
        <p class="muted">${keepLatestPerStory?'保留故事和标注。':target==='STORY'?'故事和标注也会被删除。':target==='BUILD'?'同时清理该版本的目录和无其他版本使用的故事。':'保留故事和标注。'}确认后 15 秒内可撤销。</p>
        <form id="delete">${footer('确认删除','danger',!!r.blockedReason||keepLatestPerStory&&!r.willDelete)}</form>`);
};
forms.delete=async ()=>{
    const {planId,requestId}=preview;
    const r=await write('cleanup/confirm',{planId,requestId});
    modal.close();
    if(page==='detail') go('records');
    else await render(true);
    message('已移除 '+r.deletedCount+' 条执行',btn('undo','撤销','back',[r.operationId]),15000);
};
actions.undo=async (el,id)=>{
    await write('cleanup/'+enc(id)+'/undo',{});
    message('已撤销删除');
    await render(true);
};
