package com.nuvio.tv.core.backup

import android.content.Context
import android.os.Build
import java.util.UUID

/** A separate installation ID: excluded from portable/manual backup and never overwritten on restore. */
internal object DeviceBackupLocalIdentity {
    @Synchronized
    fun get(context: Context, name: String? = null): DeviceBackupIdentity {
        val prefs = context.applicationContext.getSharedPreferences("device_backup_identity_v1", Context.MODE_PRIVATE)
        val id = prefs.getString("installation", null)
        val installation = id?.takeIf { runCatching { UUID.fromString(it).toString() == it }.getOrDefault(false) }
            ?: UUID.randomUUID().toString()
        fun label(value: String?, max: Int, fallback: String) =
            value.orEmpty().filterNot { it.isISOControl() }.trim().take(max).ifBlank { fallback }
        val device = BackupDevice(label(Build.MANUFACTURER,80,"Android"),
            label(Build.MODEL,120,"Android TV"), Build.VERSION.SDK_INT)
        val chosen = name?.trim() ?: prefs.getString("name", null) ?: device.model
        require(DeviceBackupIdentity.validLabel(chosen,120))
        if (id != installation || prefs.getString("name",null) != chosen) {
            check(prefs.edit().putString("installation",installation).putString("name",chosen).commit())
        }
        return DeviceBackupIdentity(installation,chosen,device)
    }
}
