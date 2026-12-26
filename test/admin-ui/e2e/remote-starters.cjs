/* Run after mvn -Padmin,verification install: node test/admin-ui/e2e/remote-starters.cjs [output-directory] [--browser]. */
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const { spawn, execFileSync } = require('node:child_process');
const { randomUUID } = require('node:crypto');

const repo = path.resolve(__dirname, '../../..');
const split = process.env.LENS_E2E_STORAGE === 'split';
const withBrowser = process.argv.includes('--browser');
const output = path.resolve(process.argv.slice(2).find(arg => arg !== '--browser') || path.join(repo, '.ai_working/remote-e2e'));
const run = path.join(output, 'run-' + new Date().toISOString().replace(/[:.]/g, '-'));
fs.mkdirSync(run, { recursive: true });
const token = randomUUID();
const password = randomUUID();
let adminBase;
let adminPort;
const processes = [];
const summary = { startedAt: new Date().toISOString(), runDirectory: run, checks: [], clients: [] };
let cookie = '';
let admin;

const delay = ms => new Promise(resolve => setTimeout(resolve, ms));
async function freePort() {
  const server = require('node:net').createServer();
  await new Promise((resolve, reject) => { server.once('error', reject); server.listen(0, '127.0.0.1', resolve); });
  const port = server.address().port;
  await new Promise(resolve => server.close(resolve));
  return port;
}
async function until(description, callback, timeout = 45000) {
  const deadline = Date.now() + timeout;
  let last;
  while (Date.now() < deadline) {
    try {
      const value = await callback();
      if (value) return value;
    } catch (error) { last = error; }
    await delay(250);
  }
  throw new Error(`Timed out: ${description}${last ? ': ' + last.message : ''}`);
}
async function request(url, options = {}) {
  const response = await fetch(url, { redirect: 'manual', signal: AbortSignal.timeout(4000), ...options });
  const text = await response.text();
  let data;
  try { data = JSON.parse(text); } catch { data = text; }
  return { status: response.status, headers: response.headers, data };
}
function server(route, options = {}) {
  return request(adminBase + route, { ...options, headers: { Cookie: cookie, ...options.headers } });
}
async function login() {
  const result = await request(adminBase + '/lens/api/login', {
    method: 'POST', headers: { 'Content-Type': 'application/json', Origin: adminBase },
    body: JSON.stringify({ username: 'lens', password })
  });
  assert.equal(result.status, 200);
  cookie = result.headers.get('set-cookie').split(';')[0];
}
function start(name, jar, args, env = {}) {
  assert(fs.existsSync(jar), 'Build the executable JAR first: ' + jar);
  const child = spawn('java', ['-Xmx256m', '-jar', jar, ...args], {
    cwd: run, env: { ...process.env, DLZ_LENS_TOKEN: token, ...env }, windowsHide: true, shell: false
  });
  const log = fs.createWriteStream(path.join(run, name + '.log'));
  child.stdout.pipe(log, { end: false });
  child.stderr.pipe(log, { end: false });
  child.finished = new Promise(resolve => {
    child.on('error', error => { log.write(String(error)); resolve(); });
    child.on('exit', (code, signal) => { log.end(`\nPROCESS EXIT ${code} ${signal}\n`); resolve(); });
  });
  processes.push(child);
  return child;
}
async function stop(child) {
  if (!child || child.exitCode !== null || child.signalCode !== null) return;
  child.kill();
  await Promise.race([child.finished, delay(5000)]);
  assert(child.exitCode !== null || child.signalCode !== null, 'Owned Java process did not stop');
}
function startAdmin(name) {
  return start(name, path.join(repo, 'dlz-lens-admin/target/dlz-lens-admin-0.9.2.jar'),
    [`--server.port=${adminPort}`, '--server.address=127.0.0.1',
      '--dlz.lens.storage.mode='+(split?'split':'legacy'), '--dlz.lens.file-queue-path=' + path.join(run, 'admin/inbox'),
      '--dlz.lens.story-store-path=' + path.join(run, 'admin/lens.db').replace(/\\/g, '/')], {
      DLZ_LENS_PASSWORD: password, DLZ_LENS_MANAGED_PASSWORD: String(split), DLZ_LENS_STORAGE_PATH: path.join(run, 'admin/lens.db').replace(/\\/g, '/')
    });
}
function checkClasspath(jar, client) {
  const entries = execFileSync('jar', ['tf', jar], { encoding: 'utf8' });
  if (client) {
    assert(!/BOOT-INF\/lib\/(?:dlz-lens-console-server|dlz-lens-storage|dlz-db|sqlite-jdbc)/.test(entries),
      'Business JAR must not include Lens server/database libraries');
  } else {
    assert(entries.includes('BOOT-INF/classes/com/dlz/lens/admin/mcp/'), 'Admin owns native MCP classes');
    assert(!entries.includes('BOOT-INF/lib/dlz-lens-console-server'), 'No retired server artifact');
    assert(!/BOOT-INF\/lib\/(?:dlz-lens-spring-boot|dlz-lens-console-client|dlz-lens-jdbc|dlz-lens-mybatis)/.test(entries),
      'Admin must not include business collection runtime');
  }
  return entries.split('\n').filter(entry => entry.startsWith('BOOT-INF/lib/dlz-')).map(entry => entry.trim());
}
async function business(client, route, expected = 200, method = 'GET') {
  const response = await request(client.base + route, { method });
  assert.equal(response.status, expected, client.name + ' ' + route);
  const storyId = response.headers.get('x-dlz-story-id');
  assert(storyId, 'Missing request Story ID');
  return { storyId, route, expected, data: response.data };
}
async function evidence(client, example) {
  const trace = await until(client.name + ' ' + example.route + ' completed in Admin', async () => {
    const response = await server('/lens/api/traces/' + encodeURIComponent(example.storyId));
    return response.status === 200 && response.data.completed && response.data.evidenceFinalized && response.data;
  });
  assert.equal(trace.appName, client.name);
  assert.equal(trace.buildVersion, client.version);
  assert.equal(trace.httpStatus, example.expected);
  assert.equal(trace.completeness, 'COMPLETE');
  assert(trace.routeTemplate && trace.records.length, 'Route and evidence must be present');
  assert(trace.records.every(record => record.appName === client.name));
  return trace;
}
async function verifyWorkbench(client) {
  const url='/lens/api/';
  const mutate = async (path, body, method='POST') => {
    const r=await server(url+path,{method,headers:{'Content-Type':'application/json',Origin:adminBase},body:JSON.stringify(body)});
    assert.equal(r.status,200,path+' '+JSON.stringify(r.data));
    return r.data;
  };
  const nodes=async ()=>(await server(url+'clients')).data.clients;
  const one=async ()=>(await nodes()).find(c=>c.appName===client.name);
  const c=await until('capture heartbeat',async ()=>{const node=await one();return node?.desired&&node;});
  const set=async (expectedRevision,level,pushParameters,temporaryAction='KEEP')=>{
    const r=await mutate('clients/'+c.clientId+'/capture',{expectedRevision,level,pushParameters,temporaryAction},'PUT');
    return until('client policy confirmation '+r.desired.revision,async ()=>{
      const current=await one();
      return current?.state==='APPLIED' && current.applied.appliedRevision===r.desired.revision && current;
    });
  };
  const changed=await set(0,'WARN',false,'START_30M');
  assert.equal(changed.applied.level,'LOG');
  assert.equal(changed.applied.pushParameters,false);
  const example=await business(client,'/api/products/repeated-reads');
  await evidence(client,example);
  const view=async id=>server(url+'v2/story-instances/'+id,{headers:{'X-Lens-Case-Sql':'true'}});
  const sample=(await view(example.storyId)).data;
  assert.equal(Object.values(sample.caseSql).length,6);
  assert(Object.values(sample.caseSql).every(s=>!s.sql && s.unavailable));
  assert((await nodes()).filter(n=>n.appName!==client.name).every(n=>!n.desired?.revision));
  await set(1,'LOG',true,'STOP');
  const restored=await business(client,'/api/products/repeated-reads');
  await evidence(client,restored);
  assert(Object.values((await view(restored.storyId)).data.caseSql).every(s=>s.sql));
  const mcp=(await server(url+'settings/mcp')).data;
  assert(mcp.configured && mcp.enabled);
  const disabled=await mutate('settings/mcp',{enabled:false,expectedRevision:mcp.revision},'PUT');
  assert.equal((await server('/lens/mcp')).status,503);
  await mutate('settings/mcp',{enabled:true,expectedRevision:disabled.revision},'PUT');
  const preview=await mutate('cleanup/preview',{target:'EXECUTION',targetId:example.storyId,appName:client.name});
  assert.equal(preview.willDelete,1);
  const deletion=await mutate('cleanup/confirm',{planId:preview.planId,requestId:randomUUID()});
  assert.equal((await view(example.storyId)).status,404);
  await mutate('cleanup/'+deletion.operationId+'/undo',{});
  assert.equal((await view(example.storyId)).status,200);
  const protectedId=client.examples[1].storyId;
  await mutate('favorites/'+protectedId,{},'PUT');
  const blocked=await mutate('cleanup/preview',{target:'EXECUTION',targetId:protectedId,appName:client.name});
  assert(blocked.blockedReason);
  assert.equal(blocked.willDelete,0);
  const storyId=(await view(protectedId)).data.storyId;
  console.log('Per-client policy, parameter masking, undo and favorite protection passed');
  const cleanup=await mutate('cleanup/preview',{target:'EXECUTION',targetId:example.storyId,appName:client.name});
  await mutate('cleanup/confirm',{planId:cleanup.planId,requestId:randomUUID()});
  return {protectedId,storyId,removedId:example.storyId};
}

