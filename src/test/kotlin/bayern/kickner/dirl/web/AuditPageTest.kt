package bayern.kickner.dirl.web

import bayern.kickner.dirl.audit.Actor
import bayern.kickner.dirl.audit.AuditAction
import bayern.kickner.dirl.config.AppConfig
import bayern.kickner.dirl.config.OidcConfig
import bayern.kickner.dirl.createDirl
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.server.testing.testApplication
import java.net.URLEncoder
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The audit page and its filter. */
class AuditPageTest {
    private val actor = Actor("user-1", "Ada")
    private val dataDir = Files.createTempDirectory("dirl-audit").toFile()
    private val dirl = createDirl(
        AppConfig(
            publicUrl = "https://ssh.example.com",
            dataDir = dataDir.absolutePath,
            oidc = OidcConfig(issuer = "https://id.example.com", clientId = "dirl", clientSecret = "secret"),
        ),
        dataDir,
    )

    init {
        dirl.vault.setup("correct horse battery staple extra".toCharArray(), actor)
        // No longer written, older entries must still show and be found.
        dirl.audit.record(Actor.SYSTEM, AuditAction.KEY_EXCHANGE, "web-01", "mlkem768x25519-sha256, post-quantum")
        dirl.audit.record(actor, AuditAction.TERMINAL_OPENED, "db-02")
    }

    @Test
    fun `the filter finds an action as shown, with spaces, and by its enum name`(): Unit = testApplication {
        application { dirlModule(dirl) }
        val cookie = "$SESSION_COOKIE=${dirl.sessions.create(actor).token}"
        suspend fun audit(query: String) =
            client.get("/audit?q=${URLEncoder.encode(query, Charsets.UTF_8)}") { header(HttpHeaders.Cookie, cookie) }.bodyAsText()

        listOf("key exchange", "Key Exchange", "KEY_EXCHANGE", "key_exchange").forEach { query ->
            val page = audit(query)
            assertTrue("web-01" in page, "\"$query\" finds the key exchange")
            assertFalse("db-02" in page, "\"$query\" finds only the key exchange")
        }
        assertTrue("db-02" in audit("terminal opened"))
    }
}
