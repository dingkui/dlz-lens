package com.dlz.lens.admin.workspace;

import com.dlz.lens.admin.ingestion.AdminEventProcessor;
import com.dlz.lens.admin.model.*;
import com.dlz.lens.admin.persistence.EvidenceDatabase;
import com.dlz.lens.protocol.model.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/** Example data lives in the workbench, separate from the real collector, heartbeats and event journal. */
final class WorkbenchDemo {
    static final String APP="lens-demo";
    static final String CLIENT="demo-01";
    static final String BUILD="demo-0.9.2";
    static boolean isSample(String app,String build) {
        return APP.equals(app) && (BUILD.equals(build) || (BUILD+"-fix").equals(build));
    }
    private final WorkbenchStore store;
    private final Map<String,RequestTrace> samples=new ConcurrentHashMap<>();

    WorkbenchDemo(AdminEventProcessor collector, EvidenceDatabase db, BusinessCatalog catalog) {
        store=new WorkbenchStore(db,"demo");
        Long now=store.get("initializedAt",Long.class);
        if(now==null) {
            now=System.currentTimeMillis();
            store.put("initializedAt",now);
        }
        // Three occurrences of one failure and a successful run from another build.
        createOrder("rollback",now-45000,320,1042,true);
        createOrder("rollback-2",now-90000,352,1067,true);
        createOrder("rollback-3",now-174000,286,1075,true);
        createOrder("commit",now-240000,268,1091,false);
        var slow=execution("repeated","GET","list",now-120000,2800);
        add(slow,8,ExecuteType.SELECT,"SELECT name FROM users WHERE id = ?",1042,"UserDao",31);
        add(slow,22,ExecuteType.SELECT,"SELECT COUNT(*) FROM orders WHERE user_id = ?",1042,"OrderMapper",26);
        add(slow,67,ExecuteType.SELECT,"SELECT id, total FROM orders WHERE user_id = ? LIMIT 50",1042,"OrderMapper",31);
        for(int i=0;i<48;i++) {
            var query=add(slow,140+i*51,ExecuteType.SELECT,"SELECT sku, quantity FROM order_items WHERE order_id = ?",
                    7682+i,"OrderMapper",42);
            query.setCostMs(49);
        }
        slow.setHasNPlusOne(true);
        var refused=execution("refused","POST","cancel",now-195000,68);
        refused.setRequestErrorType("BusinessFailure");
        refused.setRequestErrorMessage("订单已发货");
        add(refused,6,ExecuteType.SELECT,"SELECT status FROM orders WHERE id = ?",7682,"OrderDao",32);
        for(int i=0;i<3;i++) {
            var ok=execution("list-"+i,"GET","list",now-300000-i*27000,155+i*12);
            add(ok,8,ExecuteType.SELECT,"SELECT name FROM users WHERE id = ?",1042+i,"UserDao",31);
            add(ok,28,ExecuteType.SELECT,"SELECT id, total FROM orders WHERE user_id = ?",1042+i,"OrderMapper",31);
        }
        for(var t:List.copyOf(samples.values())) {
            if(Boolean.TRUE.equals(store.get(t.getStoryInstanceId(),Boolean.class))) {
                samples.remove(t.getStoryInstanceId());
                continue;
            }
            var engine=collector.getStoryEngine();
            var compiled=engine.getCompiler().compile(t,TraceEvidenceSupport.buildFor(t,engine.getBuildIdentity()));
            t.setCatalogPathId(compiled.getPathHash());
            t.setObservedFamilyId(compiled.getFamilyId());
            t.setObservedTypeId(compiled.getStoryTypeId());
            if(catalog!=null) catalog.observe(t,"DEMO");
        }
    }
    static BusinessCatalog.Revision entryDescription(RequestTrace t) {
        String[] text=switch(t.getEntryMethodName()) {
            case "create" -> new String[]{"创建订单","读取用户和商品，写入订单并设置收货地址。"};
            case "list" -> new String[]{"查询订单列表","按用户查询订单，可附带商品明细。"};
            default -> new String[]{"取消订单","检查发货状态，已发货的订单不能取消。"};
        };
        return new BusinessCatalog.Revision(0,text[0],text[1],"","demo","","DEMO","","","",t.getStartTime());
    }
    void describeSamples(Workbench wb) {
        for(var t:rows()) {
            var view=wb.view(t);
            if(view.story.isEmpty()) continue;
            String[] sample=switch(t.getEntryMethodName()) {
                case "create" -> t.getHttpStatus()==500
                        ? new String[]{"创建订单后回滚","写入订单后出现空指针异常，事务回滚。"}
                        : new String[]{"创建订单并提交","订单写入后事务提交。"};
                case "list" -> t.isHasNPlusOne()
                        ? new String[]{"逐单读取商品","查询列表后，为每笔订单分别查询商品明细。"}
                        : new String[]{"只返回订单","按用户读取订单列表。"};
                default -> new String[]{"订单已发货","拒绝本次取消请求，返回业务失败。"};
            };
            wb.notes.example(view.story,"",Map.of("title",sample[0],"result",sample[1]));
            for(var r:t.getRecords()) {
                String step=view.steps.get(r.getId());
                if(step==null||r.getCaller()==null) continue;
                String label=switch(r.getCaller().getFileName()) {
                    case "ItemDao.java" -> "读取商品价格";
                    case "UserDao.java" -> "读取当前用户";
                    case "OrderDao.java" -> r.getType()==ExecuteType.INSERT?"写入订单":"检查订单状态";
                    default -> "";
                };
                if(!label.isEmpty()) wb.notes.example(view.story,step,Map.of("label",label));
            }
        }
    }

