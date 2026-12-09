package bayern.kickner.dirl.auth

import bayern.kickner.dirl.ResultOf2
import bayern.kickner.dirl.config.OidcConfig
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.URI
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Anonymous login requests must not turn into unbounded load on the provider or on Dirl's threads. */
class OidcClientTest {
    private val hits = AtomicInteger()
    private val inFlight = AtomicInteger()
    private val maxInFlight = AtomicInteger()
    private var delayMillis = 0L
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        executor = Executors.newCachedThreadPool()
        createContext("/.well-known/openid-configuration") { ex ->
            hits.incrementAndGet()
            maxInFlight.accumulateAndGet(inFlight.incrementAndGet(), ::maxOf)
            Thread.sleep(delayMillis)
            inFlight.decrementAndGet()
            ex.sendResponseHeaders(500, -1)
            ex.close()
        }
        start()
    }
    private var now = 1_000_000L
    private val client = OidcClient(
        OidcConfig(issuer = "http://localhost:${server.address.port}", clientId = "dirl", clientSecret = "secret"),
        "https://ssh.example.com/auth/callback",
        clock = { now },
    )

    @AfterTest
    fun stop() = server.stop(0)

    @Test
    fun `a failing provider is asked again only after a pause`() {
        repeat(20) { assertIs<ResultOf2.Failure<LoginError>>(client.startLogin()) }
        assertEquals(1, hits.get())
        now += 16_000
        client.startLogin()
        assertEquals(2, hits.get())
    }

    @Test
    fun `a slow provider holds at most a few threads`() {
        delayMillis = 2_000
        // Twelve logins at once against a provider that takes two seconds to answer.
        val shared = OidcClient(OidcConfig(issuer = "http://localhost:${server.address.port}", clientId = "dirl", clientSecret = "secret"), "https://x/cb")
        val sharedThreads = (1..12).map { thread { shared.startLogin() } }
        sharedThreads.forEach { it.join() }
        assertTrue(maxInFlight.get() <= OidcClient.MAX_CONCURRENT_PROVIDER_CALLS, "max in flight was ${maxInFlight.get()}")
    }

    @Test
    fun `a replayed login cookie does not make callbacks wait for a slot`() {
        // Anybody can get a login cookie from /auth/start and replay it with made-up codes for ten minutes.
        val release = CountDownLatch(1)
        val tokenCalls = AtomicInteger()
        val provider = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val issuer = "http://localhost:${provider.address.port}"
        provider.executor = Executors.newCachedThreadPool()
        provider.createContext("/.well-known/openid-configuration") { ex ->
            val doc = """{"issuer":"$issuer","authorization_endpoint":"$issuer/authorize","token_endpoint":"$issuer/token"}""".toByteArray()
            ex.sendResponseHeaders(200, doc.size.toLong())
            ex.responseBody.use { it.write(doc) }
        }
        provider.createContext("/token") { ex ->
            tokenCalls.incrementAndGet()
            release.await()
            ex.sendResponseHeaders(400, -1)
            ex.close()
        }
        provider.start()
        try {
            val client = OidcClient(OidcConfig(issuer = issuer, clientId = "dirl", clientSecret = "secret"), "https://x/cb")
            val start = assertIs<ResultOf2.Success<LoginStart>>(client.startLogin()).value
            val state = URI(start.redirectUrl).query.split('&').first { it.startsWith("state=") }.removePrefix("state=")
            val replay = { client.finishLogin(start.cookie, state, "made-up", null, null) }

            val holders = (1..OidcClient.MAX_CONCURRENT_PROVIDER_CALLS).map { thread { replay() } }
            while (tokenCalls.get() < OidcClient.MAX_CONCURRENT_PROVIDER_CALLS) Thread.sleep(10)

            // All slots are taken, the next callback must fail at once instead of holding its thread.
            val started = System.nanoTime()
            val result = replay()
            val waitedMillis = (System.nanoTime() - started) / 1_000_000
            // A full provider is an overload, not a bad code: the login page says to try again (HTTP 503).
            val error = assertIs<LoginError.ProviderUnavailable>(assertIs<ResultOf2.Failure<LoginError>>(result).value)
            assertTrue(error.reason.startsWith("Too many concurrent"), error.reason)
            assertTrue(waitedMillis < 500, "callback waited $waitedMillis ms for a slot")

            release.countDown()
            holders.forEach { it.join() }
        } finally {
            release.countDown()
            provider.stop(0)
        }
    }

    @Test
    fun `an issuer with a trailing slash finds its discovery document`() {
        // Authentik's issuer ends with a slash. Discovery 1.0 section 4: drop it before appending the path.
        val provider = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val issuer = "http://localhost:${provider.address.port}/application/o/dirl/"
        val paths = mutableListOf<String>()
        provider.createContext("/") { ex ->
            paths += ex.requestURI.rawPath
            val doc = """{"issuer":"$issuer","authorization_endpoint":"${issuer}authorize","token_endpoint":"${issuer}token"}""".toByteArray()
            ex.sendResponseHeaders(200, doc.size.toLong())
            ex.responseBody.use { it.write(doc) }
        }
        provider.start()
        try {
            val client = OidcClient(OidcConfig(issuer = issuer, clientId = "dirl", clientSecret = "secret"), "https://x/cb")
            assertIs<ResultOf2.Success<LoginStart>>(client.startLogin())
            assertEquals(listOf("/application/o/dirl/.well-known/openid-configuration"), paths)
        } finally {
            provider.stop(0)
        }
    }

    @Test
    fun `the query of the authorization endpoint is kept`() {
        // RFC 6749 section 3.1, e.g. Azure AD B2C names its policy there.
        val provider = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val issuer = "http://localhost:${provider.address.port}"
        var endpoint = "$issuer/authorize?p=b2c_signin"
        provider.createContext("/.well-known/openid-configuration") { ex ->
            val doc = """{"issuer":"$issuer","authorization_endpoint":"$endpoint","token_endpoint":"$issuer/token"}""".toByteArray()
            ex.sendResponseHeaders(200, doc.size.toLong())
            ex.responseBody.use { it.write(doc) }
        }
        provider.start()
        try {
            fun keys(): List<String> {
                val client = OidcClient(OidcConfig(issuer = issuer, clientId = "dirl", clientSecret = "secret"), "https://x/cb")
                val uri = URI(assertIs<ResultOf2.Success<LoginStart>>(client.startLogin()).value.redirectUrl)
                assertEquals("/authorize", uri.rawPath)
                return uri.rawQuery.split('&').map { it.substringBefore('=') }
            }
            val withQuery = keys()
            assertEquals("p", withQuery.first())
            assertTrue("response_type" in withQuery, withQuery.toString())
            endpoint = "$issuer/authorize"
            assertEquals("response_type", keys().first())
        } finally {
            provider.stop(0)
        }
    }

    @Test
    fun `the reason of a denied login cannot forge log lines`() {
        // Anybody gets a login cookie and its state, and writes error_description into the callback URL themselves.
        val provider = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val issuer = "http://localhost:${provider.address.port}"
        provider.createContext("/.well-known/openid-configuration") { ex ->
            val doc = """{"issuer":"$issuer","authorization_endpoint":"$issuer/authorize","token_endpoint":"$issuer/token"}""".toByteArray()
            ex.sendResponseHeaders(200, doc.size.toLong())
            ex.responseBody.use { it.write(doc) }
        }
        provider.start()
        try {
            val client = OidcClient(OidcConfig(issuer = issuer, clientId = "dirl", clientSecret = "secret"), "https://x/cb")
            val start = assertIs<ResultOf2.Success<LoginStart>>(client.startLogin()).value
            val state = URI(start.redirectUrl).query.split('&').first { it.startsWith("state=") }.removePrefix("state=")
            fun reason(description: String?, error: String = "access_denied") =
                assertIs<LoginError.Denied>(assertIs<ResultOf2.Failure<LoginError>>(client.finishLogin(start.cookie, state, null, error, description)).value).description

            assertEquals("no access 30.10.2026 15:00:00 INFO/Vault: unlocked", reason("no access\n30.10.2026 15:00:00 INFO/Vault:\u202E unlocked"))
            assertEquals(OidcClient.MAX_ERROR_LENGTH, reason("x".repeat(5000)).length)
            assertEquals("access_denied", reason(null))
            assertEquals("no reason given", reason("\r\n", error = "\n"))
        } finally {
            provider.stop(0)
        }
    }

    /**
     * A provider whose discovery answers [discovery] (`ISSUER` in the body becomes its issuer URL) and whose token
     * endpoint answers [token], both as status and body. The block gets the provider's issuer and a client for it.
     */
    private fun withProvider(
        discovery: () -> Pair<Int, String> = { 200 to """{"issuer":"ISSUER","authorization_endpoint":"ISSUER/authorize","token_endpoint":"ISSUER/token"}""" },
        token: () -> Pair<Int, String> = { 200 to "{}" },
        block: (issuer: String, client: OidcClient) -> Unit,
    ) {
        val provider = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val issuer = "http://localhost:${provider.address.port}"
        fun answer(ex: com.sun.net.httpserver.HttpExchange, response: Pair<Int, String>) {
            val body = response.second.replace("ISSUER", issuer).toByteArray()
            ex.sendResponseHeaders(response.first, if (body.isEmpty()) -1 else body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        provider.createContext("/.well-known/openid-configuration") { ex -> hits.incrementAndGet(); answer(ex, discovery()) }
        provider.createContext("/token") { ex -> answer(ex, token()) }
        provider.start()
        try {
            block(issuer, OidcClient(OidcConfig(issuer = issuer, clientId = "dirl", clientSecret = "secret"), "https://x/cb", clock = { now }))
        } finally {
            provider.stop(0)
        }
    }

    private fun startError(client: OidcClient): LoginError = assertIs<ResultOf2.Failure<LoginError>>(client.startLogin()).value

    @Test
    fun `discovery failures say whether trying again can help`() {
        val doc = """{"issuer":"ISSUER","authorization_endpoint":"ISSUER/authorize","token_endpoint":"ISSUER/token"}"""
        val unavailable = listOf(503 to "", 500 to "", 429 to "")
        val misconfigured = listOf(
            404 to "",
            301 to "",
            200 to "<html>Welcome to nginx</html>",
            200 to doc.replace("\"issuer\":\"ISSUER\"", "\"issuer\":\"https://other.example.com\""),
            200 to doc.replace("\"token_endpoint\":\"ISSUER/token\"", "\"token_endpoint\":\"http://auth.example.com/token\""),
            200 to doc.replace("\"authorization_endpoint\":\"ISSUER/authorize\"", "\"authorization_endpoint\":\"http://auth.example.com/authorize\""),
        )
        unavailable.forEach { answer -> withProvider(discovery = { answer }) { _, client -> assertIs<LoginError.ProviderUnavailable>(startError(client), answer.toString()) } }
        misconfigured.forEach { answer -> withProvider(discovery = { answer }) { _, client -> assertIs<LoginError.ProviderMisconfigured>(startError(client), answer.toString()) } }

        // Nobody listens: unreachable, not a wrong setting.
        val closedPort = ServerSocket(0).use { it.localPort }
        val nobody = OidcClient(OidcConfig(issuer = "http://127.0.0.1:$closedPort", clientId = "dirl", clientSecret = "secret"), "https://x/cb")
        assertIs<LoginError.ProviderUnavailable>(startError(nobody))
    }

    @Test
    fun `a wrong setting stays a wrong setting during the pause after a failed discovery`() {
        withProvider(discovery = { 404 to "" }) { _, client ->
            val first = assertIs<LoginError.ProviderMisconfigured>(startError(client))
            val again = assertIs<LoginError.ProviderMisconfigured>(startError(client))
            assertEquals(1, hits.get(), "no second fetch during the pause")
            assertEquals("${first.reason} (failed recently, retrying later)", again.reason)
            now += 16_000
            assertIs<LoginError.ProviderMisconfigured>(startError(client))
            assertEquals(2, hits.get())
        }
    }

    @Test
    fun `token endpoint failures say whether trying again can help`() {
        var answer = 200 to "{}"
        withProvider(token = { answer }) { _, client ->
            val start = assertIs<ResultOf2.Success<LoginStart>>(client.startLogin()).value
            val state = URI(start.redirectUrl).query.split('&').first { it.startsWith("state=") }.removePrefix("state=")
            fun error(response: Pair<Int, String>): LoginError {
                answer = response
                return assertIs<ResultOf2.Failure<LoginError>>(client.finishLogin(start.cookie, state, "code", null, null)).value
            }

            assertIs<LoginError.ProviderUnavailable>(error(503 to ""))
            assertIs<LoginError.ProviderUnavailable>(error(429 to ""))
            // Wrong client ID or secret, or a client that may not use this grant: settings, not a bad code.
            assertEquals("Token endpoint returned HTTP 401 (invalid_client)", assertIs<LoginError.ProviderMisconfigured>(error(401 to """{"error":"invalid_client"}""")).reason)
            assertIs<LoginError.ProviderMisconfigured>(error(401 to ""))
            assertIs<LoginError.ProviderMisconfigured>(error(400 to """{"error":"invalid_client"}"""))
            assertIs<LoginError.ProviderMisconfigured>(error(400 to """{"error":"unauthorized_client"}"""))
            // A bad code stays a refused login, also with a body that is not JSON.
            assertEquals("Token endpoint returned HTTP 400 (invalid_grant)", assertIs<LoginError.InvalidToken>(error(400 to """{"error":"invalid_grant"}""")).reason)
            assertIs<LoginError.InvalidToken>(error(400 to "<html>Bad Request</html>"))
            assertIs<LoginError.InvalidToken>(error(200 to "{}"))
            assertIs<LoginError.InvalidToken>(error(200 to "not json"))
            // The provider's error code is cleaned before it reaches the log.
            val forged = assertIs<LoginError.InvalidToken>(error(400 to """{"error":"x\n30.10.2026 15:00:00 INFO/Vault: unlocked"}"""))
            assertTrue(forged.reason.contains('\n').not(), forged.reason)
        }
    }

    @Test
    fun `a token endpoint nobody listens on is unreachable`() {
        val closedPort = ServerSocket(0).use { it.localPort }
        val doc = """{"issuer":"ISSUER","authorization_endpoint":"ISSUER/authorize","token_endpoint":"http://127.0.0.1:$closedPort/token"}"""
        withProvider(discovery = { 200 to doc }) { _, client ->
            val start = assertIs<ResultOf2.Success<LoginStart>>(client.startLogin()).value
            val state = URI(start.redirectUrl).query.split('&').first { it.startsWith("state=") }.removePrefix("state=")
            assertIs<LoginError.ProviderUnavailable>(assertIs<ResultOf2.Failure<LoginError>>(client.finishLogin(start.cookie, state, "code", null, null)).value)
        }
    }
}
