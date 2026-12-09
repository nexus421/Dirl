package bayern.kickner.dirl.vault

import bayern.kickner.dirl.ResultOf2
import bayern.kickner.dirl.audit.Actor
import bayern.kickner.dirl.audit.AuditAction
import bayern.kickner.dirl.audit.AuditLog
import bayern.kickner.dirl.crypto.Aead
import bayern.kickner.dirl.crypto.KdfParams
import bayern.kickner.dirl.crypto.SealedBox
import bayern.kickner.dirl.crypto.deriveKek
import bayern.kickner.dirl.wipe
import bayern.kickner.klogger.infoLog
import bayern.kickner.klogger.warnLog
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import javax.crypto.SecretKey
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/** Lifecycle of the vault. The process starts in [Uninitialized] or [Sealed], never unlocked. */
sealed interface VaultState {
    /** No `vault.json` yet, the first login leads to the setup page. */
    data object Uninitialized : VaultState

    /** The vault exists but the DEK is not in memory. No SSH connections, no metrics. */
    data object Sealed : VaultState

    /**
     * The DEK is in memory and the content is decrypted.
     *
     * @property content Current decrypted content.
     */
    class Unlocked internal constructor(internal val dek: SecretKey, val content: VaultContent) : VaultState
}

/** Why the vault is [VaultState.Sealed], so the unlock page can say what happened. */
enum class SealReason {
    /** Dirl started with an existing vault, nothing unlocked it since. */
    STARTED,

    /** The automatic unlock with the key file at startup failed, the log has the reason. */
    KEY_FILE_FAILED,

    /** Somebody sealed it under Settings. */
    BY_USER,

    /** A backup was restored, it opens with the passphrase it was created with. */
    RESTORED,
}

/**
 * How the key file wrap in the vault fits the configured unlock mode, see [Vault.keyFileWrap]. The wrap is only
 * written by setup and a passphrase change, so a mode change, a replaced key file or a restored backup can leave one
 * that does not fit.
 */
enum class KeyFileWrap {
    /** Passphrase mode without a wrap, or key file mode with a wrap the configured key file opens. */
    FITS,

    /** No readable vault, or key file mode with an unreadable key file. */
    UNKNOWN,

    /** Passphrase mode, but a key file from before still opens the vault. */
    LEFT_OVER,

    /** Key file mode, but the configured key file does not open the vault, another one does. */
    FOREIGN,

    /** Key file mode, but the vault has no key file wrap yet, e.g. it was set up in passphrase mode. */
    MISSING,
}

/** Why [Vault.setup] was rejected. */
sealed interface SetupError {
    /** A vault already exists. Setup never overwrites one. */
    data object AlreadySetUp : SetupError

    /** @property reason Shown to the user. */
    data class PassphraseTooWeak(val reason: String) : SetupError

    /** Key file mode is configured, but the key file cannot be used. @property reason Shown to the user. */
    data class KeyFileUnavailable(val reason: String) : SetupError
}

/** Why an unlock was rejected. */
sealed interface UnlockError {
    /** The vault is not sealed (not set up yet, or already unlocked). */
    data object NotSealed : UnlockError

    /** @property attemptsLeft Attempts before the lockout starts. */
    data class WrongPassphrase(val attemptsLeft: Int) : UnlockError

    /** Too many failed attempts. @property untilMillis Unix milliseconds when attempts are accepted again. */
    data class LockedOut(val untilMillis: Long) : UnlockError

    /** The vault file or the key file is unreadable. @property reason Shown to the user and logged. */
    data class Unusable(val reason: String) : UnlockError
}

/** Why [Vault.changePassphrase] was rejected. */
sealed interface ChangePassphraseError {
    /** Only possible while unlocked. */
    data object NotUnlocked : ChangePassphraseError

    /** The current passphrase did not match or the lockout is active. @property reason The same as for an unlock. */
    data class Refused(val reason: UnlockError) : ChangePassphraseError

    /** @property reason Shown to the user. */
    data class TooWeak(val reason: String) : ChangePassphraseError

    /** Key file mode is configured, but the key file cannot be read to wrap the new data key. @property reason Shown. */
    data class KeyFileUnavailable(val reason: String) : ChangePassphraseError
}

