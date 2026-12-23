package com.nuvio.tv.core.ordemcerta

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Inject
import javax.inject.Singleton

/** A single owner-bound refresh record; no access token, PKCE verifier or plaintext stored. */
@Singleton
internal class OcRefreshStore @Inject constructor(@ApplicationContext context:Context) {
    private val file=AtomicFile(File(context.noBackupFilesDir,"oc-family-refresh-v1"))
    private var disabled=false
    private fun keyStore()=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
    private fun key(create:Boolean):SecretKey? {
        val ks=keyStore()
        (ks.getKey(ALIAS,null) as? SecretKey)?.let{return it}
        if(!create)return null
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore").run{
            init(KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true).build())
            generateKey()
        }
    }
    private fun replace(bytes:ByteArray):Boolean = try{
        val s=file.startWrite()
        try{s.write(bytes);file.finishWrite(s)}catch(e:Exception){file.failWrite(s);throw e}
        file.openRead().use{it.readBytes().contentEquals(bytes)}
    }catch(_:Exception){false}
    @Synchronized fun clear():Boolean {
        if(replace(byteArrayOf(0)))return true
        // If disk tombstone fails, destroy ONLY this component's dedicated key, making old ciphertext unreadable.
        return try{
            val ks=keyStore();if(ks.containsAlias(ALIAS))ks.deleteEntry(ALIAS)
            val ok=!ks.containsAlias(ALIAS);if(!ok)disabled=true
            ok
        }catch(_:Exception){disabled=true;false}
    }
    @Synchronized fun save(scope:String,r:OcRefreshEnvelope.Record,current:()->Boolean):Boolean{
        if(disabled||!current())return false
        val ok=try{
            val bytes=OcRefreshEnvelope.seal(checkNotNull(key(true)),scope,r,System.currentTimeMillis())
            replace(bytes)
        }catch(_:Exception){false}
        if(!ok||!current()){clear();return false}
        return true
    }
    /** Destructive logical take BEFORE network exchange: a crash or ambiguous response cannot replay a saved token. */
    @Synchronized fun take(scope:String,current:()->Boolean):OcRefreshEnvelope.Record?{
        if(disabled||!current())return null
        val r=try{
            val bytes=file.openRead().use{input->
                val b=ByteArray(4142);var n=0
                while(n<b.size){val got=input.read(b,n,b.size-n);if(got<0)break;n+=got}
                require(n<=4141);b.copyOf(n)
            }
            OcRefreshEnvelope.open(checkNotNull(key(false)),scope,bytes,System.currentTimeMillis())
        }catch(_:Exception){null}
        if(!clear()||!current())return null
        return r
    }
    companion object {private const val ALIAS="com.danplus.ordemcerta.family.refresh.v1"}
}
