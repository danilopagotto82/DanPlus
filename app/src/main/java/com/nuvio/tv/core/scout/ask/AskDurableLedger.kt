package com.nuvio.tv.core.scout.ask

import java.io.File
import java.io.RandomAccessFile
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.CRC32

/**
 * Offline reservation journal. No transport authority, pricing or billing proof is implied.
 * One installation-wide token ceiling; no provider/key rotation can replenish it.
 * Caller must use a dedicated directory under noBackupFilesDir, never a shared backup.
 * Explicit initialization is separate from opening: missing or corrupt state fails closed.
 * Every transition is appended and synced before returning. Ambiguous reservations stay held.
 */
internal class AskDurableLedger private constructor(private val directory: File) {
    private val journal = File(directory, "ledger.v1")
    private val guard = File(directory, "ledger.lock")
    private val seal = File(directory, "ledger.seal")
    internal enum class State { RESERVED, UNKNOWN, MEASURED }
    internal enum class Decision { RESERVED, DUPLICATE, CONFLICT, BLOCKED, UNAVAILABLE }
    internal data class Entry(val provider: AskProvider, val ceiling: Long,
                              val state: State, val measured: Long? = null)
    internal data class Snapshot(val limit: Long, val entries: Map<UUID, Entry>) {
        val committed: Long get() = entries.values.fold(0L) { sum, item ->
            Math.addExact(sum, if (item.state == State.MEASURED)
                maxOf(item.ceiling, requireNotNull(item.measured)) else item.ceiling)
        }
    }
    companion object {
        private const val MAX_BYTES = 4L * 1024 * 1024
        private const val MAX_RECORDS = 20_000
        private val mutex = Any()
        // Production initialization is deliberately limited to zero.
        fun initializeBlocked(directory: File): AskDurableLedger = initialize(directory, 0)
        // Positive ceilings are synthetic fixture values, not spend authorization.
        internal fun initializeFixture(directory: File, limit: Long): AskDurableLedger =
            initialize(directory, limit)
        fun open(directory: File): AskDurableLedger = AskDurableLedger(directory)
        private fun initialize(directory: File, limit: Long): AskDurableLedger {
            require(limit >= 0)
            // Never recreate an existing/missing journal in an already provisioned directory.
            check(directory.mkdir()) { "Ledger initialization refused" }
            val ledger = AskDurableLedger(directory)
            synchronized(mutex) {
                check(ledger.guard.createNewFile())
                check(ledger.journal.createNewFile())
                check(ledger.seal.createNewFile())
                RandomAccessFile(ledger.guard, "rw").use { lock ->
                    lock.channel.lock().use {
                        RandomAccessFile(ledger.journal, "rw").use { ledger.append(it, "V1|$limit") }
                    }
                }
            }
            return ledger
        }
        private fun crc(value: String): String = CRC32().apply {
            update(value.toByteArray(Charsets.US_ASCII))
        }.value.toString(16)
    }

    private fun <T> access(block: (RandomAccessFile, Snapshot) -> T): T = synchronized(mutex) {
        check(directory.isDirectory && guard.isFile && journal.isFile && seal.isFile) { "Ledger unavailable" }
        RandomAccessFile(guard, "rw").use { lock ->
            lock.channel.lock().use {
                check(journal.isFile) { "Ledger unavailable" }
                RandomAccessFile(journal, "rw").use { file -> block(file, read(file)) }
            }
        }
    }

    private fun append(file: RandomAccessFile, body: String) {
        val bytes = ("$body|${crc(body)}\n").toByteArray(Charsets.US_ASCII)
        check(file.length() + bytes.size <= MAX_BYTES) { "Ledger full" }
        file.seek(file.length())
        file.write(bytes)
        file.fd.sync()
        // A crash between journal and seal commits deliberately leaves the ledger unavailable.
        // Never repair a mismatch by accepting a shorter journal.
        RandomAccessFile(seal, "rw").use { target ->
            target.setLength(0)
            target.write(fingerprint(file))
            target.fd.sync()
        }
    }

    private fun fingerprint(file: RandomAccessFile): ByteArray {
        check(file.length() in 1..MAX_BYTES)
        val digest = MessageDigest.getInstance("SHA-256")
        file.seek(0)
        val buffer = ByteArray(8192)
        var remaining = file.length()
        while (remaining > 0) {
            val count = minOf(remaining, buffer.size.toLong()).toInt()
            file.readFully(buffer, 0, count)
            digest.update(buffer, 0, count)
            remaining -= count
        }
        return java.nio.ByteBuffer.allocate(40).putLong(file.length()).put(digest.digest()).array()
    }

