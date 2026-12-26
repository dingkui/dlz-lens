'use strict';

const states={APPLIED:'已生效',PENDING:'等待心跳确认',OFFLINE:'离线',RESTRICTED:'受本地策略限制',UNSUPPORTED:'旧版客户端',CONFLICT:'实例 ID 冲突'};
actions.settings=el=>{
    const rect=el.getBoundingClientRect();
    popup(`<div class="pad muted">${esc(auth.username || '本机模式')}</div>
        ${btn('capture','采集设置','adjust')}${btn('mcp','MCP 服务','plug')}
        ${btn('appearance','显示模式',theme()==='dark'?'moon':'sun')}
        ${btn('password','修改密码','padlock')}
        <div class="split">${btn('help','使用帮助','book')}${btn('updates','版本更新','refresh')}
        ${btn('about','关于我们','about')}<a href="index.html">${icon('external',16)} 经典版控制台</a></div>
        ${auth.authRequired?`<div class="split">${btn('logout','退出登录','logout')}</div>`:''}`,rect.right-197,rect.bottom+8);
};
actions.appearance=()=>openDialog('显示模式',`<div class="row">${[['light','白天模式','sun'],['dark','黑夜模式','moon'],['auto','跟随系统','monitor']].map(([v,n,i])=>btn('theme',n,i,[v],theme()===v?'primary':'btn')).join('')}</div>`);
actions.theme=(el,mode)=>{localStorage.setItem(themeKey,mode);theme();modal.close();};
actions.logout=async ()=>{await write('logout',{});login();};
actions.help=()=>openDialog('使用帮助',`<h3>定位问题</h3><p>在问题列表中点击一行查看最近一次执行。点击执行次数查看全部同类记录。按 / 搜索接口、表名、异常或现场 ID。</p>
    <h3>检查执行细节</h3><p>悬停或点按调用位置查看堆栈。只有采集到完整、安全的绑定参数时才能复制带值 SQL。复制给 AI 前请检查敏感信息。</p>
    <h3>了解系统</h3><p>从执行详情进入所属故事，查看无参数的步骤模板，补充说明，再从执行次数回到具体现场。收藏可以保护执行记录，右键菜单提供清理操作。</p>
    <div class="row">${btn('example','查看示例现场','play',[],'btn')}<a href="index.html">更多接入与诊断工具 ${icon('external')}</a></div>`);
actions.about=()=>openDialog('关于我们',`<div class="brand">${logo} DLZ Lens</div>
    <p>版本 0.9.2　·　Java 应用执行跟踪与问题排查</p>
    <p class="muted">本机${config.persistent?'已开启持久化':'使用内存存储，重启后数据将丢失'}。列表按已保留的执行记录查询。</p>`);
actions.updates=()=>openDialog('版本更新',`<h3>当前版本　0.9.2</h3>
    <p>新增问题排查、执行收藏、热点 SQL 现场、故事标注与客户端采集策略。</p>
    <p class="muted">未配置在线更新源。升级前请备份数据并核对版本说明。</p>`);
actions.password=()=>openDialog('修改密码',auth.canChangePassword&&config.persistent?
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
    openDialog('MCP 服务',`<div class="between"><h3>只读 MCP</h3><b>${r.enabled?'已开启':'未开启'}</b></div>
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
    clients=(await api('clients')).clients;
    const list=clients.filter(c=>!s.appName||c.appName===s.appName);
    openDialog('采集设置',`<div class="between"><span class="muted">每个客户端独立设置。下次心跳下发，收到回执后显示已生效。</span>
        ${btn('capture','刷新','refresh')}</div>
        ${list.map(c=>{
            const p=c.desired,a=c.applied;
            const blocked=c.state==='CONFLICT'||!p, full=p?.fullUntil>Date.now();
            return `<div class="space inset"><div class="between"><div><b>${esc(c.appName)}　${esc(c.instanceId)}</b>
                <div class="muted">${join([a?.buildVersion||c.buildId,'上次心跳 '+date(c.lastHeartbeatAt)])}</div></div>
                <div class="right">${esc(states[c.state])}<div class="muted">${a?join([levels[a.level],a.pushParameters?'推送参数':'不推送参数','修订 '+a.appliedRevision]):''}</div></div></div>
                ${blocked?`<small>${p?'有多个进程使用相同的实例 ID，请先设置唯一 ID。':'升级到 0.9.2 客户端后可设置。'}</small>`:
                `<form class="row" id="capture-${esc(c.clientId)}" data-form="capture"><input type="hidden" name="id" value="${esc(c.clientId)}">
                <label>采集等级 ${select('level',levels,p.level)}</label>
                <label><input type="checkbox" name="pushParameters" ${p.pushParameters?'checked':''}>推送参数</label>
                <span class="grow"></span>
                ${full?`<small>全量至 ${date(p.fullUntil,true)}</small><button class="btn" value="STOP">停止全量</button>`:
                  `<button class="btn" value="START_30M" ${c.online&&p.level!=='LOG'?'':'disabled'}>开启全量 30 分钟</button>`}
                <button class="primary" value="KEEP">保存</button></form>
                ${a?.parametersAllowed===false?'<small>客户端已禁止上报参数，远程设置不能覆盖本地限制。</small>':''}`}</div>`;
        }).join('')||'<p>还没有客户端心跳，请先接入应用。</p>'}
        <p class="muted">错误只保留失败执行，警告额外保留慢请求和慢 SQL，日志保留所有采集到的执行。全量仅临时调整等级。参数设置只影响后续上报。</p>`,true);
};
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
