package com.nuvio.tv.core.scout.ask

import java.io.File
import java.io.RandomAccessFile

/** Installation-local diagnostics, never proof of a provider's quota or cost. */
internal data class AskBudgetDiagnostic(
    val ledgerAvailable: Boolean,
    val committedTokens: Long?,
    val inputCharacters: Int,
    val authorizedTokens: Long = 0,
    val estimatedCost: Long? = null,
    val providerQuota: Long? = null,
    val allowed: Boolean = false
)

internal class AskLocalBudget(private val privateRoot: File) {
    companion object { private val mutex = Any() }
    private val directory = File(privateRoot, "scout_ai_ledger_v1")
    private val provisioned = File(privateRoot, "scout_ai_ledger_v1.provisioned")
    private val lockFile = File(privateRoot, "scout_ai_ledger_v1.lock")

    private fun snapshot(): AskDurableLedger.Snapshot? = synchronized(mutex) {
        runCatching {
            check(privateRoot.isDirectory)
            RandomAccessFile(lockFile, "rw").use { lock ->
                lock.channel.lock().use {
                    if (!provisioned.exists()) {
                        // Refuse pre-existing unmarked state, and persist the marker before initialization.
                        check(!directory.exists())
                        check(provisioned.createNewFile())
                        RandomAccessFile(provisioned, "rw").use { file ->
                            file.write(1)
                            file.fd.sync()
                        }
                        AskDurableLedger.initializeBlocked(directory)
                    }
                    check(provisioned.isFile && provisioned.length() == 1L &&
                        provisioned.readBytes().contentEquals(byteArrayOf(1)))
                    // Never recreate a missing or corrupt previously provisioned ledger.
                    AskDurableLedger.open(directory).snapshot()?.takeIf { it.limit == 0L }
                }
            }
        }.getOrNull()
    }

    // Character count is not a token estimate. No price, quota, or permission is fabricated.
    fun diagnostic(question: String): AskBudgetDiagnostic {
        val saved = snapshot()
        return AskBudgetDiagnostic(saved != null, saved?.committed, question.length)
    }
}
