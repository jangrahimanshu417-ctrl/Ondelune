package com.ondelune.player.ui

import org.json.JSONObject
import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * v2.6.0 B1: the backup file format. FROZEN: never change how a file is read; older backups must always restore.
 *
 * A plain backup is the JSON that [com.ondelune.player.store.Store.exportAll] makes, with one extra key,
 * "backupHeader" {app, format 2, savedAt, kind, counts}. Older apps ignore the key; this app reads 2.5.x files
 * (no header) too, working the counts out from the content.
 *
 * A password-protected backup is binary:
 *   "ONDELUNE1" (9 bytes) | header length (4 bytes, big endian) | header JSON (UTF-8, no personal data)
 *   | salt (16) | iv (12) | AES-256-GCM ciphertext of the plain JSON (tag included).
 * The key comes from the password with PBKDF2-HMAC-SHA256 (iterations kept in the header, "kdfIter").
 * The magic, length and header are the GCM associated data, so a changed header is caught too.
 */
internal object BackupCodec {
    const val MAGIC = "ONDELUNE1"
    const val FORMAT = 2
    private const val HEADER_KEY = "backupHeader"
    private const val SALT = 16
    private const val IV = 12
    private const val ITER = 120_000
    private const val MAX_HEADER = 64 * 1024

    /** What a backup holds, for the list and the confirm card; also how a written file is verified. */
    data class Counts(val playlists: Int, val smartLists: Int, val favourites: Int, val plays: Int, val audit: Int) {
        fun toJson(): JSONObject = JSONObject()
            .put("playlists", playlists).put("smartLists", smartLists).put("favourites", favourites)
            .put("plays", plays).put("audit", audit)

        companion object {
            fun fromJson(o: JSONObject?): Counts? {
                if (o == null) return null
                return Counts(
                    o.optInt("playlists", 0), o.optInt("smartLists", 0), o.optInt("favourites", 0),
                    o.optInt("plays", 0), o.optInt("audit", 0),
                )
            }
        }
    }

    /** The header of a backup, readable without the password. */
    data class Header(val savedAt: Long, val kind: String, val encrypted: Boolean, val counts: Counts?, val format: Int)

    sealed class Decoded {
        class Ok(val payload: JSONObject, val header: Header) : Decoded()
        object NeedPassword : Decoded()
        object WrongPassword : Decoded()
        class Corrupt(val reason: String) : Decoded()
    }

    fun counts(payload: JSONObject): Counts {
        val store = payload.optJSONObject("store")
        val audit = payload.optJSONObject("audit")
        return Counts(
            playlists = store?.optJSONArray("playlists")?.length() ?: 0,
            smartLists = store?.optJSONArray("smartLists")?.length() ?: 0,
            favourites = store?.optJSONArray("favourites")?.length() ?: 0,
            plays = payload.optJSONArray("listenHistory")?.length() ?: 0,
            audit = payload.optJSONArray("libraryAudit")?.length() ?: audit?.optJSONArray("entries")?.length() ?: 0,
        )
    }

    private fun headerJson(payload: JSONObject, kind: String, savedAt: Long, encrypted: Boolean): JSONObject =
        JSONObject()
            .put("app", "Ondelune")
            .put("format", FORMAT)
            .put("savedAt", savedAt)
            .put("kind", kind)
            .put("encrypted", encrypted)
            .put("counts", counts(payload).toJson())
            .also { if (encrypted) it.put("kdf", "PBKDF2WithHmacSHA256").put("kdfIter", ITER).put("cipher", "AES/GCM/NoPadding") }

    private fun header(o: JSONObject?, encrypted: Boolean): Header = Header(
        savedAt = o?.optLong("savedAt", 0L) ?: 0L,
        kind = o?.optString("kind", "manual") ?: "manual",
        encrypted = encrypted,
        counts = Counts.fromJson(o?.optJSONObject("counts")),
        format = o?.optInt("format", 1) ?: 1,
    )

    /** The bytes of a new backup. [password] null or empty = a plain backup. [payload] is not changed. */
    fun encode(payload: JSONObject, kind: String, password: CharArray?, savedAt: Long = System.currentTimeMillis()): ByteArray {
        val encrypted = password != null && password.isNotEmpty()
        val head = headerJson(payload, kind, savedAt, encrypted)
        if (!encrypted) {
            // A copy, so the caller's object never carries the header.
            val o = JSONObject(payload.toString())
            o.put(HEADER_KEY, head)
            return o.toString(2).toByteArray(Charsets.UTF_8)
        }
        val plain = payload.toString().toByteArray(Charsets.UTF_8)
        val headBytes = head.toString().toByteArray(Charsets.UTF_8)
        val prefix = ByteBuffer.allocate(MAGIC.length + 4 + headBytes.size)
            .put(MAGIC.toByteArray(Charsets.US_ASCII)).putInt(headBytes.size).put(headBytes).array()
        val rnd = SecureRandom()
        val salt = ByteArray(SALT).also { rnd.nextBytes(it) }
        val iv = ByteArray(IV).also { rnd.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(password!!, salt, ITER), GCMParameterSpec(128, iv))
        cipher.updateAAD(prefix)
        val ct = cipher.doFinal(plain)
        return ByteBuffer.allocate(prefix.size + SALT + IV + ct.size).put(prefix).put(salt).put(iv).put(ct).array()
    }

