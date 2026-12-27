package com.nuvio.tv.ui.screens.settings

import android.graphics.Bitmap
import android.os.SystemClock
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import com.nuvio.tv.BuildConfig
import com.nuvio.tv.R
import com.nuvio.tv.core.auth.AuthManager
import com.nuvio.tv.core.qr.QrCodeGenerator
import com.nuvio.tv.core.ratinglimit.RatingLimitGate
import com.nuvio.tv.core.scout.ask.AskKeyOwner
import com.nuvio.tv.core.scout.ask.AskKeyVault
import com.nuvio.tv.core.scout.ask.AskLanPairingServer
import com.nuvio.tv.core.scout.ask.CredentialPairingSession
import com.nuvio.tv.core.scout.ask.CredentialPairingTarget
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface CredentialLanEntryPoint {
    fun askKeyVault(): AskKeyVault
    fun authManager(): AuthManager
    fun ratingLimitGate(): RatingLimitGate
}

/** Shared local QR panel for credential settings. A target adapter alone decides validation/storage. */
@Composable
internal fun CredentialLanKeyPanel(
    target: CredentialPairingTarget,
    onAccepted: (String, () -> Boolean) -> Unit,
    onCancel: () -> Unit,
    cancelLabelRes: Int = R.string.action_cancel
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val latestCancel by rememberUpdatedState(onCancel)
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) latestCancel()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val context = LocalContext.current.applicationContext
    val entry = remember(context) { EntryPointAccessors.fromApplication(context,CredentialLanEntryPoint::class.java) }
    val vault = remember(entry) { entry.askKeyVault() }
    val auth = remember(entry) { entry.authManager() }
    val rating = remember(entry) { entry.ratingLimitGate() }
    var owner by remember(target) { mutableStateOf<AskKeyOwner?>(null) }
    var account by remember(target) { mutableStateOf<String?>(null) }
    var session by remember(target) { mutableStateOf<CredentialPairingSession?>(null) }
    var qr by remember(target) { mutableStateOf<Bitmap?>(null) }
    var pending by remember(target) { mutableStateOf<String?>(null) }
    var status by remember(target) { mutableStateOf(R.string.credential_lan_preparing) }
    var done by remember(target) { mutableStateOf(false) }

    fun authorized(captured: AskKeyOwner?, expectedAccount: String?): Boolean =
        (BuildConfig.DANPLUS_ASK_LAN_PAIRING_LAB_ENABLED || BuildConfig.DANPLUS_ASK_LAN_PAIRING_PRIVATE_ENABLED) && captured != null && captured.profileId == 1 &&
            vault.ownerCurrent(captured) && rating.limitFor(1) == null &&
            expectedAccount != null && auth.currentUserId == expectedAccount && auth.hasLiveSession()

    LaunchedEffect(target) {
        val captured = vault.captureOwner()
        val expectedAccount = auth.currentUserId
        if (!authorized(captured,expectedAccount) || captured == null) {
            status = R.string.credential_lan_unavailable
            return@LaunchedEffect
        }
        owner = captured
        account = expectedAccount
        val now = SystemClock.elapsedRealtime()
        val deadline = now + CredentialPairingSession.TTL_MS
        val current = CredentialPairingSession.issue(captured,target,now)
        if (current == null) { status = R.string.credential_lan_unavailable; return@LaunchedEffect }
        session = current
        val offer = current.offer(captured,now)
        var listener: AskLanPairingServer? = null
        try {
            if (offer == null) { status = R.string.credential_lan_unavailable; return@LaunchedEffect }
            withContext(Dispatchers.IO) { listener = AskLanPairingServer.startLocal(context,offer,deadline) }
            val local = listener
            if (local == null || !authorized(captured,expectedAccount)) {
                status = R.string.credential_lan_unavailable
                return@LaunchedEffect
            }
            qr = try { local.qr(offer)?.let { QrCodeGenerator.generate(it) } }
                finally { offer.keyMaterial.fill(0) }
            if (qr == null) { status = R.string.credential_lan_unavailable; return@LaunchedEffect }
            status = R.string.credential_lan_wait
            while (!done && SystemClock.elapsedRealtime() < deadline && authorized(captured,expectedAccount) && local.isAlive) {
                local.take()?.let { received ->
                    pending = received
                    qr = null
                    status = R.string.credential_lan_received
                }
                delay(250)
            }
            if (!done) status = if (SystemClock.elapsedRealtime() >= deadline)
                R.string.credential_lan_expired else R.string.credential_lan_unavailable
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { status = R.string.credential_lan_unavailable }
        finally {
            qr = null; pending = null; current.revoke(); session = null
            offer?.keyMaterial?.fill(0)
            withContext(NonCancellable + Dispatchers.IO) { listener?.closeLocal() }
        }
    }

    qr?.let {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Box(Modifier.background(Color.White, RoundedCornerShape(12.dp)).padding(10.dp)) {
                Image(bitmap = it.asImageBitmap(), contentDescription = stringResource(R.string.credential_lan_start),
                    modifier = Modifier.size(200.dp))
            }
        }
    }
    Text(stringResource(status))
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (pending != null) SettingsDialogActionButton(
            text = stringResource(R.string.credential_lan_confirm), enabled = !done,
            onClick = {
                val captured = owner
                val expectedAccount = account
                val admission = { authorized(captured,expectedAccount) }
                val reply = pending
                val value = if (reply != null && admission())
                    session?.acceptReply(captured,SystemClock.elapsedRealtime(),true,reply) else null
                done = true; pending = null; qr = null
                if (value == null) status = R.string.credential_lan_unavailable
                else onAccepted(value,admission)
            }
        )
        SettingsDialogActionButton(text = stringResource(cancelLabelRes), enabled = true, onClick = onCancel)
    }
}
