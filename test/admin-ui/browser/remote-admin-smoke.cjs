/* Called by remote-starters.cjs --browser, against its isolated Admin and two business processes. */
const { chromium } = require('playwright');
const assert = require('node:assert/strict');
const path = require('node:path');

module.exports = async ({ adminBase, password, clients, output }) => {
    const browser = await chromium.launch({ headless: true, channel: process.env.LENS_BROWSER_CHANNEL || undefined,
        executablePath: process.env.LENS_BROWSER_EXECUTABLE || undefined });
    const page = await browser.newPage({ viewport: { width: 1440, height: 1080 } });
    const errors = [], failures = [], inspected = [];
    page.on('pageerror', error => errors.push(error.message));
    page.on('response', response => {
        if (response.status() >= 400 && !response.url().endsWith('/favicon.ico')) failures.push(response.status() + ' ' + response.url());
    });
    try {
        await require('./workbench-smoke.cjs')(page, adminBase, password, clients, output);
        await page.goto(adminBase + '/lens/index.html');
        await page.locator('#loginMask.show').waitFor();
        await page.locator('#loginUser').fill('lens');
        await page.locator('#loginPass').fill(password);
        await page.locator('#loginButton').click();
        await page.locator('#loginMask').waitFor({ state: 'hidden' });
        await page.locator('#toolsMenu summary').click();
        await page.locator('[data-dialog="mcpDetails"]').click();
        await page.locator('#mcpClient').selectOption('opencode-v2');
        await page.locator('#mcpGenerate').click();
        const config = JSON.parse(await page.locator('#mcpConfig').inputValue());
        assert.equal(config.mcp.servers['dlz-lens'].url, adminBase + '/lens/mcp');
        assert.equal(config.mcp.servers['dlz-lens'].headers.Authorization, 'Bearer {env:DLZ_LENS_MCP_READ_TOKEN}');
        await page.locator('#mcpDetails [data-close]').click();
        await page.locator('#toolsMenu summary').click();
        await page.locator('[data-dialog="setupDetails"]').click();
        for (const client of clients) {
            await page.locator('#clientIntegrations').getByText(client.name, { exact: true }).waitFor();
        }
        await page.locator('#setupDetails [data-close]').click();
        await page.locator('.overview-row').first().waitFor();
        await page.screenshot({path: path.join(output, 'overview.png')});
        await page.locator('#traceTrigger').selectOption('QUEUE');
        await page.waitForFunction(() => document.querySelectorAll('.trace-item').length === 2);
        const queue = await page.locator('#traceList').innerText();
        assert.match(queue, /已返回/);
        assert.match(queue, /执行异常/);
        assert.doesNotMatch(queue, /HTTP/);
        await page.locator('.trace-item').filter({hasText: '执行异常'}).click();
        await page.locator('#traceDetail').getByText(/demo attempt failed/).first().waitFor();
        await page.locator('[data-section="correlation"]').click();
        await page.waitForFunction(() => document.querySelectorAll('.trace-item').length === 6);
        assert.match(await page.locator('#traceList').innerText(), /事件/);
        assert.equal(await page.locator('.related-run').count(), 6);
        await page.screenshot({path: path.join(output, 'related.png')});
        await page.locator('#traceReset').click();
        await page.locator('[data-quick="FAILED"]').click();
        await page.waitForFunction(() => document.querySelectorAll('.trace-item').length > 0 &&
            [...document.querySelectorAll('.trace-item')].every(item => item.querySelector('.outcome.bad')));
        await page.locator('[data-quick=""]').click();
        for (const client of clients) {
            const example = client.examples.find(item => item.route === '/api/errors/sql');
            if (!await page.locator('#advancedFilters').isVisible()) await page.locator('#showFilters').click();
            await page.locator('#requestLocator').fill(example.storyId);
            await page.locator('#requestLocate').click();
            await page.locator('#traceDetail').getByText(/demo_missing_table/).first().waitFor();
            await page.locator('#traceDetail [data-record-id]').first().click();
            await page.locator('#detailOverlay.open').waitFor();
            assert.match(await page.locator('#detailBody').innerText(), /demo_missing_table/);
            await page.locator('#detailClose').click();
            await page.locator('#savedTitle').fill(client.name + ' SQL failure');
            await page.locator('[data-save-story]').click();
            await page.waitForURL(/#saved=/);
            const savedUrl = page.url();
            await page.reload();
            await page.locator('#traceDetail').getByText(/demo_missing_table/).first().waitFor();
            assert.equal(page.url(), savedUrl);
            await page.screenshot({ path: path.join(output, 'admin-' + client.short + '.png'), fullPage: true });
            inspected.push({ appName: client.name, storyId: example.storyId, savedUrl });
        }
        assert.deepEqual(errors, []);
        assert.deepEqual(failures, []);
        return { passed: true, inspected, errors, failures };
    } finally { await browser.close(); }
};
