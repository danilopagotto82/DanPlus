package com.nuvio.tv.core.ordemcerta;
/** Only two observed release identities. No debug/LAB/suffixed variants. */
public final class OcCallbackVariantPolicy {
    private OcCallbackVariantPolicy(){}
    public static boolean allows(String id,String flavor,String build,boolean debug,boolean signatureLab){
        if(debug||signatureLab)return false;
        return ("com.danplus.shield".equals(id)&&"full".equals(flavor)&&"release".equals(build)) ||
            ("com.danexus.tv.fire.debug".equals(id)&&"fullFire".equals(flavor)&&"fireOta".equals(build));
    }
}
