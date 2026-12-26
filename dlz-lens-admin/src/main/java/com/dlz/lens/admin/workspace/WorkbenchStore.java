package com.dlz.lens.admin.workspace;

import com.dlz.lens.admin.persistence.EvidenceDatabase;
import com.fasterxml.jackson.databind.*;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/** Stores small, versioned workbench documents separately from event retention. */
public final class WorkbenchStore {
    private static final ObjectMapper JSON=new ObjectMapper().disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
    private final EvidenceDatabase db;
    private final String namespace;
    private final Map<String,String> memory=new ConcurrentHashMap<>();
    public WorkbenchStore(EvidenceDatabase db,String name) { this.db=db; this.namespace="workbench-"+name; }
    public static String encode(Object value) {
        try { return JSON.writeValueAsString(value); } catch(IOException ex) {throw new IllegalStateException(ex);}
    }
    public static <T> T decode(String value,Class<T> type) {
        try { return value==null?null:JSON.readValue(value,type); } catch(IOException ex) {throw new IllegalStateException(ex);}
    }
    public void put(String key,Object value) {
        String json=encode(value);
        if(db==null) memory.put(key,json);
        else db.put(namespace,key,json,System.currentTimeMillis());
    }
    public void remove(String key) {
        if(db==null) memory.remove(key); else db.delete(namespace,key);
    }
    public <T> T get(String key,Class<T> type) {return decode(db==null?memory.get(key):db.get(namespace,key),type);}
    public <T> Map<String,T> all(Class<T> type) {
        Map<String,T> result=new LinkedHashMap<>();
        if(db==null) memory.forEach((k,v)->result.put(k,decode(v,type)));
        else for(var d:db.list(namespace,100000)) result.put(d.getId(),decode(d.getJson(),type));
        return result;
    }
}