function pending(client) {
  const directory = path.join(run, client.short, 'boot' + client.boot + '-spool');
  return fs.existsSync(directory) ? fs.readdirSync(directory).filter(file => file.endsWith('.pending')).length : 0;
}

async function verifyDatabaseDemos() {
  for (const [name, appName, route, method] of [
    ['springboot-mybatis-standalone', 'mybatis-standalone', '/api/orders/1', 'GET'],
    ['springboot-mybatis-web', 'mybatis-web', '/api/users/1', 'GET'],
    ['springboot-dlzdb-web', 'dlzdb-web', '/api/db/seed', 'POST']
  ]) {
    const port = await freePort();
    const client = { name: appName, version: 'demo-e2e', base: 'http://127.0.0.1:' + port };
    const jar = path.join(repo, 'test/demos', name, 'target', name + '-0.9.2.jar');
    const child = start(name, jar, ['--server.port=' + port, '--dlz.lens.build-version=' + client.version],
      { DLZ_LENS_SERVER_URL: adminBase });
    try {
      await until(name + ' ready', async () => (await request(client.base + '/')).status < 500);
      const example = await business(client, route, 200, method);
      const trace = await evidence(client, example);
      assert(trace.records.some(event => ['SELECT', 'INSERT', 'UPDATE'].includes(event.type)),
        name + ' should report database operations');
      summary.checks.push(name + ' SQL and trace received');
      console.log(name + ' SQL and trace received');
    } finally {
      await stop(child);
    }
  }
}

