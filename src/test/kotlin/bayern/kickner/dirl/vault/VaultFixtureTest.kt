package bayern.kickner.dirl.vault

import bayern.kickner.dirl.ResultOf2
import bayern.kickner.dirl.audit.Actor
import bayern.kickner.dirl.audit.AuditLog
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** Unix milliseconds the fixture was written with. */
internal const val FIXTURE_TIME = 1_765_000_000_000L

/** Passphrase of the fixture vault. */
internal const val FIXTURE_PASSPHRASE = "correct horse battery staple extra"

/** The user who set up the fixture vault. */
internal val FIXTURE_ACTOR = Actor("fixture-sub", "Fixture Owner")

/** Content of the fixture vault, with the [settings] that setup wrote. */
internal fun fixtureContent(settings: VaultSettings) = VaultContent(
    hosts = listOf(
        Host(id = "h1", name = "web", address = "10.0.0.1", username = "root", keyId = "k1", tags = listOf("prod")),
    ),
    keys = listOf(
        SshKey(
            id = "k1",
            name = "fixture key",
            privateKeyPem = "-----BEGIN OPENSSH PRIVATE KEY-----\nfixture\n-----END OPENSSH PRIVATE KEY-----\n",
            publicKey = "ssh-ed25519 AAAAfixture fixture key",
            createdAt = FIXTURE_TIME,
        ),
    ),
    snippets = listOf(Snippet(id = "s1", name = "uptime", command = "uptime", folder = "status")),
    settings = settings,
)

/**
 * A vault written by Dirl 1.2.0 (`src/test/resources/vault-fixture`) must still open. The format is stable since 1.0.0,
 * a change in the encryption, the Base64 or the JSON would show up here first.
 */
class VaultFixtureTest {
    private val fixture = File("src/test/resources/vault-fixture")

    private fun copy(): File = Files.createTempDirectory("dirl-fixture").toFile().also { dir ->
        File(fixture, "vault.json").copyTo(File(dir, "vault.json"))
    }

    private fun vault(dir: File, keyFile: File? = null) = Vault(
        store = VaultStore(dir),
        audit = AuditLog(File(dir, "audit.jsonl"), clock = { FIXTURE_TIME }),
        keyFile = keyFile,
        clock = { FIXTURE_TIME },
    )

    private fun expected() = fixtureContent(
        VaultSettings(allowedUsers = listOf(AllowedUser(FIXTURE_ACTOR.sub, FIXTURE_ACTOR.name, FIXTURE_TIME)))
    )

    @Test
    fun `the vault of 1_2_0 opens with the passphrase`() {
        val vault = vault(copy())
        assertIs<ResultOf2.Success<Unit>>(vault.unlock(FIXTURE_PASSPHRASE.toCharArray(), FIXTURE_ACTOR))
        assertEquals(expected(), vault.content)
    }

    @Test
    fun `the vault of 1_2_0 opens with the key file`() {
        val vault = vault(copy(), File(fixture, "vault.key"))
        assertIs<ResultOf2.Success<Unit>>(vault.unlockWithKeyFile())
        assertEquals(expected(), vault.content)
    }
}
