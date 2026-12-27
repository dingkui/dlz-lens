package com.dlz.lens.admin.workspace;

import com.dlz.lens.admin.analysis.BusinessRouteService;
import com.dlz.lens.admin.analysis.StoryCompiler;
import com.dlz.lens.admin.feature.SqlDigest;
import com.dlz.lens.admin.model.RequestTrace;
import com.dlz.lens.admin.model.SqlRecord;
import com.dlz.lens.protocol.model.ExecuteType;
import java.util.*;

/** Immutable derivations for one revision of a retained execution. Never put bound values in summaries. */
final class ExecutionView {
    record Sql(String eventId,String digestId,String template,String dataSource,String operation,
               long costMs,Map<String,String> tables,String location) {}
    final String entry,story,kind,issueKey,focus,location;
    final List<String> facts = new ArrayList<>();
    final List<Sql> sql = new ArrayList<>();
    final Set<String> rolledBack = new LinkedHashSet<>();
    final Map<String,String> steps;
    final long watermark;

    static String text(Object value) { return Objects.toString(value,""); }
    static String key(String... parts) { return StoryCompiler.hash(String.join("\u001f",parts)); }
    static String location(SqlRecord event) {
        if(event==null || event.getCaller()==null) return "";
        var c=event.getCaller();
        String name=text(c.getFileName());
        if(name.isBlank()) name=text(c.getSimpleClassName());
        return name+(c.getLineNumber()>0?":"+c.getLineNumber():"");
    }
    static String digest(RequestTrace trace, SqlRecord event) {
        return key(text(trace.getAppName()),text(event.getDataSourceName()),
                SqlDigest.normalizeForFingerprint(text(event.getSql())));
    }
    static String template(SqlRecord record) {
        return com.dlz.lens.protocol.transport.ParameterPolicy.template(text(record.getSql()));
    }
    static boolean sql(SqlRecord r) { return r.getType()!=null && r.getType().isSql(); }

