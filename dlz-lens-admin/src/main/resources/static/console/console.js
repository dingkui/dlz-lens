let API_BASE = '';
let WS_BASE = '';
let ws = null;
let records = [];
let traces = [];
let digests = [];
let storyFamilies = [];
let storyTypes = [];
let storyRevisions = [];
let storyDoctor = null;
let storyBuild = null;
let selectedId = null;
let currentTab = 'trace';
let filters = { slow: false, error: false, op: '', keyword: '' };
let pausedRecords = null;
let digestRefreshTimer = null;

function bindUiEvents() {
    LensWorkspace.bind();
    let timer;
    document.getElementById('familySearch').oninput = () => {
        clearTimeout(timer);
        timer=setTimeout(()=>{ entryPage=0; loadEntries(); },150);
    };
    document.getElementById('entryPrev').onclick=()=>{entryPage=Math.max(0,entryPage-1);loadEntries();};
    document.getElementById('entryNext').onclick=()=>{entryPage++;loadEntries();};
    document.getElementById('ioPause').onclick = event => {
        pausedRecords = pausedRecords ? null : records.slice();
        event.currentTarget.textContent = pausedRecords ? '恢复刷新' : '暂停刷新';
        event.currentTarget.setAttribute('aria-pressed', String(Boolean(pausedRecords)));
        renderRecords();
    };
    bindTools();
    document.querySelectorAll('.tab').forEach(tab => {
        tab.addEventListener('click', () => switchTab(tab.dataset.tab));
    });
    document.getElementById('searchInput').addEventListener('input', applyFilters);
    for (const id of ['ioScope', 'collapseWaits']) document.getElementById(id).addEventListener('change', renderRecords);
    document.getElementById('opFilter').addEventListener('change', applyFilters);
    document.getElementById('chipSlow').addEventListener('click', () => toggleChip('slow'));
    document.getElementById('chipError').addEventListener('click', () => toggleChip('error'));
    document.getElementById('digestSort').addEventListener('change', loadDigests);
    document.getElementById('digestOp').addEventListener('change', loadDigests);
    document.getElementById('storyCompareButton').addEventListener('click', compareStoryBuilds);
    document.getElementById('storyDoctorButton').addEventListener('click', loadStoryDoctor);
    document.getElementById('detailClose').addEventListener('click', closeDetail);
    document.getElementById('loginForm').onsubmit = event => { event.preventDefault(); doLogin(); };
}

// Init
async function init() {
    bindUiEvents();
    // Determine base path from current URL
    const path = window.location.pathname.replace(/\/index\.html?$/, '').replace(/\/+$/, '');
    API_BASE = path;
    const proto = window.location.protocol === 'https:' ? 'wss:' : 'ws:';
    WS_BASE = proto + '//' + window.location.host + path + '/ws';

    // Check auth
    try {
        const r = await fetch(API_BASE + '/api/auth-status');
        const s = await r.json();
        if (s.authRequired && !s.authenticated) {
            document.getElementById('loginMask').classList.add('show');
            document.getElementById('loginUser').focus();
            return;
        }
    } catch(e) {}

    startConsole();
}

async function doLogin() {
    const u = document.getElementById('loginUser').value;
    const p = document.getElementById('loginPass').value;
    const err = document.getElementById('loginErr');
    err.textContent = '';
    try {
        const r = await fetch(API_BASE + '/api/login', {
            method: 'POST', headers: {'Content-Type':'application/json'},
            body: JSON.stringify({username:u, password:p})
        });
        const d = await r.json();
        if (r.ok && d.ok) {
            document.getElementById('loginMask').classList.remove('show');
            startConsole();
        } else {
            err.textContent = d.error || '登录失败';
        }
    } catch(e) { err.textContent = '网络错误'; }
}

async function startConsole() {
    // Load config
    try {
        const r = await fetch(API_BASE + '/api/config');
        const c = await r.json();
        if (c.appName) document.title = c.appName + ' - DLZ Lens';
        if (c.storyEnabled === false) document.getElementById('storyTab').title = '故事分析已关闭，仍可查看入口和运行记录';
    } catch(e) {}

    // Load existing records
    await loadRecords();
    await loadTraces();
    await loadDigests();
    await refreshStats();
    await LensWorkspace.start();
    connectWS();
    setInterval(() => {
        if (currentTab !== 'trace' || !LensWorkspace.isPaused()) refreshStats();
    }, 5000);
    setInterval(() => LensWorkspace.loadTraces(true), 3000);
}

function connectWS() {
    const el = document.getElementById('wsStatus');
    el.textContent = 'connecting...';
    el.className = 'ws-status';
    try {
        ws = new WebSocket(WS_BASE);
        ws.onopen = () => {
            el.textContent = 'WS 已连接';
            el.className = 'ws-status connected';
        };
        ws.onclose = () => {
            el.textContent = 'WS 断开，重连中...';
            el.className = 'ws-status disconnected';
            setTimeout(connectWS, 3000);
        };
        ws.onerror = () => { ws.close(); };
        ws.onmessage = (e) => {
            try {
                const msg = JSON.parse(e.data);
                if (msg.type === 'sql' && ClientScope.matches(msg.data)) {
                    addRecord(msg.data);
                    scheduleDigestRefresh();
                }
            } catch(err) {}
        };
    } catch(e) {
        setTimeout(connectWS, 3000);
    }
}

async function loadRecords() {
    try {
        const generation=ClientScope.generation();
        const r = await fetch(API_BASE + '/api/records?'+ClientScope.query({limit:'200'}));
        const d = await r.json();
        if (generation !== ClientScope.generation()) return;
        records = d.records || [];
        renderRecords();
    } catch(e) {}
}

async function loadTraces() {
    return LensWorkspace.loadTraces();
}

function setEntryCount(n) {
    document.getElementById('tabStoryBadge').textContent=n;
}
function refreshClientViews() {
    ++familySerial; ++entrySerial; entryPage=0;
    pausedRecords=null;
    document.getElementById('ioPause').textContent='暂停刷新';
    document.getElementById('ioPause').setAttribute('aria-pressed','false');
    records=[]; digests=[]; storyFamilies=[]; storyRevisions=[]; entryGroups=[];
    document.getElementById('storyDetail').textContent='请选择一个入口查看执行路径';
    document.getElementById('familySearch').value='';
    document.getElementById('entrySummary').textContent='';
    document.getElementById('storyFamilyList').replaceChildren();
    document.getElementById('tabTraceBadge').textContent='0';
    setEntryCount(0);
    closeDetail(); renderRecords(); renderDigests();
    refreshStats(); loadRecords();
    if(currentTab!=='digest') loadDigests();
    switchTab(currentTab);
}

async function refreshStats() {
    try {
        const generation=ClientScope.generation(), epoch=LensWorkspace.refreshEpoch();
        const stale=()=>generation!==ClientScope.generation() || epoch!==LensWorkspace.refreshEpoch();
        const r = await fetch(API_BASE + '/api/stats?'+ClientScope.query());
        const s = await r.json();
        if (stale()) return;
        ClientScope.update('stats',s.sources || []);
        document.getElementById('stTotal').textContent = s.totalRecords || 0;
        document.getElementById('stSlow').textContent = s.slowCount || 0;
        document.getElementById('stErr').textContent = s.errorCount || 0;
        document.getElementById('stTrace').textContent = s.traceCount || 0;
        if(currentTab!=='trace') document.getElementById('tabTraceBadge').textContent=s.traceCount||0;
        const entries=await fetch(API_BASE+'/api/catalog?'+ClientScope.query({view:'entries',limit:0}));
        if(entries.ok) {
            const result=await entries.json();
            if(!stale()) {
                setEntryCount(result.total);
                ClientScope.update('catalog',result.clients||[]);
            }
        }
    } catch(e) {}
}

function addRecord(rec) {
    records.unshift(rec);
    if (records.length > 500) records.pop();
    if (currentTab === 'sql' && !pausedRecords) {
        renderRecords();
        document.getElementById('tabSqlBadge').textContent = records.length;
    }
}

function requestIO(r) {
    return Boolean(r.requestUrl || r.requestMethod || r.storyInstanceId);
}

