package com.dlz.lens.admin.workspace;

import com.dlz.lens.admin.model.RequestTrace;
import com.dlz.lens.protocol.model.TriggerType;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

/**
 * 业务目录测试：验证跨构建入口只计一次且包含未观测路由、人工声明保护与已知来源复用并拒绝陈旧编辑、发现顺序不影响条目且清理证据保留业务名称、不同触发类型不合并、以及三构建五百路由的目录搜索。
 */
class BusinessCatalogTest {
    private static final String APP = "worker";
    private final List<RequestTrace> samples = new ArrayList<>();
    private final BusinessCatalog catalog;
    BusinessCatalogTest() throws Exception { catalog = new BusinessCatalog(null,()->samples); }

    private Map<String,Object> source(String build,String method,String route,String fingerprint) {
        var q=new HashMap<String,Object>();
        q.put("appName",APP);
        q.put("buildId",build);
        q.put("gitCommit","a".repeat(40));
        q.put("entries",List.of(Map.of("triggerType","HTTP","method",method,"route",route,"fingerprint",fingerprint)));
        var response=catalog.write("sync_entrypoints",q,APP);
        q.remove("entries");
        q.put("entryId",((List<?>)response.get("entryIds")).get(0));
        return q;
    }

    @Test void consoleCountsEntriesOnceAcrossBuildsAndIncludesUnobservedRoutes() {
        source("v1","GET","/inventory","one");
        source("v2","GET","/inventory","two");
        source("v1","GET","/health","three");
        var grouped=catalog.read("console_entries",Map.of("limit",1));
        assertThat(grouped).containsEntry("total",2).containsEntry("versionCount",3).containsEntry("hasMore",true);
        assertThat(catalog.read("console_entries",Map.of("limit",0))).containsEntry("total",2).containsEntry("versionCount",3);
        assertThat(catalog.read("console_entries",Map.of("buildId","v2"))).containsEntry("total",1);
        assertThat(catalog.read("console_entries",Map.of("instanceId","missing"))).containsEntry("total",0);
        var trace=new RequestTrace("id");
        trace.setAppName(APP); trace.setBuildId("v1"); trace.setInstanceId("node-a");
        trace.setRequestMethod("GET"); trace.setRouteTemplate("/inventory"); trace.setEvidenceFinalized(true);
        catalog.observe(trace); samples.add(trace);
        assertThat(catalog.read("console_entries",Map.of("instanceId","node-a"))).containsEntry("total",1);
        assertThat(catalog.read("console_entries",Map.of("instanceId","node-b"))).containsEntry("total",0);
    }

    private void claim(Map<String,Object> args) {
        var result=catalog.write("get_knowledge_context",args,APP);
        args.put("expectedRevision",result.get("expectedRevision"));
        args.put("lease",result.get("lease"));
        args.put("requestId",UUID.randomUUID().toString());
        args.put("source","Controller.java#save");
        args.put("fingerprint","v1");
    }

