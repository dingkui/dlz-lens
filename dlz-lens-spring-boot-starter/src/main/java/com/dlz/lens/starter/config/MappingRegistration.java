package com.dlz.lens.starter.config;

import lombok.extern.slf4j.Slf4j;

import com.dlz.lens.client.capture.CaptureSuppression;
import com.dlz.lens.client.config.LensClientProperties;
import com.dlz.lens.protocol.model.BuildIdentity;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.BeanFactory;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.*;

/**
 * 路由登记器：在应用就绪后（仅 {@code dlz.lens.catalog.register=true}）由后台守护线程把已解析的 MVC 路由与后台任务清单登记到 Admin 业务目录。
 *
 * <p>实现要点：MVC 可选，反射读取 handlerMapping 的映射（不创建 Controller 实例），过滤 Spring 内置处理器；后台任务来自 BackgroundTaskAdvisor.discoveredTasks；每 50 条分批 POST 到 Admin 的 {@code /entries} 端点并携带 Bearer Token；整个登记过程在 CaptureSuppression 下执行，异常只告警不影响业务。</p>
 */
@Slf4j
final class MappingRegistration {
    static void start(BeanFactory factory,LensClientProperties props,BuildIdentity build) {
        if(props.getToken()==null ||
                props.getServerEndpoint()==null || !props.getServerEndpoint().endsWith("/events")) return;
        Thread worker=new Thread(()->{
            try {
                CaptureSuppression.run(()->send(factory,props,build));
            } catch(Exception | LinkageError failure) {
                log.warn(
                        "[dlz-lens] mapping registration failed ({})",failure.getClass().getSimpleName());
            }
        },"lens-mapping-registration");
        worker.setDaemon(true);
        worker.start();
    }

    static List<Map<String,String>> collect(Object mapping) throws Exception {
        Map<?,?> handlers=(Map<?,?>)mapping.getClass().getMethod("getHandlerMethods").invoke(mapping);
        List<Map<String,String>> rows=new ArrayList<>();
        for(Map.Entry<?,?> h:handlers.entrySet()) {
            Object info=h.getKey(),handler=h.getValue();
            Class<?> type=(Class<?>)handler.getClass().getMethod("getBeanType").invoke(handler);
            if(type.getName().startsWith("org.springframework.")) continue;
            String name=((java.lang.reflect.Method)handler.getClass().getMethod("getMethod").invoke(handler)).getName();
            Object condition=info.getClass().getMethod("getMethodsCondition").invoke(info);
            Set<?> verbs=(Set<?>)condition.getClass().getMethod("getMethods").invoke(condition);
            Set<?> patterns=(Set<?>)info.getClass().getMethod("getPatternValues").invoke(info);
            for(Object pattern:patterns) for(Object verb:verbs) {
                Map<String,String> row=new LinkedHashMap<>();
                row.put("route",pattern.toString().isEmpty()?"/":pattern.toString());
                row.put("method",verb.toString());
                row.put("handler",type.getName()+"#"+name);
                rows.add(row);
            }
        }
        return rows;
    }

    private static void send(BeanFactory factory,LensClientProperties props,BuildIdentity build) throws Exception {
        List<Map<String,String>> rows=new ArrayList<>();
        if(factory.containsBean("requestMappingHandlerMapping"))
            rows.addAll(collect(factory.getBean("requestMappingHandlerMapping")));
        if(factory.containsBean("lensBackgroundTaskAdvisor")) {
            com.dlz.lens.starter.task.BackgroundTaskAdvisor advisor=factory.getBean(
                    "lensBackgroundTaskAdvisor",com.dlz.lens.starter.task.BackgroundTaskAdvisor.class);
            advisor.discoveredTasks().forEach((name,type)->{
                Map<String,String> row=new LinkedHashMap<>();
                row.put("route","/task/"+name);
                row.put("triggerType",type.name());
                row.put("method",type.name());
                row.put("handler",name);
                rows.add(row);
            });
        }
        Map<String,Object> data=new LinkedHashMap<>();
        data.put("appName",build.getAppName());
        data.put("buildId",build.getBuildId());
        data.put("environment",build.getEnvironment());
        data.put("gitCommit",build.getGitCommit());
        ObjectMapper mapper=new ObjectMapper();
        for(int i=0;i<rows.size();i+=50) {
            data.put("entries",rows.subList(i,Math.min(i+50,rows.size())));
            byte[] bytes=mapper.writeValueAsBytes(data);
            HttpURLConnection c=(HttpURLConnection)new URL(props.getServerEndpoint().replaceFirst("/events$","/entries")).openConnection();
            try {
                c.setConnectTimeout(2000);
                c.setReadTimeout(5000);
                c.setInstanceFollowRedirects(false);
                c.setDoOutput(true);
                c.setRequestMethod("POST");
                c.setRequestProperty("Authorization","Bearer "+props.getToken());
                c.setRequestProperty("Content-Type","application/json");
                try(java.io.OutputStream out=c.getOutputStream()){out.write(bytes);}
                if(c.getResponseCode()!=200) throw new java.io.IOException("Mapping registration rejected");
            } finally {c.disconnect();}
        }
    }
}
