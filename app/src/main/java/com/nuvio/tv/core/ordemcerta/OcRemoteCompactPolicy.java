package com.nuvio.tv.core.ordemcerta;

import java.security.MessageDigest;

public final class OcRemoteCompactPolicy {
    private OcRemoteCompactPolicy() {}
    public static boolean hash(String s) { return s != null && s.matches("[a-f0-9]{64}"); }
    public static boolean withdraw(int status) { return status==401 || status==403 || status==404 || status==410; }
    public static boolean retryManifest(int status, boolean retried) { return status==409 && !retried; }
    public static long deadline(long serverUntil, long wallNow, long elapsedNow, long oauthUntil) {
        if (wallNow<=0 || elapsedNow<0 || serverUntil<=wallNow || oauthUntil<=elapsedNow) return 0;
        long remaining=Math.min(300000L,serverUntil-wallNow);
        if (elapsedNow>Long.MAX_VALUE-remaining) return 0;
        return Math.min(elapsedNow+remaining,oauthUntil);
    }
    public static boolean match(String approved,String version,String headerManifest,String headerVersion,String etag,boolean manifest) {
        return hash(approved) && hash(version) && approved.equals(headerManifest) && version.equals(headerVersion)
            && ("\""+(manifest?approved:version)+"\"").equals(etag);
    }
    public static boolean visible(long expiry,long elapsed,boolean bound,boolean withdrawn) {
        return bound && !withdrawn && expiry>elapsed && elapsed>=0;
    }
    public static String digest(byte[] b) {
        try {
            byte[] bytes=MessageDigest.getInstance("SHA-256").digest(b);
            StringBuilder s=new StringBuilder(64);
            for(byte x:bytes) s.append(String.format(java.util.Locale.ROOT,"%02x",x&255));
            return s.toString();
        } catch(java.security.GeneralSecurityException e) { throw new IllegalStateException(e); }
    }
}
