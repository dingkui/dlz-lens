package com.dlz.lens.admin.workspace;
import com.dlz.lens.admin.ingestion.EventIngestionService;


import com.dlz.lens.admin.config.LensAdminProperties;
import com.dlz.lens.admin.ingestion.AdminEventProcessor;
import com.dlz.lens.admin.model.SqlRecord;
import com.dlz.lens.admin.model.RequestTrace;
import org.springframework.beans.factory.ListableBeanFactory;
import java.util.*;

/** Admin observations and client installation reports are independent sources of evidence. */
public class InvestigationSetupService {
    private final AdminEventProcessor collector;
    private final LensAdminProperties properties;
    private final ListableBeanFactory beans;
    public InvestigationSetupService(AdminEventProcessor collector, LensAdminProperties properties, ListableBeanFactory beans) {
        this.collector=collector; this.properties=properties; this.beans=beans;
    }
    public Map<String,Object> describe() {
        List<SqlRecord> events=collector.getStorage().getLatest(1000);
        List<RequestTrace> inbound=new ArrayList<>();
        for(RequestTrace trace:collector.getStorage().getAllTraces()) if(trace.getRequestMethod()!=null) inbound.add(trace);
        inbound.sort(Comparator.comparingLong(RequestTrace::getStartTime).reversed());
        long sql=events.stream().filter(r->r.getType()!=null && r.getType().isSql()).count();
        long callers=events.stream().filter(r->r.getCaller()!=null || r.getSourceAnchors()!=null && !r.getSourceAnchors().getAnchors().isEmpty()).count();
        long sources=events.stream().filter(r->r.getSourceAnchors()!=null && r.getSourceAnchors().getAnchors().stream()
                .anyMatch(a->a.getLineNumber()>0 && (a.getFileName()!=null || a.getRepoRelativePath()!=null))).count();
        Map<String,Object> diagnostics;
        boolean failures=false;
        try {diagnostics=collector.getStorageDiagnostics();}
        catch(RuntimeException unavailable) {diagnostics=Collections.emptyMap();failures=true;}
        failures=failures || diagnostics.get("lastError")!=null || diagnostics.get("writeFailures") instanceof Number && ((Number)diagnostics.get("writeFailures")).longValue()>0;
        boolean persistent=Boolean.TRUE.equals(diagnostics.get("enabled"));
        List<Map<String,Object>> checks=new ArrayList<>();
        check(checks,"capture","远程接收",properties.isIngestionEnabled()?"READY":"DISABLED",
                "Admin 只接收证据；客户端组件状态见下方报告。","在业务应用发起请求，再查看最近请求。");
        check(checks,"web","请求关联",inbound.isEmpty()?"WAITING":"READY",
                "已观察到 "+inbound.size()+" 次入站请求。","使用业务响应头 X-DLZ-Story-Id 定位这一次请求。");
        check(checks,"sql","SQL 证据",sql>0?"READY":"WAITING",
                sql>0?"已观察到 "+sql+" 条 SQL 事件。":"当前未观察到 SQL，尚不能确定请求是否访问数据库。",
                "执行访问数据库的业务请求，并核对业务端 JDBC 安装报告。");
        check(checks,"caller","业务调用位置",callers>0?"READY":events.isEmpty()?"WAITING":"WARNING",
                "已观察到 "+callers+" 条带调用者或源码锚点的事件。","配置业务端 include-packages 和 stack-strategy，再执行请求。");
        check(checks,"source","源码导航",sources>0?"READY":"WAITING",
                "已观察到 "+sources+" 条带文件与行号的事件。","使用与构建版本一致的源码；路径配置本身不能证明源码可用。");
        check(checks,"storage","证据存储",failures?"WARNING":persistent?"READY":properties.getStorage().isEnabled()?"WAITING":"DISABLED",
                failures?"数据库写入异常，保存或恢复可能受影响。":persistent?"数据库存储已连接。":"尚未连接持久化存储。",
                "检查 dlz.lens.storage 配置；诊断不返回数据库口令。");
        check(checks,"delivery","业务证据接收",inbound.isEmpty()?"WAITING":"READY",
                inbound.isEmpty()?"尚无保留的业务请求。":"已有业务请求证据；不代表所有客户端在线。","按应用和构建筛选，核对最近时间。");
        check(checks,"mcp","AI 查询接入","WAITING","页面不能确认助手是否已连接。","由助手调用 check_connection，确认认证和证据查询成功。");
        EventIngestionService ingestion=beans==null?null:beans.getBeanProvider(EventIngestionService.class).getIfAvailable();
        Map<String,Object> result=new LinkedHashMap<>();
        result.put("checks",checks); result.put("clients",ingestion==null?Collections.emptyList():ingestion.getClientStatuses().snapshot());
        result.put("clientStatusScope","业务端上报；90 秒未更新或积压报告标记过期。关闭或从未连接的应用状态未知；注意两端时钟偏差。");
        result.put("recentRequestId",inbound.isEmpty()?null:InvestigationPrivacy.text(inbound.get(0).getStoryInstanceId()));
        result.put("observed",Map.of("requestCount",inbound.size(),"eventCount",events.size(),"sqlCount",sql,"callerCount",callers,"sourceLocationCount",sources));
        result.put("collector",collector.getCaptureStatus()); result.put("drivers",Collections.emptyMap()); result.put("transport",Collections.emptyMap());
        result.put("effectiveConfiguration",Map.of("role","ADMIN_RECEIVER","mode","admin","appName",properties.getAppName(),"consolePath",properties.getPath(),
                "buildId",collector.getStoryEngine().getBuildIdentity().getBuildId()));
        Map<String,Object> storage=new LinkedHashMap<>();storage.put("enabled",persistent);
        storage.put("dialect",InvestigationPrivacy.text(Objects.toString(diagnostics.get("dialect"),null)));
        storage.put("writeFailures",diagnostics.getOrDefault("writeFailures",0L));
        result.put("storage",storage);
        return result;
    }
    private void check(List<Map<String,Object>> target,String key,String label,String state,String detail,String action) {
        target.add(Map.of("key",key,"label",label,"state",state,"detail",detail,"action",action));
    }
}