    private fun verifySeal(file: RandomAccessFile) {
        check(seal.isFile && seal.length() == 40L) { "Ledger seal unavailable" }
        check(MessageDigest.isEqual(seal.readBytes(), fingerprint(file))) { "Ledger seal mismatch" }
    }

    private fun read(file: RandomAccessFile): Snapshot {
        verifySeal(file)
        check(file.length() in 1..MAX_BYTES)
        val bytes = ByteArray(file.length().toInt())
        file.seek(0)
        file.readFully(bytes)
        check(bytes.last() == 10.toByte() && bytes.all { it == 10.toByte() || it.toInt() in 32..126 })
        val lines = bytes.toString(Charsets.US_ASCII).dropLast(1).split('\n')
        check(lines.size <= MAX_RECORDS)
        fun fields(line: String): List<String> {
            val p = line.split('|')
            check(p.size >= 3 && crc(p.dropLast(1).joinToString("|")) == p.last())
            return p.dropLast(1)
        }
        val header = fields(lines.first())
        check(header.size == 2 && header[0] == "V1")
        val limit = header[1].toLong().also { check(it >= 0) }
        val entries = linkedMapOf<UUID, Entry>()
        var committed = 0L
        for (line in lines.drop(1)) {
            val p = fields(line)
            check(p.size >= 2)
            val id = UUID.fromString(p[1])
            check(id.toString() == p[1])
            when (p[0]) {
                "R" -> {
                    check(p.size == 4 && id !in entries)
                    val provider = AskProvider.valueOf(p[2])
                    val ceiling = p[3].toLong()
                    check(ceiling > 0 && committed <= limit && ceiling <= limit - committed)
                    entries[id] = Entry(provider, ceiling, State.RESERVED)
                    committed = Math.addExact(committed, ceiling)
                }
                "U" -> {
                    check(p.size == 2)
                    val old = entries.getValue(id)
                    check(old.state == State.RESERVED)
                    entries[id] = old.copy(state = State.UNKNOWN)
                }
                "M" -> {
                    check(p.size == 3)
                    val old = entries.getValue(id)
                    val measured = p[2].toLong()
                    check(old.state != State.MEASURED && measured >= 0)
                    committed = Math.addExact(committed, maxOf(0L, measured - old.ceiling))
                    entries[id] = old.copy(state = State.MEASURED, measured = measured)
                }
                else -> error("Invalid ledger record")
            }
        }
        return Snapshot(limit, entries)
    }

    // This decision describes a local reservation only, never permission to transmit.
    fun reserve(id: UUID, provider: AskProvider, ceiling: Long?): Decision =
        runCatching {
            access { file, snapshot ->
                if (ceiling == null || ceiling <= 0) return@access Decision.BLOCKED
                val prior = snapshot.entries[id]
                if (prior != null) return@access if (prior.provider == provider && prior.ceiling == ceiling)
                    Decision.DUPLICATE else Decision.CONFLICT
                val used = snapshot.committed
                if (used > snapshot.limit || ceiling > snapshot.limit - used ||
                    snapshot.entries.size >= MAX_RECORDS / 3 - 1) return@access Decision.BLOCKED
                append(file, "R|$id|${provider.name}|$ceiling")
                Decision.RESERVED
            }
        }.getOrDefault(Decision.UNAVAILABLE)

    fun markUnknown(id: UUID): Boolean = runCatching {
        access { file, snapshot ->
            val prior = snapshot.entries[id] ?: return@access false
            if (prior.state == State.UNKNOWN) return@access true
            if (prior.state != State.RESERVED) return@access false
            append(file, "U|$id")
            true
        }
    }.getOrDefault(false)

    fun settle(id: UUID, measured: Long?): Boolean = runCatching {
        access { file, snapshot ->
            val prior = snapshot.entries[id] ?: return@access false
            if (measured == null || measured < 0) return@access false
            if (prior.state == State.MEASURED) return@access prior.measured == measured
            Math.addExact(snapshot.committed, maxOf(0L, measured - prior.ceiling))
            append(file, "M|$id|$measured")
            true
        }
    }.getOrDefault(false)

    fun snapshot(): Snapshot? = runCatching { access { _, snapshot -> snapshot } }.getOrNull()
}