// Keep the newest row for inspection. The original buffer remains available when expanded.
function collapseBackgroundWaits(rows) {
    const groups = new Map(), result = [];
    for (const r of rows) {
        if (requestIO(r) || r.error || r.success === false || r.slowSql ||
            !(r.tags || []).includes('REDIS_WAIT') || (r.tags || []).includes('REDIS_WAIT_OVERRUN')) {
            result.push(r);
            continue;
        }
        const c = r.caller || {};
        const key = JSON.stringify([r.appName, r.threadName, r.operationType, r.redisKeyFingerprint,
            c.className, c.methodName, c.lineNumber, r.tags.find(t => t && t.startsWith('REDIS_WAIT_MS='))]);
        const previous = groups.get(key);
        if (previous) previous.waitCount++;
        else {
            const row = {...r, waitCount:1};
            groups.set(key, row);
            result.push(row);
        }
    }
    return result;
}

function renderRecords() {
    const tbody = document.getElementById('sqlTbody');
    const empty = document.getElementById('sqlEmpty');
    let filtered = (pausedRecords || records).slice();
    const scope = document.getElementById('ioScope').value;
    if (scope !== 'all') filtered = filtered.filter(r => requestIO(r) === (scope === 'request'));
    if (filters.slow) filtered = filtered.filter(r => r.slowSql);
    if (filters.error) filtered = filtered.filter(r => r.error);
    if (filters.op === 'WRITE') filtered = filtered.filter(r => ['INSERT','UPDATE','DELETE'].includes(r.operationType));
    else if (filters.op) filtered = filtered.filter(r => r.type === filters.op || r.operationType === filters.op);
    if (filters.keyword) {
        const kw = filters.keyword.toLowerCase();
        filtered = filtered.filter(r =>
            [displaySql(r), r.errorMessage, r.errorType, r.dataSourceName, r.requestUrl, r.appName]
                .some(value => String(value || '').toLowerCase().includes(kw)) ||
            (r.caller&&r.caller.className||'').toLowerCase().includes(kw) ||
            (r.caller&&r.caller.methodName||'').toLowerCase().includes(kw)
        );
    }

    if (filtered.length === 0) {
        tbody.innerHTML = '';
        empty.style.display = 'flex';
        return;
    }
    empty.style.display = 'none';

    const frag = document.createDocumentFragment();
    if (document.getElementById('collapseWaits').checked) filtered = collapseBackgroundWaits(filtered);
    filtered.slice(0, 200).forEach(r => {
        const tr = document.createElement('tr');
        tr.dataset.id = r.id;
        if (r.error) tr.classList.add('error');
        if (r.slowSql) tr.classList.add('slow');
        if (r.nPlusOneSuspected) tr.classList.add('n-plus-one');
        if (r.id === selectedId) tr.classList.add('selected');

        const badges = [];
        badges.push('<span class="io-kind">' + (requestIO(r) ? '已关联' : '未关联') + '</span>');
        if ((r.tags || []).includes('REDIS_WAIT_OVERRUN')) badges.push('<span class="badge-slow">等待超时</span>');
        else if (r.slowSql) badges.push('<span class="badge-slow">慢</span>');
        else if ((r.tags || []).includes('REDIS_WAIT') && !r.error) badges.push('<span class="wait-count">等待</span>');
        if (r.error) badges.push('<span class="badge-error">错</span>');
        if (r.nPlusOneSuspected) badges.push('<span class="badge-n1">N+1</span>');
        const tags = r.tags || [];
        if (tags.includes('TX_HTTP_RISK')) badges.push('<span class="badge-tx">事务内HTTP</span>');
        if (tags.includes('TX_LARGE')) badges.push('<span class="badge-tx">大事务</span>');

        const time = new Date(r.timestamp).toLocaleTimeString('zh-CN', {hour12:false});
        const caller = r.caller ? formatCaller(r.caller) : '-';
        const op = r.operationType || '-';
        const isTx = ['BEGIN','COMMIT','ROLLBACK'].includes(op);
        const sqlShort = (r.waitCount > 1 ? '<span class="wait-count" title="合并同一调用位置的等待，显示最近一次耗时。取消合并可逐条查看">× ' + r.waitCount + '</span>' : '') + highlightSqlShort(displaySql(r) || '-');

        tr.innerHTML = `
            <td>${badges.join(' ')}</td>
            <td class="time">${time}</td>
            <td class="op ${safeClass(op)}">${esc(op)}</td>
            <td class="sql" title="${esc(displaySql(r))}">${sqlShort}</td>
            <td class="caller">${caller}</td>
            <td class="cost">${r.costMs >= 0 ? r.costMs + 'ms' : '-'}</td>
            <td class="tx">${r.inTransaction ? '&#128279;' : ''}</td>
        `;
        tr.onclick = () => showDetail(r.id);
        frag.appendChild(tr);
    });
    tbody.innerHTML = '';
    tbody.appendChild(frag);

    if (!pausedRecords && document.getElementById('autoScroll').checked) {
        const list = document.getElementById('sqlList');
        list.scrollTop = 0;
    }
}

function formatCaller(c) {
    if (!c) return '-';
    const shortCls = c.className ? c.className.split('.').pop() : '';
    const line = c.lineNumber > 0 ? ':' + c.lineNumber : '';
    const link = LensWorkspace.sourceLink(c, shortCls + '.' + (c.methodName || ''));
    return `<span title="${esc(c.className||'')}">${link}</span>`;
}

function highlightSqlShort(sql) {
    return esc(sql).replace(/\b(SELECT|FROM|WHERE|INSERT|INTO|UPDATE|DELETE|JOIN|LEFT|RIGHT|INNER|ON|AND|OR|ORDER|BY|GROUP|LIMIT|VALUES|SET)\b/gi, '<span class="keyword">$1</span>');
}