    fun isEncrypted(bytes: ByteArray): Boolean {
        val m = MAGIC.toByteArray(Charsets.US_ASCII)
        if (bytes.size < m.size) return false
        for (i in m.indices) if (bytes[i] != m[i]) return false
        return true
    }

    /** Reads only the header (no password needed). Null when the bytes are not an Ondelune backup. */
    fun peek(bytes: ByteArray): Header? = runCatching {
        if (isEncrypted(bytes)) {
            val (head, _) = splitEncrypted(bytes) ?: return null
            header(head, true)
        } else {
            val o = JSONObject(String(bytes, Charsets.UTF_8))
            if (o.optString("app") != "Ondelune") return null
            val h = o.optJSONObject(HEADER_KEY)
            // 2.5.x backups have no header: their date and counts come from the content.
            if (h != null) header(h, false) else Header(o.optLong("exportedAt", 0L), "manual", false, counts(o), 1)
        }
    }.getOrNull()

    /** The full backup. A plain file needs no password; an encrypted one needs the right one. */
    fun decode(bytes: ByteArray, password: CharArray?): Decoded {
        if (!isEncrypted(bytes)) {
            val o = runCatching { JSONObject(String(bytes, Charsets.UTF_8)) }.getOrNull()
                ?: return Decoded.Corrupt("Not readable")
            if (o.optString("app") != "Ondelune") return Decoded.Corrupt("Not an Ondelune backup")
            val h = o.optJSONObject(HEADER_KEY)
            o.remove(HEADER_KEY)
            val head = if (h != null) header(h, false) else Header(o.optLong("exportedAt", 0L), "manual", false, counts(o), 1)
            return Decoded.Ok(o, head)
        }
        val split = splitEncrypted(bytes) ?: return Decoded.Corrupt("Damaged header")
        val (head, bodyAt) = split
        if (password == null || password.isEmpty()) return Decoded.NeedPassword
        if (bytes.size < bodyAt + SALT + IV + 16) return Decoded.Corrupt("Too short")
        val salt = bytes.copyOfRange(bodyAt, bodyAt + SALT)
        val iv = bytes.copyOfRange(bodyAt + SALT, bodyAt + SALT + IV)
        val iter = head.optInt("kdfIter", ITER).coerceIn(1_000, 10_000_000)
        val plain = runCatching {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(password, salt, iter), GCMParameterSpec(128, iv))
            cipher.updateAAD(bytes, 0, bodyAt)
            cipher.doFinal(bytes, bodyAt + SALT + IV, bytes.size - bodyAt - SALT - IV)
        }.getOrNull() ?: return Decoded.WrongPassword // GCM cannot tell a wrong password from damage
        val o = runCatching { JSONObject(String(plain, Charsets.UTF_8)) }.getOrNull() ?: return Decoded.Corrupt("Not readable")
        if (o.optString("app") != "Ondelune") return Decoded.Corrupt("Not an Ondelune backup")
        return Decoded.Ok(o, header(head, true))
    }

    /** True when [bytes] decode with [password] and hold exactly what [expected] counts. */
    fun verify(bytes: ByteArray, password: CharArray?, expected: Counts): Boolean {
        val d = decode(bytes, password)
        if (d !is Decoded.Ok) return false
        return counts(d.payload) == expected && d.header.counts == expected
    }

    private fun splitEncrypted(bytes: ByteArray): Pair<JSONObject, Int>? {
        val start = MAGIC.length
        if (bytes.size < start + 4) return null
        val len = ByteBuffer.wrap(bytes, start, 4).int
        if (len <= 0 || len > MAX_HEADER || bytes.size < start + 4 + len) return null
        val head = runCatching { JSONObject(String(bytes, start + 4, len, Charsets.UTF_8)) }.getOrNull() ?: return null
        if (head.optString("app") != "Ondelune") return null
        return head to (start + 4 + len)
    }

    private fun key(password: CharArray, salt: ByteArray, iter: Int): SecretKeySpec {
        val spec = PBEKeySpec(password, salt, iter, 256)
        try {
            val raw = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            return SecretKeySpec(raw, "AES")
        } finally {
            spec.clearPassword()
        }
    }
}
