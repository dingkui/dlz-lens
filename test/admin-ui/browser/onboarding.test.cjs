const test = require('node:test');
const assert = require('node:assert/strict');
const { generate } = require('../../../dlz-lens-admin/src/main/resources/static/console/onboarding.js');
test('native remote configuration preserves custom root and uses credential references', () => {
    const options = { url:'http://127.0.0.1:8090/custom/lens/', client:'generic' };
    const generic = JSON.parse(JSON.stringify(generate(options)));
    assert.equal(generic.url, 'http://127.0.0.1:8090/custom/lens/mcp');
    assert.equal(generic.transport, 'streamable-http');
    const v2 = generate({ ...options, client:'opencode-v2' });
    assert.equal(v2.mcp.servers['dlz-lens'].type, 'remote');
    assert.equal(v2.mcp.servers['dlz-lens'].url, generic.url);
    assert.equal(v2.mcp.servers['dlz-lens'].headers.Authorization, 'Bearer {env:DLZ_LENS_MCP_READ_TOKEN}');
    assert.ok(!JSON.stringify(v2).includes('PASSWORD'));
});
test('rejects leaked credentials, remote plain HTTP and API URLs', () => {
    const good = {url:'https://lens.example/lens',client:'generic'};
    for (const url of ['https://user:secret@lens.example/lens','https://lens.example/lens?token=secret','http://lens.example/lens','https://lens.example/lens/api'])
        assert.throws(() => generate({...good,url}));
    assert.throws(() => generate({...good,client:'unknown'}));
});
