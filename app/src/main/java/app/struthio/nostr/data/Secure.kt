/*
 * Keeping secrets safe on the phone, and signing through a signer app. Private keys are encrypted
 * with a key held in Android's hardware Keystore. Signer apps like Amber are reached with NIP-55:
 * quietly when the app allows it, otherwise by opening it for approval.
 */
package app.struthio.nostr.data

import android.content.Context
import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import app.struthio.nostr.core.Draft
import app.struthio.nostr.core.Event
import app.struthio.nostr.core.Hex
import app.struthio.nostr.core.randomBytes
import app.struthio.nostr.R
import app.struthio.nostr.str
import app.struthio.nostr.core.Signer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Secrets at rest: AES-GCM under a hardware-backed Android Keystore key. Each account keeps its
 * secrets in a file of its own, all sealed by the same Keystore key.
 */
class SecureStore(context: Context, name: String = "secure") {
    private val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)

    /** The Keystore key that protects stored secrets, created the first time. */
    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    /** Stores a secret, encrypted. */
    fun put(name: String, value: ByteArray) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val sealed = cipher.iv + cipher.doFinal(value)
        prefs.edit().putString(name, Base64.getEncoder().encodeToString(sealed)).apply()
    }

    /** Reads a stored secret back, or null if there isn't one. */
    fun get(name: String): ByteArray? {
        val sealed = Base64.getDecoder().decode(prefs.getString(name, null) ?: return null)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, sealed, 0, 12))
        return cipher.doFinal(sealed, 12, sealed.size - 12)
    }

    /** Deletes a stored secret. */
    fun remove(name: String) {
        prefs.edit().remove(name).apply()
    }

    private companion object {
        const val ALIAS = "struthio"
    }
}

/** Reply from the signer app after an activity round trip. */
class SignerResult(
    val ok: Boolean,
    val rejected: Boolean,
    val result: String?,
    val event: String?,
    val packageName: String?,
    /** The request's id, if the signer app sent it back (NIP-55). */
    val id: String? = null,
)

/**
 * The activity plugs in here so that NIP-55 intents can be launched from anywhere. The request under
 * way is kept here rather than in the activity: Android may close that while the signer app is open,
 * and gives the answer to the new one it makes.
 */
object SignerBridge {
    @Volatile var launch: ((android.content.Intent) -> Unit)? = null
    private val mutex = Mutex()
    @Volatile private var waiting: Pair<String, CompletableDeferred<SignerResult>>? = null

    /** Longer than anyone needs to approve; after that the next request gets its turn. */
    private const val ANSWER_MS = 180_000L

    /** The signer app answered. An answer to an earlier request, given up on since, is ignored. */
    fun answer(result: SignerResult) {
        val (id, reply) = waiting ?: return
        if (result.id == null || result.id == id) reply.complete(result)
    }

    /** Opens the signer app with a request and waits for its answer. One request at a time. */
    suspend fun request(intent: android.content.Intent): SignerResult = mutex.withLock {
        val launcher = launch ?: error(str(R.string.open_zino_to_approve_this))
        val id = Hex.encode(randomBytes(8))
        val reply = CompletableDeferred<SignerResult>()
        waiting = id to reply
        try {
            withContext(Dispatchers.Main) { launcher(intent.putExtra("id", id)) }
            withTimeoutOrNull(ANSWER_MS) { reply.await() } ?: error(str(R.string.the_signer_app_did_not_answer))
        } finally {
            waiting = null
        }
    }
}

/** NIP-55: the key stays in the signer app. Remembered permissions answer silently. */
class ExternalSigner(
    private val context: Context,
    override val pubkey: String,
    private val packageName: String,
) : Signer {

    /**
     * Asks the signer app without opening it, through its content provider. Null if it wants to ask
     * the user first.
     */
    private fun resolve(type: String, payload: String, peer: String): Pair<String?, String?>? = try {
        context.contentResolver.query(
            Uri.parse("content://$packageName.$type"),
            arrayOf(payload, peer, pubkey),
            null, null, null,
        )?.use { c ->
            if (c.getColumnIndex("rejected") > -1) throw SecurityException("rejected")
            if (c.moveToFirst()) {
                val result = c.getColumnIndex("result").takeIf { it >= 0 }?.let(c::getString)
                val event = c.getColumnIndex("event").takeIf { it >= 0 }?.let(c::getString)
                result to event
            } else {
                null
            }
        }
    } catch (e: SecurityException) {
        if (e.message == "rejected") throw e
        null
    } catch (_: Exception) {
        null
    }

    /** Opens the signer app so the user can approve a request. */
    private suspend fun ask(method: String, payload: String, peer: String?): SignerResult {
        val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse("nostrsigner:" + Uri.encode(payload))).apply {
            `package` = packageName
            putExtra("type", method)
            putExtra("current_user", pubkey)
            peer?.let { putExtra("pubkey", it) }
        }
        val reply = SignerBridge.request(intent)
        if (!reply.ok) error(str(R.string.the_signer_app_failed))
        if (reply.rejected) error(str(R.string.the_signer_app_refused))
        return reply
    }

    /**
     * Signs through the signer app: quietly if allowed, otherwise by asking. In the background it
     * can't ask, so it fails instead.
     */
    override suspend fun sign(draft: Draft, background: Boolean): Event = withContext(Dispatchers.IO) {
        val json = draft.toJson()
        val signature = resolve("SIGN_EVENT", json, "")?.first
            ?: if (background) error("allow this in the signer app") else ask("sign_event", json, null).result
        val event = Event(draft.id, draft.pubkey, draft.createdAt, draft.kind, draft.tags, draft.content, signature ?: error("no signature"))
        check(event.isValid()) { "the signer returned an invalid signature" }
        event
    }

    /** Encrypts through the signer app: quietly if allowed, otherwise by asking, unless in the background. */
    override suspend fun nip44Encrypt(plaintext: String, peer: String, background: Boolean): String = withContext(Dispatchers.IO) {
        resolve("NIP44_ENCRYPT", plaintext, peer)?.first
            ?: (if (background) error("allow encryption in the signer app") else ask("nip44_encrypt", plaintext, peer).result)
            ?: error("no ciphertext")
    }

    /** Decrypts through the signer app; in the background only if quiet decryption is allowed. */
    override suspend fun nip44Decrypt(payload: String, peer: String, background: Boolean): String = withContext(Dispatchers.IO) {
        resolve("NIP44_DECRYPT", payload, peer)?.first
            ?: if (background) {
                error("allow decryption in the signer app")
            } else {
                ask("nip44_decrypt", payload, peer).result ?: error("no plaintext")
            }
    }

    companion object {
        /** True if a NIP-55 signer app is installed. */
        fun isInstalled(context: Context): Boolean {
            val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse("nostrsigner:"))
            return context.packageManager.queryIntentActivities(intent, 0).isNotEmpty()
        }

        /** The permissions Zino asks to have remembered, so routine work stays silent. */
        const val PERMISSIONS = """[{"type":"sign_event","kind":22242},{"type":"sign_event","kind":7},{"type":"sign_event","kind":1},{"type":"nip44_encrypt"},{"type":"nip44_decrypt"}]"""
    }
}
