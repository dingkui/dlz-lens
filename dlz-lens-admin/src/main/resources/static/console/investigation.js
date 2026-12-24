/* A concrete request -> evidence -> change comparison -> handover workflow. */
const LensInvestigation = (() => {
    const $ = id => document.getElementById(id);
    const baselineKey = 'lens.investigation.baselineSavedId';
    let baselineId = null, baseline = null, selection = null, selectedSavedId = null;
    let generation = 0, baselineLoadSerial = 0, locateSerial = 0, comparison = null, autoCompare = false;
    let setupTimer = null;
    const states = {READY:'已确认', WAITING:'等待观察', WARNING:'需要检查', DISABLED:'已关闭'};
    async function api(path, options) {
        const response = await fetch(API_BASE + '/api' + path, options);
        if (!response.ok) {
            const body = await response.json().catch(() => ({}));
            const error = new Error(body.error || (response.status === 401 ? '登录已失效，请刷新登录' : '请求失败：' + response.status));
            error.status = response.status; throw error;
        }
        return response.json();
    }
    const post = body => ({method:'POST', headers:{'Content-Type':'application/json'}, body:JSON.stringify(body)});
    function status(id, text) { if ($(id)) $(id).textContent = text; }
    function storedBaseline() { try { return localStorage.getItem(baselineKey); } catch (_) { return null; } }
    function rememberBaseline(id) { try { if (id) localStorage.setItem(baselineKey, id); else localStorage.removeItem(baselineKey); } catch (_) {} }
    function bind() {
        $('setupRefresh').addEventListener('click', loadSetup);
        $('requestLocate').addEventListener('click', locate);
        $('requestLocator').addEventListener('keydown', event => { if (event.key === 'Enter') locate(); });
        $('traceReset').addEventListener('click', () => { resetFilters(); LensWorkspace.resetTime(); LensWorkspace.loadTraces(); });
        document.addEventListener('click', async event => {
            const button = event.target.closest('[data-investigation]'); if (!button) return;
            event.preventDefault();
            switch (button.dataset.investigation) {
                case 'baseline': await saveBaseline(); break;
                case 'compare': await compareCurrent(); break;
                case 'clear-baseline': generation++; baselineLoadSerial++; baselineId = null; baseline = null; comparison = null; autoCompare = false; rememberBaseline(null); renderWorkspace(); break;
                case 'report': await prepareReport(); break;
                case 'copy-report':
                    try { await navigator.clipboard.writeText($('issueReportText').value); status('reportStatus', 'Markdown 已复制。'); }
                    catch (_) { $('issueReportText').focus(); $('issueReportText').select(); status('reportStatus', '浏览器未允许自动复制，已选中材料，可手动复制。'); } break;
                case 'download-report': downloadText($('issueReportText').value); break;
            }
        });
    }
    async function start() {
        await followBaseline(new URLSearchParams(location.hash.slice(1)));
        await loadSetup();
        if (!setupTimer) setupTimer = setInterval(() => { if ($('setupDetails').open || (currentTab === 'trace' && !LensWorkspace.isPaused())) loadSetup(); }, 5000);
    }
    async function followBaseline(params) {
        const serial = ++baselineLoadSerial;
        const requested = params.get('baseline') || storedBaseline();
        if (params.get('baseline') && (params.get('request') || params.get('saved'))) autoCompare = true;
        if (!requested || requested === baselineId) return;
        if (!/^[A-Za-z0-9_.:-]{1,128}$/.test(requested)) { status('requestLocateStatus', '修改前证据 ID 无效。'); return; }
        try {
            const data = await api('/saved-stories/' + encodeURIComponent(requested));
            if (serial !== baselineLoadSerial) return;
            if (!ClientScope.matches(data.instance || data.saved?.instance)) return;
            baselineId = requested; baseline = data.saved; rememberBaseline(requested);
            autoCompare = Boolean(params.get('baseline') && (params.get('request') || params.get('saved')));
        } catch (error) {
            if (serial !== baselineLoadSerial) return;
            if (error.status === 404) { generation++; baselineId = null; baseline = null; autoCompare = false; rememberBaseline(null); renderWorkspace(); status('requestLocateStatus', '修改前证据已删除或属于另一个 Console，请重新保存。'); }
            else status('requestLocateStatus', error.message);
        }
    }
    async function loadSetup() {
        const epoch=LensWorkspace.refreshEpoch();
        try {
            const setup = await api('/investigation/setup');
            if (epoch !== LensWorkspace.refreshEpoch() && !$('setupDetails').open) return;
            const checks = setup.checks || [], ready = checks.filter(check => check.state === 'READY').length;
            const effective = setup.effectiveConfiguration;
            status('setupEffective', effective ? '角色：' + effective.role + ' · 应用：' + effective.appName + ' · 构建：' + effective.buildId : '');
            status('setupSummary', ready + ' / ' + checks.length + ' 项已确认 · 未观察到不等于未接入');
            const reported = (setup.clients || []).map(c=>({...c,buildId:c.build?.buildId}));
            ClientScope.update('clients',reported);
            const clients = reported.filter(c=>ClientScope.matches(c));
            if ($('clientIntegrations')) $('clientIntegrations').innerHTML = '<h4>业务端组件状态</h4>' +
                (clients.length ? clients.map(client => '<div class="setup-check"><b>' + esc(client.appName) + '</b> · 实例 ' +
                    esc(client.instanceId) + ' · 启动 ' + esc(client.bootId) + '<p>' +
                    (client.stale ? '状态已过期，请检查业务端连接' : '最近收到上报：' + esc(new Date(client.receivedAt).toLocaleString())) +
                    '</p>' + (client.integrations || []).map(i => '<p>' + esc(i.adapter) + ' · ' + esc(i.label) + '：' + esc(i.reason) + '</p>').join('') + '</div>').join('')
                    : '<p>尚无业务端状态上报，无法推断其依赖或组件安装状态。</p>');
            $('setupChecks').innerHTML = checks.map(check => {
                const state = Object.prototype.hasOwnProperty.call(states, check.state) ? check.state : 'WAITING';
                return '<div class="setup-check ' + state + '"><b>' + esc(check.label) + '</b> · ' + states[state] +
                    '<p>' + esc(check.detail || '') + '</p><p>' + esc(check.action || '') + '</p></div>';
            }).join('');
        } catch (error) { status('setupSummary', error.message); }
        const connection = ws && ws.readyState === WebSocket.OPEN ? '实时连接已建立' : '实时连接未建立';
        status('setupLiveStatus', connection + (LensWorkspace.isPaused() ? ' · 运行记录已暂停刷新' : ' · 运行记录每 3 秒刷新'));
    }
    function resetFilters() {
        ++locateSerial;
        ['requestLocator','catalogEntryId','catalogPathId','caseStoryType','traceTrigger','traceCorrelation','traceKeyword','traceEndpoint','traceStatus','traceMethod','traceMinDuration','traceMaxDuration',
            'traceFinding','traceCompleteness'].forEach(id => $(id).value = '');
        LensWorkspace.resetLocal();
        $('catalogActive').hidden = true;
        LensWorkspace.resetPagination(); status('requestLocateStatus', '');
    }
    async function locate() {
        const serial = ++locateSerial;
        status('requestLocateStatus', '');
        try {
            let value = $('requestLocator').value.trim().replace(/^X-(?:DLZ-Story|Trace)-Id:\s*/i, '');
            if (!value) throw new Error('请粘贴执行 ID、Trace ID 或 Lens 链接。');
            let saved = false;
            if (/^https?:\/\//i.test(value) || value.startsWith('#')) {
                const url = new URL(value, location.href), params = new URLSearchParams(url.hash.slice(1));
                value = params.get('request') || params.get('saved') || url.searchParams.get('storyInstanceId') || '';
                saved = Boolean(params.get('saved'));
                if (!value) throw new Error('链接没有 request 或 saved ID。');
            }
            if (!/^[A-Za-z0-9_.:@/-]{1,128}$/.test(value)) throw new Error('执行 ID 格式无效，请只复制 ID 或完整 Lens 链接。');
            if (saved) { location.hash = 'saved=' + encodeURIComponent(value); return; }
            try {
                const found=await api('/v2/story-instances/' + encodeURIComponent(value));
                if (serial !== locateSerial) return;
                if(!ClientScope.matches(found.instance)) throw new Error('该执行不在当前客户端范围内');
                const range = LensWorkspace.timeRange();
                if (range.to != null && (found.instance.startTime < (range.from ?? 0) || found.instance.startTime > range.to))
                    throw new Error('该现场不在暂停的时间范围内，请调整时间或恢复刷新。');
                window.switchTab('trace'); await LensWorkspace.selectTrace(value); return;
            } catch (error) { if (serial !== locateSerial) return; if (error.status !== 404) throw error; }
            const data = await api('/traces/search?' + ClientScope.query({distributedTraceId:value, limit:'200', ...LensWorkspace.timeRange()}));
            if (serial !== locateSerial) return;
            const matches = (data.traces || []).filter(trace => [trace.storyInstanceId, trace.traceId, trace.distributedTraceId].includes(value));
            if (matches.length === 1) { window.switchTab('trace'); await LensWorkspace.selectTrace(matches[0].storyInstanceId); }
            else if (matches.length > 1) {
                window.switchTab('trace'); await LensWorkspace.showRelated(value);
                status('requestLocateStatus', '此 Trace ID 对应多次执行，请按执行时间选择，未自动猜测目标。');
            } else status('requestLocateStatus', '最近数据中没有此执行。已保存的证据可从保存列表或 saved 链接打开。');
        } catch (error) { if (serial === locateSerial) status('requestLocateStatus', error.message); }
    }
    function onSelection(trace, savedId) {
        generation++; selection = trace; selectedSavedId = savedId; comparison = null; renderWorkspace();
        if (autoCompare && trace.evidenceFinalized !== false && baselineId && savedId !== baselineId) { autoCompare = false; compareCurrent(); }
    }
    function clearSelection() {
        generation++; locateSerial++;
        selection = selectedSavedId = comparison = null;
    }
    function onSaved(saved) { selectedSavedId = saved.savedId; }
    function renderWorkspace() {
        if (!selection) return;
        const old = $('investigationWorkspace'); if (old) old.remove();
        const block = document.createElement('section'); block.id = 'investigationWorkspace'; block.className = 'investigation-workspace';
        const before = baseline && baseline.instance;
        block.innerHTML = '<h4>检查修改效果</h4><p class="workflow-note">先固定修改前证据，再用同一场景执行修改后的接口。这里比较两次真实观察；正式性能验收仍需要同条件的多个样本。</p>' +
            '<div class="workflow-actions"><button class="filter-chip" data-investigation="baseline"' + (selection.evidenceFinalized === false ? ' disabled' : '') + '>保存为修改前</button>' +
            '<button class="filter-chip" data-investigation="compare"' + (!baselineId || selection.evidenceFinalized === false ? ' disabled' : '') + '>与修改前比较</button>' +
            '<button class="filter-chip" data-investigation="report"' + (selection.evidenceFinalized === false ? ' disabled' : '') + '>整理给同事</button>' +
            (baselineId ? '<button class="filter-chip" data-investigation="clear-baseline">取消修改前证据</button>' : '') + '</div>' +
            '<p class="workflow-note" id="investigationStatus" role="status">' + (before ? '修改前：' + esc(entryLabel(before)) + ' ' + esc(before.routeTemplate || before.requestUrl || '') + ' · ' + esc(baseline.title || baselineId) : '尚未选择修改前证据。') + '</p>' +
            '<div id="quickComparison"></div><div id="issueReport"></div>';
        $('traceDetail').append(block);
    }
    async function saveBaseline() {
        const token = generation;
        try {
            const saved = await LensWorkspace.saveCurrent(); if (token !== generation) return;
            if (!saved) { status('investigationStatus', '证据未保存，请查看下方保存状态后重试。'); return; }
            generation++; baselineLoadSerial++; baselineId = saved.savedId; baseline = saved; comparison = null; rememberBaseline(baselineId); renderWorkspace();
            status('investigationStatus', '修改前证据已固定。修改后再执行相同场景，打开新的执行并点击“与修改前比较”。');
        } catch (error) { status('investigationStatus', error.message); }
    }
    async function compareCurrent() {
        if (!selection || !baselineId) return;
        if (selectedSavedId === baselineId || (baseline && baseline.instance.storyInstanceId === selection.storyInstanceId)) {
            status('investigationStatus', '当前仍是修改前的记录。请再次执行相同场景并打开新记录。'); return;
        }
        const token = generation;
        status('investigationStatus', '正在比较两次观察...');
        try {
            const body = {beforeSavedId:baselineId};
            if (selectedSavedId) body.afterSavedId = selectedSavedId; else body.afterStoryInstanceId = selection.storyInstanceId;
            const result = await api('/investigation/compare', post(body)); if (token !== generation) return;
            comparison = result;
            status('investigationStatus', result.status === 'OBSERVATION_ONLY' ? '单次观察对比完成。业务正确性请结合测试断言检查。' : result.status === 'INCOMPLETE' ? '证据未收齐或不完整，无法作为可靠修改结论。' : '两份证据的比较条件不一致，请检查场景、输入和环境。');
            const changes = result.findings || {};
            $('quickComparison').innerHTML = '<p class="workflow-note">' + (result.notes || []).map(esc).join('<br>') + '</p>' +
                (result.canCompare ? '<table class="comparison-table"><thead><tr><th>观察指标</th><th>修改前</th><th>修改后</th><th>变化</th></tr></thead><tbody>' +
                (result.metrics || []).map(metric => '<tr data-metric="' + esc(metric.key) + '"><td>' + esc(metric.label) + '</td><td>' + esc(metric.before) + '</td><td>' + esc(metric.after) + '</td><td>' + esc(metric.delta > 0 ? '+' + metric.delta : metric.delta) + '</td></tr>').join('') + '</tbody></table>' : '') +
                (result.canCompare ? '<p class="workflow-note">本次未再观察到：' + esc((changes.resolved || []).map(findingName).join('、') || '无') + '；新线索：' + esc((changes.added || []).map(findingName).join('、') || '无') + '</p>' : '') +
                (result.canCompare && result.firstDivergence ? '<p class="workflow-note">第一处已观测路线变化：步骤 ' + esc(result.firstDivergence.index + 1) + ' · ' + esc(stepDescription(result.firstDivergence.before)) + ' → ' + esc(stepDescription(result.firstDivergence.after)) + '</p>' : '');
        } catch (error) { if (token === generation) status('investigationStatus', error.message); }
    }
    function stepDescription(step) {
        if (!step) return '该侧无此步骤';
        const source = step.source;
        const location = source && typeof source === 'object'
            ? [source.className && source.className + (source.methodName ? '.' + source.methodName : ''),
                source.fileName && source.fileName + (source.lineNumber > 0 ? ':' + source.lineNumber : '')].filter(Boolean).join(' ')
            : source;
        return [step.type, step.operation, location].filter(Boolean).join(' · ');
    }
    async function prepareReport() {
        const token = generation;
        try {
            status('investigationStatus', '正在固定证据并整理材料...');
            const saved = await LensWorkspace.saveCurrent(); if (token !== generation) return;
            if (!saved) { status('investigationStatus', '证据未保存，材料尚未生成。请查看下方保存状态后重试。'); return; }
            const paired = baselineId && baselineId !== saved.savedId;
            const query = new URLSearchParams({savedId:paired ? baselineId : saved.savedId});
            if (paired) query.set('afterSavedId', saved.savedId);
            const response = await fetch(API_BASE + '/api/investigation/report?' + query);
            if (!response.ok) throw new Error('材料生成失败：' + response.status);
            const report = await response.text(); if (token !== generation) return;
            $('issueReport').innerHTML = '<details open><summary>排障材料预览</summary><p class="workflow-note">系统证据沿用脱敏策略。可在导出前补充现象、预期和复现步骤；补充文字只在当前浏览器处理。</p>' +
                '<div class="issue-fields"><label>现象<textarea id="issueSymptom" rows="2" maxlength="1000"></textarea></label><label>预期<textarea id="issueExpected" rows="2" maxlength="1000"></textarea></label><label>复现步骤<textarea id="issueReproduction" rows="2" maxlength="1000"></textarea></label></div>' +
                '<textarea id="issueReportText" aria-label="排障材料 Markdown" spellcheck="false"></textarea><div class="workflow-actions"><button class="filter-chip" data-investigation="copy-report">复制 Markdown</button><button class="filter-chip" data-investigation="download-report">下载 Markdown</button>' +
                '<a href="' + esc(API_BASE + '/api/saved-stories/' + encodeURIComponent(saved.savedId) + '/export?format=html') + '" download>当前证据离线 HTML</a>' +
                (paired ? '<a href="' + esc(API_BASE + '/api/saved-stories/' + encodeURIComponent(baselineId) + '/export?format=html') + '" download>修改前离线 HTML</a>' : '') + '</div><p id="reportStatus" class="workflow-note" role="status"></p></details>';
            const refresh = () => {
                const additions = [['现象','issueSymptom'],['预期','issueExpected'],['复现步骤','issueReproduction']]
                    .filter(([,id]) => $(id).value.trim()).map(([label,id]) => '**' + label + '**\n\n' + $(id).value.trim()).join('\n\n');
                $('issueReportText').value = (additions ? additions + '\n\n---\n\n' : '') + report;
            };
            ['issueSymptom','issueExpected','issueReproduction'].forEach(id => $(id).addEventListener('input', refresh)); refresh();
            status('investigationStatus', '证据已固定，材料可以离线交接。导出前请检查自行补充的文字。');
        } catch (error) { if (token === generation) status('investigationStatus', error.message); }
    }
    function downloadText(text) {
        const url = URL.createObjectURL(new Blob([text], {type:'text/markdown;charset=UTF-8'}));
        const anchor = document.createElement('a'); anchor.href = url; anchor.download = 'lens-investigation.md'; anchor.click();
        setTimeout(() => URL.revokeObjectURL(url), 1000);
    }
    const guidance = {
        N_PLUS_ONE:['重复查询线索','确认重复查询是否来自循环、关联对象加载或重复方法调用；适合时使用批量查询，再检查返回结果与查询次数。'],
        REPEATED_QUERY:['重复查询模式','核对这些查询是否符合业务需要；确认相同查询是否可以缓存、复用或合并。'],
        TRANSACTION_RISK:['事务内远程调用','确认远程调用是否必须在事务内；检查锁占用与失败处理。调整边界后同时验证数据一致性。'],
        LONG_TRANSACTION:['较长事务','检查事务内耗时步骤和边界，确认事务持续时间是否符合业务需要。'],
        LARGE_TRANSACTION:['较大事务','检查批量操作规模、锁持有与事务范围，结合业务原子性决定是否拆分。'],
        ROLLBACK:['观察到事务回滚','从异常与触发代码检查回滚原因，并用数据库结果断言确认是否符合预期。'],
        ERROR:['失败调用','先查看失败事件与异常位置，再检查下游、SQL或业务前置条件。'],
        SLOW_SQL:['慢 SQL 线索','确认可重复的慢查询，结合执行计划、数据量与索引检查原因。'],
        SLOW_METHOD:['慢方法','方法耗时包含子调用。先检查内部 HTTP、SQL 和缓存，再核对等待与计算。'],
        SLOW_HTTP:['慢远程调用','检查下游响应、重试和超时配置；HTTP 耗时范围以已采集证据为准。'],
        REDIS_REPEATED_READ:['Redis 重复读取线索','确认同一请求是否反复读取相同 key；结合 field/member 与业务语义判断是否可合并。'],
        SLOW_REDIS:['慢 Redis 调用','检查命令类型、连接及服务端状态，重新采集同条件样本。']
    };
    function findingName(kind) { return guidance[kind] ? guidance[kind][0] : String(kind); }
    function actionableFindings(findings) {
        if (!findings.length) return '';
        const rank = kind => kind === 'ERROR' || kind === 'ROLLBACK' ? 0 : kind === 'N_PLUS_ONE' ? 1 : 2;
        return '<h4 style="margin-top:12px">值得先检查的线索</h4>' + findings.slice().sort((a,b) => rank(a.kind) - rank(b.kind)).slice(0,3).map(finding => {
            const kind = finding.kind || finding.findingKind, guide = guidance[kind] || [kind,'查看触发事件与源码，结合业务预期验证这条线索。'];
            const evidence = finding.evidence || [], anchors = finding.sourceAnchors && finding.sourceAnchors.anchors || [];
            return '<div class="story-type-card actionable-finding"><b>' + esc(guide[0]) + '</b><p><b>观察到：</b>' + esc(finding.summary || finding.explanation || finding.message || '') +
                ' · ' + safeNumber(finding.occurrenceCount, 1) + ' 次 · 采集事件耗时 ' + safeNumber(finding.totalDurationMs, 0) + 'ms</p><p><b>建议检查：</b>' + esc(guide[1]) +
                '</p><p>' + evidence.slice(0,6).map((item,index) => '<a href="#" data-evidence-event="' + esc(item.eventId) + '">查看触发事件 ' + (index + 1) + '</a>').join(' · ') +
                '</p>' + anchors.slice(0,2).map(anchor => '<p>' + LensWorkspace.sourceLink(anchor) + '</p>').join('') + '<p class="workflow-note">这是需要结合业务验证的线索。' + (finding.evidenceTruncated ? '部分证据已截断。' : '') + '</p></div>';
        }).join('');
    }
    function scopeChanged() {
        ++baselineLoadSerial;
        baselineId = baseline = comparison = null;
        autoCompare = false;
        followBaseline(new URLSearchParams());
        loadSetup();
    }
    return {bind,start,scopeChanged,resetFilters,followBaseline,loadSetup,onSelection,clearSelection,onSaved,actionableFindings};
})();