/**
 * The encrypted store for hosts, keys, host key pins and snippets.
 *
 * A random 256 bit data encryption key (DEK) encrypts the whole content with AES-256-GCM, with a new nonce on every
 * write. The DEK itself is stored only wrapped: encrypted with a key encryption key (KEK) derived from the passphrase
 * with Argon2id, and in key file mode additionally with the key file. Changing the passphrase creates a new DEK and
 * deletes the local backups, see [changePassphrase]. After a mode change, a replaced key file or a restore the key
 * file wrap may not fit the mode any more, see [keyFileWrap], and an unlock the user confirmed fixes it.
 *
 * After [MAX_ATTEMPTS] wrong passphrases, whether at unlock, key export or passphrase change, further attempts are
 * refused for [lockoutDuration] without even running Argon2. The counter is kept in memory only, a restart resets
 * it, which costs an attacker a restart per five tries.
 *
 * All methods are blocking (Argon2 takes up to a second) and thread-safe. Call them off the request thread.
 *
 * @property store File access.
 * @property audit Receives every setup, unlock, lockout and passphrase change.
 * @property keyFile The key file in key file mode, otherwise `null`.
 * @property clock Unix milliseconds, injectable for tests.
 * @property lockoutDuration How long unlocking is refused after [MAX_ATTEMPTS] failures.
 * @property kdfParams Creates the Argon2 parameters for a new vault or a new passphrase. Tests use cheap ones.
 */