function esc(s) {
    if (s === null || s === undefined) return '';
    return String(s).replace(/&/g,'&amp;').replace(/</g,'&lt;').replace(/>/g,'&gt;')
        .replace(/"/g,'&quot;').replace(/'/g,'&#39;').replace(/`/g,'&#96;');
}

function safeClass(s) {
    return String(s || '').replace(/[^A-Za-z0-9_-]/g, '');
}

function safeNumber(value, fallback) {
    const n = Number(value);
    return Number.isFinite(n) ? n : fallback;
}

function toggleChip(type) {
    filters[type] = !filters[type];
    document.getElementById('chip' + type.charAt(0).toUpperCase()+type.slice(1)).classList.toggle('active', filters[type]);
    renderRecords();
}

function applyFilters() {
    filters.keyword = document.getElementById('searchInput').value;
    filters.op = document.getElementById('opFilter').value;
    renderRecords();
}

function switchTab(tab) {
    currentTab = tab;
    document.querySelectorAll('.tab').forEach(t => t.classList.toggle('active', t.dataset.tab === tab));
    document.getElementById('sqlPanel').style.display = tab === 'sql' ? 'flex' : 'none';
    document.getElementById('sqlToolbar').style.display = tab === 'sql' ? 'flex' : 'none';
    document.getElementById('digestPanel').style.display = tab === 'digest' ? 'flex' : 'none';
    document.getElementById('digestToolbar').style.display = tab === 'digest' ? 'flex' : 'none';
    document.getElementById('tracePanel').classList.toggle('active', tab === 'trace');
    document.getElementById('storyPanel').classList.toggle('active', tab === 'story');
    LensWorkspace.switchTab(tab);
    if (tab === 'trace') loadTraces();
    if (tab === 'story') loadStoryFamilies();
    if (tab === 'digest') loadDigests();
}

// ===== 热点 SQL（sqlDigest 聚合）=====
function scheduleDigestRefresh() {
    if (digestRefreshTimer) clearTimeout(digestRefreshTimer);
    digestRefreshTimer = setTimeout(loadDigests, 500);
}

async function loadDigests() {
    try {
        const sort = document.getElementById('digestSort').value;
        const op = document.getElementById('digestOp').value;
        const generation=ClientScope.generation();
        const q=ClientScope.query({limit:100,sort});
        if(op) q.set('operation',op);
        const r=await fetch(API_BASE+'/api/digests?'+q);
        const d = await r.json();
        if (generation !== ClientScope.generation()) return;
        digests = d.digests || [];
        renderDigests();
        document.getElementById('tabDigestBadge').textContent = digests.length;
    } catch(e) {}
}

function renderDigests() {
    const tbody = document.getElementById('digestTbody');
    const empty = document.getElementById('digestEmpty');
    if (digests.length === 0) {
        tbody.innerHTML = '';
        empty.style.display = 'flex';
        return;
    }
    empty.style.display = 'none';
    const frag = document.createDocumentFragment();
    digests.forEach(d => {
        const tr = document.createElement('tr');
        const op = d.operationType || '-';
        const n1 = d.nPlusOneSuspected ? '<span class="badge-n1">N+1</span>' : '';
        tr.innerHTML = `
            <td class="op ${safeClass(op)}">${esc(op)}</td>
            <td class="sql" title="${esc(d.sampleSql||'')}">${highlightSqlShort(d.digest||'')}</td>
            <td style="text-align:right">${d.count}</td>
            <td style="text-align:right">${d.avgCostMs}ms</td>
            <td style="text-align:right">${d.maxCostMs}ms</td>
            <td style="text-align:right">${d.totalCostMs}ms</td>
            <td style="text-align:center">${d.slowCount > 0 ? '<span class="badge-slow">' + d.slowCount + '</span>' : '-'}</td>
            <td style="text-align:center">${d.errorCount > 0 ? '<span class="badge-error">' + d.errorCount + '</span>' : '-'}</td>
            <td class="caller">${n1} ${esc(d.caller||'-')}</td>
        `;
        frag.appendChild(tr);
    });
    tbody.innerHTML = '';
    tbody.appendChild(frag);
}

async function showDetail(id) {
    selectedId = id;
    document.querySelectorAll('#sqlTbody tr').forEach(tr => tr.classList.toggle('selected', tr.dataset.id === id));
    try {
        const local = LensWorkspace.findRecord(id);
        if (local) {
            renderDetail(local);
            document.getElementById('detailOverlay').classList.add('open');
            return;
        }
        const r = await fetch(API_BASE + '/api/records/' + id);
        if (!r.ok) return;
        const rec = await r.json();
        if(!ClientScope.matches(rec)) return;
        renderDetail(rec);
        document.getElementById('detailOverlay').classList.add('open');
    } catch(e) {}
}

function closeDetail() {
    document.getElementById('detailOverlay').classList.remove('open');
    selectedId = null;
    document.querySelectorAll('#sqlTbody tr.selected').forEach(tr => tr.classList.remove('selected'));
}

function renderDetail(r) {
    document.getElementById('detailTitle').textContent = (r.type === 'METHOD' ? '业务方法' : r.operationType||'SQL') + ' 详情';
    const badges = [];
    if (r.slowSql) badges.push('<span class="badge-slow">慢调用</span>');
    if (r.error) badges.push('<span class="badge-error">错误</span>');
    if (r.nPlusOneSuspected) badges.push('<span class="badge-n1">疑似N+1</span>');
    const tags = r.tags || [];
    if (tags.includes('TX_HTTP_RISK')) badges.push('<span class="badge-tx">事务内HTTP</span>');
    if (tags.includes('TX_LARGE')) badges.push('<span class="badge-tx">大事务</span>');

    let paramsHtml = '-';
    if (r.parameters && r.parameters.length > 0) {
        paramsHtml = '<table class="params-table"><thead><tr><th>#</th><th>值</th><th>类型</th></tr></thead><tbody>';
        r.parameters.forEach((p,i) => {
            paramsHtml += `<tr><td>${i+1}</td><td class="val" title="${esc(String(p.value))}">${esc(String(p.value))}</td><td>${esc(p.type||'')}</td></tr>`;
        });
        paramsHtml += '</tbody></table>';
    }

    let callerHtml = '-';
    if (r.caller) {
        const c = r.caller;
        const line = c.lineNumber > 0 ? ':' + c.lineNumber : '';
        let ideLink = '';
        if (c.filePath && c.lineNumber > 0) {
            ideLink = `<a href="#" class="ide-link" data-file="${esc(c.filePath)}" data-line="${safeNumber(c.lineNumber,1)}">在 IDE 中打开</a>`;
        }
        let mapperInfo = '';
        if (r.mapperLocation) {
            const m = r.mapperLocation;
            mapperInfo = `
                <div class="detail-section">
                    <h4>MyBatis Mapper</h4>
                    <div class="kv">
                        <div class="k">Mapper接口</div><div class="v">${esc(m.mapperInterface||'-')}</div>
                        <div class="k">Mapper方法</div><div class="v">${esc(m.mapperMethod||'-')}</div>
                        <div class="k">XML文件</div><div class="v">${esc(m.xmlResource || '-')}（行号见源码锚点）</div>
                        <div class="k">SQL ID</div><div class="v">${esc(m.statementId||'-')}</div>
                    </div>
                </div>`;
        }
        callerHtml = `
            <div class="kv">
                <div class="k">类名</div><div class="v">${esc(c.className||'-')}</div>
                <div class="k">方法</div><div class="v">${esc(c.methodName||'-')}</div>
                <div class="k">行号</div><div class="v">${c.lineNumber > 0 ? c.lineNumber : '-'}</div>
                <div class="k">文件</div><div class="v">${c.filePath ? esc(c.filePath) : '-'} ${ideLink ? ' | ' + ideLink : ''}</div>
            </div>
            ${mapperInfo}`;
    }

    let stackHtml = '-';
    if (r.callStack && r.callStack.length > 0) {
        stackHtml = '<ul class="stack-list">';
        const isUserFrame = (cls) => {
            if (!cls) return false;
            const skip = ['java.','javax.','sun.','com.sun.','org.springframework.','org.apache.ibatis.','com.zaxxer.hikari','org.apache.tomcat','com.dlz.sql.'];
            return !skip.some(p => cls.startsWith(p));
        };
        r.callStack.filter(Boolean).forEach((f,i) => {
            const isUser = isUserFrame(f.className);
            const fileName = f.fileName || (f.className || 'unknown').split('.').pop() + '.java';
            const line = f.lineNumber > 0 ? ':' + f.lineNumber : '';
            let link = '';
            if (isUser && f.lineNumber > 0) {
                link = LensWorkspace.sourceLink(f, fileName);
            } else {
                link = `<span class="line">${esc(fileName)}${line}</span>`;
            }
            stackHtml += `<li class="${isUser?'user-code':''}">
                <span class="idx">${i}</span>
                <span class="frame"><span class="class-name">${esc(f.className)}</span>.<span class="method">${esc(f.methodName)}</span>(${link})</span>
            </li>`;
        });
        stackHtml += '</ul>';
    }

    let txHtml = r.transactionId ? `<div class="k">事务ID</div><div class="v">${esc(r.transactionId)}</div>` : '';
    let errHtml = r.error ? `<div class="detail-section">
        <h4>错误信息</h4>
        <div style="color:var(--red);font-family:monospace;font-size:12px;white-space:pre-wrap">${esc(r.errorMessage||'')}</div>
    </div>` : '';
    let issuesHtml = '';
    if (r.issues && r.issues.length > 0) {
        issuesHtml = `<div class="detail-section">
            <h4>诊断问题</h4>
            <ul class="issue-list">${r.issues.map(i => `<li>${esc(i)}</li>`).join('')}</ul>
        </div>`;
    }

    const body = document.getElementById('detailBody');
    body.innerHTML = `
        <div style="margin-bottom:12px">${badges.join(' ')}</div>
        <div class="detail-section">
            <h4>基本信息</h4>
            <div class="kv">
                <div class="k">操作类型</div><div class="v" style="color:var(--${opColor(r.operationType)})">${esc(r.operationType||'-')}</div>
                <div class="k">耗时</div><div class="v" style="color:${r.error?'var(--red)':r.slowSql?'var(--orange)':'var(--green)'}">${r.costMs}ms</div>
                <div class="k">执行时间</div><div class="v">${new Date(r.timestamp).toLocaleString('zh-CN')}</div>
                <div class="k">数据源</div><div class="v">${esc(r.dataSourceName||'-')}</div>
                <div class="k">连接ID</div><div class="v">${esc(r.connectionId||'-')}</div>
                <div class="k">TraceID</div><div class="v">${r.traceId?`<a href="#" class="trace-filter-link" data-trace-id="${esc(r.storyInstanceId || r.traceId)}">${esc(r.traceId)}</a>`:'-'}</div>
                ${txHtml}
                ${r.type !== 'HTTP' && r.type !== 'METHOD' && r.affectedRows>=0?`<div class="k">影响行数</div><div class="v">${r.affectedRows}</div>`:''}
            </div>
        </div>
        ${errHtml}
        ${LensWorkspace.eventDetails(r)}
        ${issuesHtml}
        <div class="detail-section">
            <h4>${r.type === 'HTTP' ? 'HTTP 调用' : r.type === 'REDIS' ? 'Redis 命令' : r.type === 'METHOD' ? '业务方法（耗时包含子调用）' : '完整 SQL'}</h4>
            ${sqlActions(LensWorkspace.statementFor(r))}
            <div class="sql-full" data-statement>${LensWorkspace.statementFor(r)?.sql ? esc(displaySql(r)) : highlightSql(displaySql(r))}</div>
        </div>
        <div class="detail-section">
            <h4>参数 (${r.parameters?r.parameters.length:0})</h4>
            ${paramsHtml}
        </div>
        <div class="detail-section">
            <h4>业务调用者</h4>
            ${callerHtml}
        </div>
        <div class="detail-section">
            <h4>调用栈 (点击跳转 IDE)</h4>
            ${stackHtml}
        </div>
    `;
}

function opColor(op) {
    switch(op) {
        case 'SELECT': return 'blue';
        case 'INSERT': return 'green';
        case 'UPDATE': return 'orange';
        case 'DELETE': return 'red';
        case 'BEGIN': case 'COMMIT': case 'ROLLBACK': return 'cyan';
        default: return 'fg';
    }
}

function displaySql(record) {
    const statement = LensWorkspace.statementFor(record);
    return statement?.sql || record?.boundSql || record?.sql || '';
}

function sqlActions(statement) {
    if (!statement) return '';
    if (!statement.sql) return '<span class="sql-unavailable">仅模板 · ' +
        esc(statement.unavailable || '无法还原绑定值') + '</span>';
    return '<button type="button" class="filter-chip copy-statement" aria-live="polite">复制 SQL</button>';
}

async function copyStatement(button) {
    const sql = button.closest('.timeline-event, .detail-section').querySelector('[data-statement]');
    if (!sql) return;
    try {
        await navigator.clipboard.writeText(sql.textContent);
        button.textContent = '已复制';
    } catch {
        // Plain HTTP deployments may not have a Clipboard API.
        const range = document.createRange();
        range.selectNodeContents(sql);
        const selection = window.getSelection();
        selection.removeAllRanges();
        selection.addRange(range);
        let copied = false;
        try { copied = document.execCommand('copy'); } catch { /* leave selected for manual copy */ }
        if (copied) selection.removeAllRanges();
        button.textContent = copied ? '已复制' : '已选中，请手动复制';
    }
    setTimeout(() => { button.textContent = '复制 SQL'; }, 2000);
}

function highlightSql(sql) {
    return esc(sql)
        .replace(/\b(SELECT|FROM|WHERE|INSERT|INTO|UPDATE|DELETE|JOIN|LEFT|RIGHT|INNER|OUTER|CROSS|ON|AND|OR|ORDER|BY|GROUP|HAVING|LIMIT|OFFSET|VALUES|SET|AS|DISTINCT|UNION|ALL|EXISTS|IN|LIKE|BETWEEN|IS|NULL|NOT|CASE|WHEN|THEN|ELSE|END|BEGIN|COMMIT|ROLLBACK|SAVEPOINT)\b/gi, '<span class="keyword">$1</span>')
        .replace(/'([^']*)'/g, '<span class="string">\'$1\'</span>')
        .replace(/\b(\d+)\b/g, '<span class="number">$1</span>');
}

