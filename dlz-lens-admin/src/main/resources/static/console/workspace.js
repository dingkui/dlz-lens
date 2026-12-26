/* Request investigation, saved evidence and development acceptance workflows. */
const LensWorkspace = (() => {
    let pausedAt = null, endpoint = '', catalogBuild = '';
    let offset = 0, total = 0, requestSerial = 0;
    let selectionSerial = 0, refreshEpoch = 0;
    let activeTrace = null, activeSavedId = null, familyId = null, acceptanceReport = null;
    let captureTimer = null;
    const $ = id => document.getElementById(id);
    async function api(path, options) {
        const response = await fetch(API_BASE + '/api' + path, options);
        if (!response.ok) {
            const error = await response.json().catch(() => ({}));
            throw new Error(error.error || (response.status === 401 ? '登录已失效，请刷新登录' : '请求失败：' + response.status));
        }
        return response.status === 204 ? null : response.json();
    }
    const post = body => ({method: 'POST', headers: {'Content-Type': 'application/json'}, body: JSON.stringify(body)});
    function message(id, error) { if ($(id)) $(id).textContent = error.message || String(error); }
    function download(value, filename, type = 'application/json') {
        const blob = new Blob([typeof value === 'string' ? value : JSON.stringify(value, null, 2)], {type});
        const url = URL.createObjectURL(blob), a = document.createElement('a');
        a.href = url; a.download = filename; a.click(); setTimeout(() => URL.revokeObjectURL(url), 1000);
    }
    function renderEntryInfo(versions, detail) {
        const box=document.createElement('section');
        box.className='entry-info';
        detail.prepend(box);
        const heading=node('div','');
        heading.className='entry-heading';
        const label=node('label','业务说明 · 版本');
        const picker=node('select','');
        picker.setAttribute('aria-label','说明版本');
        versions.forEach((v,i)=>picker.add(new Option(v.buildId,String(i))));
        label.append(picker);
        const cases=node('button','');
        heading.append(label,cases);
        box.append(heading);
        let section;
        function draw() {
            const entry=versions[Number(picker.value)];
            cases.textContent='查看此版本现场 ('+entry.sampleCount+')';
            cases.disabled=!entry.sampleCount;
            cases.onclick=()=>apply(entry);
            section?.remove();
            section=node('section','');
            box.append(section);
            details(entry,section);
        }
        picker.onchange=draw;
        draw();
        function node(tag, text) {
            const n = document.createElement(tag);
            n.textContent = text;
            return n;
        }
        function apply(entry, path) {
            LensInvestigation.resetFilters();
            catalogBuild = entry.buildId;
            $('traceTrigger').value = entry.triggerType;

            $('catalogEntryId').value = entry.entryId;
            $('catalogPathId').value = path || '';
            $('catalogActive').hidden = false;
            $('catalogActive').textContent = entry.title + (path ? ' · 指定路径' : '') + ' ×';
            $('catalogActive').title = entry.buildId + ' · 点击移除入口筛选';
            showOverview();
            window.switchTab('trace');
        }
        async function details(entry, section) {

            section.textContent = '加载说明与路径…';
            const q = ClientScope.query({entryId:entry.entryId,buildId:entry.buildId});
            try {
                const [detail, paths] = await Promise.all(['detail','paths'].map(view => api('/catalog?view='+view+'&'+q)));
                const item = detail.items[0], k = item?.knowledge;
                if (!item) throw new Error('该版本没有可用的业务说明');
                section.replaceChildren(node('div', k ? k.title+'\n'+k.description : '尚无业务说明'));
                section.append(node('p', [item?.handler, item?.gitCommit || '提交未知', k?.source, k?.origin].filter(Boolean).join(' · ')));
                const edit = node('button','编辑并锁定说明');
                const controls = node('div','');
                const status = node('p','');
                section.append(controls,status);
                controls.append(edit);
                async function save(change) {
                    try {
                        const response = await api('/catalog/description',post({appName:item.appName,entryId:item.entryId,
                            buildId:item.buildId,expectedRevision:item.revision,...change}));
                        if (response.status === 'SAVED') { draw(); loadEntries(); return; }
                        status.textContent = '说明已经更新，请重新打开后再编辑。';
                    } catch (e) { status.textContent = e.message; }
                }
                if (k?.origin === 'MANUAL') {
                    const unlock = node('button','解除人工锁定');
                    unlock.onclick = () => save({unlock:true});
                    controls.append(unlock);
                }
                edit.onclick = () => {
                    const form = node('form','');
                    const field = (kind,label,value,max) => {
                        const input = node(kind,'');
                        input.setAttribute('aria-label',label);
                        input.placeholder=label; input.value=value || ''; input.maxLength=max;
                        form.append(input);
                        return input;
                    };
                    const title = field('input','业务名称',k?.title,500);
                    const keywords = field('input','别名和关键词',k?.keywords,500);
                    const text = field('textarea','业务用途、关键步骤和常见错误',k?.description,3000);
                    text.rows=5;
                    title.required = text.required = true;
                    form.append(node('button','保存并保护人工说明'));
                    form.onsubmit = event => { event.preventDefault(); save({title:title.value,keywords:keywords.value,description:text.value}); };
                    controls.replaceChildren(form);
                    title.focus();
                };
                for (const path of paths.items) {
                    if (path.origin === 'PREDICTED') {
                        section.append(node('p','源码推断 · '+path.prediction));
                    } else {
                        const button = node('button','实测路径 '+path.pathId.slice(0,8)+' · '+path.sampleCount+' 次');
                        button.disabled = !path.sampleCount;
                        button.onclick = () => apply(entry,path.pathId);
                        section.append(button);
                    }
                }
                if (paths.hasMore) section.append(node('p','仅展示前 '+paths.items.length+' 条路径'));
            } catch (e) { section.textContent = e.message; }
        }
    }
    let previewSerial=0;
    function bindPreview() {
        const dialog=$('caseDialog'), text=$('caseText');
        $('caseClose').onclick=()=>dialog.close();
        dialog.onclose=()=>{
            ++previewSerial;
            text.value='';
            $('caseNotes').querySelectorAll('textarea').forEach(n=>{n.oninput=null; n.value='';});
        };
        $('caseCopy').onclick=async()=>{
            try { await navigator.clipboard.writeText(text.value); $('caseResult').textContent='已复制'; }
            catch (_) { text.focus(); text.select(); $('caseResult').textContent='内容已选中，请手动复制'; }
        };
        $('caseDownload').onclick=()=>{
            const sql=dialog.dataset.kind==='sql';
            download(text.value,sql?'lens-case.sql':'lens-case.md',sql?'text/plain':'text/markdown');
        };
        document.addEventListener('click',event=>{
            const button=event.target.closest('[data-case-action]');
            if(!button) return;
            const {caseAction,caseId,storyIndex}=button.dataset;
            if(caseAction==='open'||caseAction==='list') {
                const story=storyTypes[Number(storyIndex)];
                LensInvestigation.resetFilters();
                $('catalogEntryId').value=story.entryId;
                $('caseStoryType').value=story.storyTypeId;
                $('catalogActive').hidden=false;
                $('catalogActive').textContent='故事 '+(Number(storyIndex)+1)+' · '+(story.outcome||'现场')+' ×';
                $('catalogActive').title='仅看当前故事的现场，点击移除';
                showOverview();
                window.switchTab('trace');
                if(caseId) selectTrace(caseId);
                return;
            }
            preview(caseAction,caseId,storyIndex===undefined?null:storyTypes[Number(storyIndex)]);
        });
    }
    async function preview(kind,id,story) {
        const serial=++previewSerial;
        const sql=kind==='sql', dialog=$('caseDialog');
        dialog.dataset.kind=kind;
        $('caseHeading').textContent=sql?'现场 SQL':story?'故事排障材料预览':'现场排障材料预览';
        $('caseNote').textContent=sql?'SQL 可能含业务参数和写操作。请核对数据源及数据库方言，Lens 不会执行这些语句。':'仅预览脱敏证据，不创建收藏。';
        $('caseCopy').disabled=$('caseDownload').disabled=true;
        $('caseText').value='';
        $('caseNotes').hidden=sql;
        const notes=[...$('caseNotes').querySelectorAll('textarea')];
        notes.forEach(n=>{ n.value=''; n.oninput=null; });
        $('caseResult').textContent='正在整理…';
        dialog.showModal();
        try {
            let body='', note='';
            if(story) {
                const steps=(story.canonicalTokens||[]).map(t=>t.split('|')[0]).filter(t=>/^[A-Z_]{1,32}$/.test(t));
                body='# 故事排障材料\n\n- 业务入口 ID '+story.entryId+'\n- 故事 ID '+story.storyTypeId+
                    '\n- 结果 '+(String(story.outcome||'').replace(/[^\w:.-]/g,'')||'未知')+
                    (steps.length?'\n- 事件顺序 '+steps.join(' → '):'')+
                    '\n- 观察次数 '+story.observationCount+'\n- 错误次数 '+(story.errorCount??'未知')+'\n- 当前范围内保留的现场 '+story.cases.length+'\n\n';
                if(!id) body+='暂无可用现场，仅提供故事统计。';
                else body+='以下为代表现场的脱敏证据，优先选取最近一次失败。\n\n';
            }
            if(id) {
                const path=sql?'case-sql':'preview';
                const response=await fetch(API_BASE+'/api/investigation/'+path+'?'+new URLSearchParams({storyInstanceId:id}),{cache:'no-store'});
                if(!response.ok) throw new Error(response.status===404?'现场已过期，请重新选择案例。':'读取失败，请检查登录状态或稍后重试。');
                if(sql) {
                    const rows=await response.json();
                    const ready=rows.filter(r=>r.statement.sql);
                    note='共 '+rows.length+' 条 SQL，可导出 '+ready.length+' 条。';
                    if(!rows.length) note='此现场没有 SQL 事件。';
                    if(rows.length!==ready.length) note+=' 缺失或脱敏的参数不能还原，已跳过对应语句。';
                    body=rows.map((r,i)=>{
                        const source=String(r.dataSource||'默认数据源').replace(/[\r\n\u2028\u2029]/g,' ');
                        const value=r.statement.sql;
                        return '-- '+(i+1)+' · '+source+'\n'+(value?value.trimEnd()+(value.trimEnd().endsWith(';')?'':'\n;'):'-- 跳过：'+r.statement.unavailable);
                    }).join('\n\n');
                    if(!ready.length) {
                        if(serial!==previewSerial) return;
                        $('caseText').value=body;
                        $('caseResult').textContent=note;
                        return;
                    }
                } else body+=await response.text();
            }
            if(serial!==previewSerial) return;
            const refresh=()=>{
                const extra=notes.filter(n=>n.value.trim()).map(n=>'**'+n.parentElement.firstChild.nodeValue+'**\n\n'+n.value.trim()).join('\n\n');
                $('caseText').value=(extra?extra+'\n\n---\n\n':'')+body;
            };
            if(!sql) notes.forEach(n=>n.oninput=refresh);
            refresh();
            $('caseResult').textContent=note;
            $('caseCopy').disabled=$('caseDownload').disabled=false;
        } catch(error) {
            if(serial===previewSerial) $('caseResult').textContent=error.message;
        }
    }
    function caseActions(id) {
        return '<button class="filter-chip" data-case-action="sql" data-case-id="'+esc(id)+'">现场 SQL</button>'+
            '<button class="filter-chip" data-case-action="report" data-case-id="'+esc(id)+'">排障材料预览</button>';
    }
    function bind() {
        bindPreview();
        $('catalogActive').onclick = () => { LensInvestigation.resetFilters(); loadTraces(); };
        LensInvestigation.bind();
        $('traceDetail').addEventListener('click', event => {
            const jump = event.target.closest('[data-section]');
            if (!jump) return;
            if (jump.dataset.section === 'endpoint') return sameEndpoint();
            if (jump.dataset.section === 'correlation' && activeTrace?.distributedTraceId) {
                return showRelated(activeTrace.distributedTraceId);
            }
            if (jump.dataset.section === 'overview') return showOverview();
            const target = $(jump.dataset.section);
            if (target) target.scrollIntoView({block:'start'});
        });
        const more = $('showFilters'), panel = $('advancedFilters');
        more.onclick = () => {
            panel.hidden = !panel.hidden;
            more.setAttribute('aria-expanded', String(!panel.hidden));
            resize();
        };
        document.querySelectorAll('[data-quick]').forEach(button => {
            button.onclick = () => {
                showOverview();
                $('traceFinding').value = button.dataset.quick;
                offset = 0;
                loadTraces();
            };
        });
        if (window.ResizeObserver) {
            const layout = new ResizeObserver(resize);
            layout.observe($('traceToolbar'));
            layout.observe(document.querySelector('.topbar'));
        }
        $('tracePause').onclick = togglePause;
        $('traceTrigger').onchange = () => {
            if ($('traceTrigger').value && $('traceTrigger').value !== 'HTTP') {
                $('traceMethod').value = ''; $('traceStatus').value = '';
            }
            showOverview(); offset = 0; loadTraces();
        };
        ClientScope.bind();
        $('traceEndpoint').addEventListener('input', () => {
            if (!$('traceEndpoint').value.trim()) endpoint = '';
        });
        function search() {
            endpoint = $('traceEndpoint').value.trim();
            offset = 0;
            loadTraces();
        }
        $('beforeRequest').onchange = $('afterRequest').onchange = updateCompare;
        $('compareSaved').onclick = () => {
            location.hash = new URLSearchParams({baseline:$('beforeRequest').value, saved:$('afterRequest').value}).toString();
        };
        $('traceSearchButton').addEventListener('click', search);
        ['traceKeyword', 'traceCorrelation', 'traceEndpoint', 'traceMinDuration', 'traceMaxDuration', 'traceFrom', 'traceTo'].forEach(id =>
            $(id).addEventListener('keydown', e => { if (e.key === 'Enter') search(); }));
        $('tracePrev').addEventListener('click', () => { offset = Math.max(0, offset - 50); loadTraces(); });
        $('traceNext').addEventListener('click', () => { if (offset + 50 < total) { offset += 50; loadTraces(); } });
        $('savedRefresh').addEventListener('click', loadSaved);
        $('savedImport').addEventListener('change', importSaved);
        $('storyAcceptanceButton').addEventListener('click', accept);
        $('storyBaselineButton').addEventListener('click', () => {
            const baseline = $('storyBeforeBuild').value;
            if (baseline) { localStorage.setItem('lens.baselineBuild', baseline); $('storyBaselineButton').textContent = '基线已记住'; }
        });
        $('acceptExport').addEventListener('click', () => download(acceptanceReport, 'lens-acceptance.json'));
        $('storyRouteButton').addEventListener('click', routes);
        $('storyCatalogExport').addEventListener('click', () => { window.location.href = API_BASE + '/api/v2/story-catalog/export'; });
        window.addEventListener('resize', resize);
        window.addEventListener('hashchange', followHash);
        document.addEventListener('click', async e => {
            const save = e.target.closest('[data-save-story]');
            if (save) { e.preventDefault(); await saveCurrent(); return; }
            const open = e.target.closest('[data-saved-open]');
            if (open) { e.preventDefault(); await openSaved(open.dataset.savedOpen); return; }
            const remove = e.target.closest('[data-saved-delete]');
            if (remove) {
                e.preventDefault();
                if (!confirm('删除这份保存的证据？')) return;
                try { await api('/saved-stories/' + encodeURIComponent(remove.dataset.savedDelete), {method: 'DELETE'}); await loadSaved(); }
                catch (error) { message('savedStatus', error); } return;
            }
            const evidence = e.target.closest('[data-evidence-event]');
            if (evidence) { e.preventDefault(); showDetail(evidence.dataset.evidenceEvent); }
        });
    }
    async function start() { resize(); await LensInvestigation.start(); await followHash(); }
    function resize() {
        const main = document.querySelector('.main');
        if (main) main.style.height = Math.max(180, window.innerHeight - main.getBoundingClientRect().top) + 'px';
    }
    function switchTab(tab) {
        $('traceToolbar').style.display = tab === 'trace' ? 'flex' : 'none';
        ['saved', 'capture'].forEach(name => $(name + 'Panel').style.display = tab === name ? 'flex' : 'none');
        if (captureTimer) { clearInterval(captureTimer); captureTimer = null; }
        if (tab === 'saved') loadSaved();
        if (tab === 'capture') { loadCapture(); captureTimer = setInterval(loadCapture, 3000); }
        resize();
    }
    async function followHash() {
        const params = new URLSearchParams(location.hash.substring(1));
        await LensInvestigation.followBaseline(params);
        if (params.get('saved')) {
            await openSaved(params.get('saved'));
            if (params.has('baseline') && params.get('saved') === activeSavedId)
                $('investigationWorkspace')?.scrollIntoView({block:'start'});
        }
        else if (params.get('request')) { window.switchTab('trace'); await selectTrace(params.get('request')); }
        else if (params.get('record')) await showDetail(params.get('record'));
    }
    function setHash(key, value) {
        const hash = '#' + new URLSearchParams({[key]: value});
        if (location.hash !== hash) history.replaceState(null, '', hash);
    }
    function showOverview() {
        ++selectionSerial;
        activeTrace = activeSavedId = null;
        LensInvestigation.clearSelection();
        const params = new URLSearchParams(location.hash.slice(1));
        ['request','saved','record'].forEach(key => params.delete(key));
        history.replaceState(null, '', location.pathname + location.search + (params.size ? '#' + params : ''));
        $('traceDetail').scrollTop = 0;
        $('requestLocateStatus').textContent = '';
        renderTraces();
        renderOverview();
    }
    function isPaused() { return pausedAt !== null; }

    function resetTime() {
        const from = $('traceFrom'), to = $('traceTo');
        from.value = '';
        if (isPaused()) {
            const local = new Date(pausedAt - new Date(pausedAt).getTimezoneOffset() * 60000);
            from.max = to.max = to.value = local.toISOString().slice(0, -1);
        } else {
            from.max = to.max = to.value = '';
        }
    }

    function timeRange() {
        if (!isPaused()) return {};
        const from = $('traceFrom'), to = $('traceTo');
        if (from.validity.badInput || to.validity.badInput) throw new Error('请填写完整时间。');
        if (!to.value || to.validity.rangeOverflow) to.value = to.max;
        const end = Math.min(pausedAt, new Date(to.value).getTime());
        const start = from.value ? new Date(from.value).getTime() : null;
        if (!Number.isFinite(end) || (start !== null && (!Number.isFinite(start) || start > end))) {
            throw new Error('开始时间不能晚于截止时间。');
        }
        return start === null ? {to:end} : {from:start, to:end};
    }

    function togglePause() {
        // Ignore in-flight list and detail responses from the previous refresh mode.
        ++requestSerial;
        ++refreshEpoch;
        pausedAt = isPaused() ? null : Date.now();
        const paused = isPaused(), button = $('tracePause');
        button.textContent = paused ? '恢复刷新' : '暂停刷新';
        button.title = paused ? '清除时间限制并立即刷新' : '暂停自动刷新并按时间查询，后台继续采集';
        button.setAttribute('aria-pressed', String(paused));
        $('traceTime').hidden = !paused;
        $('traceFrom').disabled = $('traceTo').disabled = !paused;
        resetTime();
        $('requestLocateStatus').textContent = '';
        if (!paused) {
            offset = 0;
            loadTraces();
            refreshStats();
            if (activeTrace?.evidenceFinalized === false && !activeSavedId) {
                pollEvidence(activeTrace.storyInstanceId || activeTrace.traceId, selectionSerial, 0);
            }
        }
    }
    function scopeChanged() {
        ++requestSerial;
        familyId = null;
        acceptanceReport = null;
        LensInvestigation.resetFilters();
        traces = []; total=0;
        showOverview();
        refreshClientViews();
        LensInvestigation.scopeChanged();
    }
    function openEntry(entry) {
        LensInvestigation.resetFilters();
        $('catalogEntryId').value=entry.entryId;
        $('catalogActive').hidden=false;
        $('catalogActive').textContent=entry.title+' ×';
        $('catalogActive').title='点击移除入口筛选';
        showOverview();
        window.switchTab('trace');
    }
    function showRelated(correlation) {
        LensInvestigation.resetFilters();
        $('traceCorrelation').value = correlation;
        if ($('advancedFilters').hidden) $('showFilters').click();
        showOverview(); offset = 0;
        return loadTraces();
    }
    function sameEndpoint() {
        if (!activeTrace) return;
        const trace = activeTrace;
        LensInvestigation.resetFilters();

        $('traceTrigger').value = trace.triggerType || 'HTTP';
        endpoint = $('traceEndpoint').value = trace.routeTemplate || (trace.requestUrl || '').split('?')[0];
        $('traceMethod').value = trace.requestMethod || '';
        showOverview();
        loadTraces();
    }
    async function loadTraces(automatic = false) {
        if (automatic && isPaused()) return;
        if (currentTab !== 'trace') return;
        const quick = $('traceFinding').value;
        document.querySelectorAll('[data-quick]').forEach(button =>
            button.setAttribute('aria-pressed', String(button.dataset.quick === quick)));
        const count = [...$('advancedFilters').querySelectorAll('input:not(#requestLocator),select')].filter(field =>
            field.value && (field.id !== 'traceFinding' || ![...document.querySelectorAll('[data-quick]')].some(b => b.dataset.quick === quick))).length;
        $('showFilters').textContent = '更多筛选' + (count ? ' (' + count + ')' : '');
        const serial = ++requestSerial;
        const query = ClientScope.query({offset: String(offset), limit: '50'});
        const fields = {caseStoryType:'storyTypeId',catalogEntryId:'entryId', catalogPathId:'pathId', traceTrigger: 'triggerType', traceCorrelation: 'distributedTraceId', traceKeyword: 'keyword', traceStatus: 'status',
            traceMinDuration: 'minDurationMs', traceMaxDuration: 'maxDurationMs', traceMethod: 'method',
            traceFinding: 'finding', traceCompleteness: 'completeness'};
        Object.entries(fields).forEach(([id, field]) => { if ($(id).value !== '') query.set(field, $(id).value); });
        if (endpoint) query.set('endpoint',endpoint);
        if (catalogBuild && !query.has('buildId')) query.set('buildId',catalogBuild);
        try {
            for (const [key,value] of Object.entries(timeRange())) query.set(key,value);
            const data = await api('/traces/search?' + query);
            if (serial !== requestSerial) return;
            ClientScope.update('apps',(data.applications || []).map(appName=>({appName})));
            traces = data.traces || []; total = data.total || 0;
            renderTraces(); $('tabTraceBadge').textContent = total;
            $('tracePage').textContent = (total ? offset + 1 : 0) + '–' + Math.min(offset + traces.length, total) + ' / ' + total;
            $('tracePrev').disabled = offset === 0; $('traceNext').disabled = !data.hasMore;
            if (!activeTrace && !location.hash.match(/(?:#|&)(request|saved)=/)) renderOverview();
        } catch (error) { if (serial === requestSerial) message('tracePage', error); }
    }
    // Keep the privileged SQL projection local to these record objects, outside exported JSON.
    const timelineSql = new WeakMap();
    async function loadTimeline(id) {
        const data = await api('/v2/story-instances/' + encodeURIComponent(id), {
            cache: 'no-store', headers: {'X-Lens-Case-Sql': 'true'}
        });
        const statements = data.caseSql || {};
        for (const row of data.instance.records || []) {
            if (Object.prototype.hasOwnProperty.call(statements, row.id)) {
                timelineSql.set(row, statements[row.id]);
            }
        }
        return data;
    }

    async function selectTrace(id) {
        const serial = ++selectionSerial;
        try {
            const data = await loadTimeline(id);
            if (serial !== selectionSerial) return;
            if (!ClientScope.matches(data.instance)) throw new Error('该执行不在当前客户端范围内');
            activeTrace = data.instance; activeSavedId = null;
            $('traceDetail').scrollTop = 0;
            renderTraceDetail(activeTrace); renderFindings(data.compiledStory); setHash('request', id);
            LensInvestigation.onSelection(activeTrace, activeSavedId);
            if (!isPaused() && activeTrace.evidenceFinalized === false) {
                const epoch = refreshEpoch;
                setTimeout(() => pollEvidence(id, serial, 0, epoch), 700);
            }
            document.querySelectorAll('.trace-item').forEach(item => item.classList.toggle('selected', item.dataset.tid === id));
        } catch (error) { if (serial === selectionSerial) $('traceDetail').textContent = error.message + '。已淘汰的请求可以从保存的证据中打开。'; }
    }
    async function pollEvidence(id, serial, attempts, epoch = refreshEpoch) {
        const stale = () => isPaused() || epoch !== refreshEpoch || serial !== selectionSerial || currentTab !== 'trace';
        if (stale()) return;
        try {
            const data = await loadTimeline(id);
            if (stale()) return;
            if (data.instance.evidenceFinalized) {
                const title = $('savedTitle') ? $('savedTitle').value : '';
                activeTrace = data.instance; renderTraceDetail(activeTrace); renderFindings(data.compiledStory);
                $('savedTitle').value = title;
                LensInvestigation.onSelection(activeTrace, activeSavedId);
            } else if (attempts < 30) setTimeout(() => pollEvidence(id, serial, attempts + 1, epoch), 1000);
            else {
                $('evidenceStatus').textContent = '证据仍未最终归档，将每 5 秒继续检查。可重新打开执行，或检查采集与异步超时配置。';
                setTimeout(() => pollEvidence(id, serial, attempts + 1, epoch), 5000);
            }
        } catch (error) { if (!stale()) message('evidenceStatus', error); }
    }
    function decorateTrace(trace) {
        const id = trace.storyInstanceId || trace.traceId;
        const block = document.createElement('div'); block.className = 'detail-section'; block.id = 'saveEvidence';
        block.innerHTML = '<div class="toolbar" style="height:auto;flex-wrap:wrap;padding:8px 0">' +
            '<input id="savedTitle" placeholder="证据标题（可选）" style="width:200px">' +
            (!activeSavedId ? '<button class="filter-chip" data-save-story' + (trace.evidenceFinalized === false ? ' disabled title="后台事件尚未收齐，稍后重新打开执行再保存"' : '') + '>保存此执行</button>' : exportLinks(activeSavedId)) +
            '<a href="#' + esc(new URLSearchParams({[activeSavedId ? 'saved' : 'request']: activeSavedId || id}).toString()) + '">当前证据链接</a>' +
            '<label>IDE <select id="ideChoice"><option value="idea">IDEA</option><option value="vscode">VS Code</option></select></label></div>' +
            '<div id="evidenceStatus">' + esc(trace.completeness || 'OPEN') + ' · 丢失事件 ' + safeNumber(trace.droppedEventCount, 0) +
            ' · Build ' + esc(trace.buildId || '-') + (trace.evidenceFinalized === false ? ' · 后台事件尚未收齐' : '') + '</div><div id="traceFindings"></div>' +
            exceptionHtml(trace.requestExceptionDetails, trace.requestExceptionTruncated, '请求异常链');
        if (!activeSavedId) {
            const actions=document.createElement('div');
            actions.className='case-actions';
            actions.innerHTML=caseActions(id);
            $('traceDetail').querySelector('.request-summary').append(actions);
        }
        $('traceDetail').append(block);
        $('diagnosis').append($('traceFindings'));
        $('ideChoice').value = localStorage.getItem('lens.ide') || 'idea';
        $('ideChoice').addEventListener('change', () => localStorage.setItem('lens.ide', $('ideChoice').value));
    }
    function renderFindings(observation) {
        const findings = observation && observation.findings || [];
        const target = $('traceFindings'); if (!target) return;
        target.innerHTML = LensInvestigation.actionableFindings(findings) + (findings.length ? '<details style="margin-top:12px"><summary>全部诊断与原始证据（' + findings.length + '）</summary>' + findings.map(f =>
            '<div class="story-type-card"><b>' + esc(f.kind || f.findingKind || '-') + '</b> ' + esc(f.summary || f.message || '') +
            '<p>' + esc(f.explanation || '') + '</p><p>重复 ' + safeNumber(f.occurrenceCount, 1) + ' 次 · 耗时 ' +
            safeNumber(f.totalDurationMs, 0) + 'ms · 采集耗时占比 ' + Math.round((f.durationContributionRatio || 0) * 100) + '% · 事务 ' + esc((f.transactionIds || []).join(', ') || '-') + '</p>' +
            '<p style="color:var(--fg2)">占比采用采集事件耗时之和，重叠 IO 未去重。' + (f.evidenceTruncated ? ' · 证据已截断' : '') + '</p>' +
            '<div>' + (f.evidence || []).map(e => '<a href="#" data-evidence-event="' + esc(e.eventId) + '">' + esc(e.eventId) + '</a>' +
                (e.caller ? ' ' + esc(e.caller.className) + '.' + esc(e.caller.methodName) : '')).join(' · ') + '</div>' +
            (f.transactionScopes || []).map(t => '<div>事务 ' + esc(t.transactionId) + ' · ' + esc(t.outcome || '') + ' · ' + safeNumber(t.startedAt, 0) + ' → ' + safeNumber(t.endedAt, 0) + '</div>').join('') +
            (f.sourceAnchors && f.sourceAnchors.anchors || []).map(anchor => '<div>' + sourceLink(anchor) + '</div>').join('') + '</div>').join('') + '</details>'
            : '<p style="margin-top:8px;color:var(--fg2)">当前证据未触发诊断。业务结果请继续通过已有测试断言检查。</p>');
    }
    async function saveCurrent() {
        if (!activeTrace) return;
        const trace = activeTrace, serial = selectionSerial;
        try {
            if (activeSavedId) return (await api('/saved-stories/' + encodeURIComponent(activeSavedId))).saved;
            const saved = await api('/saved-stories', post({storyInstanceId: trace.storyInstanceId || trace.traceId,
                title: $('savedTitle').value}));
            if (serial !== selectionSerial || trace !== activeTrace || currentTab !== 'trace') return;
            activeSavedId = saved.savedId;
            $('evidenceStatus').innerHTML = '证据已保存。 ' + exportLinks(saved.savedId);
            setHash('saved', saved.savedId);
            LensInvestigation.onSaved(saved);
            return saved;
        } catch (error) { if (serial === selectionSerial && trace === activeTrace) message('evidenceStatus', error); }
    }
    function exportLinks(id) {
        const base = API_BASE + '/api/saved-stories/' + encodeURIComponent(id) + '/export?format=';
        return '<a href="' + esc(base + 'json') + '" download>导出 JSON</a> · <a href="' + esc(base + 'html') + '" download>导出 HTML</a>';
    }
    function updateCompare() {
        const a = $('beforeRequest').value, b = $('afterRequest').value;
        $('compareSaved').disabled = !a || !b || a === b;
    }
    async function loadSaved() {
        try {
            const generation=ClientScope.generation();
            const data = await api('/saved-stories?'+ClientScope.query());
            if (generation!==ClientScope.generation()) return;
            data.savedStories = (data.savedStories || []).filter(s=>ClientScope.matches(s));
            for (const id of ['beforeRequest','afterRequest']) {
                const select = $(id), previous = select.value;
                select.replaceChildren(new Option('选择已保存的执行',''));
                for (const sample of data.savedStories || []) {
                    const label = [sample.title, entryLabel(sample), entryRoute(sample),
                        new Date(sample.savedAt).toLocaleString('zh-CN')].filter(Boolean).join(' · ');
                    select.add(new Option(label,sample.savedId));
                }
                if ([...select.options].some(o => o.value === previous)) select.value = previous;
            }
            updateCompare();
            $('savedStatus').textContent = (data.savedStories || []).length + ' / ' + data.capacity + ' 份；单份最多 2 MiB，超量淘汰最旧证据';
            $('savedList').innerHTML = (data.savedStories || []).map(saved =>
                '<div class="story-type-card"><h3>' + esc(saved.title) + '</h3><p style="margin:8px 0">' +
                esc(entryLabel(saved)) + ' ' + esc(entryRoute(saved)) + ' ' + esc(statusLabel(saved)) + ' · ' +
                safeNumber(saved.totalCostMs, 0) + 'ms · ' + esc(saved.completeness) + ' · ' + new Date(saved.savedAt).toLocaleString('zh-CN') + '</p>' +
                '<a href="#saved=' + encodeURIComponent(saved.savedId) + '" data-saved-open="' + esc(saved.savedId) + '">重新打开</a> · ' + exportLinks(saved.savedId) +
                ' · <button class="filter-chip" data-saved-delete="' + esc(saved.savedId) + '">删除</button></div>').join('') || '<p style="padding:20px">暂无保存的证据。打开执行后点击“保存此执行”。</p>';
        } catch (error) { message('savedStatus', error); }
    }
    async function openSaved(id) {
        const serial = ++selectionSerial;
        try {
            const data = await api('/saved-stories/' + encodeURIComponent(id));
            if (serial !== selectionSerial) return;
            if (!ClientScope.matches(data.instance)) throw new Error('该证据不在当前客户端范围内');
            window.switchTab('trace'); activeTrace = data.instance; activeSavedId = id;
            renderTraceDetail(activeTrace); renderFindings(data.compiledStory); setHash('saved', id);
            LensInvestigation.onSelection(activeTrace, activeSavedId);
        } catch (error) { if (serial === selectionSerial) $('traceDetail').textContent = error.message; }
    }
    async function importSaved(e) {
        const file = e.target.files[0]; if (!file) return;
        try {
            if (file.size > 2 * 1024 * 1024) throw new Error('单份证据不能超过 2 MiB');
            const saved = await api('/saved-stories/import', {method: 'POST', headers: {'Content-Type': 'application/json'}, body: await file.text()});
            await loadSaved(); await openSaved(saved.savedId);
        } catch (error) { message('savedStatus', error); }
        e.target.value = '';
    }
    async function loadCapture() {
        try {
            const state = await api('/capture');
            $('captureStatus').textContent = 'Admin 全局 · '+(state.enabled ? '接收中' : '已停止') + ' · 已索引事件 ' + state.acceptedCount;
            $('captureMetrics').textContent = JSON.stringify(state, null, 2) + '\n指标仅反映 Admin 接收器，不代表业务端采集开销或配置。';
        } catch (error) { message('captureStatus', error); }
    }
    async function accept() {
        try {
            const request = {beforeBuildId: $('storyBeforeBuild').value, afterBuildId: $('storyAfterBuild').value,
                scenario: $('acceptScenario').value || null, inputLabel: $('acceptInput').value || null,
                environment: $('acceptEnvironment').value || null, minSamples: Number($('acceptSamples').value),
                maxAverageDurationIncreaseRatio: Number($('acceptDuration').value), maxP95DurationIncreaseRatio: Number($('acceptDuration').value),
                maxSqlCountIncrease: Number($('acceptSql').value), maxHttpCountIncrease: Number($('acceptHttp').value),
                maxErrorRateIncrease: Number($('acceptError').value), durationToleranceMs: Number($('acceptTolerance').value),
                failOnUnobserved: $('acceptUnobserved').checked, allowUnlabeled: $('acceptUnlabeled').checked};
            if (familyId) request.familyId = familyId;
            acceptanceReport = await api('/v2/story-acceptance', post(request));
            $('acceptExport').disabled = false;
            $('acceptanceReport').innerHTML = '<h3 style="margin:10px 0">' + esc(acceptanceReport.status) + '</h3>' +
                (acceptanceReport.notes || []).map(note => '<p>' + esc(note) + '</p>').join('') +
                (acceptanceReport.results || []).map(r => '<div class="story-token">' + esc(r.status) + ' · ' + esc(r.rule) +
                    ' · ' + formatMetric(r.beforeValue) + ' → ' + formatMetric(r.afterValue) +
                    ' · 样本 ' + safeNumber(r.beforeSamples, 0) + '/' + safeNumber(r.afterSamples, 0) + '<p>' + esc(r.reason || '') + '</p></div>').join('');
            $('acceptanceReport').closest('details').open = true;
        } catch (error) { message('acceptanceReport', error); $('acceptanceReport').closest('details').open = true; }
    }
    async function routes() {
        try {
            const query = new URLSearchParams({format: 'json'});
            if (familyId) query.set('familyId', familyId);
            if ($('storyAfterBuild').value) query.set('buildId', $('storyAfterBuild').value);
            const report = await api('/v2/business-routes?' + query);
            const panel = $('storyDiffPanel'); panel.classList.add('open');
            panel.innerHTML = '<h3>已观察业务路线</h3><button id="routesDownload" class="filter-chip">导出 Markdown</button><div id="routesPreview"></div>';
            $('routesPreview').innerHTML = '<p style="margin-top:8px;color:var(--fg2)">仅包含已执行的路线，未观察分支需要补充测试。</p>' +
                (report.families || []).map(family => '<div style="margin-top:12px"><b>' + esc(family.method || '') + ' ' + esc(family.endpoint || '') + '</b> · ' + esc(family.entryPoint || '') +
                    (family.routes || []).map(route => '<p style="margin-top:6px">' + esc(route.outcome || '') + ' · ' + safeNumber(route.observationCount, 0) + ' 次观察</p>' +
                        '<table class="route-table"><thead><tr><th>步骤</th><th>表 / 服务</th><th>源码</th></tr></thead><tbody>' + (route.steps || []).map(step => '<tr><td>' +
                            esc(step.kind || '') + ' ' + esc(step.operation || '') + '</td><td>' + esc((step.tables || []).join(', ') || step.target || '') + '</td><td>' +
                            (step.sourceAnchors && step.sourceAnchors.anchors || []).map(a => sourceLink(a)).join('<br>') + '</td></tr>').join('') + '</tbody></table>').join('') + '</div>').join('');
            $('routesDownload').addEventListener('click', () => { query.set('format', 'markdown'); window.location.href = API_BASE + '/api/v2/business-routes?' + query; });
        } catch (error) { $('storyDiffPanel').classList.add('open'); message('storyDiffPanel', error); }
    }
    function exceptionHtml(details, truncated, title) {
        if (!(details || []).length) return '';
        return '<div class="detail-section"><h4>' + esc(title) + (truncated ? '（已截断）' : '') + '</h4>' + details.map(d =>
            '<details open><summary>' + esc(d.relation || 'ROOT') + ' · ' + esc(d.type) + ': ' + esc(d.message || '') +
            (d.truncated ? '（已截断）' : '') + '</summary><ul class="stack-list">' + (d.stack || []).filter(Boolean).map(frame =>
                '<li>' + esc(frame.className || '') + '.' + esc(frame.methodName || '') + ' (' +
                sourceLink(frame, frame.fileName || frame.filePath || 'unknown') + ')</li>').join('') + '</ul></details>').join('') + '</div>';
    }
    function eventDetails(record) {
        const http = record.httpDetails;
        let html = '';
        if (http) html += '<div class="detail-section"><h4>HTTP 专用详情</h4><div class="kv">' +
            '<div class="k">方法 / 状态</div><div class="v">' + esc(http.method || '-') + ' / ' + safeNumber(http.statusCode, 0) + '</div>' +
            '<div class="k">URL</div><div class="v">' + esc(http.url || '-') + '</div>' +
            '<div class="k">请求 / 响应大小</div><div class="v">' + (http.requestBodyBytes >= 0 ? http.requestBodyBytes + ' B' : '未知') + ' / ' +
            (http.responseBodyBytes >= 0 ? http.responseBodyBytes + ' B' : '未知') + '（声明或已知长度）</div>' +
            '<div class="k">耗时范围</div><div class="v">取得响应头，不包括正文消费</div></div>' +
            '<pre class="sql-full">' + esc(JSON.stringify({request: http.requestHeaders, response: http.responseHeaders}, null, 2)) + '</pre></div>';
        html += exceptionHtml(record.exceptionDetails, record.exceptionTruncated, 'IO 异常链');
        const anchors = record.sourceAnchors && record.sourceAnchors.anchors || [];
        if (anchors.length) html += '<div class="detail-section"><h4>源码锚点</h4>' + anchors.map(anchor => '<div>' + esc(anchor.role || '') + ' · ' + sourceLink(anchor) +
            ' · 可信度 ' + Math.round((anchor.confidence || 0) * 100) + '%</div>').join('') + '</div>';
        return html;
    }
    function sourceLink(anchor, label) {
        const owner = label || (anchor.className ? anchor.className + (anchor.methodName ? '.' + anchor.methodName : '') : anchor.repoRelativePath || anchor.fileName || '-');
        const line = safeNumber(anchor.lineNumber, 0), path = anchor.filePath || anchor.resolvedPath || '';
        const text = esc(owner) + (line > 0 ? ':' + line : '');
        return path && line > 0 && /^(?:[a-z]:[\\/]|\/)/i.test(path)
            ? '<a href="#" class="ide-link" data-file="' + esc(path) + '" data-line="' + line + '">' + text + '</a>' : text;
    }
    function openIde(file, line) {
        if (!file || !/^(?:[a-z]:[\\/]|\/)/i.test(file) || line < 1) return;
        const target = localStorage.getItem('lens.ide') || 'idea';
        window.location.href = target === 'vscode'
            ? 'vscode://file/' + encodeURI(file.replace(/\\/g, '/')).replace(/#/g, '%23').replace(/\?/g, '%3F') + ':' + line
            : 'jetbrains://idea/navigate/reference?path=' + encodeURIComponent(file) + '&line=' + line;
    }
    return {bind, start, switchTab, renderEntryInfo, caseActions, openEntry, scopeChanged, resetLocal:()=>{ endpoint=catalogBuild=''; }, showRelated, isPaused, refreshEpoch:()=>refreshEpoch, resetTime, timeRange, loadTraces, selectTrace, decorateTrace, eventDetails, sourceLink, openIde, resize,
        statementFor: record => timelineSql.get(record),
        saveCurrent, resetPagination: () => { offset = 0; }, getSelection: () => ({trace: activeTrace, savedId: activeSavedId}),
        selectFamily: id => { familyId = id; }, findRecord: id => activeTrace && (activeTrace.records || []).find(record => record.id === id)};
})();
