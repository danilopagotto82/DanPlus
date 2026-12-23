package com.nuvio.tv.core.ordemcerta

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import com.nuvio.tv.BuildConfig
import com.nuvio.tv.MainActivity
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/** Candidate only: no callback data is logged, saved, or forwarded to general deep links. */
@AndroidEntryPoint
class OcOAuthCallbackActivity : ComponentActivity() {
    @Inject internal lateinit var runtime: OcFamilyAccessRuntime
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val raw = intent?.takeIf { it.action == Intent.ACTION_VIEW }?.dataString
        setIntent(Intent())
        if (OcCompactRemoteBinding.homologated && OcCallbackVariantPolicy.allows(BuildConfig.APPLICATION_ID,
                BuildConfig.FLAVOR, BuildConfig.BUILD_TYPE, BuildConfig.DEBUG, BuildConfig.SIGNATURE_LAB) && savedInstanceState == null &&
            raw != null && runtime.acceptCompactCallback(raw)) {
            startActivity(Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        }
        finish()
    }
}