    @Test
    void protectsManualEntriesReusesKnownSourcesAndRejectsStaleEdits() {
        var one=source("a","POST","/orders","v1");
        assertThat(source("b","GET","/orders","v1").get("entryId")).isNotEqualTo(one.get("entryId"));
        claim(one);
        assertThat(catalog.write("get_knowledge_context",Map.of("appName",APP,"entryId",one.get("entryId"),
                "buildId","a"),APP)).containsEntry("status","BUSY");
        one.put("title","订单提交");
        one.put("description","保存订单和明细");
        one.put("keywords","永久保存 orderItems");
        assertThat(catalog.write("update_knowledge",one,APP)).containsEntry("revision",1);
        assertThat(catalog.read("search_catalog",Map.of("query","order items"))).containsEntry("total",1);
        var two=source("b","POST","/orders","v1");
        assertThat(two.get("entryId")).isEqualTo(one.get("entryId"));
        claim(two);
        two.put("fromBuildId","a");
        assertThat(catalog.write("confirm_knowledge",two,APP)).containsEntry("state","CURRENT");
        one.put("requestId","stale");
        assertThat(catalog.write("update_knowledge",one,APP)).containsEntry("status","CONFLICT");
        one.put("expectedRevision",1);
        one.put("title","人工标题");
        assertThat(catalog.manual(one)).containsEntry("revision",2);
        assertThat(catalog.write("get_knowledge_context",one,APP)).containsEntry("status","LOCKED");
        assertThat(catalog.read("search_catalog",Map.of("query","人工标题","buildId","b"))).containsEntry("total",0);
        one.put("expectedRevision",2);
        one.put("unlock",true);
        assertThat(catalog.manual(one)).containsEntry("revision",3);
        var changed=source("c","POST","/orders","v2");
        claim(changed);
        changed.put("fromBuildId","b");
        changed.put("fingerprint","v2");
        assertThat(catalog.write("confirm_knowledge",changed,APP)).containsEntry("status","REVIEW_REQUIRED");
        assertThatThrownBy(()->catalog.write("get_knowledge_context",two,"other")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void discoveryOrderDoesNotChangeEntryAndClearingEvidenceKeepsBusinessName() throws Exception {
        for(String order:List.of("SMR","SRM","RSM","RMS","MSR","MRS")) {
            samples.clear();
            BusinessCatalog c=new BusinessCatalog(null,()->samples);
            var t=new RequestTrace("execution");
            t.setAppName(APP); t.setRequestMethod("GET"); t.setRouteTemplate("/items/{id}");
            t.setBuildId("b"); t.setCatalogPathId("path"); t.setEvidenceFinalized(true);
            for(char op:order.toCharArray()) switch(op) {
                case 'S' -> c.write("sync_entrypoints",Map.of("appName",APP,"buildId","b",
                        "entries",List.of(Map.of("method","GET","triggerType","HTTP","route","/items/{id}"))),APP);
                case 'M' -> c.register(APP,"b","dev",null,"HTTP","GET","/items/{id}","Items#get");
                case 'R' -> { samples.add(t); c.observe(t); c.observe(t); }
            }
            var q=Map.<String,Object>of("entryId",BusinessCatalog.entryId(t));
            var list=c.read("search_catalog",q);
            assertThat(list).containsEntry("total",1);
            assertThat(list.get("items").toString()).contains("REGISTERED","SOURCE","RUNTIME","sampleCount=1");
            samples.clear();
            assertThat(c.read("search_catalog",q).get("items").toString()).contains("sampleCount=0");
        }
    }

    @Test
    void differentTriggersNeverMerge() {
        RequestTrace t=new RequestTrace("local");
        t.setAppName(APP);
        t.setRouteTemplate("/task/cleanup");
        t.setTriggerType(TriggerType.QUEUE);
        var id=BusinessCatalog.entryId(t);
        t.setTriggerType(TriggerType.SCHEDULED);
        assertThat(BusinessCatalog.entryId(t)).isNotEqualTo(id);
        t.setTriggerType(TriggerType.QUEUE);
        t.setBuildId("another");
        assertThat(BusinessCatalog.entryId(t)).isEqualTo(id);
    }

    @Test
    void catalogSearchWithThreeBuildsAndFiveHundredRoutes() {
        String[] scenarios=("保存管道 订单提交 用户注册 退款审批 数据集预览 清理节点 队列状态 消息重发 批量导入 库存盘点 "+
                "文件解析 元数据同步 项目归档 密码重置 成员邀请 表单校验 权限核对 客户查询 费用报销 发票开具 "+
                "执行脚本 定时调度 资源下载 指标统计 任务取消 处理告警 发送邮件 计算余额 重新编译 版本发布").split(" ");
        List<Object> expected=new ArrayList<>();
        for(int i=0;i<500;i++) for(int b=0;b<3;b++) {
            var args=source("build"+b,"POST","/pipeline/"+i,"v1");
            claim(args);
            args.put("title",i<30?scenarios[i]:"业务处理"+i);
            args.put("description","校验输入后执行服务");
            catalog.write("update_knowledge",args,APP);
            if(b==0 && i<30) expected.add(args.get("entryId"));
        }
        long[] times=new long[90];
        for(int i=0;i<times.length;i++) {
            int k=i%30;
            long start=System.nanoTime();
            var page=catalog.read("search_catalog",Map.of("query",scenarios[k]+"为什么失败","limit",5));
            times[i]=(System.nanoTime()-start)/1000000;
            assertThat(page.get("items").toString()).contains((String)expected.get(k));
        }
        Arrays.sort(times);
        System.out.println("CATALOG 1500 bindings, 90 queries, p95Ms="+times[85]);
        assertThat(catalog.read("search_catalog",Map.of("query","不存在的商品"))).containsEntry("total",0);
        assertThat(catalog.read("search_catalog",Map.of("query","业务处理","offset",10))).containsEntry("nextOffset",20);
    }
}
