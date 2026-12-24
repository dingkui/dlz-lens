/* Real browser UI regression with a local API fixture; no application database is touched. */
const {chromium} = require('playwright');
const http = require('http');
const fs = require('fs');
const path = require('path');
const assert = require('assert');
const consoleRoot = path.resolve(__dirname, '../../../dlz-lens-admin/src/main/resources/static/console');
const baselineKey = 'lens.investigation.baselineSavedId';
const beforeSavedId = '12345678-1234-1234-1234-123456789001';
const afterSavedId = '12345678-1234-1234-1234-123456789002';
const xss = '<img src=x onerror="window.INVESTIGATION_XSS=1">';
const caller = {className:'example.ProductService', methodName:'investigation', fileName:'ProductService.java',
    filePath:'D:/source/ProductService.java', lineNumber:42};
const epoch = Date.now() - 120000;
function makeTrace(id, sqlCount, overrides = {}) {
    const records = Array.from({length:sqlCount}, (_, index) => ({id:id + '-sql-' + index, type:'SQL', operationType:'SELECT',
        sql:sqlCount === 1 ? 'SELECT id, name, stock FROM demo_product WHERE id IN (?, ?)' : 'SELECT id, name, stock FROM demo_product WHERE id = ?',
        timestamp:epoch + 1000 + index, costMs:3, success:true, error:false, affectedRows:1, parameters:[], tags:[], caller,
        storyInstanceId:id, sourceAnchors:{anchors:[{...caller, role:'BUSINESS_CALLER', confidence:1}]}}));
    return {traceId:id, storyInstanceId:id, distributedTraceId:'distributed-shared', requestMethod:'GET',
        requestUrl:'/api/products/investigation', routeTemplate:'/api/products/investigation', startTime:epoch,
        endTime:epoch + 100, totalCostMs:100, httpStatus:200, sqlCount, completed:true, evidenceFinalized:true,
        hasNPlusOne:sqlCount === 6, appName:'Fixture', buildId:'fixture:v1:test', completeness:'COMPLETE',
        droppedEventCount:0, records, ...overrides};
}
const before = makeTrace('request-before', 6);
const after = makeTrace('request-after', 1, {startTime:epoch + 10000});
const unrelated = makeTrace('request-unrelated', 1, {routeTemplate:'/api/unrelated', requestUrl:'/api/unrelated', startTime:epoch + 20000});
const incomplete = makeTrace('request-incomplete', 1, {completeness:'PARTIAL', droppedEventCount:1, startTime:epoch + 30000});
const instances = new Map([before, after, unrelated, incomplete].map(trace => [trace.storyInstanceId, trace]));
const saved = new Map();
const fixture = {traces:[], holdComparisons:false, pendingComparisons:[], comparisons:[], saves:[], searches:[], reports:[],
    holdSavedReads:new Set(), pendingSavedReads:[], holdInstanceReads:new Set(), pendingInstanceReads:[], instanceReads:[], failSave:false};
