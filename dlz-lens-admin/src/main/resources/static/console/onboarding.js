/* Configuration generation is local to the browser. It never reads or writes credentials. */
const LensOnboarding = (() => {
    function generate(options) {
        const url = new URL(options.url.trim());
        if (!['http:', 'https:'].includes(url.protocol) || url.username || url.password || url.search || url.hash)
            throw new Error('请填写不含账号、查询参数的 HTTP(S) Console 地址。');
        if (url.protocol === 'http:' && !['localhost', '127.0.0.1', '[::1]'].includes(url.hostname))
            throw new Error('远程 MCP 连接要求 HTTPS；本机可使用 http://127.0.0.1。');
        if (/(^|\/)api(\/|$)/.test(url.pathname)) throw new Error('填写 Console 页面地址，不要加 /api。');
        const endpoint = url.toString().replace(/\/+$/, '') + '/mcp';
        if (options.client === 'opencode-v2') return { mcp: { servers: { 'dlz-lens': {
            type: 'remote', url: endpoint, oauth: false,
            headers: { Authorization: 'Bearer {env:DLZ_LENS_MCP_READ_TOKEN}' }
        } } } };
        if (options.client !== 'generic') throw new Error('不支持的配置格式。');
        return { transport: 'streamable-http', url: endpoint,
            authentication: { scheme: 'Bearer', environmentVariable: 'DLZ_LENS_MCP_READ_TOKEN' },
            note: '连接参数说明；请按客户端文档配置凭据注入，非通用可直接导入格式。' };

    }
    function init() {
        const $ = id => document.getElementById(id);
        if (!$('mcpGenerate')) return;
        $('mcpUrl').value = location.origin + (typeof API_BASE === 'string' ? API_BASE : '/lens');
        $('mcpGenerate').addEventListener('click', () => {
            try {
                const config = generate({url:$('mcpUrl').value, client:$('mcpClient').value});
                $('mcpConfig').value = JSON.stringify(config, null, 2);
                $('mcpStatus').textContent = '配置已生成，尚未验证连接。保存到助手配置后调用 check_connection。';
            } catch (error) { $('mcpConfig').value = ''; $('mcpStatus').textContent = error.message; }
        });
        $('mcpCopy').addEventListener('click', async () => {
            if (!$('mcpConfig').value) { $('mcpStatus').textContent = '请先生成配置。'; return; }
            try { await navigator.clipboard.writeText($('mcpConfig').value); $('mcpStatus').textContent = '已复制；请合并到助手配置，不要覆盖已有工具。'; }
            catch (_) { $('mcpConfig').focus(); $('mcpConfig').select(); $('mcpStatus').textContent = '已选中配置，请手动复制。'; }
        });
        for (const id of ['mcpUrl', 'mcpClient']) $('' + id).addEventListener('input', () => {
            $('mcpConfig').value = ''; $('mcpStatus').textContent = '配置已变更，请重新生成。';
        });
    }
    return { generate, init };
})();
if (typeof module !== 'undefined' && module.exports) module.exports = LensOnboarding;
if (typeof document !== 'undefined') document.addEventListener('DOMContentLoaded', LensOnboarding.init);
