package com.nuvio.tv.core.ordemcerta;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

public final class OcRefreshEnvelope {
    private OcRefreshEnvelope() {}
    public static final long MAX_GRANT_MS=86400000L;
    public static final class Record {
        public final String token;
        public final long issued, until;
        public Record(String token,long issued,long until){this.token=token;this.issued=issued;this.until=until;}
    }
    public static boolean valid(Record r,long now){
        return r!=null && r.token!=null && r.token.matches("[!-~]{16,4096}") && r.issued>0 &&
            r.until>r.issued && r.until-r.issued<=MAX_GRANT_MS && now>=r.issued && now<r.until;
    }
    public static byte[] seal(SecretKey key,String scope,Record r,long now)throws GeneralSecurityException{
        if(!valid(r,now)||scope==null||scope.isEmpty()||scope.length()>4096)throw new GeneralSecurityException("Invalid envelope");
        byte[] token=r.token.getBytes(StandardCharsets.US_ASCII);
        byte[] plain=ByteBuffer.allocate(16+token.length).putLong(r.issued).putLong(r.until).put(token).array();
        try {
            Cipher c=Cipher.getInstance("AES/GCM/NoPadding");c.init(Cipher.ENCRYPT_MODE,key);
            c.updateAAD(scope.getBytes(StandardCharsets.UTF_8));
            byte[] iv=c.getIV(), encrypted=c.doFinal(plain);
            if(iv.length!=12)throw new GeneralSecurityException("Invalid IV");
            return ByteBuffer.allocate(1+iv.length+encrypted.length).put((byte)1).put(iv).put(encrypted).array();
        } finally {java.util.Arrays.fill(token,(byte)0);java.util.Arrays.fill(plain,(byte)0);}
    }
    public static Record open(SecretKey key,String scope,byte[] bytes,long now)throws GeneralSecurityException{
        if(bytes==null||bytes.length<61||bytes.length>4141||bytes[0]!=1||scope==null||scope.isEmpty()||scope.length()>4096)
            throw new GeneralSecurityException("Invalid envelope");
        Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE,key,new GCMParameterSpec(128,bytes,1,12));c.updateAAD(scope.getBytes(StandardCharsets.UTF_8));
        byte[] plain=c.doFinal(bytes,13,bytes.length-13);
        try {
            ByteBuffer b=ByteBuffer.wrap(plain);long issued=b.getLong(),until=b.getLong();
            byte[] t=new byte[b.remaining()];b.get(t);
            try {
                Record r=new Record(new String(t,StandardCharsets.US_ASCII),issued,until);
                if(!valid(r,now))throw new GeneralSecurityException("Expired or invalid");
                return r;
            }finally{java.util.Arrays.fill(t,(byte)0);}
        }finally{java.util.Arrays.fill(plain,(byte)0);}
    }
}
