package com.nuvio.tv.core.backup

import android.content.Context
import androidx.lifecycle.viewModelScope
import com.nuvio.tv.ui.screens.backup.BackupDialog
import com.nuvio.tv.ui.screens.backup.BackupPinStep
import com.nuvio.tv.ui.screens.backup.BackupViewModel
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class PortableBackupEnvelopeTest {
    private val pin = "531602947284"
    private val document = BackupDocument(
        BackupHeader(
            createdAtMs = 1_762_600_000_000L,
            appVersion = "2.1.2",
            device = BackupDevice("Test", "Private device", 30),
            profileNames = listOf("Private profile"),
            parts = setOf(BackupPart.SETTINGS)
        ),
        mapOf(BackupPart.SETTINGS to listOf(BackupEntry(
            BackupStoreKind.PROFILE_STORE, "scout", 1, mapOf("key" to BackupValue.Text("Private setting"))
        )))
    )

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun portablePinMismatchDismissalAndCancelledPickerNeverOpenAProvider() = runBlocking {
        val context = mockk<Context>(relaxed = true)
        val backupFiles = mockk<BackupFiles> { every { list() } returns emptyList() }
        val manager = mockk<BackupManager> {
            every { files } returns backupFiles
            every { includeSecrets } returns MutableStateFlow(false)
            every { lastBackupMs } returns MutableStateFlow(0L)
            every { received } returns MutableStateFlow<PortableBackupInput?>(null)
        }
        val saved = BackupSaved(SavedBackup("1", "test.json", 0L, 0L), document)
        Dispatchers.setMain(Dispatchers.Unconfined)
        try {
            val vm = BackupViewModel(
                context,
                manager,
                mockk<OnlineBackupClient>(relaxed = true),
                mockk<DriveSyncRuntime>(relaxed = true)
            )
            try {
                vm.requestPortableExport(saved)
                vm.pinEntered(pin)
                vm.pinEntered(pin.reversed())
                assertNull((vm.state.value.pin as BackupPinStep.PortableExport).first)
                assertFalse(vm.state.value.busy)
                vm.dismissPin()
                assertNull(vm.state.value.pin)
                assertNull(vm.state.value.pinError)
                vm.requestPortableExport(saved)
                vm.pinEntered(pin)
                vm.pinEntered(pin)
                val ready = withTimeout(30_000L) { vm.state.first { !it.busy && it.dialog != null } }
                val exported = ready.dialog as BackupDialog.PortableExport
                val parsed = PortableBackupInput.parse(exported.payload) as PortableBackupInput.Encrypted
                assertEquals(document, PortableBackupEnvelope.open(parsed.box, pin))
                vm.exportPortable(null)
                assertNull(vm.state.value.dialog)
                assertFalse(vm.state.value.busy)
                verify(exactly = 0) { context.contentResolver }
            } finally {
                vm.viewModelScope.cancel()
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun encryptsProfileMetadataAndSettingsAndRestoresTheSameDocument() {
        val text = PortableBackupEnvelope.seal(document, pin)
        assertFalse(text.contains("Private"))
        val box = checkNotNull(PortableBackupEnvelope.inspect(text))
        assertEquals(document, PortableBackupEnvelope.open(box, pin))
        assertThrows(WrongBackupPinException::class.java) {
            PortableBackupEnvelope.open(box, "531602947285")
        }
    }

    @Test
    fun rejectsTamperingAndExcessiveKeyDerivationWork() {
        val text = PortableBackupEnvelope.seal(document, pin)
        val box = checkNotNull(PortableBackupEnvelope.inspect(text))
        val replacement = if (box.data.first() == 'A') 'B' else 'A'
        assertThrows(WrongBackupPinException::class.java) {
            PortableBackupEnvelope.open(box.copy(data = replacement + box.data.drop(1)), pin)
        }
        assertThrows(IllegalArgumentException::class.java) {
            PortableBackupEnvelope.inspect(JSONObject(text).put("iterations", Int.MAX_VALUE).toString())
        }
    }

    @Test
    fun legacyBackupRemainsRecognizableAndShortPinCannotExport() {
        assertNull(PortableBackupEnvelope.inspect(BackupFormat.encode(document)))
        assertThrows(IllegalArgumentException::class.java) { PortableBackupEnvelope.seal(document, "123456") }
    }
}
