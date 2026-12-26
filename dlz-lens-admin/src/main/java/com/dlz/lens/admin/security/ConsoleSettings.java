package com.dlz.lens.admin.security;

import com.dlz.lens.admin.persistence.EvidenceDatabase;
import com.dlz.lens.admin.workspace.WorkbenchStore;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import java.security.*;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.util.*;

/** Shared by all REST filters, session checks and WebSocket handshakes of one Admin. */
public final class ConsoleSettings {
    private record Password(byte[] salt, byte[] hash,long version) {}
    public record Mcp(boolean enabled,long revision) {}
    private volatile Password password;
    private volatile Mcp mcp=new Mcp(true,0);
    private WorkbenchStore store;
    private String userKey;
    public synchronized void initialize(EvidenceDatabase db,String account,boolean managed) {
        store=new WorkbenchStore(db,"settings");
        userKey="password-"+UUID.nameUUIDFromBytes(Objects.toString(account,"").getBytes(java.nio.charset.StandardCharsets.UTF_8));
        if(managed) password=store.get(userKey,Password.class);
        mcp=Objects.requireNonNullElse(store.get("mcp",Mcp.class),mcp);
    }
    public Mcp mcp(){return mcp;}
    public synchronized Mcp toggle(boolean enabled,long revision) {
        if(mcp.revision()!=revision) throw new ResponseStatusException(HttpStatus.CONFLICT);
        var updated=new Mcp(enabled,revision+1);
        store.put("mcp",updated); mcp=updated; return updated;
    }
    public long version(){var saved=password;return saved==null?0:saved.version();}
    public boolean matches(String configured,String supplied) {
        if(supplied==null || supplied.length()>1024) return false;
        Password saved=password;
        if(saved==null) return MessageDigest.isEqual(configured.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                supplied.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        return MessageDigest.isEqual(saved.hash(),derive(supplied,saved.salt()));
    }
    public synchronized void change(String configured,String old,String next) {
        if(!matches(configured,old)) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        if(next==null || next.length()<8 || next.length()>256 || next.isBlank() || next.equals(old))
            throw new IllegalArgumentException();
        byte[] salt=new byte[16];new SecureRandom().nextBytes(salt);
        var updated=new Password(salt,derive(next,salt),version()+1);
        store.put(userKey,updated); password=updated;
    }
    private byte[] derive(String value,byte[] salt) {
        var key=new PBEKeySpec(value.toCharArray(),salt,600000,256);
        try {return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(key).getEncoded();}
        catch(GeneralSecurityException e){throw new IllegalStateException(e);}
        finally {key.clearPassword();}
    }
}
