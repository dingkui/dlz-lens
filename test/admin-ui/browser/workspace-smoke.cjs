/* Run with Playwright installed. This isolated fixture never connects to application databases. */
const {chromium} = require('playwright');
const http = require('http');
const fs = require('fs');
const path = require('path');
const assert = require('assert');
const consoleRoot = path.resolve(__dirname, '../../../dlz-lens-admin/src/main/resources/static/console');
const id = '12345678-1234-1234-1234-123456789abc';
const caller = {className: 'example.OrderService', methodName: 'submit', fileName: 'OrderService.java', filePath: 'D:/source/OrderService.java', lineNumber: 87};
const record = {id: 'http-event', type: 'HTTP', operationType: 'HTTP', sql: 'GET https://inventory.test/check?token=[masked]',
    requestUrl: '/orders', requestMethod: 'GET', timestamp: 1000, costMs: 300, success: false, error: true, errorMessage: 'upstream unavailable',
    affectedRows: -1, traceId: 'distributed-1', storyInstanceId: 'request-1', caller, callStack: [caller], parameters: [], tags: ['TX_HTTP_RISK'],
    sourceAnchors: {anchors: [{...caller, role: 'BUSINESS_CALLER', confidence: 1}]},
    httpDetails: {method: 'GET', url: 'https://inventory.test/check?token=[masked]', statusCode: 504, requestHeaders: {'accept': 'application/json'}, responseHeaders: {'content-type': 'application/json'}, requestBodyBytes: 0, responseBodyBytes: -1},
    exceptionDetails: [{type: 'java.io.IOException', message: 'upstream unavailable', relation: 'ROOT', stack: [caller]}]};
const timelineStatement = "select 'O''Brien', '<img src=x onerror=window.XSS=1>', " + "1234567890, ".repeat(12) + "42 as last_value";
const trace = {appName:'orders',instanceId:'node-1',traceId: 'request-1', storyInstanceId: 'request-1', distributedTraceId: 'distributed-1', requestMethod: 'GET', requestUrl: '/orders',
    routeTemplate: '/orders', startTime: 900, totalCostMs: 350, httpStatus: 500, sqlCount: 0, hasError: true, hasTxHttpRisk: true,
    buildId: 'orders:v2:test', completeness: 'COMPLETE', droppedEventCount: 0, records: [
        {...record, methodEventId:'method-1'},
        {id:'sql-ok', type:'SELECT', operationType:'SELECT', sql:'select ?, ?', methodEventId:'method-1', timestamp:1001, costMs:0},
        {id:'sql-old', type:'SELECT', operationType:'SELECT', sql:'select ?', methodEventId:'method-1', timestamp:1002, costMs:0},
        {id:'method-1', type:'METHOD', operationType:'BUSINESS_METHOD', sql:'example.OrderService.submit',
         timestamp:1000, costMs:342, success:false, errorType:'example.OrderException'}
    ]};
const compiled = {findings: [{kind: 'TRANSACTION_RISK', occurrenceCount: 1, totalDurationMs: 300, explanation: '事务内执行HTTP',
    evidence: [{eventId: record.id, caller}], transactionIds: ['tx-1'], durationContributionRatio: 1, sourceAnchors: record.sourceAnchors}]};
