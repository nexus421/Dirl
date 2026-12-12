package bayern.kickner.dirl.web

import bayern.kickner.dirl.audit.Actor
import bayern.kickner.dirl.audit.AuditAction
import bayern.kickner.dirl.config.AppConfig
import bayern.kickner.dirl.config.OidcConfig
import bayern.kickner.dirl.createDirl
import bayern.kickner.dirl.ssh.generateEd25519Key
import bayern.kickner.dirl.vault.Host
import bayern.kickner.dirl.vault.UnlockError
import io.ktor.client.HttpClient
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.header
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentDisposition
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.http.parameters
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The routes through which a private key leaves Dirl or disappears: export and delete. */
class KeyExportTest {
    private val actor = Actor("user-1", "Ada")
    private val passphrase = "correct horse battery staple extra"
    private val dataDir = Files.createTempDirectory("dirl-key-export").toFile()
    private val dirl = createDirl(
        AppConfig(
            publicUrl = "https://ssh.example.com",
            dataDir = dataDir.absolutePath,
            oidc = OidcConfig(issuer = "https://id.example.com", clientId = "dirl", clientSecret = "secret"),
        ),
        dataDir,
    )
    private val key = generateEd25519Key("deploy")

    init {
        dirl.vault.setup(passphrase.toCharArray(), actor)
        dirl.vault.update { it.copy(keys = listOf(key)) }
    }

    private class Browser(val client: HttpClient, val cookie: String)

    private fun ApplicationTestBuilder.browser(): Browser {
        application { dirlModule(dirl) }
        return Browser(createClient { followRedirects = false }, "$SESSION_COOKIE=${dirl.sessions.create(actor).token}")
    }

    private suspend fun Browser.post(path: String, form: Parameters = Parameters.Empty): HttpResponse =
        client.submitForm(path, form) {
            header(HttpHeaders.Cookie, cookie)
            header(HttpHeaders.Origin, "https://ssh.example.com")
        }

    private suspend fun Browser.export(passphrase: String) = post("/keys/${key.id}/export", parameters { append("passphrase", passphrase) })

    private fun audited(action: AuditAction) = dirl.audit.tail(1000).count { it.action == action }

    @Test
    fun `a key is exported only with the right passphrase and the export is audited`(): Unit = testApplication {
        val browser = browser()

        val refused = browser.export("not the passphrase at all")
        val page = refused.bodyAsText()
        assertEquals(HttpStatusCode.BadRequest, refused.status)
        assertTrue(page.contains("Wrong passphrase"), page)
        assertFalse(page.contains("PRIVATE KEY"), "no part of the key on a refused export")
        assertEquals(null, refused.headers[HttpHeaders.ContentDisposition])
        assertEquals(0, audited(AuditAction.KEY_EXPORTED))

        val exported = browser.export(passphrase)
        assertEquals(HttpStatusCode.OK, exported.status)
        assertEquals(key.privateKeyPem, exported.bodyAsText())
        assertTrue(exported.headers[HttpHeaders.ContentDisposition]!!.startsWith("attachment"), "a download, not a page")
        val entry = dirl.audit.tail(1000).single { it.action == AuditAction.KEY_EXPORTED }
        assertEquals(actor.sub, entry.sub)
        assertEquals("deploy", entry.detail)
    }

    @Test
    fun `wrong passphrases on the key export share the unlock lockout`(): Unit = testApplication {
        val browser = browser()
        repeat(4) { assertEquals(HttpStatusCode.BadRequest, browser.export("not the passphrase at all").status) }
        val locked = browser.export("not the passphrase at all").bodyAsText()
        assertTrue(locked.contains("Too many wrong passphrases"), locked)

        val stillLocked = browser.export(passphrase)
        assertEquals(HttpStatusCode.BadRequest, stillLocked.status, "the right passphrase does not help during the lockout")
        assertFalse(stillLocked.bodyAsText().contains("PRIVATE KEY"))
        assertEquals(0, audited(AuditAction.KEY_EXPORTED))
        assertEquals(1, audited(AuditAction.VAULT_LOCKED_OUT))
        // The export is no way around the lockout of the passphrase change and the other checks.
        assertIs<UnlockError.LockedOut>((dirl.vault.verifyPassphrase(passphrase.toCharArray(), actor) as bayern.kickner.dirl.ResultOf2.Failure).value)
    }

    @Test
    fun `the file name of an exported key cannot carry path or header characters`(): Unit = testApplication {
        dirl.vault.update { c -> c.copy(keys = c.keys.map { it.copy(name = "../evil\r\nX: y\"") }) }
        val exported = browser().export(passphrase)
        assertEquals(HttpStatusCode.OK, exported.status)
        val header = assertNotNull(exported.headers[HttpHeaders.ContentDisposition])
        assertFalse(header.any { it == '/' || it == '\r' || it == '\n' }, header)
        assertEquals("id_.._evil__X__y_", ContentDisposition.parse(header).parameter(ContentDisposition.Parameters.FileName))
        assertEquals(null, exported.headers["X"], "no header of its own")
    }

    @Test
    fun `a key used by a host is not deleted, also not by a request typed by hand`(): Unit = testApplication {
        val spare = generateEd25519Key("spare")
        val host = Host(id = "h", name = "web", address = "10.0.0.5", username = "root", keyId = key.id)
        dirl.vault.update { it.copy(keys = listOf(key, spare), hosts = listOf(host)) }
        val browser = browser()

        val refused = browser.post("/keys/${key.id}/delete")
        assertEquals(HttpStatusCode.BadRequest, refused.status)
        assertTrue(refused.bodyAsText().contains("is used by web"))
        assertEquals(listOf(key.id, spare.id), dirl.vault.content!!.keys.map { it.id }, "the used key stays")
        assertEquals(0, audited(AuditAction.KEY_DELETED))

        val deleted = browser.post("/keys/${spare.id}/delete")
        assertEquals("/keys?done=key-deleted", deleted.headers[HttpHeaders.Location])
        assertEquals(listOf(key.id), dirl.vault.content!!.keys.map { it.id })
        assertEquals("spare", dirl.audit.tail(1000).single { it.action == AuditAction.KEY_DELETED }.detail)
    }
}