function openIde(file, line) {
    LensWorkspace.openIde(file, line);
}

function filterByTrace(traceId) {
    closeDetail();
    switchTab('trace');
    selectTrace(traceId);
}

function bindTools() {
    const menu = document.getElementById('toolsMenu');
    const toggle = menu.querySelector('summary');
    document.addEventListener('click', event => {
        if (!menu.contains(event.target)) menu.open = false;
    });
    document.addEventListener('focusin', event => {
        if (!menu.contains(event.target)) menu.open = false;
    });
    menu.addEventListener('keydown', event => {
        if (event.key === 'Escape' && menu.open) {
            menu.open = false;
            toggle.focus();
        }
    });
    menu.querySelectorAll('[data-dialog]').forEach(button => {
        const dialog = document.getElementById(button.dataset.dialog);
        button.addEventListener('click', () => {
            menu.open = false;
            toggle.focus();
            if (dialog.id === 'clearDialog') {
                const app = ClientScope.values().appName || '';
                dialog.dataset.app = app;
                document.getElementById('clearError').textContent = '';
                document.getElementById('clearScope').textContent = app
                    ? '应用「'+app+'」 · 全部版本和节点' : '全部应用 · 全部版本和节点';
                const entries = document.getElementById('deleteEntries');
                entries.checked = false;
                entries.disabled = !app;
                entries.onchange = () => {
                    document.getElementById('clearWarning').textContent = entries.checked
                        ? '将删除该应用的入口、版本说明、全部故事和现场，不保留最后一条。'
                        : '保留入口和故事。每个故事只保留开始时间最近的一条现场及其明细，其余运行数据将删除。'+
                            (app ? '' : '如需删除入口，请先在顶部选择一个应用。');
                    document.getElementById('confirmClear').textContent = entries.checked ? '删除入口及全部故事' : '确认清理';
                };
                entries.onchange();
            }
            dialog.showModal();
            if (dialog.id === 'setupDetails') LensInvestigation.loadSetup();
        });
        dialog.querySelector('[data-close]').addEventListener('click', () => dialog.close());
    });
    document.getElementById('confirmClear').addEventListener('click', clearAll);
}

async function clearAll() {
    const dialog = document.getElementById('clearDialog');
    const confirm = document.getElementById('confirmClear');
    const error = document.getElementById('clearError');
    const app = dialog.dataset.app;
    const remove = document.getElementById('deleteEntries').checked;
    if (!dialog.open || confirm.disabled || (remove && !app) || app !== (ClientScope.values().appName || '')) return;
    const params = new URLSearchParams();
    if (app) params.set('appName',app);
    if (remove) params.set('deleteEntries','true');
    confirm.disabled = true;
    error.textContent = '';
    try {
        const response = await fetch(API_BASE + '/api/clear' + (params.size ? '?'+params : ''), {method:'POST'});
        if (!response.ok) throw new Error();
    } catch {
        error.textContent = '清空请求未确认成功，请检查连接和登录状态，刷新后核对数据。';
        return;
    } finally {
        confirm.disabled = false;
    }
    dialog.close();
    storyTypes = [];
    LensWorkspace.scopeChanged();
}

// Trace view