let saved = null, captured = true, retained = true;
const searchRequests = [], pageErrors = [];
function json(res, value, code = 200) { res.writeHead(code, {'Content-Type': 'application/json'}); res.end(JSON.stringify(value)); }
const server = http.createServer(async (req, res) => {
    const url = new URL(req.url, 'http://localhost'); const route = url.pathname.replace(/^\/lens/, '');
    let body = ''; for await (const chunk of req) body += chunk;
    if (!route.startsWith('/api/')) {
        const filename = route === '/' || route === '/index.html' ? 'index.html' : route.substring(1);
        if (!['index.html','scope.js', 'console.js', 'workspace.js', 'investigation.js', 'onboarding.js'].includes(filename)) { res.writeHead(404); res.end(); return; }
        res.writeHead(200, {'Content-Type': filename.endsWith('.js') ? 'text/javascript' : 'text/html'});
        res.end(fs.readFileSync(path.join(consoleRoot, filename))); return;
    }
    if (route === '/api/auth-status') return json(res, {authRequired: true, authenticated: true});
    if (route === '/api/investigation/preview') {
        assert.equal(url.searchParams.get('storyInstanceId'),'request-1');
        return res.end('# 现场已脱敏');
    }
    if (route === '/api/investigation/case-sql') return json(res,[{statement:{sql:'select 42'}},{statement:{unavailable:'参数已脱敏'}}]);
    if (route === '/api/catalog') {
        const versions=['orders:v1:test','orders:v2:test'].map(buildId=>({entryId:'orders-entry',appName:'orders',
            buildId,method:'GET',triggerType:'HTTP',route:'/orders',handler:'OrderController.submit',
            title:'订单',sources:['RUNTIME'],sampleCount:1,families:['family-1'],observed:buildId===trace.buildId?[{id:'request-1',type:'s1',node:'node-1',start:1000,error:true,duration:350}]:[]}));
        return json(res,{total:1,items:[{entryId:'orders-entry',versions,sampleCount:2}],hasMore:false});
    }
    if (route === '/api/config') return json(res, {appName: 'Fixture', storyEnabled: true});
    if (route === '/api/stats') return json(res, {totalRecords: 1, errorCount: 1, traceCount: 1,sources:[{appName:'orders',buildId:'orders:v2:test',instanceId:'node-1'}]});
    if (route === '/api/records') return json(res, {records: [record]});
    if (route === '/api/digests') return json(res, {digests: []});
    if (route === '/api/investigation/setup') return json(res, {checks: [{key:'capture', label:'采集器', state:'READY', detail:'已运行', action:'调用业务接口'}], recentRequestId:'request-1'});
    if (route === '/api/traces/search') { searchRequests.push(url.searchParams.toString()); return json(res, {applications:["orders","catalog"], traces: retained ? [trace] : [], total: retained ? 1 : 0, retainedCount: retained ? 1 : 0, hasMore: false}); }
    if (route === '/api/v2/story-instances/request-1') return json(res, {
        instance: trace, compiledStory: compiled,
        caseSql: req.headers['x-lens-case-sql'] === 'true' ? {
            'sql-ok': {sql:timelineStatement}, 'sql-old': {unavailable:'参数未采集'}
        } : undefined
    });
    if (route === '/api/records/http-event') return json(res, record);
    if (route === '/api/saved-stories' && req.method === 'POST') { saved = {savedId: id, savedAt: Date.now(), title: JSON.parse(body).title || '故障证据', instance: trace}; return json(res, saved, 201); }
    if (route === '/api/saved-stories') return json(res, {savedStories: saved ? [{...trace, savedId: id, title: saved.title, savedAt: saved.savedAt}] : [], capacity: 100});
    if (route === '/api/saved-stories/' + id) return json(res, {saved, instance: trace, compiledStory: compiled});
    if (route === '/api/clear') { retained = false; return json(res, {ok: true}); }
    if (route === '/api/capture') {
        return json(res, {enabled: true, role: 'ADMIN_RECEIVER', acceptedCount: 1, sanitizationFailures: 0});
    }
    if (route === '/api/v2/story-types') return json(res, {types:[{storyTypeId:'s1',canonicalTokens:['LANE:main','SQL|SELECT|select id from products'],outcome:'HTTP:2xx',observationCount:40, sampleStoryInstanceId:'request-1'}]});
    if (route === '/api/v2/story-families') return json(res, {families: [{familyId: 'family-1',appName:'orders', routeTemplate: '/orders', entryPoint: 'OrderController.submit', typeCount: 1, observationCount: 40}], build: {buildId: 'orders:v2:test'}});
    if (route === '/api/v2/story-revisions') return json(res, {revisions: [{appName:'orders',buildId: 'orders:v1:test'}, {appName:'orders',buildId: 'orders:v2:test'}]});
    if (route === '/api/v2/story-doctor') return json(res, {familyCount: 1, typeCount: 1, revisionCount: 2, callerCoverage: 1, store: {}});
    if (route === '/api/v2/story-types') return json(res, {types: []});
    if (route === '/api/v2/story-acceptance') return json(res, {status: 'INCONCLUSIVE', notes: ['样本不足'], results: [{rule: 'MIN_SAMPLES', status: 'INCONCLUSIVE', beforeSamples: 1, afterSamples: 1, reason: '最少20个样本'}]});
    if (route === '/api/v2/business-routes') return json(res, {families: [{endpoint: '/orders', routes: [{steps: [{kind: 'HTTP', target: 'inventory.test'}]}]}]});
    return json(res, {error: 'Unknown fixture route ' + route}, 404);
});
(async () => {
    await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
    let browser;
    try {
        browser = await chromium.launch({executablePath:process.env.LENS_BROWSER_EXECUTABLE,headless: true, channel: process.env.LENS_BROWSER_CHANNEL || undefined});
        const page = await browser.newPage({viewport: {width: 1440, height: 1000}});
        page.on('pageerror', error => pageErrors.push(error.message));
        await page.goto('http://127.0.0.1:' + server.address().port + '/lens/');
        await page.locator('[data-tab="trace"]').click();
        await Promise.all([page.waitForResponse(r => r.url().includes('appName=orders')),page.locator('#traceApp').selectOption('orders')]);
        assert(searchRequests.some(q => q.includes('appName=orders')));
        await Promise.all([page.waitForResponse(r => r.url().includes('triggerType=QUEUE')), page.locator('#traceTrigger').selectOption('QUEUE')]);
        const task = await page.evaluate(() => {
            const t = {triggerType:'QUEUE', routeTemplate:'/task/sync.consume', httpStatus:0, completeness:'COMPLETE'};
            return [entryLabel(t), entryRoute(t), statusLabel(t), requestOutcome(t)[1],
                requestOutcome({...t, requestErrorType:'Exception'})[1], requestOutcome({...t, hasError:true})[1]];
        });
        assert.deepEqual(task, ['队列','sync.consume','','已返回','执行异常','含错误事件']);
        await page.locator('#traceBuild').selectOption('orders:v2:test');
        await Promise.all([page.waitForResponse(r => r.url().includes('/traces/search?') && r.url().includes('instanceId=node-1')),
            page.locator('#traceNode').selectOption('node-1')]);
        for (const width of [390,768,1024,1280,1440]) {
            await page.setViewportSize({width,height:1000});
            assert(await page.locator('.topbar').evaluate(bar=>bar.scrollWidth<=bar.clientWidth), 'header overflow at '+width);
            if (width>=768) assert((await page.locator('.topbar').boundingBox()).height<60);
        }
        await page.locator('#toolsMenu summary').click();
        await page.locator('#clearButton').click();
        assert.match(await page.locator('#clearScope').innerText(),/orders.*全部版本和节点/);
        assert(!await page.locator('#deleteEntries').isChecked());
        assert.match(await page.locator('#clearWarning').innerText(),/每个故事/);
        await page.locator('#deleteEntries').check();
        assert.match(await page.locator('#clearWarning').innerText(),/不保留最后一条/);
        await page.route('**/api/clear?**',route=>route.fulfill({status:503}),{times:1});
        const [deletion] = await Promise.all([page.waitForRequest(r=>r.url().includes('/api/clear?')),page.locator('#confirmClear').click()]);
        const removal = new URL(deletion.url()).searchParams;
        assert.deepStrictEqual(Object.fromEntries(removal),{appName:'orders',deleteEntries:'true'});
        await page.locator('#clearError').getByText(/未确认成功/).waitFor();
        await page.keyboard.press('Escape');
        assert(!await page.locator('#clearButton').isVisible());
        await page.locator('#traceEndpoint').evaluate(el=>el.value='lens');
        await page.locator('[data-tab="sql"]').click();
        await Promise.all([page.waitForResponse(r => r.url().includes('/traces/search?')),page.locator('[data-tab="trace"]').click()]);
        const scoped=new URLSearchParams(searchRequests.at(-1));
        assert.strictEqual(scoped.get('endpoint'),null);
        assert.strictEqual(scoped.get('instanceId'),'node-1');
        assert.strictEqual(scoped.get('buildId'),'orders:v2:test');
        assert.strictEqual(await page.locator('#catalogOpen').count(),0);
        await page.locator('[data-tab="story"]').click();
        await page.locator('#entrySummary').getByText(/1 个入口/).waitFor();
        assert.strictEqual(await page.locator('#tabStoryBadge').textContent(),'1');
        await page.locator('.story-family-item').first().click();
        await page.locator('[data-story-index="0"][data-case-action="report"]').click();
        await page.waitForFunction(()=>document.querySelector('#caseText').value.includes('现场已脱敏'));
        await page.locator('#caseNotes textarea').first().fill('订单未生成');
        assert.match(await page.locator('#caseText').inputValue(),/订单未生成/);
        await page.locator('#caseClose').click();
        await page.locator('.story-cases summary').click();
        await page.locator('.case-row [data-case-action="sql"]').click();
        await page.waitForFunction(()=>document.querySelector('#caseText').value.includes('select 42'));
        assert.doesNotMatch(await page.locator('#caseText').inputValue(),/订单未生成/);
        assert.match(await page.locator('#caseResult').innerText(),/可导出 1 条/);
        const [sqlFile]=await Promise.all([page.waitForEvent('download'),page.locator('#caseDownload').click()]);
        assert.strictEqual(sqlFile.suggestedFilename(),'lens-case.sql');
        const exportedSql=require('node:fs').readFileSync(await sqlFile.path(),'utf8');
        assert.match(exportedSql,/select 42\s*;/);
        assert.doesNotMatch(exportedSql,/订单未生成|\[masked\]/);
        await page.locator('#caseClose').click();
        await Promise.all([page.waitForResponse(r=>r.url().includes('/traces/search?')),
            page.locator('.case-row [data-case-action="open"]').click()]);
        assert.strictEqual(new URLSearchParams(searchRequests.at(-1)).get('storyTypeId'),'s1');
        await page.locator('.request-summary [data-case-action="report"]').click();
        await page.waitForFunction(()=>document.querySelector('#caseText').value.includes('现场已脱敏'));
        await page.locator('#caseClose').click();
        await page.locator('#scopeReset').click();
        await page.locator('#traceTrigger').selectOption('');
        await page.locator('#tracePause').click();
        assert.strictEqual(await page.locator('#tracePause').getAttribute('aria-pressed'),'true');
        await page.locator('#tracePause').click();
        await page.locator('#traceStatus').selectOption('5xx'); await page.locator('#traceSearchButton').click();
        await page.locator('.overview-row').first().click();
        await page.locator('[data-section="overview"]').click();
        await page.locator('.overview-row').first().waitFor();
        await page.locator('.trace-item').click();
        assert.equal(await page.locator('.timeline-event').first().getAttribute('data-record-id'), 'method-1');
        assert.match(await page.locator('.timeline-event').first().innerText(), /OrderService.submit/);
        assert.match(await page.locator('.timeline-event').last().innerText(), /↳/);
        const sql = page.locator('.timeline-event[data-record-id="sql-ok"]');
        const old = page.locator('.timeline-event[data-record-id="sql-old"]');
        assert.equal(await sql.locator('code').textContent(), timelineStatement);
        assert.equal(await sql.locator('img').count(), 0);
        assert.match(await old.innerText(), /仅模板.*参数未采集/);
        assert.equal(await old.locator('.copy-statement').count(), 0);
        await page.evaluate(() => Object.defineProperty(navigator, 'clipboard',
            {configurable:true, value:{writeText: async value => {window.copiedStatement=value;}}}));
        await sql.getByRole('button', {name:'复制 SQL'}).click();
        assert.equal(await page.evaluate(() => window.copiedStatement), timelineStatement);
        assert.equal(await page.locator('#detailOverlay.open').count(), 0);
        await sql.locator('.event-time').click();
        await page.locator('#detailOverlay.open').waitFor();
        assert.equal(await page.locator('#detailBody .sql-full').textContent(), timelineStatement);
        await page.locator('#detailClose').click();
        await page.evaluate(() => delete navigator.clipboard);
        await page.locator('.time-coverage').getByText(/50 ms 未归因/).waitFor();
        await page.locator('[data-evidence-event="http-event"]').first().click();
        await page.locator('#detailBody').getByText('HTTP 专用详情', {exact: true}).waitFor();
        assert((await page.locator('#detailBody').innerText()).includes('504'));
        assert(!(await page.locator('#detailBody').innerText()).includes('影响行数'));
        assert(await page.locator('#detailBody [data-line="87"]').count() > 0);
        await page.locator('#detailClose').click();
        await page.locator('#savedTitle').fill('<script>window.XSS=1</script>');
        await page.locator('[data-save-story]').click();
        await page.locator('#evidenceStatus').getByText('导出 JSON').waitFor();
        assert(page.url().includes('#saved='));
        await page.locator('#toolsMenu summary').click();
        await page.locator('#clearButton').click();
        assert(await page.locator('#clearDialog:modal').isVisible());
        assert(await page.locator('#deleteEntries').isDisabled());
        assert(!await page.locator('#deleteEntries').isChecked());
        await page.locator('#clearDialog [data-close]').click();
        assert(retained);
        await page.locator('#toolsMenu summary').click();
        await page.locator('#clearButton').click();
        await page.route('**/api/clear', route=>route.fulfill({status:503}), {times:1});
        await page.locator('#confirmClear').click();
        await page.locator('#clearError').getByText(/未确认成功/).waitFor();
        assert(retained);
        assert(await page.locator('.trace-item').count()>0);
        assert(await page.locator('#confirmClear').isEnabled());
        await Promise.all([page.waitForResponse(r=>r.url().endsWith('/api/clear')),page.locator('#confirmClear').click()]);
        await page.locator('#clearDialog').waitFor({state:'hidden'});
        assert(!retained);
        await page.locator('[data-tab="saved"]').click();
        await page.locator('[data-saved-open]').click();
        await page.locator('[data-evidence-event="http-event"]').first().waitFor();
        assert.strictEqual(await page.evaluate(() => window.XSS), undefined);
        await page.locator('[data-tab="capture"]').click();
        await page.locator('#captureStatus').getByText(/接收中/).waitFor();
        assert.strictEqual(await page.locator('#capturePause').count(), 0);
        await page.locator('#captureStatus').getByText(/已索引事件 1/).waitFor();
        assert(!await page.locator('#captureStatus').textContent().then(text => text.includes('采样率')));
        await page.locator('[data-tab="story"]').click();
        await page.locator('#familySearch').fill('OrderController');
        await page.locator('.story-family-item').first().click();
        await page.getByText('SELECT products',{exact:true}).waitFor();
        await page.locator('#versionTools > summary').click();
        await page.locator('#storyBeforeBuild').selectOption('orders:v1:test');
        await page.locator('#storyAfterBuild').selectOption('orders:v2:test');
        await page.locator('#storyAcceptanceButton').click();
        await page.locator('#acceptanceReport').getByText('INCONCLUSIVE', {exact: true}).waitFor();
        assert.strictEqual(await page.locator('#acceptExport').isEnabled(), true);
        await page.locator('#storyRouteButton').click(); await page.locator('#routesPreview').getByText(/inventory.test/).waitFor();
        assert(searchRequests.some(query => query.includes('status=5xx')));
        await page.evaluate(() => {
            traces = [{httpStatus: 200, hasError: true, requestErrorType: 'BusinessFailure'},
                {httpStatus: 401, hasError: true}];
            renderTraces();
        });
        assert((await page.locator('.trace-item').first().textContent()).includes('业务失败'));
        assert.strictEqual(await page.locator('.trace-item').last().locator('.badge-error').textContent(), 'HTTP 401');
        await page.locator('[data-tab="sql"]').click();
        await page.evaluate(() => {
            const wait = {type:'REDIS', operationType:'BLPOP', costMs:2037, timestamp:Date.now(),
                tags:['REDIS_WAIT'], sql:'BLPOP [masked]', appName:'workloader'};
            records = [{...wait,id:'latest'}, {...wait,id:'older'}, {...wait,id:'error',error:true},
                {...wait,id:'late',slowSql:true,tags:['REDIS_WAIT','REDIS_WAIT_OVERRUN']},
                {...wait,id:'req',storyInstanceId:'request-1'}];
            renderRecords();
        });
        const rows = page.locator('#sqlTbody tr');
        assert.strictEqual(await rows.count(), 4);
        assert((await rows.first().innerText()).includes('× 2'));
        await page.selectOption('#ioScope','background');
        assert.strictEqual(await rows.count(), 3);
        assert.strictEqual(await page.locator('#sqlTbody tr.error').count(), 1);
        assert.strictEqual(await page.locator('#sqlTbody tr.slow').count(), 1);
        await page.uncheck('#collapseWaits');
        assert.strictEqual(await rows.count(), 4);
        await page.selectOption('#ioScope','request');
        assert.strictEqual(await rows.count(), 1);
        assert.deepStrictEqual(pageErrors, []);
        if (process.env.LENS_SCREENSHOT_DIR) {
            fs.mkdirSync(process.env.LENS_SCREENSHOT_DIR, {recursive: true});
            await page.screenshot({path: path.join(process.env.LENS_SCREENSHOT_DIR, 'lens-workflows.png'), fullPage: true});
        }
        process.stdout.write('PASS: request search, evidence details/source, save/reopen after clear, XSS escaping, read-only Admin receiver, acceptance and routes\n');
    } finally { if (browser) await browser.close(); await new Promise(resolve => server.close(resolve)); }
})().catch(error => { console.error(error); process.exitCode = 1; });