const pageErrors = [], unexpectedRoutes = [];
function compiled(trace) {
    return {findings:trace.hasNPlusOne ? [{kind:'N_PLUS_ONE', explanation:'Repeated query evidence ' + xss,
        occurrenceCount:6, totalDurationMs:18, evidence:[{eventId:trace.records[0].id, caller}],
        sourceAnchors:{anchors:[caller]}}] : []};
}
function json(res, value, status = 200) {
    res.writeHead(status, {'Content-Type':'application/json'}); res.end(JSON.stringify(value));
}
function snapshot(trace, id, title) {
    return {savedId:id, savedAt:Date.now(), title:title || 'Saved request', instance:trace};
}
function compare(body) {
    const left = saved.get(body.beforeSavedId)?.instance;
    const right = body.afterSavedId ? saved.get(body.afterSavedId)?.instance : instances.get(body.afterStoryInstanceId);
    if (!left || !right) return {status:'NOT_COMPARABLE', canCompare:false, notes:['Missing request evidence'], metrics:[], findings:{}};
    if (right.completeness !== 'COMPLETE') return {status:'INCOMPLETE', canCompare:false,
        notes:['事件丢失，不能形成可靠结论。'], metrics:[], findings:{added:[], resolved:['N_PLUS_ONE'], remaining:[]},
        firstDivergence:{index:0, before:{type:'SQL'}, after:{type:'HTTP'}}};
    if (left.routeTemplate !== right.routeTemplate) return {status:'NOT_COMPARABLE', canCompare:false,
        notes:['接口不同；请选择相同请求场景。'], metrics:[], findings:{added:[], resolved:['N_PLUS_ONE'], remaining:[]},
        firstDivergence:{index:0, before:{type:'SQL'}, after:{type:'HTTP'}}};
    return {status:'OBSERVATION_ONLY', canCompare:true, notes:['这是两次运行的观察；没有业务断言。', xss],
        metrics:[{key:'sqlCount', label:'SQL 次数', before:left.sqlCount, after:right.sqlCount, delta:right.sqlCount - left.sqlCount}],
        findings:{added:[], resolved:left.hasNPlusOne && !right.hasNPlusOne ? ['N_PLUS_ONE'] : [], remaining:[]},
        firstDivergence:{index:0, before:{type:'SQL', operation:'SELECT', source:{...caller, methodName:'find'}},
            after:{type:'SQL', operation:'SELECT', source:caller}}, before:left, after:right};
}
const server = http.createServer(async (req, res) => {
    const url = new URL(req.url, 'http://localhost');
    const route = url.pathname.replace(/^\/lens/, '');
    let content = ''; for await (const chunk of req) content += chunk;
    if (!route.startsWith('/api/')) {
        const name = route === '/' || route === '/index.html' ? 'index.html' : route.slice(1);
        if (!['index.html','scope.js','console.js','workspace.js','investigation.js','onboarding.js'].includes(name)) { res.writeHead(404); res.end(); return; }
        res.writeHead(200, {'Content-Type':name.endsWith('.js') ? 'text/javascript' : 'text/html'});
        res.end(fs.readFileSync(path.join(consoleRoot, name))); return;
    }
    if (route === '/api/auth-status') return json(res, {authRequired:true, authenticated:true});
    if (route === '/api/catalog/description' && req.method==='POST') {
        fixture.catalogEdit=JSON.parse(content);
        return json(res,{status:'SAVED',revision:2});
    }
    if (['/api/v2/story-families','/api/v2/story-doctor','/api/v2/story-revisions'].includes(route)) return json(res,{});
    if (route === '/api/catalog') {
        const item = {revision:1,entryId:'orders',appName:'Fixture',method:'POST',route:'/orders',title:'保存订单',
            triggerType:'HTTP',sampleCount:2,buildId:'fixture:v1:test',state:'CURRENT',sources:['SOURCE','RUNTIME'],
            knowledge:{description:'核对库存 <img src=x onerror="window.INVESTIGATION_XSS=true">'}};
        if(url.searchParams.get('view')==='entries') return json(res,{total:1,items:[{versions:[item],entryId:item.entryId,sampleCount:2}]});
        return json(res, {total:1,items:url.searchParams.get('view') === 'paths' ?
            [{origin:'OBSERVED',pathId:'observed-1',sampleCount:2}]:[item]});
    }
    if (route === '/api/config') return json(res, {appName:'Fixture', storyEnabled:true});
    if (route === '/api/stats') return json(res, {totalRecords:6, traceCount:fixture.traces.length});
    if (route === '/api/records') return json(res, {records:before.records});
    if (route === '/api/digests') return json(res, {digests:[]});
    if (route === '/api/investigation/setup') return json(res, {checks:[
        {key:'web', label:'请求采集', state:fixture.traces.length ? 'READY' : 'WAITING', detail:'尚未观察到业务请求', action:'调用业务接口后查看最近请求。'},
        {key:'sql', label:'SQL 采集', state:'WAITING', detail:'未观察到不代表未接入', action:'执行使用数据库的业务接口。'},
        {key:'caller', label:'源码位置', state:'WARNING', detail:xss, action:'检查业务包配置。'},
        {key:'storage', label:'数据库存储', state:'READY', detail:'SQLite3', action:'已确认。'}]});
    if (route === '/api/traces/search') {
        fixture.searches.push(new URLSearchParams(url.searchParams));
        let items = fixture.traces;
        if (url.searchParams.has('from')) items = items.filter(trace => trace.startTime >= Number(url.searchParams.get('from')));
        if (url.searchParams.has('to')) items = items.filter(trace => trace.startTime <= Number(url.searchParams.get('to')));
        const correlation = url.searchParams.get('distributedTraceId');
        if (correlation) items = items.filter(trace => trace.distributedTraceId === correlation);
        const keyword = url.searchParams.get('keyword');
        if (keyword) items = items.filter(trace => [trace.storyInstanceId,trace.traceId,trace.distributedTraceId].some(id => id.includes(keyword)));
        const limit = Number(url.searchParams.get('limit') || 50);
        const offset = Number(url.searchParams.get('offset') || 0);
        return json(res, {traces:items.slice(offset,offset+limit), total:items.length, retainedCount:fixture.traces.length, hasMore:items.length>offset+limit});
    }
    if (route.startsWith('/api/v2/story-instances/')) {
        const id = decodeURIComponent(route.slice('/api/v2/story-instances/'.length));
        fixture.instanceReads.push(id);
        const trace = instances.get(id);
        if (trace && fixture.holdInstanceReads.has(id)) {
            fixture.pendingInstanceReads.push(() => json(res, {instance:trace, compiledStory:compiled(trace), baselineEligible:true})); return;
        }
        return trace ? json(res, {instance:trace, compiledStory:compiled(trace), baselineEligible:trace.completeness === 'COMPLETE'}) : json(res, {error:'No such instance'}, 404);
    }
    if (route === '/api/saved-stories' && req.method === 'POST') {
        const body = JSON.parse(content); fixture.saves.push(body);
        if (fixture.failSave) return json(res, {error:'Fixture storage unavailable'}, 503);
        const trace = instances.get(body.storyInstanceId);
        if (!trace) return json(res, {error:'No such instance'}, 404);
        const id = trace.storyInstanceId === before.storyInstanceId ? beforeSavedId : afterSavedId;
        const item = snapshot(trace, id, body.title); saved.set(id, item); return json(res, item, 201);
    }
    if (route === '/api/saved-stories') return json(res, {savedStories:[...saved.values()].map(item => ({...item.instance, ...item})), capacity:100});
    if (route.startsWith('/api/saved-stories/')) {
        const id = route.slice('/api/saved-stories/'.length).split('/')[0];
        const item = saved.get(id);
        if (item && fixture.holdSavedReads.has(id)) {
            fixture.pendingSavedReads.push(() => json(res, {saved:item, instance:item.instance, compiledStory:compiled(item.instance)})); return;
        }
        return item ? json(res, {saved:item, instance:item.instance, compiledStory:compiled(item.instance)}) : json(res, {error:'No saved evidence'}, 404);
    }
    if (route === '/api/investigation/compare') {
        const body = JSON.parse(content); fixture.comparisons.push(body);
        const result = compare(body);
        if (fixture.holdComparisons) { fixture.pendingComparisons.push(() => json(res, result)); return; }
        return json(res, result);
    }
    if (route === '/api/investigation/report') {
        fixture.reports.push(new URLSearchParams(url.searchParams));
        res.writeHead(200, {'Content-Type':'text/markdown;charset=UTF-8'});
        res.end('# Lens 排障材料\n\n修改前保存 ID：' + url.searchParams.get('savedId') +
            '\n\n修改后保存 ID：' + url.searchParams.get('afterSavedId') +
            '\n\nSQL 次数：6 → 1\n\nOBSERVATION_ONLY：没有业务断言，未确认性能验收。\n'); return;
    }
    unexpectedRoutes.push(route); return json(res, {error:'Unknown fixture route ' + route}, 404);
});
async function until(predicate, label) {
    const deadline = Date.now() + 5000;
    while (!predicate()) {
        if (Date.now() > deadline) throw new Error('Timed out: ' + label);
        await new Promise(resolve => setTimeout(resolve, 20));
    }
}
async function locate(page, value) {
    if (!await page.locator('#advancedFilters').isVisible()) await page.locator('#showFilters').click();
    await page.locator('#requestLocator').fill(value);
    await page.locator('#requestLocate').click();
}
async function selected(page, id) {
    await page.waitForFunction(value => new URLSearchParams(location.hash.slice(1)).get('request') === value, id);
    await page.locator('#investigationWorkspace').waitFor();
}
async function paints(page) {
    await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))));
}
(async () => {
    await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
    const base = 'http://127.0.0.1:' + server.address().port;
    let browser;
    try {
        browser = await chromium.launch({executablePath:process.env.LENS_BROWSER_EXECUTABLE,headless:true, channel:process.env.LENS_BROWSER_CHANNEL || undefined});
        const page = await browser.newPage({viewport:{width:1600, height:1100}, acceptDownloads:true});
        page.on('pageerror', error => pageErrors.push(error.message));
        await page.goto(base + '/lens/');
        assert(!await page.locator('#requestLocator').isVisible());
        assert.strictEqual(await page.locator('#investigationBar,#requestLatest').count(),0);
        await page.locator('#toolsMenu summary').click();
        await page.locator('[data-dialog="mcpDetails"]').click();
        assert(await page.locator('#mcpDetails:modal').isVisible());
        assert(!await page.locator('#toolsMenu[open]').count());
        assert.strictEqual(await page.locator('#mcpUrl').inputValue(), base + '/lens');
        await page.locator('#mcpGenerate').click();
        let config = JSON.parse(await page.locator('#mcpConfig').inputValue());
        assert.strictEqual(config.url, base + '/lens/mcp');
        assert.strictEqual(config.transport, 'streamable-http');
        assert((await page.locator('#mcpStatus').innerText()).includes('尚未验证'));
        await page.locator('#mcpClient').selectOption('opencode-v2');
        assert.strictEqual(await page.locator('#mcpConfig').inputValue(), '');
        await page.locator('#mcpGenerate').click();
        config = JSON.parse(await page.locator('#mcpConfig').inputValue());
        assert.strictEqual(config.mcp.servers['dlz-lens'].type, 'remote');
        assert.strictEqual(config.mcp.servers['dlz-lens'].headers.Authorization, 'Bearer {env:DLZ_LENS_MCP_READ_TOKEN}');
        await page.locator('#mcpUrl').fill('https://user:secret@example.com/lens');
        await page.locator('#mcpGenerate').click();
        assert.strictEqual(await page.locator('#mcpConfig').inputValue(), '');
        assert(!(await page.locator('#mcpStatus').innerText()).includes('secret'));
        await page.keyboard.press('Escape');
        await page.locator('#mcpDetails').waitFor({state:'hidden'});
        assert.strictEqual(await page.locator('[data-tab="trace"]').getAttribute('class'), 'tab active');
        assert(await page.locator('#tracePanel').isVisible());
        assert((await page.locator('#traceList').innerText()).includes('当前筛选范围内暂无执行'));
        await page.locator('#toolsMenu summary').click();
        await page.locator('[data-dialog="setupDetails"]').click();
        await page.locator('#setupSummary').getByText(/项已确认/).waitFor();
        assert((await page.locator('#setupChecks').innerText()).includes('未观察到不代表未接入'));
        assert.strictEqual(await page.evaluate(() => window.INVESTIGATION_XSS), undefined);

        await page.locator('#setupDetails [data-close]').click();
        fixture.traces = [after, before];
        await page.locator('[data-tab="story"]').click();
        await page.locator('#familySearch').fill('保存订单');
        await page.locator('.story-family-item').first().click();
        const pathButton = page.getByRole('button',{name:/实测路径 observed/});
        await pathButton.waitFor();
        await page.getByRole('button',{name:'编辑并锁定说明'}).click();
        await page.getByLabel('业务名称',{exact:true}).fill('确认订单');
        await page.getByLabel('业务用途、关键步骤和常见错误').fill('已人工核实的说明');
        const refreshed = page.waitForResponse(response=>new URL(response.url()).searchParams.get('view')==='entries');
        await page.getByRole('button',{name:'保存并保护人工说明'}).click();
        await refreshed;
        await page.getByLabel('业务名称',{exact:true}).waitFor({state:'hidden'});
        await pathButton.waitFor();
        assert.strictEqual(fixture.catalogEdit.description,'已人工核实的说明');
        assert.strictEqual(fixture.catalogEdit.expectedRevision,1);
        assert.strictEqual(await page.locator('.entry-info img').count(),0);
        const scoped = page.waitForResponse(response => {
            const q = new URL(response.url()).searchParams;
            return q.get('entryId')==='orders' && q.get('pathId')==='observed-1' && q.get('buildId')==='fixture:v1:test';
        });
        await pathButton.click();
        await scoped;
        await page.locator('#catalogActive').click();
        await page.locator('#traceSearchButton').click();
        await page.locator('[data-tid="request-before"] .trace-time').waitFor();
        assert(!(await page.locator('[data-tid="request-before"] .trace-time').innerText()).includes('时间未知'));
        await page.locator('.overview-row').first().waitFor();
        await page.locator('[data-quick="BUSINESS_FAILURE"]').click();
        await until(() => fixture.searches.some(query => query.get('finding') === 'BUSINESS_FAILURE'), 'business failure filter');
        await page.locator('[data-quick=""]').click();
        await page.locator('#showFilters').click();
        assert.strictEqual(await page.locator('#traceObserveNow').count(),0);
        const from=page.locator('#traceFrom'), to=page.locator('#traceTo');
        assert(!await from.isVisible() && !await to.isVisible());
        assert(await from.isDisabled() && await to.isDisabled());
        const runSearch=async selector=>{
            const [response]=await Promise.all([
                page.waitForResponse(r=>r.url().includes('/traces/search?')),
                page.locator(selector).click()
            ]);
            return new URL(response.url()).searchParams;
        };
        // A response started before the pause must not replace the visible rows.
        let pendingRefresh;
        await page.route('**/api/traces/search?**', route=>{pendingRefresh=route;},{times:1});
        await page.evaluate(()=>{window.testRefresh=LensWorkspace.loadTraces(true);});
        await until(()=>pendingRefresh,'pending automatic refresh');
        await page.locator('#tracePause').click();
        await pendingRefresh.fulfill({json:{traces:[makeTrace('late-response',1)],total:1,hasMore:false}});
        await page.evaluate(()=>window.testRefresh);
        assert.strictEqual(await page.locator('[data-tid="late-response"]').count(),0);
        assert(await from.isVisible() && await to.isVisible());
        const cutoff=await to.evaluate(el=>new Date(el.value).getTime());
        assert(Math.abs(Date.now()-cutoff)<5000);
        const observed = makeTrace('request-observed', 1, {startTime:cutoff+1});
        instances.set(observed.storyInstanceId, observed);
        const boundary=makeTrace('request-boundary',1,{startTime:cutoff});
        fixture.traces = [observed, boundary, after, before];
        assert.strictEqual((await runSearch('#traceSearchButton')).get('to'),String(cutoff));
        await page.locator('[data-tid="request-boundary"]').waitFor();
        if (process.env.LENS_SCREENSHOT_DIR) {
            fs.mkdirSync(process.env.LENS_SCREENSHOT_DIR, {recursive:true});
            await page.screenshot({path:path.join(process.env.LENS_SCREENSHOT_DIR, 'paused.png'),clip:{x:0,y:0,width:1600,height:400}});
        }
        assert.strictEqual(await page.locator('[data-tid="request-observed"]').count(),0);
        const stoppedAt=fixture.searches.length;
        await page.evaluate(()=>LensWorkspace.loadTraces(true));
        assert.strictEqual(fixture.searches.length,stoppedAt);
        await locate(page, observed.storyInstanceId);
        await page.locator('#requestLocateStatus').getByText(/不在暂停的时间范围/).waitFor();
        await to.fill('');
        assert.strictEqual((await runSearch('#traceSearchButton')).get('to'),String(cutoff));
        await to.fill('2099-01-01T10:00');
        assert.strictEqual((await runSearch('#traceSearchButton')).get('to'),String(cutoff));
        fixture.traces=[observed,...Array.from({length:51},(_,i)=>makeTrace('older-'+i,1))];
        await runSearch('#traceSearchButton');
        const next=await runSearch('#traceNext');
        assert.strictEqual(next.get('offset'),'50');
        assert.strictEqual(next.get('to'),String(cutoff));
        await page.locator('[data-tid="older-50"]').waitFor();

        await from.fill('2020-10-09T09:00');
        await to.fill('2020-10-09T10:00');
        const range=await runSearch('#traceSearchButton');
        assert(Number(range.get('from')) < Number(range.get('to')));
        assert(Number(range.get('to')) < cutoff);
        fixture.traces=[observed, after, before];
        const reset=await runSearch('#traceReset');
        assert.strictEqual(reset.get('to'),String(cutoff));
        assert(!reset.has('from'));
        await locate(page, 'distributed-shared');
        await page.locator('#requestLocateStatus').getByText(/对应多次执行/).waitFor();
        assert(!page.url().includes('#request='), 'Ambiguous distributed ID must not choose an arbitrary instance');
        assert(fixture.searches.filter(q=>q.has('distributedTraceId')).every(q=>q.get('to')===String(cutoff)));
        await from.fill('2020-10-09T09:00');
        const live=await runSearch('#tracePause');
        assert(!live.has('from') && !live.has('to'));
        assert(!await from.isVisible() && !await to.isVisible());
        assert(await from.isDisabled() && await to.isDisabled());
        assert.strictEqual(await from.inputValue(),'');
        assert.strictEqual(await to.inputValue(),'');
        await page.locator('[data-tid="request-observed"]').waitFor();
        await page.locator('#traceReset').click(); fixture.traces = [after, before];

        await locate(page, 'X-DLZ-Story-Id: request-before'); await selected(page, before.storyInstanceId);
        await page.locator('#showFilters').click();
        if (process.env.LENS_SCREENSHOT_DIR) {
            fs.mkdirSync(process.env.LENS_SCREENSHOT_DIR, {recursive:true});
            await page.screenshot({path:path.join(process.env.LENS_SCREENSHOT_DIR, 'request.png')});
        }
        await page.locator('#traceFindings').getByText('重复查询线索', {exact:true}).first().waitFor();
        assert.strictEqual(await page.evaluate(() => window.INVESTIGATION_XSS), undefined);
        await page.locator('#savedTitle').fill(xss);
        await page.locator('[data-investigation="baseline"]').click();
        await page.locator('#investigationStatus').getByText(/修改前证据已固定/).waitFor();
        assert.strictEqual(await page.evaluate(key => localStorage.getItem(key), baselineKey), beforeSavedId);
        assert.strictEqual(fixture.saves[0].storyInstanceId, before.storyInstanceId);
        assert.strictEqual(await page.evaluate(() => window.INVESTIGATION_XSS), undefined);
        await locate(page, base + '/lens/#request=request-after'); await selected(page, after.storyInstanceId);
        await page.locator('[data-investigation="compare"]').click();
        await page.locator('[data-metric="sqlCount"]').waitFor();
        assert.deepStrictEqual(await page.locator('[data-metric="sqlCount"] td').allTextContents(), ['SQL 次数','6','1','-5']);
        assert((await page.locator('#quickComparison').innerText()).includes('重复查询线索'));
        assert((await page.locator('#quickComparison').innerText()).includes('ProductService.java:42'));
        assert(!(await page.locator('#quickComparison').innerText()).includes('[object Object]'));
        assert((await page.locator('#investigationStatus').innerText()).includes('单次观察'));
        assert.strictEqual(await page.evaluate(() => window.INVESTIGATION_XSS), undefined);

        await page.reload();
        await page.locator('#investigationStatus').getByText(/修改前：/).waitFor();
        assert(await page.locator('[data-investigation="compare"]').isEnabled());
        await page.locator('[data-investigation="compare"]').click();
        await page.locator('[data-metric="sqlCount"]').waitFor();
        await page.goto(base + '/lens/#request=request-after&baseline=' + beforeSavedId);
        await page.locator('[data-metric="sqlCount"]').waitFor();
        assert.strictEqual(fixture.comparisons.at(-1).beforeSavedId, beforeSavedId);
        assert.strictEqual(fixture.comparisons.at(-1).afterStoryInstanceId, after.storyInstanceId);

        await page.locator('[data-investigation="report"]').click();
        await page.locator('#issueReportText').waitFor();
        assert(fixture.saves.some(body => body.storyInstanceId === after.storyInstanceId), 'Handover must pin current evidence first');
        assert.strictEqual(fixture.reports.at(-1).get('savedId'), beforeSavedId);
        assert.strictEqual(fixture.reports.at(-1).get('afterSavedId'), afterSavedId);
        await page.locator('#issueSymptom').fill('商品查询重复出现 ' + xss);
        await page.locator('#issueExpected').fill('保持商品结果相同，减少数据库查询。');
        await page.locator('#issueReproduction').fill('1. 问题版\n2. 保存修改前\n3. 批量查询版');
        const markdown = await page.locator('#issueReportText').inputValue();
        assert(markdown.includes('**现象**') && markdown.includes('保持商品结果相同') && markdown.includes('SQL 次数：6 → 1'));
        assert.strictEqual(await page.evaluate(() => window.INVESTIGATION_XSS), undefined);
        assert(!fixture.saves.some(body => JSON.stringify(body).includes('保持商品结果相同')), 'Local handover additions must remain in this browser');
        const downloadEvent = page.waitForEvent('download');
        await page.locator('[data-investigation="download-report"]').click();
        const download = await downloadEvent;
        assert.strictEqual(download.suggestedFilename(), 'lens-investigation.md');
        assert.strictEqual(fs.readFileSync(await download.path(), 'utf8'), markdown);

        await locate(page, unrelated.storyInstanceId); await selected(page, unrelated.storyInstanceId);
        await page.locator('[data-investigation="compare"]').click();
        await page.locator('#investigationStatus').getByText(/比较条件不一致/).waitFor();
        assert.strictEqual(await page.locator('[data-metric="sqlCount"]').count(), 0);
        assert((await page.locator('#quickComparison').innerText()).includes('接口不同'));
        assert(!(await page.locator('#quickComparison').innerText()).includes('本次未再观察到'));
        assert(!(await page.locator('#quickComparison').innerText()).includes('第一处已观测路线变化'));
        await locate(page, incomplete.storyInstanceId); await selected(page, incomplete.storyInstanceId);
        await page.locator('[data-investigation="compare"]').click();
        await page.locator('#investigationStatus').getByText(/证据未收齐或不完整/).waitFor();
        assert.strictEqual(await page.locator('[data-metric="sqlCount"]').count(), 0);
        assert(!(await page.locator('#quickComparison').innerText()).includes('本次未再观察到'));
        assert(!(await page.locator('#quickComparison').innerText()).includes('第一处已观测路线变化'));

        fixture.holdComparisons = true;
        await locate(page, after.storyInstanceId); await selected(page, after.storyInstanceId);
        await page.locator('[data-investigation="compare"]').click();
        await until(() => fixture.pendingComparisons.length === 1, 'delayed comparison request');
        await locate(page, unrelated.storyInstanceId); await selected(page, unrelated.storyInstanceId);
        let delayedResponse = page.waitForResponse(response => response.url().endsWith('/api/investigation/compare'));
        fixture.pendingComparisons.shift()(); await (await delayedResponse).finished(); await paints(page);
        assert.strictEqual(await page.locator('[data-metric="sqlCount"]').count(), 0, 'Late comparison must not render against another selected request');
        assert(page.url().includes('request-unrelated'));
        await locate(page, after.storyInstanceId); await selected(page, after.storyInstanceId);
        await page.locator('[data-investigation="compare"]').click();
        await until(() => fixture.pendingComparisons.length === 1, 'comparison pending before baseline clear');
        await page.locator('[data-investigation="clear-baseline"]').click();
        delayedResponse = page.waitForResponse(response => response.url().endsWith('/api/investigation/compare'));
        fixture.pendingComparisons.shift()(); await (await delayedResponse).finished(); await paints(page);
        assert.strictEqual(await page.locator('[data-metric="sqlCount"]').count(), 0, 'Late comparison must not restore a cleared baseline');
        assert.strictEqual(await page.evaluate(key => localStorage.getItem(key), baselineKey), null);
        assert((await page.locator('#investigationStatus').innerText()).includes('尚未选择修改前'));
        assert(await page.locator('[data-investigation="compare"]').isDisabled());

        fixture.holdComparisons = false;
        await locate(page, before.storyInstanceId); await selected(page, before.storyInstanceId);
        await page.locator('[data-investigation="baseline"]').click();
        await page.locator('#investigationStatus').getByText(/修改前证据已固定/).waitFor();
        fixture.holdSavedReads.add(afterSavedId);
        await page.evaluate(id => { location.hash = 'request=request-after&baseline=' + id; }, afterSavedId);
        await until(() => fixture.pendingSavedReads.length === 1, 'late baseline/hash read');
        await page.locator('[data-investigation="clear-baseline"]').click();
        const delayedBaseline = page.waitForResponse(response => response.url().endsWith('/api/saved-stories/' + afterSavedId));
        fixture.holdSavedReads.delete(afterSavedId); fixture.pendingSavedReads.shift()();
        await (await delayedBaseline).finished(); await paints(page);
        assert.strictEqual(await page.evaluate(key => localStorage.getItem(key), baselineKey), null, 'Late hash baseline read must not revive a cancelled baseline');
        assert.strictEqual(await page.locator('[data-investigation="clear-baseline"]').count(), 0);
        assert(await page.locator('[data-investigation="compare"]').isDisabled());

        fixture.holdInstanceReads.add(before.storyInstanceId);
        const afterReadCount = fixture.instanceReads.filter(id => id === after.storyInstanceId).length;
        await locate(page, before.storyInstanceId);
        await until(() => fixture.pendingInstanceReads.length === 1, 'locator A probe held');
        await locate(page, after.storyInstanceId);
        await until(() => fixture.instanceReads.filter(id => id === after.storyInstanceId).length >= afterReadCount + 2, 'locator B probe and selection');
        await selected(page, after.storyInstanceId); await paints(page);
        fixture.holdInstanceReads.delete(before.storyInstanceId);
        const obsoleteSelection = page.waitForRequest(request => request.url().endsWith('/api/v2/story-instances/' + before.storyInstanceId), {timeout:350})
            .then(() => true, () => false);
        const delayedLocator = page.waitForResponse(response => response.url().endsWith('/api/v2/story-instances/' + before.storyInstanceId));
        fixture.pendingInstanceReads.shift()(); await (await delayedLocator).finished();
        assert.strictEqual(await obsoleteSelection, false, 'Late locator A probe must not issue a new selection after locator B');
        assert(page.url().includes('request-after'), 'Latest locator B must remain selected');
        assert.strictEqual(await page.locator('#requestLocator').inputValue(), after.storyInstanceId);

        fixture.failSave = true;
        await page.locator('[data-investigation="report"]').click();
        await page.locator('#evidenceStatus').getByText('Fixture storage unavailable', {exact:true}).waitFor();
        await paints(page);
        const failedReportStatus = await page.locator('#investigationStatus').innerText();
        assert(!failedReportStatus.includes('正在固定'), 'Save failure must terminate the material-generation pending message');
        assert(failedReportStatus.includes('保存'), 'Save failure must provide an explicit saving action hint');
        assert.strictEqual(await page.locator('#issueReportText').count(), 0, 'No material should claim pinned evidence after save fails');
        fixture.failSave = false;
        assert.deepStrictEqual(pageErrors, []);
        assert.deepStrictEqual(unexpectedRoutes, []);
        if (process.env.LENS_SCREENSHOT_DIR) {
            fs.mkdirSync(process.env.LENS_SCREENSHOT_DIR, {recursive:true});
            await page.screenshot({path:path.join(process.env.LENS_SCREENSHOT_DIR, 'lens-investigation.png'), fullPage:true});
        }
        process.stdout.write('PASS: setup/empty state, pause cutoff/time filters/precise ID, ambiguous distributed trace, baseline persistence/hash comparison, real UI 6→1 observation, pinned Markdown handover/local additions, XSS, incomplete/incomparable boundaries, stale comparison/baseline/locator responses and save-failure recovery\n');
    } finally {
        for (const respond of fixture.pendingComparisons) respond();
        for (const respond of fixture.pendingSavedReads) respond();
        for (const respond of fixture.pendingInstanceReads) respond();
        if (browser) await browser.close();
        await new Promise(resolve => server.close(resolve));
    }
})().catch(error => { console.error(error); process.exitCode = 1; });
