package com.nuvio.tv.core.ordemcerta;
/** Conservative local grant validity, never extends OAuth expiry or original grant. */
public final class OcGrantLease {
 private OcGrantLease(){}
 public static boolean valid(long issued,long until,long now){
  return issued>0&&until>issued&&until-issued<=OcRefreshEnvelope.MAX_GRANT_MS&&now>=issued&&now<until;
 }
 public static long deadline(long issued,long until,long wall,long elapsed,long oauth){
  if(!valid(issued,until,wall)||elapsed<0||oauth<=elapsed)return 0L;
  long remaining=until-wall;
  if(elapsed>Long.MAX_VALUE-remaining)return 0L;
  return Math.min(oauth,elapsed+remaining);
 }
 public static boolean retained(boolean bound,boolean revoked,boolean valid,boolean hasSession,boolean refreshing){
  return bound&&!revoked&&valid&&(hasSession||refreshing);
 }
}
