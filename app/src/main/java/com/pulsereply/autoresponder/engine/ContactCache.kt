package com.pulsereply.autoresponder.engine

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract
import androidx.core.content.ContextCompat
import java.util.concurrent.atomic.AtomicLong

object ContactCache {

    private const val CACHE_TTL_MS = 5 * 60 * 1000L

    @Volatile
    private var cachedNames: Set<String> = emptySet()

    private val lastRefreshMs = AtomicLong(0L)

    fun hasContactsPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_CONTACTS
        ) == PackageManager.PERMISSION_GRANTED

    fun isSavedContact(context: Context, senderName: String): Boolean {
        if (!hasContactsPermission(context)) return false
        val normalized = senderName.trim().lowercase()
        if (normalized.isEmpty()) return false

        val now = System.currentTimeMillis()
        if (now - lastRefreshMs.get() > CACHE_TTL_MS || cachedNames.isEmpty()) {
            refresh(context)
        }
        return cachedNames.contains(normalized)
    }

    fun refresh(context: Context) {
        if (!hasContactsPermission(context)) return
        val names = HashSet<String>(256)
        runCatching {
            context.contentResolver.query(
                ContactsContract.Contacts.CONTENT_URI,
                arrayOf(ContactsContract.Contacts.DISPLAY_NAME_PRIMARY),
                null,
                null,
                null
            )?.use { cursor ->
                val idx = cursor.getColumnIndex(ContactsContract.Contacts.DISPLAY_NAME_PRIMARY)
                if (idx >= 0) {
                    while (cursor.moveToNext()) {
                        val name = cursor.getString(idx)?.trim()?.lowercase()
                        if (!name.isNullOrEmpty()) names.add(name)
                    }
                }
            }
        }
        cachedNames = names
        lastRefreshMs.set(System.currentTimeMillis())
    }
}
