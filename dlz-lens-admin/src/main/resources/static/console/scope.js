// The three selectors own the query scope. Local filters never rewrite it.
const ClientScope = (() => {
    const $ = id => document.getElementById(id);
    const fields = [['traceApp','appName','全部应用'], ['traceBuild','buildId','全部版本'], ['traceNode','instanceId','全部节点']];
    const sources = new Map();
    let generation = 0;
    const values = () => Object.fromEntries(fields.map(([id,key]) => [key,$(id).value]).filter(([,v]) => v));
    const matches = (item, scope = values()) => Object.entries(scope).every(([k,v]) => item?.[k] === v);
    const query = extra => new URLSearchParams({...extra, ...values()});
    function render() {
        const selected = values(), parents = {};
        const all = [...sources.values()].flat();
        for (const [id,key,label] of fields) {
            const select = $(id);
            const opts = new Map();
            for (const row of all) {
                if (!row[key] || !matches(row, parents)) continue;
                opts.set(row[key],row[key]);
            }
            if (selected[key]) opts.set(selected[key],selected[key]);
            const sorted = [...opts.keys()].sort();
            const signature = JSON.stringify(sorted);
            if (select.dataset.options !== signature) {
                select.replaceChildren(new Option(label,''),...sorted.map(v => new Option(v,v)));
                select.dataset.options = signature;
            }
            select.value = selected[key] || '';
            select.title = selected[key] || label;
            if (selected[key]) parents[key] = selected[key];
        }
        const nodes = new Map(all.filter(s => s.instanceId && matches(s,selected))
            .map(s => [JSON.stringify([s.appName,s.buildId,s.instanceId]),s]));
        const labels=[...nodes.values()].map(s=>[s.appName,s.buildId,s.instanceId].filter(Boolean).join(' · '));
        $('scopeSummary').textContent = nodes.size ? nodes.size+' 个客户端' : '暂无节点信息';
        $('scopeSummary').title=labels.slice(0,50).join('\n');
        $('scopeReset').disabled = !Object.keys(selected).length;
        $('clearButton').disabled = !selected.appName && !!(selected.buildId || selected.instanceId);
        $('clearButton').title = $('clearButton').disabled ? '请先选择应用或重置客户端范围' : '清理所选应用的运行数据';
    }
    function counts(data) {
        return data.total+' 个入口 · '+(data.versionCount ?? data.total)+' 条入口版本记录';
    }
    function update(name,rows) { sources.set(name,rows); render(); }
    function change(index) {
        fields.slice(index+1).forEach(([id]) => $(id).value='');
        generation++;
        render();
        LensWorkspace.scopeChanged();
    }
    function bind() {
        fields.forEach(([id],i) => $(id).onchange = () => change(i));
        $('scopeReset').onclick = () => change(-1);
    }
    return {bind, update, counts, values, matches, query, generation:()=>generation};
})();