class Vault(
    private val store: VaultStore,
    private val audit: AuditLog,
    private val keyFile: File? = null,
    private val clock: () -> Long = System::currentTimeMillis,
    private val lockoutDuration: Duration = 15.minutes,
    private val kdfParams: () -> KdfParams = { KdfParams.generate() },
) {
    private val json = Json { ignoreUnknownKeys = false }
    private val lock = Any()
    private var failedAttempts = 0
    private var lockedUntil = 0L

    /** The envelope as last read or written, so a content update does not need to reread the file. */
    private var envelope: VaultEnvelope? = null

    /** Current state. Reads are lock-free, changes happen under the lock. */
    @Volatile
    var state: VaultState = if (store.exists()) VaultState.Sealed else VaultState.Uninitialized
        private set

    /** Why the vault is sealed. Only a hint for the unlock page, it means nothing while [state] is not [VaultState.Sealed]. */
    @Volatile
    var sealReason: SealReason = SealReason.STARTED
        private set

    /** Called after every state change, outside the lock. The connection manager closes everything on seal. */
    val listeners: MutableList<(VaultState) -> Unit> = CopyOnWriteArrayList()

    /** The decrypted content, or `null` if the vault is not unlocked. */
    val content: VaultContent? get() = (state as? VaultState.Unlocked)?.content

    /**
     * Creates a new vault and leaves it unlocked. [actor] becomes the first allowed user, in the same write, so there
     * is no moment in which nobody is allowed. In key file mode the DEK is wrapped with the key file as well.
     * [passphrase] is wiped before returning.
     */
    fun setup(passphrase: CharArray, actor: Actor): ResultOf2<Unit, SetupError> {
        val result = synchronized(lock) {
            if (state != VaultState.Uninitialized || store.exists()) return@synchronized ResultOf2.Failure(SetupError.AlreadySetUp)
            val weak = checkPassphrase(passphrase)
            if (weak != null) return@synchronized ResultOf2.Failure(SetupError.PassphraseTooWeak(weak))

            val keyFileKek = keyFile?.let { file ->
                readKeyFile(file).getOrElse { return@synchronized ResultOf2.Failure(SetupError.KeyFileUnavailable(it.message ?: "unreadable")) }
            }

            val dek = Aead.generateKey()
            val params = kdfParams()
            val wrapped = WrappedDek(
                passphrase = wrapDek(dek, passphrase, params),
                keyfile = keyFileKek?.let { kek -> wrapWith(dek, kek).also { kek.wipe() } },
            )
            val owner = AllowedUser(actor.sub, actor.name, clock())
            val content = VaultContent(settings = VaultSettings(allowedUsers = listOf(owner)))
            val newEnvelope = VaultEnvelope(kdf = params, wrappedDek = wrapped, data = encryptContent(content, dek))
            store.write(newEnvelope)
            envelope = newEnvelope
            state = VaultState.Unlocked(dek, content)
            ResultOf2.Success(Unit)
        }
        passphrase.wipe()
        if (result is ResultOf2.Success) {
            audit.record(actor, AuditAction.VAULT_SETUP)
            infoLog { "Vault created and unlocked" }
            notifyListeners()
        }
        return result
    }

    /**
     * Unlocks with the passphrase. [passphrase] is wiped before returning.
     *
     * @param fixKeyFileWrap Also bring the key file wrap in line with the unlock mode, see [fixKeyFileWrap]. Only
     *   when the user chose it on the unlock page, after [keyFileWrap] reported a mismatch.
     */
    fun unlock(passphrase: CharArray, actor: Actor, fixKeyFileWrap: Boolean = false): ResultOf2<Unit, UnlockError> {
        var fixed: String? = null
        val result = synchronized(lock) {
            if (state != VaultState.Sealed) return@synchronized ResultOf2.Failure(UnlockError.NotSealed)
            val now = clock()
            if (now < lockedUntil) return@synchronized ResultOf2.Failure(UnlockError.LockedOut(lockedUntil))

            val current = readEnvelope().getOrElse { return@synchronized ResultOf2.Failure(UnlockError.Unusable(it.message ?: "unreadable")) }
            val kek = deriveKek(passphrase, current.kdf)
            val dek = Aead.open(current.wrappedDek.passphrase, Aead.keyOf(kek)).also { kek.wipe() }

            dek.fold(
                onSuccess = {
                    openWith(current, it).also { opened ->
                        if (opened is ResultOf2.Success && fixKeyFileWrap) fixed = fixKeyFileWrap(passphrase)
                    }
                },
                onFailure = { registerFailure(now, actor) },
            )
        }
        passphrase.wipe()
        if (result is ResultOf2.Success) {
            audit.record(actor, AuditAction.VAULT_UNLOCKED, detail = fixed)
            notifyListeners()
        }
        return result
    }

    /**
     * How the key file wrap in the vault fits the configured unlock mode. Needs no passphrase, so the unlock page can
     * explain a mismatch before anything changes. [KeyFileWrap.UNKNOWN] if there is no readable vault or key file.
     */
    fun keyFileWrap(): KeyFileWrap = synchronized(lock) {
        val current = (if (state is VaultState.Unlocked) envelope else readEnvelope().getOrNull()) ?: return@synchronized KeyFileWrap.UNKNOWN
        val kek = keyFile?.let { readKeyFile(it).getOrNull() }
        checkWrap(current, kek).also { kek?.wipe() }
    }

    /** Unlocks with the key file, used once at startup in key file mode. */
    fun unlockWithKeyFile(): ResultOf2<Unit, UnlockError> {
        val file = keyFile ?: return ResultOf2.Failure(UnlockError.Unusable("Key file mode is not configured"))
        val result = synchronized(lock) {
            if (state != VaultState.Sealed) return@synchronized ResultOf2.Failure(UnlockError.NotSealed)
            val current = readEnvelope().getOrElse { return@synchronized ResultOf2.Failure(UnlockError.Unusable(it.message ?: "unreadable")) }
            val wrapped = current.wrappedDek.keyfile
                ?: return@synchronized ResultOf2.Failure(UnlockError.Unusable("The vault has no key file wrap, it was set up in passphrase mode"))
            val kek = readKeyFile(file).getOrElse { return@synchronized ResultOf2.Failure(UnlockError.Unusable(it.message ?: "unreadable")) }
            val dek = Aead.open(wrapped, Aead.keyOf(kek)).also { kek.wipe() }
            dek.fold(
                onSuccess = { openWith(current, it) },
                onFailure = { ResultOf2.Failure(UnlockError.Unusable("The key file does not match this vault")) },
            )
        }
        if (result is ResultOf2.Success) {
            audit.record(Actor.SYSTEM, AuditAction.VAULT_UNLOCKED, detail = "key file")
            notifyListeners()
        } else if (state == VaultState.Sealed) sealReason = SealReason.KEY_FILE_FAILED
        return result
    }

    /**
     * Checks the passphrase while unlocked, before sensitive actions such as exporting a private key. Failures count
     * towards the same lockout as unlock attempts, so this is no way around it. [passphrase] is wiped.
     */
    fun verifyPassphrase(passphrase: CharArray, actor: Actor): ResultOf2<Unit, UnlockError> {
        val result = synchronized(lock) {
            if (state !is VaultState.Unlocked) return@synchronized ResultOf2.Failure(UnlockError.NotSealed)
            val current = envelope ?: return@synchronized ResultOf2.Failure(UnlockError.Unusable("No vault loaded"))
            matchPassphrase(passphrase, current, actor)
        }
        passphrase.wipe()
        return result
    }

    /** The encrypted vault file as stored on disk, for a backup download. `null` if there is no vault. */
    fun exportEncrypted(): ByteArray? = synchronized(lock) { if (store.exists()) store.file.readBytes() else null }

    /**
     * Restores a vault from an encrypted backup ([exportEncrypted] or a copy of `vault.json`). Only possible before
     * a vault exists. The vault is sealed afterwards and needs the passphrase it was created with.
     *
     * @return `null` on success, otherwise a reason to show.
     */
    fun restore(bytes: ByteArray, actor: Actor): String? {
        val error = synchronized(lock) {
            if (state != VaultState.Uninitialized || store.exists()) return@synchronized "A vault already exists"
            val parsed = runCatching { json.decodeFromString<VaultEnvelope>(bytes.decodeToString()) }
                .getOrElse { return@synchronized "This is not a Dirl vault file" }
            parsed.kdf.problem()?.let { return@synchronized "This backup has unusable KDF parameters: $it" }
            store.write(parsed)
            envelope = null
            sealReason = SealReason.RESTORED
            state = VaultState.Sealed
            null
        }
        if (error == null) {
            audit.record(actor, AuditAction.VAULT_RESTORED)
            notifyListeners()
        }
        return error
    }

    /** Drops the DEK and the decrypted content from memory. */
    fun seal(actor: Actor) {
        val wasUnlocked = synchronized(lock) {
            val unlocked = state is VaultState.Unlocked
            if (unlocked) {
                sealReason = SealReason.BY_USER
                // Drops the only reference to the key and the content. The GC frees them later, nothing is overwritten.
                state = VaultState.Sealed
            }
            unlocked
        }
        if (wasUnlocked.not()) return
        audit.record(actor, AuditAction.VAULT_LOCKED)
        notifyListeners()
    }

    /**
     * Applies [transform] to the content and writes the result. Concurrent updates are serialized, each one sees the
     * result of the previous one.
     *
     * @return the new content, or `null` if the vault is not unlocked.
     */
    fun update(transform: (VaultContent) -> VaultContent): VaultContent? = synchronized(lock) {
        val unlocked = state as? VaultState.Unlocked ?: return@synchronized null
        val current = envelope ?: return@synchronized null
        val newContent = transform(unlocked.content)
        val newEnvelope = current.copy(data = encryptContent(newContent, unlocked.dek))
        store.write(newEnvelope)
        envelope = newEnvelope
        state = VaultState.Unlocked(unlocked.dek, newContent)
        newContent
    }

    /**
     * Replaces the passphrase. A passphrase is usually changed because the old one may be known to someone, so this
     * makes sure the old one opens nothing on this machine any more:
     *
     * - A new random DEK encrypts the content. Rewrapping the old DEK would not be enough: every older copy of the
     *   file would still give the old passphrase the very key that encrypts the current vault.
     * - The local backups `vault.json.1` to `.N` are deleted, they hold the old wrap and the old data.
     * - In key file mode the new DEK is wrapped with the key file as well, otherwise any key file wrap is dropped.
     *
     * A wrong [old] counts towards the lockout like a failed unlock. Encrypted backups downloaded earlier still open
     * with the old passphrase and contain the data of that time. Both arrays are wiped before returning.
     */
    fun changePassphrase(old: CharArray, new: CharArray, actor: Actor): ResultOf2<Unit, ChangePassphraseError> {
        val result = synchronized(lock) {
            val unlocked = state as? VaultState.Unlocked ?: return@synchronized ResultOf2.Failure(ChangePassphraseError.NotUnlocked)
            val current = envelope ?: return@synchronized ResultOf2.Failure(ChangePassphraseError.NotUnlocked)
            val weak = checkPassphrase(new)
            if (weak != null) return@synchronized ResultOf2.Failure(ChangePassphraseError.TooWeak(weak))

            val matches = matchPassphrase(old, current, actor)
            if (matches is ResultOf2.Failure) return@synchronized ResultOf2.Failure(ChangePassphraseError.Refused(matches.value))

            val keyFileKek = keyFile?.let { file ->
                readKeyFile(file).getOrElse { return@synchronized ResultOf2.Failure(ChangePassphraseError.KeyFileUnavailable(it.message ?: "unreadable")) }
            }
            rekey(unlocked.content, new, keyFileKek)
            ResultOf2.Success(Unit)
        }
        old.wipe()
        new.wipe()
        if (result is ResultOf2.Success) audit.record(actor, AuditAction.PASSPHRASE_CHANGED)
        return result
    }

    /**
     * Writes [content] under a new random DEK, wrapped with [passphrase] and, if given, with [keyFileKek], and deletes
     * the local backups, which hold the old DEK. Leaves the vault unlocked with the new DEK. [keyFileKek] is wiped,
     * [passphrase] is not. Must run under [lock].
     */
    private fun rekey(content: VaultContent, passphrase: CharArray, keyFileKek: ByteArray?) {
        val dek = Aead.generateKey()
        val params = kdfParams()
        val newEnvelope = VaultEnvelope(
            kdf = params,
            wrappedDek = WrappedDek(
                passphrase = wrapDek(dek, passphrase, params),
                keyfile = keyFileKek?.let { kek -> wrapWith(dek, kek).also { kek.wipe() } },
            ),
            data = encryptContent(content, dek),
        )
        store.write(newEnvelope)
        store.deleteBackups()
        envelope = newEnvelope
        state = VaultState.Unlocked(dek, content)
    }

    /**
     * Makes the key file wrap follow the configured unlock mode after a passphrase unlock, see [KeyFileWrap]:
     *
     * - [KeyFileWrap.LEFT_OVER] and [KeyFileWrap.FOREIGN]: the retired key file would still open the vault and
     *   everything written later. Every older copy carries the same DEK, so this re-keys like [changePassphrase]
     *   instead of only dropping or rewriting the wrap, and deletes the local backups.
     * - [KeyFileWrap.MISSING]: no other key file can open the vault, so the configured one is only added to the
     *   current DEK and the backups stay.
     *
     * The data and the passphrase stay the same. A failed write leaves the old file, the vault stays unlocked with it.
     * Must run under [lock] right after a successful [openWith].
     *
     * @return the audit detail if something changed, otherwise `null`.
     */
    private fun fixKeyFileWrap(passphrase: CharArray): String? {
        val unlocked = state as? VaultState.Unlocked ?: return null
        val current = envelope ?: return null
        val kek = keyFile?.let { readKeyFile(it).getOrNull() }
        val wrap = checkWrap(current, kek)
        return runCatching {
            when (wrap) {
                KeyFileWrap.FITS, KeyFileWrap.UNKNOWN -> null
                KeyFileWrap.LEFT_OVER, KeyFileWrap.FOREIGN -> {
                    rekey(unlocked.content, passphrase, kek)
                    warnLog { "The key file wrap did not match the unlock mode ($wrap), the vault was re-keyed and the local backups deleted" }
                    "re-keyed, the old key file opens nothing any more"
                }
                KeyFileWrap.MISSING -> {
                    val added = current.copy(wrappedDek = current.wrappedDek.copy(keyfile = wrapWith(unlocked.dek, checkNotNull(kek))))
                    store.write(added)
                    envelope = added
                    infoLog { "The configured key file was added to the vault" }
                    "key file added"
                }
            }
        }.onFailure { warnLog { "Fixing the key file wrap ($wrap) failed, the vault stays as it was: ${it.message}" } }
            .getOrNull()
            .also { kek?.wipe() }
    }

    /** Compares the key file wrap of [current] with the configured mode. [kek] is the configured key file, if readable. */
    private fun checkWrap(current: VaultEnvelope, kek: ByteArray?): KeyFileWrap {
        val wrapped = current.wrappedDek.keyfile
        return when {
            keyFile == null -> if (wrapped == null) KeyFileWrap.FITS else KeyFileWrap.LEFT_OVER
            kek == null -> KeyFileWrap.UNKNOWN
            wrapped == null -> KeyFileWrap.MISSING
            Aead.open(wrapped, Aead.keyOf(kek)).onSuccess { it.wipe() }.isSuccess -> KeyFileWrap.FITS
            else -> KeyFileWrap.FOREIGN
        }
    }

    private fun openWith(current: VaultEnvelope, dekBytes: ByteArray): ResultOf2<Unit, UnlockError> {
        val dek = Aead.keyOf(dekBytes).also { dekBytes.wipe() }
        val plain = Aead.open(current.data, dek).getOrElse {
            return ResultOf2.Failure(UnlockError.Unusable("The vault data does not match its key, restore a backup"))
        }
        val content = runCatching { json.decodeFromString<VaultContent>(plain.decodeToString()) }
            .also { plain.wipe() }
            .getOrElse { return ResultOf2.Failure(UnlockError.Unusable("Cannot parse the vault content: ${it.message}")) }

        envelope = current
        failedAttempts = 0
        state = VaultState.Unlocked(dek, content)
        infoLog { "Vault unlocked with ${content.hosts.size} host(s) and ${content.keys.size} key(s)" }
        return ResultOf2.Success(Unit)
    }

    /**
     * Checks [passphrase] against the passphrase wrap of [current] while unlocked. Refused without Argon2 during the
     * lockout, a wrong one counts towards it like a failed unlock. Must run under [lock].
     */
    private fun matchPassphrase(passphrase: CharArray, current: VaultEnvelope, actor: Actor): ResultOf2<Unit, UnlockError> {
        val now = clock()
        if (now < lockedUntil) return ResultOf2.Failure(UnlockError.LockedOut(lockedUntil))
        val kek = deriveKek(passphrase, current.kdf)
        val ok = Aead.open(current.wrappedDek.passphrase, Aead.keyOf(kek)).onSuccess { it.wipe() }.isSuccess
        kek.wipe()
        if (ok.not()) return registerFailure(now, actor)
        failedAttempts = 0
        return ResultOf2.Success(Unit)
    }

    private fun registerFailure(now: Long, actor: Actor): ResultOf2<Unit, UnlockError> {
        failedAttempts++
        val lockedOut = failedAttempts >= MAX_ATTEMPTS
        if (lockedOut.not()) {
            audit.record(actor, AuditAction.VAULT_UNLOCK_FAILED, detail = "attempt $failedAttempts of $MAX_ATTEMPTS")
            return ResultOf2.Failure(UnlockError.WrongPassphrase(MAX_ATTEMPTS - failedAttempts))
        }
        failedAttempts = 0
        lockedUntil = now + lockoutDuration.inWholeMilliseconds
        audit.record(actor, AuditAction.VAULT_LOCKED_OUT, detail = "$MAX_ATTEMPTS wrong passphrases")
        warnLog { "Vault unlock locked for $lockoutDuration after $MAX_ATTEMPTS wrong passphrases" }
        return ResultOf2.Failure(UnlockError.LockedOut(lockedUntil))
    }

    /** Reads the file and refuses KDF parameters that would exhaust the heap or hang the unlock. */
    private fun readEnvelope(): Result<VaultEnvelope> = runCatching {
        store.read().also { read -> read.kdf.problem()?.let { error("The vault file has unusable KDF parameters: $it") } }
    }

    private fun wrapDek(dek: SecretKey, passphrase: CharArray, params: KdfParams): SealedBox {
        val kek = deriveKek(passphrase, params)
        return wrapWith(dek, kek).also { kek.wipe() }
    }

    private fun wrapWith(dek: SecretKey, kek: ByteArray): SealedBox {
        val raw = dek.encoded
        return Aead.seal(raw, Aead.keyOf(kek)).also { raw.wipe() }
    }

    private fun encryptContent(content: VaultContent, dek: SecretKey): SealedBox {
        val plain = json.encodeToString<VaultContent>(content).toByteArray(Charsets.UTF_8)
        return Aead.seal(plain, dek).also { plain.wipe() }
    }

    private fun notifyListeners() {
        val current = state
        listeners.forEach { listener ->
            runCatching { listener(current) }.onFailure { warnLog { "A vault state listener failed: ${it.message}" } }
        }
    }

    companion object {
        /** Wrong passphrases before the lockout starts. */
        const val MAX_ATTEMPTS = 5

        /** Expected size of the key file in bytes. */
        const val KEY_FILE_SIZE = 32

        /** Reads the key file and checks its size. Create it with `head -c 32 /dev/urandom > /etc/dirl/kek`. */
        fun readKeyFile(file: File): Result<ByteArray> = runCatching {
            val bytes = file.readBytes()
            require(bytes.size == KEY_FILE_SIZE) { "Key file ${file.absolutePath} must contain exactly $KEY_FILE_SIZE bytes, has ${bytes.size}" }
            bytes
        }
    }
}