(async () => {
  try {
    adminPort = await freePort();
    adminBase = 'http://127.0.0.1:' + adminPort;
    const adminJar = path.join(repo, 'dlz-lens-admin/target/dlz-lens-admin-0.9.2.jar');
    summary.adminLibraries = checkClasspath(adminJar, false);
    admin = startAdmin('admin-first');
    await until('Admin ready', async () => (await request(adminBase + '/lens/api/auth-status')).status === 200);
    const home = await request(adminBase + '/');
    assert.equal(home.status, 302);
    assert.equal(new URL(home.headers.get('location'), adminBase).pathname, '/lens/');
    const page = await request(adminBase + '/lens/');
    assert.equal(page.status, 200);
    assert(String(page.data).includes('<html'));
    assert.equal((await request(adminBase + '/lens/api/stats')).status, 401);
    assert.equal((await request(adminBase + '/lens/api/ingest/v1/events', {
      method: 'POST', headers: { Authorization: 'Bearer wrong-token', 'Content-Type': 'application/json' }, body: '{}'
    })).status, 401);
    await login();
    summary.checks.push('Admin UI, home redirect, browser login and ingestion token');
    console.log('Admin ready; starting both pure Starter business JARs');

    for (const boot of [2, 3]) {
      const businessPort = await freePort();
      const client = { boot, short: 'boot' + boot, name: `lens-remote-boot${boot}-demo`,
        version: `remote-boot${boot}-v1`, base: 'http://127.0.0.1:' + businessPort };
      const jar = path.join(repo, `test/demos/remote-spring-boot${boot}-demo/target/remote-spring-boot${boot}-demo-0.9.2.jar`);
      client.libraries = checkClasspath(jar, true);
      start(client.short, jar, [`--server.port=${businessPort}`, '--server.address=127.0.0.1',
        '--dlz.lens.heartbeat-interval-ms=1000',
        ...(boot === 3 ? ['--dlz.lens.tasks.enabled=true', '--lens.demo.task-probe=true'] : [
          '--dlz.lens.build-version=' + client.version, '--dlz.lens.spool-enabled=true',
          '--dlz.lens.spool-path=' + path.join(run, client.short, 'boot2-spool').replace(/\\/g, '/')
        ]),
        '--lens.demo.data-directory=' + path.join(run, client.short).replace(/\\/g, '/')], {
        DLZ_LENS_SERVER_URL: adminBase
      });
      await until(client.name + ' ready', async () => (await request(client.base + '/api/products')).status === 200);
      assert.equal((await request(client.base + '/lens/')).status, 404);
      assert.equal((await request(client.base + '/lens/api/auth-status')).status, 404);
      client.examples = [];
      const list = await business(client, '/api/products');
      assert.equal(list.data.length, 2);
      const listTrace = await evidence(client, list);
      assert(listTrace.records.some(record => record.sql && record.sql.includes('demo_product') && record.success));
      assert(listTrace.records.some(record => record.caller && record.caller.className.includes('ProductService')));
      const repeat = await business(client, '/api/products/repeated-reads');
      const repeatTrace = await evidence(client, repeat);
      assert.equal(repeatTrace.sqlCount, 6);
      assert.equal(repeatTrace.hasNPlusOne, true);
      const timelinePath = '/lens/api/v2/story-instances/' + encodeURIComponent(repeat.storyId);
      assert.equal((await server(timelinePath)).data.caseSql, undefined);
      const timeline = await server(timelinePath, {headers:{'X-Lens-Case-Sql':'true'}});
      assert.equal(timeline.status, 200);
      assert.equal(timeline.headers.get('cache-control'), 'no-store');
      const rendered = timeline.data.instance.records.filter(r => r.type === 'SELECT')
        .map(r => timeline.data.caseSql[r.id].sql);
      assert.equal(rendered.length, 6);
      rendered.forEach((sql, i) => assert(sql && sql.endsWith('WHERE id = ' + (i % 2 + 1)), sql));
      const failure = await business(client, '/api/errors/sql', 500);
      const failedTrace = await evidence(client, failure);
      assert(failedTrace.records.some(record => record.success === false && record.errorType));
      const before = (await business(client, '/api/products/1')).data.stock;
      const commit = await business(client, '/api/products/1/reserve', 200, 'POST');
      assert.equal((await business(client, '/api/products/1')).data.stock, before - 1);
      const commitTrace = await evidence(client, commit);
      assert(commitTrace.records.some(record => record.operationType === 'COMMIT'));
      const committed = await server('/lens/api/v2/story-instances/' + encodeURIComponent(commit.storyId),
        {headers:{'X-Lens-Case-Sql':'true'}});
      const update = commitTrace.records.find(r => r.type === 'UPDATE');
      assert.match(committed.data.caseSql[update.id].sql, /stock = stock - 1 WHERE id = 1 AND stock > 0/i);
      const rollback = await business(client, '/api/products/1/reserve?fail=true', 500, 'POST');
      assert.equal((await business(client, '/api/products/1')).data.stock, before - 1);
      const rollbackTrace = await evidence(client, rollback);
      assert(rollbackTrace.records.some(record => record.operationType === 'ROLLBACK'));
      client.examples = [list, repeat, failure, commit, rollback].map(item => ({ storyId: item.storyId, route: item.route }));
      summary.clients.push(client);
      if (boot === 3) {
        await business(client, '/api/task-probe', 200, 'POST');
        const failure = await until('failed background task', async () => {
          const result = await server('/lens/api/traces/search?triggerType=QUEUE&finding=FAILED');
          return result.data?.traces?.find(t => t.evidenceFinalized);
        });
        client.failedTask = failure.storyInstanceId;
      }
      console.log(`Boot ${boot}: SQL, source caller, N+1, error, commit and rollback passed`);
    }
    summary.checks.push('Boot 2 and Boot 3 pure Starters push complete request evidence to one Admin');
    if (withBrowser) {
      summary.browser = await require('../browser/remote-admin-smoke.cjs')({ adminBase, password, clients: summary.clients, output: run });
      summary.checks.push('Real browser login, both clients state/evidence, saved evidence reload and native MCP setup');
    }
    const pinned=await verifyWorkbench(summary.clients[0]);
    const beforeRestart = (await server('/lens/api/stats')).data;
    assert.equal(beforeRestart.consoleStorage.storage, 'dlz-db');
    assert.equal(beforeRestart.consoleStorage.dialect, 'sqlite');
    assert.equal(beforeRestart.consoleStorage.writeFailures, 0);
    assert.equal(beforeRestart.consoleStorage.mode,split?'split':'legacy');
    if(!split) assert(fs.statSync(path.join(run, 'admin/lens.db')).size > 0);
    const oldStory = summary.clients[0].examples[0].storyId;
    await stop(admin);
    cookie = '';
    console.log('Admin stopped; checking business availability and bounded disk spool');
    for (const client of summary.clients) {
      client.offline = await business(client, '/api/products/repeated-reads');
      client.pendingWhileOffline = await until(client.name + ' disk spool', async () => pending(client));
    }
    admin = startAdmin('admin-restarted');
    await until('restarted Admin ready', async () => (await request(adminBase + '/lens/api/auth-status')).status === 200);
    await login();
    const favorites=await server('/lens/api/traces/search?favoriteOnly=true');
    assert(favorites.data.traces.some(t=>t.storyInstanceId===pinned.protectedId));
    const catalog=await server('/lens/api/stories/'+pinned.storyId);
    assert.equal(catalog.status,200);
    if(withBrowser) assert.equal(catalog.data.title,'商品重复查询');
    const task = await until('restored background task', async ()=>{
      const r=await server('/lens/api/traces/' + summary.clients.find(c => c.boot === 3).failedTask);
      return r.status===200&&r;
    });
    assert.equal(task.data.triggerType, 'QUEUE');
    assert.equal(task.data.requestErrorType, 'IllegalStateException');
    assert.equal(task.data.routeTemplate, '/task/demo.consume');
    const restored = await server('/lens/api/traces/' + oldStory);
    assert.equal(restored.status, 200);
    assert.equal(restored.data.completeness, 'COMPLETE');
    for (const client of summary.clients) {
      await evidence(client, client.offline);
      await until(client.name + ' spool drained', async () => pending(client) === 0);
      client.offline = { storyId: client.offline.storyId, route: client.offline.route };
    }
    summary.checks.push('Business requests continue during Admin outage; pending batches replay and spool drains');
    summary.checks.push('Admin restart restores prior request evidence from dlz-db SQLite');
    summary.stats = (await server('/lens/api/stats')).data;
    assert.equal(summary.stats.consoleStorage.writeFailures, 0);
    const records = (await server('/lens/api/records?limit=500')).data.records;
    assert(records.every(record => summary.clients.some(client => client.name === record.appName)),
      'Admin private storage queries must not appear as business evidence');
    await verifyDatabaseDemos();
    await until('expired deletion physically removed',async ()=>{
      const removed=await server('/lens/api/traces/'+pinned.removedId);
      return removed.status===404;
    });
    assert.equal((await server('/lens/api/v2/story-instances/'+pinned.protectedId)).status,200);
    if (split) {
      const newPassword=randomUUID();
      const updated=await server('/lens/api/account/password',{method:'PUT',headers:{Origin:adminBase,'Content-Type':'application/json'},
        body:JSON.stringify({currentPassword:password,newPassword})});
      assert.equal(updated.status,200);
      assert.equal((await server('/lens/api/config')).status,401);
      for (const [attempt,expected] of [[password,401],[newPassword,200]]) {
        const result=await request(adminBase+'/lens/api/login',{method:'POST',headers:{Origin:adminBase,'Content-Type':'application/json'},
          body:JSON.stringify({username:'lens',password:attempt})});
        assert.equal(result.status,expected);
      }
    }
    summary.passed = true;
    console.log('Admin restart, SQLite restoration and both client replay checks passed');
  } catch (error) {
    summary.passed = false;
    summary.error = error.stack;
    console.error(error.stack);
    process.exitCode = 1;
  } finally {
    await Promise.all(processes.map(stop));
    summary.finishedAt = new Date().toISOString();
    fs.writeFileSync(path.join(run, 'result.json'), JSON.stringify(summary, null, 2));
    fs.writeFileSync(path.join(output, 'latest-result.json'), JSON.stringify(summary, null, 2));
    console.log('Result: ' + path.join(run, 'result.json'));
  }
})();