const triggerLabels = {SCHEDULED:'定时', MESSAGE:'消息', QUEUE:'队列', EVENT:'事件', MANUAL:'手动'};
function isTask(t) { return Boolean(t.triggerType && t.triggerType !== 'HTTP'); }
function entryLabel(t) { return isTask(t) ? (triggerLabels[t.triggerType] || '任务') : (t.requestMethod || 'HTTP'); }
function entryRoute(t) { return isTask(t) ? (t.routeTemplate || '-').replace(/^\/task\//, '') : (t.requestUrl || t.routeTemplate || '-'); }
function statusLabel(t) { return isTask(t) ? '' : 'HTTP ' + (safeNumber(t.httpStatus, 0) || '—'); }

function requestOutcome(t) {
    const http = safeNumber(t.httpStatus, 0);
    if (t.requestErrorType === 'BusinessFailure') return ['bad','业务失败'];
    if (http >= 500) return ['bad','服务端错误'];
    if (http >= 400) return ['bad','请求失败'];
    if (t.requestErrorType) return ['bad',isTask(t) ? '执行异常' : '请求异常'];
    if (t.evidenceFinalized === false || t.completeness === 'OPEN') return ['pending','采集中'];
    if (t.hasError) return ['warn','含错误事件'];
    if (isTask(t)) return t.completeness && t.completeness !== 'COMPLETE' ? ['pending','证据不完整'] : ['good','已返回'];
    if (http >= 300) return ['pending','重定向'];
    if (http >= 200) return ['good','HTTP 正常'];
    return ['pending','状态未知'];
}

function requestBadge(t) {
    const [kind, label] = requestOutcome(t);
    return '<span class="outcome ' + kind + '">' + label + '</span>';
}

function executionTime(t) {
    if (!(t.startTime > 0)) return '时间未知';
    const date = new Date(t.startTime);
    return date.toLocaleString('zh-CN', {hour12:false}) + '.' + String(date.getMilliseconds()).padStart(3,'0');
}

function relatedExecutions(rows) {
    return '<div class="section-heading"><h3>关联执行 · 本页按开始时间排列</h3></div>' +
        '<p class="quiet">同一毫秒内的先后顺序未知。关联 ID 只用于检索，不能证明因果关系。</p>' +
        [...rows].sort((a,b) => a.startTime - b.startTime).map(t => {
            const id = t.storyInstanceId || t.traceId || '';
            return `<button class="overview-row related-run" data-open-request="${esc(id)}">
                <time>${esc(executionTime(t))}</time>${requestBadge(t)}
                <strong>${esc(entryLabel(t))}</strong>
                <code>${esc(entryRoute(t))}<small>${esc(t.appName || '')} · #${esc(id.slice(-8))}</small></code>
                <span>${t.totalCostMs >= 0 ? safeNumber(t.totalCostMs, 0) + ' ms' : '—'}</span>
            </button>`;
        }).join('');
}

function renderOverview() {
    const detail = document.getElementById('traceDetail');
    if (!traces.length) {
        detail.innerHTML = LensWorkspace.isPaused()
            ? '<div class="empty"><p>没有匹配的现场</p><p class="hint">调整时间范围或恢复刷新，查看新执行。</p></div>'
            : '<div class="empty"><p>等待执行记录</p><p class="hint">调用接口或触发任务后，现场会自动出现在列表中。</p></div>';
        return;
    }
    const failed = traces.filter(t => requestOutcome(t)[0] === 'bad');
    const slowest = traces.filter(t => t.totalCostMs >= 0).sort((a,b) => b.totalCostMs - a.totalCostMs);
    const section = (title, rows) => '<div class="section-heading"><h3>' + title + '</h3></div>' +
        (rows.slice(0, 4).map(t => `<button class="overview-row" data-open-request="${esc(t.storyInstanceId || t.traceId)}">
            ${requestBadge(t)}<strong>${esc(entryLabel(t))}</strong><code>${esc(entryRoute(t))}</code>
            <span>${t.totalCostMs >= 0 ? t.totalCostMs + ' ms' : '—'}</span></button>`).join('') || '<p class="quiet">本页没有匹配的执行</p>');
    detail.innerHTML = `<header class="request-summary"><h2>本页概览</h2>
        <div class="metrics"><span>执行 <b>${traces.length}</b></span>
        <span>失败 <b class="${failed.length ? 'bad' : ''}">${failed.length}</b></span>
        <span>业务失败 <b>${failed.filter(t => t.requestErrorType === 'BusinessFailure').length}</b></span>
        <span>含慢 SQL <b>${traces.filter(t => t.hasSlowSql).length}</b></span></div></header>` +
        (document.getElementById('traceCorrelation').value ? relatedExecutions(traces) :
            section('最近失败', failed) + section('耗时最长', slowest));
}

function renderTraces() {
    const list = document.getElementById('traceList');
    const selected = LensWorkspace.getSelection().trace;
    const selectedId = selected && (selected.storyInstanceId || selected.traceId);
    if (!traces.length) {
        list.innerHTML = '<div class="empty"><p>当前筛选范围内暂无执行</p><p class="hint">重置筛选，或检查应用接入状态。</p></div>';
        return;
    }
    list.innerHTML = traces.map(t => {
        const id = t.storyInstanceId || t.traceId || '';
        const url = entryRoute(t);
        const status = safeNumber(t.httpStatus, 0);
        const time = executionTime(t);
        return `<button class="trace-item ${id === selectedId ? 'selected' : ''}" data-tid="${esc(id)}">
            <span class="row-head">${requestBadge(t)} <span class="${status >= 400 ? 'badge-error' : ''}">${esc(statusLabel(t))}</span>
            ${t.hasSlowSql ? '<span class="warn">慢 SQL</span>' : ''} ${t.hasNPlusOne ? '<span class="warn">N+1</span>' : ''}
            <b>${t.totalCostMs >= 0 ? t.totalCostMs + ' ms' : '—'}</b></span>
            <span class="route"><b>${esc(entryLabel(t))}</b><span title="${esc(url)}" dir="rtl"><bdi>${esc(url)}</bdi></span></span>
            <span class="row-tail"><span>${esc(t.appName || id.slice(-12))}</span><time class="trace-time">${esc(time)}</time></span>
        </button>`;
    }).join('');
}

async function selectTrace(traceId) {
    return LensWorkspace.selectTrace(traceId);
}

// Costs may overlap or extend beyond the request. Their sum is an upper bound
// on covered time, so the remainder is a lower bound, never a CPU estimate.
// A method finishes after its children and may arrive last. Rebuild scopes by ID.
function methodTimeline(records) {
    const parents = new Set(records.filter(r => r.type === 'METHOD' && r.id).map(r => r.id));
    if (!parents.size) return records.map(row => ({row, depth:0}));
    const children = new Map(), roots = [], result = [], seen = new Set();
    for (const row of records) {
        if (!parents.has(row.methodEventId)) roots.push(row);
        else {
            if (!children.has(row.methodEventId)) children.set(row.methodEventId, []);
            children.get(row.methodEventId).push(row);
        }
    }
    // Prefer roots, then include any orphaned/cyclic imported evidence once.
    const stack = roots.concat(records).reverse().map(row => ({row, depth:0}));
    while (stack.length) {
        const item = stack.pop();
        if (seen.has(item.row)) continue;
        seen.add(item.row);
        result.push(item);
        const nested = children.get(item.row.id) || [];
        for (let i=nested.length-1; i>=0; i--) stack.push({row:nested[i], depth:item.depth+1});
    }
    return result;
}

function timeCoverage(trace, rows) {
    if (trace.evidenceFinalized === false || !(trace.totalCostMs > 0)) return '';
    const total = trace.totalCostMs;
    const costs = rows.filter(row => row.type !== 'METHOD').reduce((sum, row) => sum + Math.max(0, safeNumber(row.costMs, 0)), 0);
    const gap = Math.max(0, total - costs);
    if (!gap) return '';
    const hint = gap >= 200 && gap >= total / 2
        ? ' · 大部分耗时未被事件覆盖，可检查未接入的 HTTP 客户端、等待或业务计算。' : '';
    return '<p class="time-coverage" title="总耗时减去非方法事件耗时之和，按毫秒估算。并发事件可能重叠，差额不能直接视为 Java 执行时间。">' +
        '事件耗时合计（不含方法）' + costs + ' ms · <strong>至少 ' + gap + ' ms 未归因</strong>' + hint + '</p>';
}

function renderTraceDetail(trace) {
    const detail = document.getElementById('traceDetail');
    const records = trace.records || [];
    const startTime = trace.startTime || (records.length > 0 ? records[0].timestamp : 0);
    const correlation = trace.distributedTraceId;
    const requestError = trace.requestErrorMessage
        ? `<div class="detail-section"><h4>${trace.requestErrorType === "BusinessFailure" ? "业务失败" : isTask(trace) ? "执行异常" : "请求异常"}</h4><div style="color:var(--red);font-family:monospace;font-size:12px;white-space:pre-wrap">${esc(trace.requestErrorType||'Error')}: ${esc(trace.requestErrorMessage)}</div></div>`
        : '';

    const requestId = trace.storyInstanceId || trace.traceId || '';
    const failures = records.filter(r => r.error || r.success === false);
    let html = `
        <nav class="request-jumps" aria-label="执行详情导航">
            <button data-section="overview">← 本页概览</button>
            <button data-section="endpoint">${isTask(trace) ? '同任务执行' : '同接口请求'}</button>
            <button data-section="eventTimeline">执行时间线</button>
            <button data-section="saveEvidence">保存与导出</button>
            <button data-section="investigationWorkspace">对比与报告</button>
        </nav>
        <header class="request-summary">
            <div class="summary-meta">${requestBadge(trace)} <strong>${esc(statusLabel(trace))}</strong>
                <span>${esc(trace.appName || '')}</span>
                <time>${startTime ? esc(new Date(startTime).toLocaleString('zh-CN',{hour12:false})) : ''}</time>
            </div>
            <h2><span>${esc(entryLabel(trace))}</span> ${esc(entryRoute(trace))}</h2>
            <div class="request-id">执行 ID <code>${esc(requestId)}</code></div>
            ${correlation && correlation !== requestId ? '<div class="request-id">关联 ID <code>' + esc(correlation) + '</code> <button data-section="correlation">查看关联执行</button></div>' : ''}
            ${trace.distributedTraceId && trace.distributedTraceId !== requestId ? '<div class="request-id">Trace ID <code>' + esc(trace.distributedTraceId) + '</code></div>' : ''}
            <div class="metrics">
                <span>总耗时 <b>${trace.totalCostMs >= 0 ? trace.totalCostMs + ' ms' : '—'}</b></span>
                <span>SQL <b>${safeNumber(trace.sqlCount,0)}</b></span>
                ${records.some(r => r.type === 'METHOD') ? '<span>业务方法 <b>' + records.filter(r => r.type === 'METHOD').length + '</b></span>' : ''}
                <span>事件 <b>${records.length}</b></span>
                <span>失败事件 <b class="${failures.length ? 'bad' : ''}">${failures.length}</b></span>
            </div>
            ${timeCoverage(trace, records)}
            ${requestError}
            ${trace.completeness && trace.completeness !== 'COMPLETE' ? '<p class="warn">采集数据尚不完整 · ' + esc(trace.completeness) + '</p>' : ''}
        </header>
        <div id="diagnosis"></div>
        <div class="section-heading" id="eventTimeline"><h3>执行时间线</h3><span>点击事件查看详情与调用位置</span></div>
        <div class="trace-timeline">
    `;

    if (records.length === 0) {
        html += '<div class="empty"><div class="icon">&#10003;</div><p>本次执行未采集到 SQL / IO 事件</p><p class="hint">可能没有执行 IO，或相应组件尚未接入。可查看接入检查。</p></div>';
    }

    methodTimeline(records).forEach(({row:r, depth}) => {
        const isMethod = r.type === 'METHOD';
        const label = isMethod ? (r.success === false ? '方法异常' : '业务方法') : (r.operationType || r.eventType || 'IO');
        const statement = LensWorkspace.statementFor(r);
        const name = displaySql(r) || '';
        const title = isMethod ? name.split('.').slice(-2).join('.') : name;
        let eventClass = 'sql';
        if (r.error || r.success === false) eventClass = 'sql-error';
        else if (r.slowSql) eventClass = 'sql-slow';
        if (['BEGIN','COMMIT','ROLLBACK','ROLLBACK_SAVEPOINT'].includes(r.operationType)) {
            eventClass = 'tx-' + (r.operationType === 'ROLLBACK_SAVEPOINT' ? 'rollback' : r.operationType.toLowerCase());
        }
        const offset = startTime ? ((r.timestamp - startTime)).toFixed(0) : 0;
        const time = new Date(r.timestamp).toLocaleTimeString('zh-CN',{hour12:false}) + '.' + String(r.timestamp%1000).padStart(3,'0');
        const caller = r.caller ? (r.caller.className || 'unknown').split('.').pop() + '.' + (r.caller.methodName || 'unknown') : '';
        html += `<div class="timeline-event ${safeClass(eventClass)}" style="margin-left:${Math.min(6,depth)*18}px" data-record-id="${esc(r.id)}">
            <div class="event-time"><strong>${esc(label)}</strong> +${offset}ms ${time}</div>
            ${statement
                ? `<div class="event-statement">${depth ? '<span aria-hidden="true">↳</span>' : ''}<code class="event-sql" data-statement>${esc(name)}</code>${sqlActions(statement)}</div>`
                : `<div class="event-sql" title="${esc(name)}">${depth ? '↳ ' : ''}${esc(title.substring(0,120))}${title.length>120?'...':''}</div>`}
            ${isMethod && r.errorType ? '<div class="badge-error">' + esc(r.errorType) + '</div>' : ''}
            <div class="event-caller">${esc(caller)}${caller && r.caller.lineNumber > 0 ? ":" + safeNumber(r.caller.lineNumber,0) : ""}</div>
            <div class="event-cost" title="${isMethod ? '耗时包含子调用' : ''}">${r.costMs>=0?r.costMs+'ms':''}</div>
        </div>`;
    });

    html += '</div>';
    detail.innerHTML = html;
    LensWorkspace.decorateTrace(trace);
}

// Story Catalog: deterministic, read-only and AI-independent.
async function loadStoryFamilies() {
    const generation=ClientScope.generation();
    try {
        const responses = await Promise.all([
            fetch(API_BASE + '/api/v2/story-families?limit=500'),
            fetch(API_BASE + '/api/v2/story-revisions?limit=500'),
            fetch(API_BASE + '/api/v2/story-doctor')
        ]);
        if (!responses[0].ok) return;
        const data = await responses[0].json();
        const revisions=responses[1].ok ? ((await responses[1].json()).revisions || []) : [];
        const doctor=responses[2].ok ? await responses[2].json() : null;
        if(generation!==ClientScope.generation()) return;
        const {appName,buildId,instanceId}=ClientScope.values();
        storyFamilies=(data.families||[]).filter(f=>!appName||appName===f.appName);
        storyBuild=data.build||null;
        storyRevisions=instanceId?[]:revisions.filter(r=>(!appName||appName===r.appName)&&(!buildId||buildId===r.buildId));
        storyDoctor=doctor;
        document.getElementById('versionTools').hidden=Boolean(buildId||instanceId);
        renderStoryBuildSelectors();
        renderStoryDoctor();
    } catch(e) {}
    finally { if(generation===ClientScope.generation()) loadEntries(); }
}

async function loadStoryDoctor() {
    try {
        const response = await fetch(API_BASE + '/api/v2/story-doctor');
        if (response.ok) {
            storyDoctor = await response.json();
            renderStoryDoctor();
        }
    } catch(e) {}
}

function renderStoryDoctor() {
    const el = document.getElementById('storyDoctorSummary');
    if (!el || !storyDoctor) return;
    if(Object.keys(ClientScope.values()).length) { el.textContent='当前范围的执行路径按入口分组'; return; }
    const caller = Math.round((storyDoctor.highConfidenceCallerCoverage || 0) * 100);
    const dropped = safeNumber(storyDoctor.droppedEvents, 0);
    const partial = safeNumber(storyDoctor.partialInstances, 0);
    const singleton = safeNumber(storyDoctor.singletonTypes, 0);
    const variants = safeNumber(storyDoctor.queryVariantCount, 0);
    el.textContent = 'Caller HIGH ' + caller + '% · 丢事件 ' + dropped + ' · 残缺 ' + partial +
        ' · 单例类型 ' + singleton + ' · 查询变体 ' + variants +
        ' · 队列 ' + safeNumber(storyDoctor.queueDepth, 0) + '/' + safeNumber(storyDoctor.queueCapacity, 0) +
        (storyDoctor.storeError ? ' · 存储异常' : ' · 存储正常');
    el.style.color = (dropped > 0 || partial > 0 || storyDoctor.storeError) ? 'var(--orange)' : 'var(--green)';
}

function renderStoryBuildSelectors() {
    const builds = [...new Set(storyRevisions.map(item => item.buildId).filter(Boolean))];
    const options = builds.map(build => '<option value="' + esc(build) + '">' + esc(build) + '</option>').join('');
    const before = document.getElementById('storyBeforeBuild');
    const after = document.getElementById('storyAfterBuild');
    before.innerHTML = '<option value="">Before</option>' + options;
    after.innerHTML = '<option value="">After</option>' + options;
    if (builds.length > 1) {
        before.value = builds[builds.length - 2];
        after.value = builds[builds.length - 1];
    }
    const baseline = localStorage.getItem('lens.baselineBuild');
    if (baseline && builds.includes(baseline)) before.value = baseline;
}

async function compareStoryBuilds() {
    const before = document.getElementById('storyBeforeBuild').value;
    const after = document.getElementById('storyAfterBuild').value;
    if (!before || !after) return;
    try {
        const response = await fetch(API_BASE + '/api/v2/story-diff?beforeBuildId=' + encodeURIComponent(before)
            + '&afterBuildId=' + encodeURIComponent(after));
        if (response.ok) renderStoryDiff(await response.json());
    } catch(e) {}
}

function renderStoryDiff(diff) {
    const panel = document.getElementById('storyDiffPanel');
    const changes = diff.changes || [];
    let html = '<div style="font-size:12px;margin-bottom:7px"><b>版本差异</b> · ' +
        (diff.comparable ? '<span style="color:var(--green)">可比较</span>'
            : '<span style="color:var(--orange)">' + esc(diff.comparabilityReason || '不可比较') + '</span>') + '</div>';
    if (changes.length === 0) html += '<div style="color:var(--fg3)">没有观察到差异</div>';
    changes.forEach(change => {
        const metrics = (change.metricChanges || []).map(metric => esc(metric.metric) + ' '
            + formatMetric(metric.beforeValue) + ' → ' + formatMetric(metric.afterValue)).join(' · ');
        const findings = [];
        (change.addedFindings || []).forEach(item => findings.push('<span style="color:var(--red)">新增 ' + esc(item.split('|')[0]) + '</span>'));
        (change.resolvedFindings || []).forEach(item => findings.push('<span style="color:var(--green)">解决 ' + esc(item.split('|')[0]) + '</span>'));
        const anchor = bestAnchor(change.afterSourceAnchors) || bestAnchor(change.beforeSourceAnchors);
        html += '<div class="story-diff-change"><b>' + esc(change.lineageKind || 'CHANGE') + '</b>' +
            (change.beforeToken || change.afterToken ? '<div>第一分歧：' + esc(change.beforeToken || '∅') + ' → ' + esc(change.afterToken || '∅') + '</div>' : '') +
            (metrics ? '<div>' + metrics + '</div>' : '') +
            (findings.length ? '<div>' + findings.join(' · ') + '</div>' : '') +
            (anchor ? '<div>源码：' + anchorHtmlInline(anchor) + '</div>' : '') + '</div>';
    });
    panel.innerHTML = html;
    panel.classList.add('open');
}

function formatMetric(value) {
    return Number.isInteger(value) ? String(value) : Number(value || 0).toFixed(2);
}

let entryGroups=[], entryPage=0, entrySerial=0, familySerial=0;
async function loadEntries() {
    const serial=++entrySerial;
    const term=document.getElementById('familySearch').value.trim();
    const q=ClientScope.query({view:'entries',query:term,offset:entryPage*25,limit:25});
    try {
        const response=await fetch(API_BASE+'/api/catalog?'+q);
        if(!response.ok) throw new Error('无法读取入口目录');
        const data=await response.json();
        if(serial!==entrySerial) return;
        entryGroups=data.items;
        if(!term) setEntryCount(data.total);
        document.getElementById('entrySummary').textContent=ClientScope.counts(data);
        document.getElementById('entryPrev').disabled=entryPage===0;
        document.getElementById('entryNext').disabled=!data.hasMore;
        document.getElementById('entryPage').textContent=(data.total?entryPage*25+1:0)+'–'+(entryPage*25+entryGroups.length)+' / '+data.total;
        renderStoryFamilies();
    } catch(e) {
        if(serial===entrySerial) document.getElementById('storyFamilyList').textContent='无法读取入口目录，请重试';
    }
}

function renderStoryFamilies() {
    const list=document.getElementById('storyFamilyList');
    list.innerHTML=entryGroups.map(group=>{
        const e=group.versions[0];
        const label=[triggerLabels[e.triggerType]||e.method||e.triggerType,e.route].join(' ');
        return '<div class="story-family-item" data-entry-id="'+esc(group.entryId)+'">'+
            '<div class="route">'+esc(label)+'</div><div class="entry">'+esc(e.appName)+' · '+
            esc(e.title!==e.route ? e.title : (e.handler||'暂无说明'))+'</div>'+
            '<div class="meta"><span>'+group.versions.length+' 个版本</span><span>'+
            (group.sampleCount?group.sampleCount+' 次近期执行':'暂无近期样本')+'</span></div></div>';
    }).join('') || '<div class="empty">当前范围内没有匹配的入口</div>';
}

async function selectCatalogEntry(id) {
    const group=entryGroups.find(item=>item.entryId===id);
    if(!group) return;
    const serial=++familySerial;
    const detail=document.getElementById('storyDetail');
    detail.textContent='正在读取执行路径…';
    document.querySelectorAll('.story-family-item').forEach(el=>el.classList.toggle('selected',el.dataset.entryId===id));
    const versions=group.versions, entry=versions[0];
    const observed=versions.flatMap(v=>(v.observed||[]).map(sample=>({...sample,build:v.buildId}))).sort((a,b)=>b.start-a.start);
    const ids=[...new Set(versions.flatMap(v=>v.families||[]))];
    const scope=ClientScope.values();
    // Older catalog snapshots have no recorded family IDs.
    if(!ids.length && !scope.instanceId) {
        for(const f of storyFamilies) {
            const parts=(f.familyKey||'').split('|');
            if(f.appName===entry.appName && f.routeTemplate===entry.route && parts[1]===entry.triggerType &&
                    (!entry.method||entry.method===parts[2])) ids.push(f.familyId);
        }
    }
    LensWorkspace.selectFamily(ids.length===1?ids[0]:null);
    try {
        const groups=await Promise.all(ids.map(async familyId=>{
            const response=await fetch(API_BASE+'/api/v2/story-types?'+ClientScope.query({familyId,limit:500}));
            if(!response.ok) throw new Error();
            return (await response.json()).types||[];
        }));
        if(serial!==familySerial) return;
        const types=[];
        for(const type of groups.flat()) {
            const samples=observed.filter(t=>t.type===type.storyTypeId);
            const revisions=storyRevisions.filter(r=>r.storyTypeId===type.storyTypeId);
            const row={...type,cases:samples,entryId:id};
            if(scope.instanceId) {
                if(!samples.length) continue;
                row.observationCount=samples.length;
                row.errorCount=samples.filter(t=>t.error).length;
            } else if(scope.buildId) {
                if(!revisions.length&&!samples.length) continue;
                row.observationCount=revisions.length?revisions.reduce((n,r)=>n+r.observationCount,0):samples.length;
                row.errorCount=revisions.length?revisions.reduce((n,r)=>n+r.errorCount,0):samples.filter(t=>t.error).length;
            }
            types.push(row);
        }
        storyTypes=types.sort((a,b)=>b.observationCount-a.observationCount);
        renderStoryTypes({routeTemplate:[entry.method,entry.route].filter(Boolean).join(' '),appName:entry.appName,
            entryPoint:entry.handler||entry.title,observationCount:types.reduce((n,t)=>n+t.observationCount,0)},storyTypes);
        const open=document.createElement('button');
        open.className='filter-chip';
        open.disabled=!group.sampleCount;
        open.textContent=group.sampleCount?'查看全部现场 ('+group.sampleCount+')':'暂无近期样本';
        open.onclick=()=>LensWorkspace.openEntry(entry);
        LensWorkspace.renderEntryInfo(versions,detail);
        detail.prepend(open);
        detail.scrollTop=0;
    } catch(e) { if(serial===familySerial) detail.textContent='无法读取执行路径，请重新选择入口。'; }
}

function pathSummary(tokens) {
    const sequence = tokens.filter(token => !token.startsWith('LANE:')).map(token => {
        const [kind, action, target = ''] = token.split('|');
        if (kind === 'SQL') {
            const table = target.match(/\b(?:from|into|update)\s+([\w.]+)/i);
            return action + (table ? ' ' + table[1] : '');
        }
        return [kind, action].filter(Boolean).join(' ');
    });
    const text = sequence.slice(0,8).join(' → ') || '未观察到可展示的调用';
    return esc(text) + (sequence.length > 8 ? ' … 共 ' + sequence.length + ' 步' : '');
}

function storyCases(type,index) {
    const samples=type.cases;
    const representative=samples.find(s=>s.error)||samples[0];
    return '<div class="case-actions"><button class="filter-chip" data-case-action="report" data-story-index="'+index+
        '" data-case-id="'+esc(representative?.id||'')+'">排障材料预览</button>'+
         (samples.length?'<button class="filter-chip" data-case-action="list" data-story-index="'+index+'">在运行记录中查询</button>':'')+
        '<span class="workflow-note">'+(representative?'优先使用最近失败现场':'无保留现场，仅预览统计')+'</span></div>'+
        (samples.length?'<details class="story-cases"><summary>案例（现场） · '+samples.length+' 次</summary>'+
        samples.map(s=>'<div class="case-row"><div><strong>'+esc(new Date(s.start).toLocaleString('zh-CN'))+'</strong> · '+
            esc(s.error?'失败':s.complete?'已完成':'证据不完整')+' · '+safeNumber(s.duration,0)+' ms'+
            '<small>'+esc([s.build,s.node,s.id].filter(Boolean).join(' · '))+'</small></div>'+
            '<div class="case-actions"><button class="filter-chip" data-case-action="open" data-story-index="'+index+'" data-case-id="'+esc(s.id)+'">打开现场</button>'+
            LensWorkspace.caseActions(s.id)+'</div></div>').join('')+'</details>':'');
}

function renderStoryTypes(family, types) {
    const detail = document.getElementById('storyDetail');
    if (!family) return;
    let html = '<h3>' + esc(family.routeTemplate || '-') + '</h3>' +
        '<p class="path-summary">' + esc(family.appName || '-') + ' · ' + esc(family.entryPoint || '未知入口') +
        ' · ' + safeNumber(family.observationCount,0) + ' 次观察</p>' +
        '<p class="path-summary">每种调用路径和结果归为一个故事。展开故事下的案例，查看每次执行的现场。</p>';
    if (!types.length) html += '<div class="empty">该业务暂无可分析的故事</div>';
    types.forEach((type, index) => {
        const tokens = type.canonicalTokens || [];
        const steps = type.canonicalSteps || [];
        const anchors = type.sourceAnchors && type.sourceAnchors.anchors || [];
        const tokenHtml = steps.length ? steps.map(step => '<div class="story-step"><div>' + esc(step.token || '-') +
                (safeNumber(step.occurrenceCount, 1) > 1 ? '<span class="count">×' + safeNumber(step.occurrenceCount, 1) + '</span>' : '') +
                '</div><div class="parents">' + esc(step.stepId || '') +
                ((step.parentStepIds || []).length ? ' ← ' + esc((step.parentStepIds || []).join(', ')) : '') +
                ' · ' + safeNumber(step.totalDurationMs, 0) + 'ms</div>' + stepAnchorSummary(step) + '</div>').join('')
            : tokens.map(token => '<div class="story-token">' + esc(token) + '</div>').join('');
        const anchorHtml = anchors.length === 0
            ? '<div style="font-size:11px;color:var(--fg3)">当前样本没有高可信源码锚点</div>'
            : anchors.map(anchor => {
                const owner = anchor.className
                    ? anchor.className + (anchor.methodName ? '.' + anchor.methodName : '')
                    : (anchor.repoRelativePath || anchor.fileName || '-');
                const line = safeNumber(anchor.lineNumber, 0);
                return '<div class="story-anchor"><span class="role">' + esc(anchor.role || 'UNKNOWN') + '</span>' +
                    '<span>' + esc(owner) + (line > 0 ? ':' + line : '') + '</span>' +
                    '<span class="confidence">' + Math.round((anchor.confidence || 0) * 100) + '%</span></div>';
            }).join('');
        const revisions = storyRevisions.filter(revision => revision.storyTypeId === type.storyTypeId);
        const revisionHtml = revisions.map(revision => {
            const metrics = Object.keys(revision.metricTotals || {}).filter(key => key.endsWith('.count') && !key.startsWith('TOKEN|'))
                .map(key => esc(key) + ' ' + formatMetric((revision.metricTotals[key] || 0) / Math.max(1, revision.observationCount || 1))).join(' · ');
            const findings = Object.keys(revision.findingObservationCounts || {}).map(key => key.split('|')[0]).join(', ');
            const queryVariants = Object.entries(revision.queryVariantCounts || {}).sort((a, b) => b[1] - a[1]);
            const variantHtml = queryVariants.slice(0, 8).map(entry => '<div class="story-token">' +
                esc((revision.queryVariantSignatures || {})[entry[0]] || entry[0]) +
                '<span class="count">×' + safeNumber(entry[1], 0) + '</span></div>').join('');
            return '<div style="font-size:10px;color:var(--fg2);margin:3px 0"><b>' + esc(revision.buildId || '-') + '</b>' +
                (metrics ? ' · ' + metrics : '') + (findings ? ' · Finding: ' + esc(findings) : '') +
                (queryVariants.length ? ' · QueryVariant ' + queryVariants.length : '') + '</div>' +
                (variantHtml ? '<div style="margin:4px 0 8px">' + variantHtml +
                    (queryVariants.length > 8 ? '<div style="color:var(--fg3)">其余 ' + (queryVariants.length - 8) + ' 种未展开</div>' : '') + '</div>' : '');
        }).join('');
        html += '<div class="story-type-card ' + (safeNumber(type.errorCount, 0) > 0 ? 'error' : '') + '">' +
            '<div class="story-type-head"><span style="color:var(--fg);font-weight:bold">故事 ' + (index + 1) + '</span>' +
            '<span class="outcome">' + esc(type.outcome || 'UNKNOWN') + '</span>' +
            '<span>' + safeNumber(type.observationCount, 0) + ' 次</span>' +
            (safeNumber(type.errorCount, 0) > 0 ? '<span class="badge-error">' + safeNumber(type.errorCount, 0) + ' 错误</span>' : '') +
            '</div><div class="path-summary">' + pathSummary(tokens) + '</div>' +
            storyCases(type,index) +
            '<details class="path-meta"><summary>步骤、版本与调用位置</summary><code>' + esc(type.storyTypeId || '') + '</code>' +
            '<div class="detail-section"><h4>采集步骤</h4>' + tokenHtml + '</div>' +
            '<div class="detail-section"><h4>版本统计</h4>' + (revisionHtml || '<div style="color:var(--fg3)">暂无版本统计</div>') + '</div>' +
            '<div class="detail-section"><h4>代码位置</h4>' + anchorHtml + '</div>' +
            '</details></div>';
    });
    detail.innerHTML = html;
}

function stepAnchorSummary(step) {
    const anchor = bestAnchor(step.sourceAnchors);
    return anchor ? '<div style="font-size:10px;color:var(--cyan)">' + anchorHtmlInline(anchor) + '</div>' : '';
}

function bestAnchor(set) {
    const anchors = set && set.anchors || [];
    return anchors.slice().sort((a, b) => (b.confidence || 0) - (a.confidence || 0))[0] || null;
}

function anchorHtmlInline(anchor) {
    const owner = anchor.className ? anchor.className + (anchor.methodName ? '.' + anchor.methodName : '')
        : (anchor.repoRelativePath || anchor.fileName || '-');
    return LensWorkspace.sourceLink(anchor, owner) +
        ' [' + esc(anchor.role || 'UNKNOWN') + ' ' + Math.round((anchor.confidence || 0) * 100) + '%]';
}


document.addEventListener('click', event => {
    const ideLink = event.target.closest('.ide-link');
    if (ideLink) {
        event.preventDefault();
        event.stopPropagation();
        openIde(ideLink.dataset.file || '', safeNumber(ideLink.dataset.line, 1));
        return;
    }
    const traceFilter = event.target.closest('.trace-filter-link');
    if (traceFilter) {
        event.preventDefault();
        filterByTrace(traceFilter.dataset.traceId || '');
        return;
    }
    const preview = event.target.closest('[data-open-request]');
    if (preview) { selectTrace(preview.dataset.openRequest); return; }
    const traceItem = event.target.closest('.trace-item');
    if (traceItem) {
        selectTrace(traceItem.dataset.tid || '');
        return;
    }
    const storyFamily = event.target.closest('.story-family-item');
    if (storyFamily) {
        selectCatalogEntry(storyFamily.dataset.entryId);
        return;
    }
    const storyInstance = event.target.closest('.story-instance-link');
    if (storyInstance) {
        event.preventDefault();
        filterByTrace(storyInstance.dataset.storyId);
        return;
    }
    const copy = event.target.closest('.copy-statement');
    if (copy) { copyStatement(copy); return; }
    const timelineEvent = event.target.closest('.timeline-event');
    if (timelineEvent && event.target.closest('[data-statement]') && !window.getSelection().isCollapsed) return;
    if (timelineEvent) {
        showDetail(timelineEvent.dataset.recordId || '');
    }
});

init();