    ExecutionView(RequestTrace t, StoryCompiler compiler, long slow, long sequence) {
        watermark=sequence;
        entry=BusinessCatalog.entryId(t);
        story=t.getCatalogPathId()!=null && t.isEvidenceFinalized() && t.isBaselineEligible()
                && (t.getRouteTemplate()!=null || t.getEntryClassName()!=null) ? key(entry,t.getCatalogPathId()):"";
        var records=t.getRecords();
        steps=story.isEmpty()?Map.of():compiler.eventSteps(records);
        SqlRecord failure=null, longest=null;
        Map<String,List<String>> writes=new HashMap<>();
        Map<String,List<Sql>> groups=new LinkedHashMap<>();
        boolean rollback=false;
        for(SqlRecord r:records) {
            if(!r.isSuccess() && failure==null) failure=r;
            if(r.getType()!=ExecuteType.TX && (longest==null || r.getCostMs()>longest.getCostMs())) longest=r;
            String op=text(r.getOperationType()).toUpperCase(Locale.ROOT), tx=text(r.getTransactionId());
            if(r.getType()==ExecuteType.TX) {
                if("ROLLBACK".equals(op) && r.isSuccess()) {
                    rollback=true;
                    if(!tx.isBlank() && t.isEvidenceFinalized() && t.isBaselineEligible()) rolledBack.addAll(writes.getOrDefault(tx,List.of()));
                }
                if(Set.of("BEGIN","COMMIT","ROLLBACK","ROLLBACK_SAVEPOINT").contains(op)) writes.remove(tx);
            }
            if(!sql(r) || r.getSql()==null || r.getId()==null) continue;
            if(op.isEmpty()) op=r.getType().name();
            if(!tx.isBlank() && r.isSuccess() && Set.of("UPDATE","INSERT","DELETE","MERGE").contains(op))
                writes.computeIfAbsent(tx,k->new ArrayList<>()).add(r.getId());
            String ds=text(r.getDataSourceName());
            Map<String,String> tables=new LinkedHashMap<>();
            for(String table: BusinessRouteService.tables(r.getSql()))
                tables.put(key(text(t.getAppName()),ds,table.toLowerCase(Locale.ROOT)),table);
            Sql hit=new Sql(r.getId(),digest(t,r),template(r),ds,op,Math.max(0,r.getCostMs()),tables,location(r));
            sql.add(hit);
            groups.computeIfAbsent(hit.digestId(), k->new ArrayList<>()).add(hit);
        }
        String error=text(t.getRequestErrorType());
        boolean business="BusinessFailure".equals(error);
        boolean failed=rollback || business || !error.isEmpty() || t.isHasError() || t.getHttpStatus()>=400 || failure!=null;
        boolean isSlow=t.getTotalCostMs()>=slow || t.isHasSlowSql() || (longest!=null && longest.isSlowSql());
        kind=business?"BUSINESS_FAILURE":failed?"ERROR":isSlow?"SLOW":"";
        String event="",pos="",signature=kind;
        if(rollback) facts.add("事务回滚");
        if(failed) {
            if(error.isEmpty() && failure!=null) error=text(failure.getErrorType());
            if(error.isEmpty() && t.getHttpStatus()>=400) error="HTTP "+t.getHttpStatus();
            if(error.isEmpty() && !rollback) error="执行失败";
            if(business) {
                facts.add("业务失败");
                if(t.getHttpStatus()>0) facts.add("HTTP "+t.getHttpStatus());
                if(!text(t.getRequestErrorMessage()).isBlank()) facts.add(t.getRequestErrorMessage());
            } else if(!error.isEmpty()) facts.add(error);
            signature=business?key(error,text(t.getRequestErrorMessage())):error;
            if(failure!=null) {event=text(failure.getId()); pos=location(failure);}
            else if(rollback && (t.getRequestExceptionDetails()==null || t.getRequestExceptionDetails().isEmpty())) {
                for(var r:records) if(r.getType()==ExecuteType.TX && "ROLLBACK".equals(r.getOperationType())) {
                    event=text(r.getId());pos=location(r);
                }
            }
            if(t.getRequestExceptionDetails()!=null && !t.getRequestExceptionDetails().isEmpty()) {
                var frames=t.getRequestExceptionDetails().get(0).getStack();
                if(frames!=null && !frames.isEmpty()) {
                    var frame=frames.get(0);
                    if(frame.getFileName()!=null) pos=frame.getFileName()+":"+frame.getLineNumber();
                }
            }
        }
        var repeat=groups.values().stream().max(Comparator.comparingInt(List::size)).orElse(List.of());
        if(repeat.size()>1) {
            facts.add("同一 SQL 模板执行 "+repeat.size()+" 次");
            if(!failed) {var hit=repeat.get(0); event=hit.eventId(); pos=hit.location(); signature=hit.digestId();}
        }
        if(isSlow && longest!=null && (longest.getType()==ExecuteType.HTTP || longest.isSlowSql())) {
            facts.add((longest.getType()==ExecuteType.HTTP?"外部调用":sql(longest)?"SQL":"调用")+"耗时 "+longest.getCostMs()+" ms");
            if(!failed && event.isEmpty()) {
                event=text(longest.getId()); pos=location(longest);
                signature=sql(longest)?digest(t,longest):text(longest.getSql());
            }
        }
        if(isSlow && facts.isEmpty()) facts.add("执行耗时 "+t.getTotalCostMs()+" ms");
        if(!t.isBaselineEligible()) facts.add(t.isCompleted()?"采集不完整":"执行中");
        focus=event;
        location=pos;
        issueKey=kind.isEmpty()?"":key(entry,kind,signature,pos);
    }

    void describe(Map<String,Object> out) {
        out.put("entryId",entry); out.put("storyId",story); out.put("kind",kind);
        out.put("facts",facts); out.put("issueKey",issueKey); out.put("location",location);
        out.put("focusEventId",focus);
    }
}