    private void createOrder(String id,long start,int duration,int user,boolean rollback) {
        var t=execution(id,"POST","create",start,duration);
        if(id.equals("commit")) {
            t.setBuildId(BUILD+"-fix");
            t.setBuildVersion("0.9.2-fix");
        }
        add(t,5,ExecuteType.TX,"BEGIN",null,null,0);
        add(t,8,ExecuteType.SELECT,"SELECT name FROM users WHERE id = ?",user,"UserDao",31);
        for(int i=0;i<12;i++) {
            add(t,25+i*12,ExecuteType.SELECT,"SELECT id, price FROM products WHERE id = ?",391+i,"ItemDao",47);
        }
        add(t,210,ExecuteType.INSERT,"INSERT INTO orders (user_id, total) VALUES (?, 99.00)",user,"OrderDao",58);
        if(rollback) {
            var failure=add(t,duration-22,ExecuteType.METHOD,"OrderService.create",null,"OrderService",87);
            failure.setSuccess(false);
            failure.setErrorType("NullPointerException");
            failure.setErrorMessage("address is null");
            t.setRequestErrorType(failure.getErrorType());
            t.setRequestErrorMessage(failure.getErrorMessage());
            t.setHasError(true);
            t.setErrorCount(1);
            t.setHttpStatus(500);
        }
        add(t,duration-15,ExecuteType.TX,rollback?"ROLLBACK":"COMMIT",null,null,0);
    }

    Collection<RequestTrace> rows(){return samples.values();}
    RequestTrace get(String id){return samples.get(id);}
    void remove(String id){
        if(samples.containsKey(id)){
            store.put(id,true);
            samples.remove(id);
        }
    }

    private RequestTrace execution(String id,String method,String name,long start,int ms) {
        String key="lens-demo-"+id;
        var t=new RequestTrace(key);
        t.setAppName(APP);
        t.setInstanceId(CLIENT);
        t.setBuildId(BUILD);
        t.setBuildVersion("0.9.2");
        t.setBuildEnvironment("demo");
        t.setDistributedTraceId("demo-trace-"+id);
        t.setRequestMethod(method);
        t.setRouteTemplate("/order/"+name);
        t.setRequestUrl(t.getRouteTemplate());
        t.setEntryClassName("example.OrderController");
        t.setEntryMethodName(name);
        t.setStartTime(start);
        t.setEndTime(start+ms);
        t.setTotalCostMs(ms);
        t.setHttpStatus(200);
        t.setCompleted(true);
        t.setCompleteness(StoryCompleteness.COMPLETE);
        t.setEvidenceFinalized(true);
        samples.put(key,t);
        return t;
    }

    private static SqlRecord add(RequestTrace t,int at,ExecuteType type,String label,Integer arg,String file,int line){
        var r=new SqlRecord();
        r.setId(t.getStoryInstanceId()+"-"+at);
        r.setTraceId(t.getStoryInstanceId());
        r.setStoryInstanceId(t.getStoryInstanceId());
        r.setTimestamp(t.getStartTime()+at);
        r.setType(type);
        r.setOperationType(type==ExecuteType.TX?label:type.name());
        r.setSuccess(true);
        if(t.getEntryMethodName().equals("create")) r.setTransactionId("demo-tx");
        if(type!=ExecuteType.TX) r.setSql(label);
        if(type.isSql()) {
            r.setDataSourceName("demo");
            r.setCostMs(5);
            r.caseSql=new CaseSql(label.replace("?",String.valueOf(arg)),null);
        }
        if(file!=null){
            String method=t.getEntryMethodName();
            r.setCaller(new CallerInfo("example."+file,method,file+".java",line));
            r.setCallStack(List.of(new StackFrame("example."+file,method,file+".java",line),
                    new StackFrame("example.OrderController",method,"OrderController.java",26)));
        }
        t.addRecord(r);
        return r;
    }
}
