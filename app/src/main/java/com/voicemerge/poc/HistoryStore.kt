// Copyright 2026 MTs0ra, GPL-3.0-or-later
package com.voicemerge.poc

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import java.security.KeyStore
import java.util.concurrent.Executors
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec

/**
 * Build 50 History: read texts kept 24 h in the app-private SQLite file history.db.
 * The text column is AES-GCM ciphertext, key in the Android Keystore (non-extractable, no auth needed to decrypt: the
 * biometric prompt in the UI is a gate, the Keystore key is what protects the file). Dedupe key = HMAC-SHA256 (Keystore key), no plain hash.
 * Expired rows are filtered at read time and deleted on app start, after every insert and by HistoryPurgeJob.
 * Never logs text, only counts.
 */
object HistoryStore {
    const val READING = 0
    const val DICTATION = 1 // schema is ready; no dictation feature exists yet, so this tab stays empty
    const val MAX_CHARS = 50_000
    private const val TTL_MS = 24L * 3600 * 1000
    private const val TAG = "VoiceMergePoc"
    private const val AES_ALIAS = "rr_history_aes"
    private const val MAC_ALIAS = "rr_history_mac"

    class Entry(val id: Long, val kind: Int, val ts: Long, val text: String)

    private val io = Executors.newSingleThreadExecutor()
    private var db: SQLiteDatabase? = null

    @Synchronized private fun db(ctx: Context): SQLiteDatabase {
        db?.let { return it }
        val d = SQLiteDatabase.openOrCreateDatabase(ctx.applicationContext.getDatabasePath("history.db").also { it.parentFile?.mkdirs() }, null)
        d.rawQuery("PRAGMA journal_mode=TRUNCATE", null).close() // no -wal / -journal copy of old rows lingering
        d.rawQuery("PRAGMA secure_delete=ON", null).close() // deleted rows are overwritten with zeros
        d.execSQL("CREATE TABLE IF NOT EXISTS history (id INTEGER PRIMARY KEY AUTOINCREMENT, kind INTEGER NOT NULL, ts INTEGER NOT NULL, mac BLOB NOT NULL, iv BLOB NOT NULL, ct BLOB NOT NULL, UNIQUE(kind, mac))")
        db = d
        return d
    }

    private fun ks() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun aesKey(): javax.crypto.SecretKey {
        val s = ks()
        (s.getKey(AES_ALIAS, null) as? javax.crypto.SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(AES_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
        }.generateKey()
    }

    private fun macKey(): javax.crypto.SecretKey {
        val s = ks()
        (s.getKey(MAC_ALIAS, null) as? javax.crypto.SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(MAC_ALIAS, KeyProperties.PURPOSE_SIGN).build())
        }.generateKey()
    }

    private fun mac(text: String): ByteArray = Mac.getInstance("HmacSHA256").apply { init(macKey()) }.doFinal(text.toByteArray())

    /** Saves a read (async, off the main thread). Same text again = moved to the top. [ts] only for the debug back-dating hook. */
    fun add(ctx: Context, text: String, kind: Int = READING, ts: Long = System.currentTimeMillis(), purgeAfter: Boolean = true) {
        val t = text.trim().take(MAX_CHARS)
        if (t.isEmpty()) return
        val app = ctx.applicationContext
        io.execute {
            try {
                val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, aesKey()) }
                val ct = c.doFinal(t.toByteArray())
                val d = db(app)
                synchronized(this) {
                    d.execSQL("DELETE FROM history WHERE kind=? AND mac=?", arrayOf<Any>(kind, mac(t))) // replace = bump to newest
                    d.execSQL("INSERT INTO history (kind, ts, mac, iv, ct) VALUES (?,?,?,?,?)", arrayOf<Any>(kind, ts, mac(t), c.iv, ct))
                }
                if (purgeAfter) purge(app)
                HistoryPurgeJob.schedule(app)
            } catch (e: Exception) {
                Log.w(TAG, "history add failed: ${e.javaClass.simpleName}") // class only, never text
            }
        }
    }

    /** Newest first, expired rows (older than 24 h) are never returned even if the purge is late. */
    fun list(ctx: Context, kind: Int): List<Entry> = synchronized(this) {
        val out = ArrayList<Entry>()
        try {
            val cipherKey = aesKey()
            db(ctx).rawQuery("SELECT id, ts, iv, ct FROM history WHERE kind=? AND ts>? ORDER BY ts DESC, id DESC",
                arrayOf(kind.toString(), (System.currentTimeMillis() - TTL_MS).toString())).use { c ->
                while (c.moveToNext()) {
                    try {
                        val cp = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, cipherKey, GCMParameterSpec(128, c.getBlob(2))) }
                        out.add(Entry(c.getLong(0), kind, c.getLong(1), String(cp.doFinal(c.getBlob(3)))))
                    } catch (e: Exception) { Log.w(TAG, "history row ${c.getLong(0)} unreadable: ${e.javaClass.simpleName}") }
                }
            }
        } catch (e: Exception) { Log.w(TAG, "history list failed: ${e.javaClass.simpleName}") }
        out
    }

    /** Deletes rows older than 24 h; returns how many. Logs counts only. */
    fun purge(ctx: Context): Int = synchronized(this) {
        try {
            val d = db(ctx)
            val before = count(d)
            d.execSQL("DELETE FROM history WHERE ts<=?", arrayOf<Any>(System.currentTimeMillis() - TTL_MS))
            val n = before - count(d)
            Log.i(TAG, "history purge: deleted=$n remaining=${before - n}")
            n
        } catch (e: Exception) { Log.w(TAG, "history purge failed: ${e.javaClass.simpleName}"); 0 }
    }

    private fun count(d: SQLiteDatabase) = d.rawQuery("SELECT COUNT(*) FROM history", null).use { it.moveToFirst(); it.getInt(0) }

    /** Debug hook only (MainActivity, debug builds): counts, never text. */
    fun logCounts(ctx: Context, why: String) = synchronized(this) {
        val d = db(ctx)
        Log.i(TAG, "history counts ($why): rows=${count(d)} visible=${list(ctx, READING).size + list(ctx, DICTATION).size}")
    }

    /** Debug hook only: waits for queued writes, then runs [then] on the io thread. */
    fun afterWrites(then: () -> Unit) = io.execute(then)
}
