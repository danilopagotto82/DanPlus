package com.nuvio.tv.core.backup

import org.json.JSONObject

/** Portable files expose only the format and authenticated ciphertext, including outside the app. */
internal object PortableBackupEnvelope {
    private const val FORMAT = "danplus-portable-backup"
    private const val RECOVERY_FORMAT = "danplus-drive-recovery"
    private const val ONLINE_FORMAT = "danplus-online-backup"
    private const val VERSION = 1
    private const val MAX_BACKUP_BYTES = 16 * 1024 * 1024
    const val MAX_FILE_BYTES = 24 * 1024 * 1024
    const val MIN_PIN_LENGTH = 12
    const val MIN_ONLINE_PIN_LENGTH = BackupCrypto.MIN_PIN_LENGTH
    const val MAX_ONLINE_BYTES = 16 * 1024 * 1024

    fun sealOnline(payload: String, pin: String): String {
        if (payload.toByteArray(Charsets.UTF_8).size > (MAX_ONLINE_BYTES / 4 * 3)) throw OnlineBackupTooLarge()
        return sealText(pin, ONLINE_FORMAT, MIN_ONLINE_PIN_LENGTH) { payload }.also(::checkOnlineSize)
    }

    fun openOnline(text: String, pin: String): String {
        checkOnlineSize(text)
        require(pin.length >= MIN_ONLINE_PIN_LENGTH && BackupCrypto.isValidPin(pin))
        return BackupCrypto.open(requireNotNull(inspect(text, ONLINE_FORMAT)), pin)
    }

    private fun checkOnlineSize(text: String) {
        if (text.toByteArray(Charsets.UTF_8).size > MAX_ONLINE_BYTES) throw OnlineBackupTooLarge()
    }

    fun seal(document: BackupDocument, pin: String): String = sealText(pin, FORMAT) { BackupFormat.encode(document) }

    fun sealRecovery(payload: String, pin: String): String = sealText(pin, RECOVERY_FORMAT) { payload }

    fun openRecovery(text: String, pin: String): String {
        require(BackupCrypto.isValidPin(pin) && pin.length >= MIN_PIN_LENGTH)
        require(text.toByteArray(Charsets.UTF_8).size <= MAX_FILE_BYTES)
        val plain = BackupCrypto.open(requireNotNull(inspect(text, RECOVERY_FORMAT)), pin)
        require(plain.toByteArray(Charsets.UTF_8).size <= MAX_BACKUP_BYTES)
        return plain
    }

    private inline fun sealText(pin: String, format: String, minimumPinLength: Int = MIN_PIN_LENGTH, encode: () -> String): String {
        require(BackupCrypto.isValidPin(pin) && pin.length >= minimumPinLength)
        val text = encode()
        require(text.toByteArray(Charsets.UTF_8).size <= MAX_BACKUP_BYTES)
        val box = BackupCrypto.seal(text, pin)
        return JSONObject().put("format", format).put("version", VERSION)
            .put("kdf", box.kdf).put("iterations", box.iterations)
            .put("salt", box.salt).put("iv", box.iv).put("data", box.data).toString()
    }

    /** A legacy Arc backup is passed to its existing decoder. */
    fun inspect(text: String): SealedBox? = inspect(text, FORMAT)

    private fun inspect(text: String, format: String): SealedBox? {
        val root = JSONObject(text)
        if (root.optString("format") != format) return null
        if (format == RECOVERY_FORMAT || format == ONLINE_FORMAT) {
            require(root.keys().asSequence().toSet() == setOf("format", "version", "kdf", "iterations", "salt", "iv", "data"))
            require(root.get("version") is Int && root.get("iterations") is Int)
        }
        require(root.getInt("version") == VERSION)
        val kdf = root.getString("kdf")
        require(kdf == "PBKDF2WithHmacSHA256" || kdf == "PBKDF2WithHmacSHA1")
        val iterations = root.getInt("iterations")
        require(iterations in 600_000..BackupCrypto.MAX_ITERATIONS)
        if (format == ONLINE_FORMAT) require(iterations == 600_000)
        val salt = root.getString("salt")
        val iv = root.getString("iv")
        val data = root.getString("data")
        require(salt.length == 24 && iv.length == 16 && data.length in 24..MAX_FILE_BYTES)
        return SealedBox(kdf, iterations, salt, iv, data)
    }

    fun open(box: SealedBox, pin: String): BackupDocument =
        BackupFormat.decode(BackupCrypto.open(box, pin))
}

internal sealed interface PortableBackupInput {
    data class Legacy(val document: BackupDocument) : PortableBackupInput
    data class Encrypted(val box: SealedBox) : PortableBackupInput

    companion object {
        fun parse(text: String): PortableBackupInput =
            PortableBackupEnvelope.inspect(text)?.let(::Encrypted) ?: Legacy(BackupFormat.decode(text))
    }
}
