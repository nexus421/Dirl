package bayern.kickner.dirl.web

import bayern.kickner.dirl.ResultOf2
import bayern.kickner.dirl.audit.Actor
import bayern.kickner.dirl.audit.AuditAction
import bayern.kickner.dirl.config.AppConfig
import bayern.kickner.dirl.config.OidcConfig
import bayern.kickner.dirl.config.UnlockMode
import bayern.kickner.dirl.config.validateConfig
import bayern.kickner.dirl.createDirl
import bayern.kickner.dirl.vault.KeyFileWrap
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.statement.bodyAsText
import io.ktor.client.statement.readRawBytes
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.parameters
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class WebTest {
    private val config = AppConfig(
        publicUrl = "https://ssh.example.com",
        dataDir = Files.createTempDirectory("dirl-web").toString(),
        oidc = OidcConfig(issuer = "https://id.example.com", clientId = "dirl", clientSecret = "secret", allowedSubjects = listOf("user-1")),
    )
    private val dirl = createDirl(config, java.io.File(config.dataDir))

    private fun ApplicationTestBuilder.noRedirects() = createClient { followRedirects = false }

    @Test
    fun `every response carries the security headers`(): Unit = testApplication {
        application { dirlModule(dirl) }
        val response = noRedirects().get("/healthz")
        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(CONTENT_SECURITY_POLICY, response.headers["Content-Security-Policy"])
        assertEquals("nosniff", response.headers["X-Content-Type-Options"])
        // "no-referrer" makes browsers send "Origin: null" on form posts, which the origin check rejects.
        assertEquals("same-origin", response.headers["Referrer-Policy"])
        assertEquals("max-age=31536000", response.headers["Strict-Transport-Security"])
        assertTrue(CONTENT_SECURITY_POLICY.contains("manifest-src 'self'"), "the browser may load the app manifest")
    }

    @Test
    fun `the app manifest and its icons load without a session`(): Unit = testApplication {
        application { dirlModule(dirl) }
        val client = noRedirects()
        val response = client.get("/static/manifest.json")
        assertEquals(HttpStatusCode.OK, response.status, "browsers fetch the manifest without cookies")
        assertTrue(response.headers[HttpHeaders.ContentType]!!.startsWith("application/json"), response.headers.toString())
        val manifest = Json.parseToJsonElement(response.bodyAsText()).jsonObject
        assertEquals("Dirl", manifest["name"]?.jsonPrimitive?.content)
        assertEquals("standalone", manifest["display"]?.jsonPrimitive?.content)
        assertEquals("/", manifest["start_url"]?.jsonPrimitive?.content)
        val icons = manifest["icons"]!!.jsonArray.map { it.jsonObject }
        assertEquals(setOf("192x192", "512x512"), icons.map { it["sizes"]!!.jsonPrimitive.content }.toSet(), "Chromium needs both")
        val maskable = icons.filter { it["purpose"]?.jsonPrimitive?.content == "maskable" }.map { it["src"]!!.jsonPrimitive.content }
        assertEquals(listOf("/static/icons/app-maskable-512.png"), maskable, "without one Android puts the icon on a white plate")
        (icons.map { it["src"]!!.jsonPrimitive.content to it["sizes"]!!.jsonPrimitive.content } + ("/static/icons/app-180.png" to "180x180")).forEach { (src, sizes) ->
            val icon = client.get(src)
            assertEquals(HttpStatusCode.OK, icon.status, src)
            assertEquals("image/png", icon.headers[HttpHeaders.ContentType], src)
            assertEquals(sizes, pngSize(icon.readRawBytes()), src)
        }
    }

    @Test
    fun `the phone icons fill their whole square, the system cuts the corners`() {
        listOf("app-180.png", "app-maskable-512.png").forEach { name ->
            val icon = ImageIO.read(assertNotNull(javaClass.getResource("/static/icons/$name"), name))
            val corners = listOf(0 to 0, icon.width - 1 to 0, 0 to icon.height - 1, icon.width - 1 to icon.height - 1)
            corners.forEach { (x, y) -> assertEquals(255, icon.getRGB(x, y) ushr 24, "$name is transparent at $x,$y") }
        }
    }

    @Test
    fun `the logo moves before the work and stands still in the app bar`(): Unit = testApplication {
        val unlocked = dirlWithRelease(null)
        application { dirlModule(unlocked) }
        val cookie = "$SESSION_COOKIE=${unlocked.sessions.create(Actor("user-1", "Ada")).token}"
        val client = noRedirects()
        val bar = client.get("/") { header(HttpHeaders.Cookie, cookie) }.bodyAsText().substringAfter("<header class=\"appbar\">").substringBefore("</header>")
        assertTrue(bar.contains("src=\"/static/favicon.svg\""), bar)
        assertFalse(bar.contains("/static/logo.svg"), "every click loads a new page, the logo would start again each time")

        unlocked.vault.seal(Actor("user-1", "Ada"))
        val unlock = client.get("/unlock") { header(HttpHeaders.Cookie, cookie) }.bodyAsText().substringAfter("<div class=\"center-card\">")
        assertTrue(unlock.contains("Unlock vault") && unlock.contains("src=\"/static/logo.svg\""), unlock)
    }

    @Test
    fun `the moving logo plays once and only for people who want motion`(): Unit = testApplication {
        application { dirlModule(dirl) }
        val client = noRedirects()
        val logo = client.get("/static/logo.svg")
        assertEquals(HttpStatusCode.OK, logo.status, "the login page needs it without a session")
        assertTrue(logo.headers[HttpHeaders.ContentType]!!.startsWith("image/svg+xml"), logo.headers.toString())
        val svg = logo.bodyAsText()
        assertFalse(svg.contains("infinite"), "it lights up once and stays on")
        assertFalse(svg.substringBefore("@media (prefers-reduced-motion: no-preference)").contains("animation"), "motion only inside the media query")
        assertTrue(svg.contains("animation"), svg)
        assertFalse(client.get("/static/favicon.svg").bodyAsText().contains("animation"), "Firefox would play it in the tab")
    }

    /** `WIDTHxHEIGHT` from the header of a PNG file. */
    private fun pngSize(png: ByteArray): String {
        assertTrue(png.copyOfRange(1, 4).decodeToString() == "PNG", "not a PNG")
        fun int(at: Int) = (0..3).fold(0) { acc, i -> (acc shl 8) or (png[at + i].toInt() and 0xff) }
        return "${int(16)}x${int(20)}"
    }

    @Test
    fun `every page links the manifest and the home screen icon`(): Unit = testApplication {
        val unlocked = dirlWithRelease(null)
        application { dirlModule(unlocked) }
        val client = noRedirects()
        val cookie = "$SESSION_COOKIE=${unlocked.sessions.create(Actor("user-1", "Ada")).token}"
        listOf(client.get("/login"), client.get("/") { header(HttpHeaders.Cookie, cookie) }).forEach { response ->
            val page = response.bodyAsText()
            assertEquals(HttpStatusCode.OK, response.status, page)
            assertTrue(page.contains("<link href=\"/static/manifest.json\" rel=\"manifest\">"), page)
            assertTrue(page.contains("<link href=\"/static/icons/app-180.png\" rel=\"apple-touch-icon\">"), page)
            assertTrue(page.contains("<meta name=\"theme-color\""), page)
        }
    }

    /** A Dirl whose update check answers [latest] instead of asking GitHub, counting the questions in [asked]. */
    private fun dirlWithRelease(latest: String?, asked: AtomicInteger = AtomicInteger()) = createDirl(
        config, Files.createTempDirectory("dirl-update-web").toFile(), latestRelease = { asked.incrementAndGet(); latest },
    ).also { it.vault.setup("correct horse battery staple extra".toCharArray(), Actor("user-1", "Ada")) }

    @Test
    fun `opening a page starts the update check`(): Unit = testApplication {
        val asked = AtomicInteger()
        val dirl = dirlWithRelease("99.0.0", asked)
        application { dirlModule(dirl) }
        val cookie = "$SESSION_COOKIE=${dirl.sessions.create(Actor("user-1", "Ada")).token}"
        assertEquals(0, asked.get(), "nothing is asked before a page is opened")
        noRedirects().get("/") { header(HttpHeaders.Cookie, cookie) }
        val deadline = System.currentTimeMillis() + 5000
        while (asked.get() == 0 && System.currentTimeMillis() < deadline) Thread.sleep(10)
        assertEquals(1, asked.get())
        noRedirects().get("/keys") { header(HttpHeaders.Cookie, cookie) }
        Thread.sleep(200)
        assertEquals(1, asked.get(), "the next page within the hour does not ask again")
    }

    @Test
    fun `a newer release shows in the footer of logged in pages only`(): Unit = testApplication {
        val dirl = dirlWithRelease("99.0.0")
        runBlocking { dirl.updates.checkIfDue(CoroutineScope(Dispatchers.IO))?.join() }
        application { dirlModule(dirl) }
        val client = noRedirects()
        val cookie = "$SESSION_COOKIE=${dirl.sessions.create(Actor("user-1", "Ada")).token}"

        val page = client.get("/") { header(HttpHeaders.Cookie, cookie) }.bodyAsText()
        assertTrue(page.contains("99.0.0 available"), "footer must show the release")
        assertTrue(page.contains("href=\"https://github.com/nexus421/Dirl/releases/tag/v99.0.0\""), "link to the release")
        val login = client.get("/login").bodyAsText()
        assertFalse(login.contains("available"), "not before login")
        assertFalse(login.contains("<footer") || login.contains(bayern.kickner.dirl.BuildConfig.VERSION), "and no version either")
        val settings = client.get("/settings") { header(HttpHeaders.Cookie, cookie) }.bodyAsText()
        assertTrue(settings.contains("99.0.0"), "the settings show the latest release")
    }

    @Test
    fun `the running version shows no update`(): Unit = testApplication {
        val dirl = dirlWithRelease(bayern.kickner.dirl.BuildConfig.VERSION)
        runBlocking { dirl.updates.checkIfDue(CoroutineScope(Dispatchers.IO))?.join() }
        application { dirlModule(dirl) }
        val cookie = "$SESSION_COOKIE=${dirl.sessions.create(Actor("user-1", "Ada")).token}"
        assertFalse(noRedirects().get("/") { header(HttpHeaders.Cookie, cookie) }.bodyAsText().contains("available"))
    }

    @Test
    fun `the update check can be turned off and on in the settings`(): Unit = testApplication {
        val dirl = dirlWithRelease("99.0.0")
        runBlocking { dirl.updates.checkIfDue(CoroutineScope(Dispatchers.IO))?.join() }
        application { dirlModule(dirl) }
        val client = noRedirects()
        val cookie = "$SESSION_COOKIE=${dirl.sessions.create(Actor("user-1", "Ada")).token}"
        suspend fun save(on: Boolean) = client.submitForm("/settings/updates", parameters { if (on) append("updateCheck", "on") }) {
            header(HttpHeaders.Cookie, cookie)
            header(HttpHeaders.Origin, "https://ssh.example.com")
        }

        val off = save(on = false)
        assertEquals(HttpStatusCode.Found, off.status)
        assertEquals("/settings?done=settings-saved", off.headers[HttpHeaders.Location])
        assertFalse(dirl.vault.content!!.settings.updateCheck)
        assertFalse(client.get("/") { header(HttpHeaders.Cookie, cookie) }.bodyAsText().contains("available"), "hidden when off")
        val audited = dirl.audit.tail().first()
        assertEquals(AuditAction.SETTINGS_CHANGED, audited.action)
        assertEquals("updateCheck=off", audited.detail)

        save(on = true)
        assertTrue(dirl.vault.content!!.settings.updateCheck)
        assertTrue(client.get("/") { header(HttpHeaders.Cookie, cookie) }.bodyAsText().contains("99.0.0 available"))
    }

    @Test
    fun `the terminal clipboard can be turned on and off in the settings`(): Unit = testApplication {
        val dirl = dirlWithRelease(null)
        application { dirlModule(dirl) }
        val client = noRedirects()
        val cookie = "$SESSION_COOKIE=${dirl.sessions.create(Actor("user-1", "Ada")).token}"
        val key = bayern.kickner.dirl.ssh.generateEd25519Key("k")
        val host = bayern.kickner.dirl.vault.Host(id = "h", name = "web", address = "127.0.0.1", port = 1, username = "u", keyId = key.id)
        dirl.vault.update { it.copy(keys = listOf(key), hosts = listOf(host)) }
        suspend fun save(on: Boolean) = client.submitForm("/settings/terminal", parameters { if (on) append("terminalClipboard", "on") }) {
            header(HttpHeaders.Cookie, cookie)
            header(HttpHeaders.Origin, "https://ssh.example.com")
        }
        suspend fun terminal() = client.get("/hosts/h/terminal") { header(HttpHeaders.Cookie, cookie) }.bodyAsText()

        assertFalse(dirl.vault.content!!.settings.terminalClipboard, "off by default")
        assertFalse(terminal().contains("data-clipboard"))
        assertTrue(client.get("/settings") { header(HttpHeaders.Cookie, cookie) }.bodyAsText().contains("name=\"terminalClipboard\""))

        val on = save(on = true)
        assertEquals(HttpStatusCode.Found, on.status)
        assertEquals("/settings?done=settings-saved", on.headers[HttpHeaders.Location])
        assertTrue(dirl.vault.content!!.settings.terminalClipboard)
        assertEquals("terminalClipboard=on", dirl.audit.tail().first().detail)
        assertEquals(AuditAction.SETTINGS_CHANGED, dirl.audit.tail().first().action)
        assertTrue(terminal().contains("data-clipboard=\"on\""))
        val checkbox = Regex("<input[^>]*name=\"terminalClipboard\"[^>]*>").find(client.get("/settings") { header(HttpHeaders.Cookie, cookie) }.bodyAsText())!!.value
        assertTrue(checkbox.contains("checked"), "the settings show it as on")

        save(on = false)
        assertFalse(dirl.vault.content!!.settings.terminalClipboard)
        assertEquals("terminalClipboard=off", dirl.audit.tail().first().detail)
        assertFalse(terminal().contains("data-clipboard"))
    }

    /** A sample like a Debian 13 host sends, with a hostile unit name. */
    private val sample = bayern.kickner.dirl.ssh.RawMetrics(
        uptimeSeconds = 3 * 86400.0 + 7200, load1 = 0.54, load5 = 0.50, load15 = 0.37, cpuPercent = 12.0, cores = 4,
        memTotalKiB = 4_000_000, memAvailableKiB = 1_000_000, swapTotalKiB = 1_000_000, swapFreeKiB = 750_000,
        disks = listOf(
            bayern.kickner.dirl.ssh.DiskUsage("/dev/sda1", "/", "ext4", 10_000_000, 2_500_000),
            bayern.kickner.dirl.ssh.DiskUsage("/dev/sdb1", "/srv/data", "xfs", 20_000_000, 18_000_000),
        ),
        reboot = bayern.kickner.dirl.ssh.RebootStatus(needed = true, newerKernel = "6.12.41+deb13-amd64"),
        failedUnits = listOf("backup.service", "<script>alert(1)</script>.service"),
        osName = "Debian GNU/Linux 13 (trixie)", kernel = "6.12.38+deb13-amd64", loggedInUsers = 2,
        zram = bayern.kickner.dirl.ssh.ZramUsage(origBytes = 1_288_490_188, comprBytes = 429_496_729, memUsedBytes = 440_000_000),
    )

    /** A number as Dirl prints it, in the JVM's locale like the pages (`0,54` with a German one). */
    private fun num(pattern: String, value: Double) = pattern.format(value)

    /** The overview row of the host named [name] in [page]. */
    private fun cardOf(page: String, name: String): String =
        page.split("class=\"host-row ").drop(1).first { it.contains(">$name</a>") }

    @Test
    fun `the overview shows exactly the metrics chosen per host`(): Unit = testApplication {
        dirl.vault.setup("correct horse battery staple extra".toCharArray(), Actor("user-1", "Ada"))
        val key = bayern.kickner.dirl.ssh.generateEd25519Key("k")
        val plain = bayern.kickner.dirl.vault.Host(id = "a", name = "plain", address = "10.0.0.1", username = "u", keyId = key.id)
        val all = plain.copy(id = "b", name = "everything", overview = bayern.kickner.dirl.vault.OverviewMetric.entries.toSet())
        val none = plain.copy(id = "c", name = "nothing", overview = emptySet())
        dirl.vault.update { it.copy(keys = listOf(key), hosts = listOf(plain, all, none)) }
        listOf(plain, all, none).forEach { dirl.metrics.record(it.id, sample) }
        application { dirlModule(dirl) }
        val cookie = "$SESSION_COOKIE=${dirl.sessions.create(Actor("user-1", "Ada")).token}"
        val page = noRedirects().get("/") { header(HttpHeaders.Cookie, cookie) }.bodyAsText()

        val default = cardOf(page, "plain")
        listOf(">CPU<", ">RAM<", ">Disk<").forEach { assertTrue(default.contains(it), "default shows $it") }
        listOf("Load", "Swap", "Up ", "failed", "Reboot", "zram", "Debian", "logged in", "/srv/data").forEach { assertFalse(default.contains(it), "default hides $it") }

        val everything = cardOf(page, "everything")
        assertTrue(everything.contains("title=\"/srv/data\""), "a long mount point stays readable as tooltip")
        listOf(
            ">CPU<", ">RAM<", ">Swap<", ">Disk<", ">/srv/data<",
            "Load ${num("%.2f", 0.54)} ${num("%.2f", 0.50)} ${num("%.2f", 0.37)}", "4 cores", "Up 3 d 2 h", "Reboot needed",
            "2 failed services", "zram ${num("%.1f", 1.2)} GiB in 420 MiB RAM (${num("%.1f", 2.9)}x)", "Debian GNU/Linux 13 (trixie)", "6.12.38+deb13-amd64",
            "2 logged in",
        ).forEach { assertTrue(everything.contains(it), "all metrics show $it") }

        val nothing = cardOf(page, "nothing")
        assertFalse(nothing.contains("class=\"meters\"") || nothing.contains("class=\"facts\""), "nothing chosen shows no metrics")
        assertTrue(nothing.contains("status-icon"), "the connection state stays")
    }

    @Test
    fun `zram shows how much RAM it really saves and says when it is nearly empty`(): Unit = testApplication {
        dirl.vault.setup("correct horse battery staple extra".toCharArray(), Actor("user-1", "Ada"))
        val key = bayern.kickner.dirl.ssh.generateEd25519Key("k")
        val zramOnly = setOf(bayern.kickner.dirl.vault.OverviewMetric.ZRAM)
        val busy = bayern.kickner.dirl.vault.Host(id = "a", name = "busy", address = "10.0.0.1", username = "u", keyId = key.id, overview = zramOnly)
        val idle = busy.copy(id = "b", name = "idle")
        val zeros = busy.copy(id = "c", name = "zeros")
        dirl.vault.update { it.copy(keys = listOf(key), hosts = listOf(busy, idle, zeros)) }
        val mib = 1024L * 1024
        // Like the first host in the field: 186 MiB stored, 33 MiB compressed, 35 MiB RAM taken.
        dirl.metrics.record("a", sample.copy(zram = bayern.kickner.dirl.ssh.ZramUsage(186 * mib, 33 * mib, 35 * mib)))
        // Like the second: a few pages swapped out, mostly zero filled ones that zram stores without compressing.
        dirl.metrics.record("b", sample.copy(zram = bayern.kickner.dirl.ssh.ZramUsage(70 * 4096, 4130, 0)))
        // Many zero filled pages cost no RAM at all, the factor must not divide by zero.
        dirl.metrics.record("c", sample.copy(zram = bayern.kickner.dirl.ssh.ZramUsage(64 * mib, 0, 0)))
        application { dirlModule(dirl) }
        val cookie = "$SESSION_COOKIE=${dirl.sessions.create(Actor("user-1", "Ada")).token}"
        val client = noRedirects()
        val page = client.get("/") { header(HttpHeaders.Cookie, cookie) }.bodyAsText()

        assertTrue(cardOf(page, "busy").contains("zram 186 MiB in 35 MiB RAM (${num("%.1f", 5.3)}x)"), cardOf(page, "busy"))
        val idleCard = cardOf(page, "idle")
        assertTrue(idleCard.contains("zram on, nearly empty"), idleCard)
        assertFalse(Regex("""\d+x\)""").containsMatchIn(idleCard), "no factor from a few zero filled pages")
        val zerosCard = cardOf(page, "zeros")
        assertTrue(zerosCard.contains("zram 64 MiB in 0 KiB RAM"), zerosCard)
        assertFalse(zerosCard.contains("Infinity") || zerosCard.contains("NaN") || Regex("""\d+x\)""").containsMatchIn(zerosCard), "no factor without RAM")

        val details = client.get("/hosts/a") { header(HttpHeaders.Cookie, cookie) }.bodyAsText()
        assertTrue(details.contains("186 MiB stored, 33 MiB compressed, 35 MiB RAM used (${num("%.1f", 5.3)}x)"), "all three values on the host page")
        val idleDetails = client.get("/hosts/b") { header(HttpHeaders.Cookie, cookie) }.bodyAsText()
        assertTrue(idleDetails.contains("on, nearly empty (280 KiB stored)"), "the host page says how little")
    }

    @Test
    fun `the host page shows every metric and escapes text from the server`(): Unit = testApplication {
        dirl.vault.setup("correct horse battery staple extra".toCharArray(), Actor("user-1", "Ada"))
        val key = bayern.kickner.dirl.ssh.generateEd25519Key("k")
        val host = bayern.kickner.dirl.vault.Host(id = "a", name = "web", address = "10.0.0.1", username = "u", keyId = key.id, overview = emptySet())
        dirl.vault.update { it.copy(keys = listOf(key), hosts = listOf(host)) }
        dirl.metrics.record(host.id, sample)
        application { dirlModule(dirl) }
        val cookie = "$SESSION_COOKIE=${dirl.sessions.create(Actor("user-1", "Ada")).token}"
        val page = noRedirects().get("/hosts/a") { header(HttpHeaders.Cookie, cookie) }.bodyAsText()
        listOf(
            "${num("%.2f", 0.54)} / ${num("%.2f", 0.50)} / ${num("%.2f", 0.37)}", "4 cores", "3 d 2 h", "yes, 6.12.38+deb13-amd64 runs, 6.12.41+deb13-amd64 is installed",
            "backup.service", "Debian GNU/Linux 13 (trixie)", "Logged in users", "/srv/data",
        ).forEach { assertTrue(page.contains(it), "host page shows $it") }
        assertFalse(page.contains("<script>alert(1)"), "a unit name from the server must not become markup")
        assertTrue(page.contains("&lt;script&gt;alert(1)&lt;/script&gt;.service"))
    }

    @Test
    fun `the host form offers the overview choice with the default ticked`(): Unit = testApplication {
        dirl.vault.setup("correct horse battery staple extra".toCharArray(), Actor("user-1", "Ada"))
        val key = bayern.kickner.dirl.ssh.generateEd25519Key("k")
        dirl.vault.update { it.copy(keys = listOf(key)) }
        application { dirlModule(dirl) }
        val client = noRedirects()
        val cookie = "$SESSION_COOKIE=${dirl.sessions.create(Actor("user-1", "Ada")).token}"
        val form = client.get("/hosts/new") { header(HttpHeaders.Cookie, cookie) }.bodyAsText()
        bayern.kickner.dirl.vault.OverviewMetric.entries.forEach { metric ->
            val checked = Regex("""<input[^>]*name="overview"[^>]*value="${metric.name}"[^>]*>""").find(form)?.value
            assertTrue(checked != null, "${metric.name} is offered")
            assertEquals(metric in bayern.kickner.dirl.vault.DEFAULT_OVERVIEW, checked.contains("checked"), metric.name)
        }

        val saved = client.submitForm("/hosts", parameters {
            append("name", "web"); append("address", "10.0.0.5"); append("port", "22"); append("username", "root"); append("keyId", key.id)
            append("overviewShown", "1"); append("overview", "UPTIME"); append("overview", "FAILED_SERVICES")
        }) {
            header(HttpHeaders.Cookie, cookie)
            header(HttpHeaders.Origin, "https://ssh.example.com")
        }
        assertEquals(HttpStatusCode.Found, saved.status)
        assertEquals(
            setOf(bayern.kickner.dirl.vault.OverviewMetric.UPTIME, bayern.kickner.dirl.vault.OverviewMetric.FAILED_SERVICES),
            dirl.vault.content!!.hosts.single().overview,
        )
    }

    @Test
    fun `an unknown host is a plain 404 on every host page`(): Unit = testApplication {
        dirl.vault.setup("correct horse battery staple extra".toCharArray(), Actor("user-1", "Ada"))
        application { dirlModule(dirl) }
        val client = noRedirects()
        val cookie = "$SESSION_COOKIE=${dirl.sessions.create(Actor("user-1", "Ada")).token}"
        for (path in listOf("/hosts/nope", "/hosts/nope/edit", "/hosts/nope/files", "/hosts/nope/terminal")) {
            val response = client.get(path) { header(HttpHeaders.Cookie, cookie) }
            assertEquals(HttpStatusCode.NotFound, response.status, path)
            assertTrue(response.bodyAsText().contains("This address does not exist in Dirl."), path)
        }
        val deleted = client.post("/hosts/nope/delete") {
            header(HttpHeaders.Cookie, cookie)
            header(HttpHeaders.Origin, "https://ssh.example.com")
        }
        assertEquals(HttpStatusCode.NotFound, deleted.status)
    }

    @Test
    fun `pages require a login`(): Unit = testApplication {
        application { dirlModule(dirl) }
        val response = noRedirects().get("/")
        assertEquals(HttpStatusCode.Found, response.status)
        assertEquals("/login", response.headers[HttpHeaders.Location])
    }

    @Test
    fun `a logged in user is sent to the vault setup first`(): Unit = testApplication {
        application { dirlModule(dirl) }
        val session = dirl.sessions.create(Actor("user-1", "Ada"))
        val response = noRedirects().get("/") { header(HttpHeaders.Cookie, "$SESSION_COOKIE=${session.token}") }
        assertEquals("/unlock", response.headers[HttpHeaders.Location])
    }

    @Test
    fun `posts and websockets from a foreign origin are rejected`(): Unit = testApplication {
        application { dirlModule(dirl) }
        val session = dirl.sessions.create(Actor("user-1", "Ada"))
        val client = noRedirects()
        val cookie = "$SESSION_COOKIE=${session.token}"

        assertEquals(HttpStatusCode.Forbidden, client.post("/logout") { header(HttpHeaders.Cookie, cookie) }.status)
        assertEquals(HttpStatusCode.Forbidden, client.post("/logout") { header(HttpHeaders.Cookie, cookie); header(HttpHeaders.Origin, "https://evil.example") }.status)
        assertEquals(HttpStatusCode.Found, client.post("/logout") { header(HttpHeaders.Cookie, cookie); header(HttpHeaders.Origin, "https://ssh.example.com") }.status)

        // The handshake with the right origin succeeds (the server then closes for the unknown host), with a foreign one it fails.
        dirl.vault.setup("correct horse battery staple extra".toCharArray(), Actor("user-1", "Ada"))
        val wsSession = dirl.sessions.create(Actor("user-1", "Ada"))
        val wsClient = createClient { install(WebSockets) }
        suspend fun handshake(origin: String) = runCatching {
            wsClient.webSocket("/ws/terminal/x", request = {
                header(HttpHeaders.Cookie, "$SESSION_COOKIE=${wsSession.token}")
                header(HttpHeaders.Origin, origin)
            }) {}
        }
        assertTrue(handshake("https://ssh.example.com").isSuccess)
        assertTrue(handshake("https://evil.example").isFailure)
    }

    @Test
    fun `path tricks neither bypass the login nor end as server errors`(): Unit = testApplication {
        application { dirlModule(dirl) }
        val client = noRedirects()
        assertEquals(HttpStatusCode.BadRequest, client.get("/static/..%2Fsettings").status)
        assertEquals("/login", client.get("/login/..%2Fsettings").headers[HttpHeaders.Location])
    }

    @Test
    fun `a path that only starts like a public one needs a login`(): Unit = testApplication {
        application { dirlModule(dirl) }
        val client = noRedirects()
        listOf("/loginX", "/login-history", "/auth/tokens", "/auth/", "/healthzfoo").forEach { path ->
            val response = client.get(path)
            assertEquals(HttpStatusCode.Found, response.status, path)
            assertEquals("/login", response.headers[HttpHeaders.Location], path)
        }
        // The real public paths stay reachable without a session.
        assertEquals(HttpStatusCode.OK, client.get("/login").status)
        assertEquals("ok", client.get("/healthz").bodyAsText())
        assertEquals(HttpStatusCode.OK, client.get("/static/app.css").status)
        assertTrue(client.get("/auth/callback").status != HttpStatusCode.Found, "the callback answers itself")
    }

    @Test
    fun `automatic reloads do not keep an idle session alive`(): Unit = testApplication {
        var now = 1_000_000L
        val dataDir = Files.createTempDirectory("dirl-idle").toFile()
        val clocked = createDirl(config.copy(dataDir = dataDir.absolutePath), dataDir) { now }
        clocked.vault.setup("correct horse battery staple extra".toCharArray(), Actor("user-1", "Ada"))
        application { dirlModule(clocked) }
        val client = noRedirects()
        val cookie = "$SESSION_COOKIE=${clocked.sessions.create(Actor("user-1", "Ada")).token}"

        // Every minute, ten minutes past the idle timeout, the overview reloads itself, nobody touches the browser.
        val idle = config.session.idleTimeoutMinutes
        repeat(idle + 10) {
            now += 60_000
            val reload = client.get("/?$AUTO_REFRESH_PARAM=1") { header(HttpHeaders.Cookie, cookie) }
            if (it < idle - 1) assertEquals(HttpStatusCode.OK, reload.status, "minute ${it + 1}")
        }
        assertEquals("/login", client.get("/") { header(HttpHeaders.Cookie, cookie) }.headers[HttpHeaders.Location])
    }

    @Test
    fun `real requests keep the session alive`(): Unit = testApplication {
        var now = 1_000_000L
        val dataDir = Files.createTempDirectory("dirl-active").toFile()
        val clocked = createDirl(config.copy(dataDir = dataDir.absolutePath), dataDir) { now }
        clocked.vault.setup("correct horse battery staple extra".toCharArray(), Actor("user-1", "Ada"))
        application { dirlModule(clocked) }
        val client = noRedirects()
        val cookie = "$SESSION_COOKIE=${clocked.sessions.create(Actor("user-1", "Ada")).token}"
        repeat(config.session.idleTimeoutMinutes + 10) {
            now += 60_000
            assertEquals(HttpStatusCode.OK, client.get("/") { header(HttpHeaders.Cookie, cookie) }.status)
        }
    }

    @Test
    fun `ending your own session clears the cookie like a logout`(): Unit = testApplication {
        dirl.vault.setup("correct horse battery staple extra".toCharArray(), Actor("user-1", "Ada"))
        application { dirlModule(dirl) }
        val client = noRedirects()
        val own = dirl.sessions.create(Actor("user-1", "Ada"))
        val other = dirl.sessions.create(Actor("user-1", "Ada"))
        suspend fun end(id: String) = client.submitForm("/settings/sessions/revoke", parameters { append("id", id) }) {
            header(HttpHeaders.Cookie, "$SESSION_COOKIE=${own.token}")
            header(HttpHeaders.Origin, "https://ssh.example.com")
        }

        val endedOther = end(other.id)
        assertEquals("/settings?done=session-revoked", endedOther.headers[HttpHeaders.Location])
        assertTrue(endedOther.headers.getAll(HttpHeaders.SetCookie).orEmpty().none { it.startsWith("$SESSION_COOKIE=") })

        val endedOwn = end(own.id)
        assertEquals("/login", endedOwn.headers[HttpHeaders.Location])
        val cleared = endedOwn.headers.getAll(HttpHeaders.SetCookie).orEmpty().firstOrNull { it.startsWith("$SESSION_COOKIE=") }
        assertTrue(cleared != null && cleared.startsWith("$SESSION_COOKIE=;") && cleared.contains("Max-Age=0"), "was: $cleared")
    }

    @Test
    fun `too long snippets are refused with the input kept instead of cut silently`(): Unit = testApplication {
        dirl.vault.setup("correct horse battery staple extra".toCharArray(), Actor("user-1", "Ada"))
        application { dirlModule(dirl) }
        val client = noRedirects()
        val cookie = "$SESSION_COOKIE=${dirl.sessions.create(Actor("user-1", "Ada")).token}"
        suspend fun post(url: String, name: String, command: String) = client.submitForm(url, parameters { append("name", name); append("command", command) }) {
            header(HttpHeaders.Cookie, cookie)
            header(HttpHeaders.Origin, "https://ssh.example.com")
        }
        val long = "echo " + "x".repeat(4100) + " end"

        val added = post("/snippets", "long one", long)
        assertEquals(HttpStatusCode.BadRequest, added.status)
        val page = added.bodyAsText()
        assertTrue(page.contains("Command is longer than 4000 characters"), "the reason must be shown")
        assertTrue(page.contains("x".repeat(4100) + " end") && page.contains("value=\"long one\""), "the input must stay in the form")
        assertEquals(emptyList(), dirl.vault.content!!.snippets, "nothing may be stored")

        assertTrue(post("/snippets", "n".repeat(65), "ls").bodyAsText().contains("Name is longer than 64 characters"))

        // Editing keeps the edit form, so a second try saves the same snippet instead of adding a new one.
        assertEquals(HttpStatusCode.Found, post("/snippets", "disk", "df -h").status)
        val id = dirl.vault.content!!.snippets.single().id
        val edited = post("/snippets/$id", "disk", long)
        assertEquals(HttpStatusCode.BadRequest, edited.status)
        assertTrue(edited.bodyAsText().contains("action=\"/snippets/$id\""), "the error must show the edit form")
        assertEquals("df -h", dirl.vault.content!!.snippets.single().command)
    }

    @Test
    fun `access requests show the subject and warn about a name that is already taken`(): Unit = testApplication {
        dirl.vault.setup("correct horse battery staple extra".toCharArray(), Actor("user-1", "Ada Lovelace"))
        dirl.access.recordRequest("sub-of-mallory", "ada lovelace")
        dirl.access.recordRequest("sub-of-bob", "Bob Builder")
        application { dirlModule(dirl) }
        val cookie = "$SESSION_COOKIE=${dirl.sessions.create(Actor("user-1", "Ada Lovelace")).token}"
        val page = noRedirects().get("/settings") { header(HttpHeaders.Cookie, cookie) }.bodyAsText()

        val requests = page.substringAfter("Access requests").substringBefore("</table>")
        fun row(sub: String) = requests.substringBefore(sub).substringAfterLast("<tr>")
        // The subject is visible on phones too, the name alone proves nothing.
        assertTrue(requests.contains("<td class=\"mono small muted break\">sub-of-mallory</td>"), requests)
        assertFalse(requests.contains("hide-sm"), "no column of the requests is hidden on phones")
        assertTrue(row("sub-of-mallory").contains("same name as an allowed user"), "same name, any case")
        assertFalse(row("sub-of-bob").contains("same name as an allowed user"))
    }

    @Test
    fun `removing a subject that is not in the list keeps its sessions`(): Unit = testApplication {
        // user-1 is break-glass from the config, the vault list only holds user-2.
        dirl.vault.setup("correct horse battery staple extra".toCharArray(), Actor("user-2", "Bob"))
        application { dirlModule(dirl) }
        val client = noRedirects()
        val breakGlass = "$SESSION_COOKIE=${dirl.sessions.create(Actor("user-1", "Ada")).token}"
        val other = "$SESSION_COOKIE=${dirl.sessions.create(Actor("user-2", "Bob")).token}"

        val revoked = client.submitForm("/settings/users/revoke", parameters { append("sub", "user-1") }) {
            header(HttpHeaders.Cookie, other)
            header(HttpHeaders.Origin, "https://ssh.example.com")
        }
        assertEquals(HttpStatusCode.Found, revoked.status)
        assertEquals(HttpStatusCode.OK, client.get("/settings") { header(HttpHeaders.Cookie, breakGlass) }.status, "the session must stay")
    }

    @Test
    fun `a restore without a multipart body is a bad request, not a server error`(): Unit = testApplication {
        application { dirlModule(dirl) }
        val cookie = "$SESSION_COOKIE=${dirl.sessions.create(Actor("user-1", "Ada")).token}"
        val response = noRedirects().submitForm("/setup/restore", parameters { append("file", "x") }) {
            header(HttpHeaders.Cookie, cookie)
            header(HttpHeaders.Origin, "https://ssh.example.com")
        }
        assertEquals(HttpStatusCode.BadRequest, response.status)
    }

    @Test
    fun `the overview updates fast only while hosts are on their way to a status, and not forever`(): Unit = testApplication {
        dirl.vault.setup("correct horse battery staple extra".toCharArray(), Actor("user-1", "Ada"))
        val key = bayern.kickner.dirl.ssh.generateEd25519Key("k")
        // Port 1 on loopback refuses at once, so the host fails without waiting for a timeout.
        val host = bayern.kickner.dirl.vault.Host(id = "w", name = "waiting", address = "127.0.0.1", port = 1, username = "u", keyId = key.id)
        dirl.vault.update { it.copy(keys = listOf(key), hosts = listOf(host)) }
        application { dirlModule(dirl) }
        val client = noRedirects()
        val cookie = "$SESSION_COOKIE=${dirl.sessions.create(Actor("user-1", "Ada")).token}"
        /** The next update as `seconds; url` from the live part, after checking the fallback without JavaScript says the same. */
        suspend fun refresh(url: String): String {
            val page = client.get(url) { header(HttpHeaders.Cookie, cookie) }.bodyAsText()
            val live = Regex("<div data-live-url=\"([^\"]+)\" data-live-seconds=\"(\\d+)\">").find(page)!!.groupValues
            val fallback = Regex("<noscript>\\s*<meta http-equiv=\"refresh\" content=\"([^\"]+)\">\\s*</noscript>").find(page)!!.groupValues[1]
            val next = "${live[2]}; url=${live[1]}".replace("&amp;", "&")
            assertEquals(next, fallback.replace("&amp;", "&"), "without JavaScript the page reloads with the same timing")
            assertEquals(1, Regex("http-equiv=\"refresh\"").findAll(page).count(), "no reload for browsers with JavaScript")
            return next
        }

        assertEquals("1; url=/?autorefresh=1&wait=1", refresh("/"), "a host not tried yet is on its way")
        assertEquals("1; url=/?autorefresh=1&wait=30", refresh("/?autorefresh=1&wait=29"))
        assertEquals("60; url=/?autorefresh=1", refresh("/?autorefresh=1&wait=30"), "after half a minute of fast updates back to once a minute")

        dirl.connections.connection(host.id)
        assertIs<bayern.kickner.dirl.ssh.ConnectionState.Failed>(dirl.connections.state(host.id))
        assertEquals("60; url=/?autorefresh=1", refresh("/"), "a failed host waits for nobody")
    }

    @Test
    fun `the keys page puts generate on top and folds every key, opening only the new one`(): Unit = testApplication {
        dirl.vault.setup("correct horse battery staple extra".toCharArray(), Actor("user-1", "Ada"))
        val used = bayern.kickner.dirl.ssh.generateEd25519Key("used", now = 1000)
        val spare = bayern.kickner.dirl.ssh.generateEd25519Key("spare", now = 2000)
        val host = bayern.kickner.dirl.vault.Host(id = "h", name = "web", address = "10.0.0.5", username = "root", keyId = used.id)
        dirl.vault.update { it.copy(keys = listOf(used, spare), hosts = listOf(host)) }
        application { dirlModule(dirl) }
        val client = noRedirects()
        val cookie = "$SESSION_COOKIE=${dirl.sessions.create(Actor("user-1", "Ada")).token}"
        val rowPattern = Regex("""<details class="key-row"( open="open")?>(.*?)</details>""", RegexOption.DOT_MATCHES_ALL)
        suspend fun page(url: String) = client.get(url) { header(HttpHeaders.Cookie, cookie) }.bodyAsText()

        val plain = page("/keys")
        assertTrue(plain.indexOf("action=\"/keys/generate\"") < plain.indexOf("class=\"key-row\""), "generate comes before the keys")
        assertTrue(Regex("""<details class="import">.*?action="/keys/import"""", RegexOption.DOT_MATCHES_ALL).containsMatchIn(plain), "import is folded")
        val rows = rowPattern.findAll(plain).toList()
        assertEquals(2, rows.size)
        assertTrue(rows.none { it.groupValues[1].isNotEmpty() }, "a normal visit opens no key")
        val (spareRow, usedRow) = rows.map { it.groupValues[2] }
        assertTrue(spareRow.contains("unused") && spareRow.contains("/keys/${spare.id}/delete"), "an unused key is marked and can be deleted")
        assertTrue(usedRow.contains("1 host") && usedRow.contains("web") && usedRow.contains("/keys/${used.id}/delete").not())
        assertTrue(usedRow.contains("/keys/${used.id}/rename") && usedRow.contains("/keys/${used.id}/export"))
        assertTrue(usedRow.contains("${used.publicKey} dirl"), "the authorized_keys line is in the row")

        val generated = client.submitForm("/keys/generate", parameters { append("name", "fresh") }) {
            header(HttpHeaders.Cookie, cookie)
            header(HttpHeaders.Origin, "https://ssh.example.com")
        }
        assertEquals("/keys?done=key-generated", generated.headers[HttpHeaders.Location])
        val opened = rowPattern.findAll(page("/keys?done=key-generated")).filter { it.groupValues[1].isNotEmpty() }.toList()
        assertEquals(1, opened.size, "only the new key is open")
        assertTrue(opened.single().groupValues[2].contains("fresh"))

        val failed = client.submitForm("/keys/import", parameters { append("name", "bad"); append("privateKey", "garbage") }) {
            header(HttpHeaders.Cookie, cookie)
            header(HttpHeaders.Origin, "https://ssh.example.com")
        }
        assertEquals(HttpStatusCode.BadRequest, failed.status)
        assertTrue(failed.bodyAsText().contains("<details class=\"import\" open=\"open\">"), "a failed import keeps the form open")
    }

    @Test
    fun `a passphrase change on the settings page needs the same new passphrase twice and the current one`(): Unit = testApplication {
        val unlocked = dirlWithRelease(null)
        application { dirlModule(unlocked) }
        val client = noRedirects()
        val cookie = "$SESSION_COOKIE=${unlocked.sessions.create(Actor("user-1", "Ada")).token}"
        val current = "correct horse battery staple extra"
        val next = "another very long passphrase 42"
        suspend fun change(old: String, new: String, confirm: String) = client.submitForm(
            "/settings/passphrase",
            parameters { append("old", old); append("new", new); append("confirm", confirm) },
        ) {
            header(HttpHeaders.Cookie, cookie)
            header(HttpHeaders.Origin, "https://ssh.example.com")
        }
        fun opens(passphrase: String) = unlocked.vault.verifyPassphrase(passphrase.toCharArray(), Actor("user-1", "Ada")) is ResultOf2.Success

        val mismatch = change(current, next, "$next typo")
        assertEquals(HttpStatusCode.BadRequest, mismatch.status)
        assertTrue(mismatch.bodyAsText().contains("The new passphrases do not match."))
        val wrongOld = change("not the current passphrase", next, next)
        assertEquals(HttpStatusCode.BadRequest, wrongOld.status)
        assertTrue(wrongOld.bodyAsText().contains("Wrong passphrase"))
        assertTrue(opens(current), "nothing changed so far")

        val changed = change(current, next, next)
        assertEquals("/settings?done=passphrase-changed", changed.headers[HttpHeaders.Location])
        assertTrue(opens(next))
    }

    @Test
    fun `the backup download is the encrypted vault file and is audited`(): Unit = testApplication {
        val unlocked = dirlWithRelease(null)
        val key = bayern.kickner.dirl.ssh.generateEd25519Key("deploy")
        unlocked.vault.update { it.copy(keys = listOf(key), hosts = listOf(bayern.kickner.dirl.vault.Host(id = "h", name = "secret-db", address = "10.0.0.5", username = "root", keyId = key.id))) }
        application { dirlModule(unlocked) }
        val response = noRedirects().get("/settings/backup") { header(HttpHeaders.Cookie, "$SESSION_COOKIE=${unlocked.sessions.create(Actor("user-1", "Ada")).token}") }

        assertEquals(HttpStatusCode.OK, response.status)
        assertTrue(response.headers[HttpHeaders.ContentDisposition]!!.startsWith("attachment"), "a download")
        val bytes = response.readRawBytes()
        assertTrue(bytes.contentEquals(unlocked.vault.exportEncrypted()), "exactly the file on disk")
        val text = bytes.decodeToString()
        listOf("PRIVATE KEY", "secret-db", "10.0.0.5", key.publicKey).forEach { assertFalse(text.contains(it), "no plaintext: $it") }
        assertEquals(1, unlocked.audit.tail().count { it.action == AuditAction.VAULT_EXPORTED })
    }

    @Test
    fun `sealing on the settings page locks the vault and every page leads to the unlock page`(): Unit = testApplication {
        val unlocked = dirlWithRelease(null)
        application { dirlModule(unlocked) }
        val client = noRedirects()
        val cookie = "$SESSION_COOKIE=${unlocked.sessions.create(Actor("user-1", "Ada")).token}"

        val sealed = client.post("/vault/seal") {
            header(HttpHeaders.Cookie, cookie)
            header(HttpHeaders.Origin, "https://ssh.example.com")
        }
        assertEquals("/unlock", sealed.headers[HttpHeaders.Location])
        assertEquals(null, unlocked.vault.content, "the content is gone from memory")
        assertEquals(1, unlocked.audit.tail().count { it.action == AuditAction.VAULT_LOCKED })
        listOf("/", "/keys", "/settings", "/settings/backup", "/snippets/export").forEach { path ->
            val response = client.get(path) { header(HttpHeaders.Cookie, cookie) }
            assertEquals("/unlock", response.headers[HttpHeaders.Location], path)
        }
        assertEquals(HttpStatusCode.OK, client.get("/unlock") { header(HttpHeaders.Cookie, cookie) }.status, "the session itself stays")
    }

    @Test
    fun `the example config from the quick start is valid`() {
        val loaded = bayern.kickner.dirl.config.loadConfig(java.io.File("config.example.json"))
        assertIs<ResultOf2.Success<AppConfig>>(loaded, "config.example.json: $loaded")
    }

    @Test
    fun `config validation reports every problem`() {
        val broken = config.copy(port = 0, publicUrl = "http://ssh.example.com/", oidc = config.oidc.copy(issuer = "ftp://x", clientSecret = " ", scopes = listOf("profile")))
        val issues = validateConfig(broken)
        assertEquals(6, issues.size, issues.joinToString("\n"))
        assertTrue(validateConfig(config.copy(publicUrl = "http://localhost:8080")).isEmpty())
    }

    @Test
    fun `publicUrl must have the form browsers send as Origin`() {
        // A path, query, fragment or user info never matches the Origin header and breaks the absolute links.
        listOf(
            "https://ssh.example.com:443", "http://localhost:80", "https://SSH.example.com",
            "https://ssh.example.com/dirl", "https://ssh.example.com?x=1", "https://ssh.example.com#top", "https://user@ssh.example.com",
        ).forEach { url ->
            assertEquals(1, validateConfig(config.copy(publicUrl = url)).size, url)
        }
        assertTrue(validateConfig(config.copy(publicUrl = "https://ssh.example.com:8443")).isEmpty())
        assertEquals("https://ssh.example.com:8443", originOf("https://ssh.example.com:8443"))
    }

    @Test
    fun `uploaded names cannot leave the directory`() {
        assertEquals("a.txt", safeFileName("../../a.txt"))
        assertEquals("b.txt", safeFileName("C:\\x\\b.txt"))
        assertEquals(null, safeFileName(".."))
        assertEquals("a__b_c_.txt", headerSafeFileName("a\r\nb\"c\\.txt"))
        assertEquals("parent", parentOf("/parent/child").removePrefix("/"))
    }

    /** `/unlock` as Ada sees it, she is on the break-glass list of [config]. */
    private fun unlockPage(dirl: Dirl): String {
        var page = ""
        testApplication {
            application { dirlModule(dirl) }
            val cookie = "$SESSION_COOKIE=${dirl.sessions.create(Actor("user-1", "Ada")).token}"
            page = noRedirects().get("/unlock") { header(HttpHeaders.Cookie, cookie) }.bodyAsText()
        }
        return page
    }

    @Test
    fun `the unlock page names the reason the vault is sealed`() {
        val actor = Actor("user-1", "Ada")
        val passphrase = "correct horse battery staple extra"
        val restarted = "Dirl was restarted and is sealed."
        val keyFileFailed = "the automatic unlock at startup failed"

        // A restart in passphrase mode: a new instance on the same data.
        val plainDir = Files.createTempDirectory("dirl-sealed").toFile()
        val plainConfig = config.copy(dataDir = plainDir.absolutePath)
        createDirl(plainConfig, plainDir).vault.setup(passphrase.toCharArray(), actor)
        val afterRestart = unlockPage(createDirl(plainConfig, plainDir))
        assertTrue(afterRestart.contains(restarted), afterRestart)
        assertFalse(afterRestart.contains(keyFileFailed))

        // Key file mode, the key file cannot be read at startup.
        val keyDir = Files.createTempDirectory("dirl-sealed-key").toFile()
        val keyFile = java.io.File(keyDir, "kek").apply { writeBytes(ByteArray(32) { 7 }) }
        val keyConfig = config.copy(dataDir = keyDir.absolutePath, unlockMode = UnlockMode.KEYFILE, keyFile = keyFile.absolutePath)
        createDirl(keyConfig, keyDir).vault.setup(passphrase.toCharArray(), actor)
        keyFile.delete()
        val noKey = createDirl(keyConfig, keyDir).also { assertIs<ResultOf2.Failure<*>>(it.vault.unlockWithKeyFile()) }
        val failedPage = unlockPage(noKey)
        assertTrue(failedPage.contains(keyFileFailed), failedPage)
        assertTrue(failedPage.contains(restarted))
        assertFalse(failedPage.contains("Unlock and re-encrypt"), "an unreadable key file is no reason to re-encrypt")

        // Key file mode, another key file: the page explains instead of pointing to the log.
        keyFile.writeBytes(ByteArray(32) { 9 })
        val wrongKey = createDirl(keyConfig, keyDir).also { assertIs<ResultOf2.Failure<*>>(it.vault.unlockWithKeyFile()) }
        val wrongKeyPage = unlockPage(wrongKey)
        assertTrue(wrongKeyPage.contains("does not open this vault, another key file does"), wrongKeyPage)
        assertTrue(wrongKeyPage.contains("Unlock and re-encrypt"))
        assertFalse(wrongKeyPage.contains(keyFileFailed))

        // Key file mode, unlocked at startup and then sealed under Settings: no restart, no failed unlock.
        keyFile.writeBytes(ByteArray(32) { 7 })
        val sealedByHand = createDirl(keyConfig, keyDir).also {
            assertIs<ResultOf2.Success<*>>(it.vault.unlockWithKeyFile())
            it.vault.seal(actor)
        }
        val byHandPage = unlockPage(sealedByHand)
        assertTrue(byHandPage.contains("The vault was sealed under Settings."), byHandPage)
        assertTrue(byHandPage.contains("restart Dirl to unlock it with the key file"), byHandPage)
        assertFalse(byHandPage.contains(restarted))
        assertFalse(byHandPage.contains(keyFileFailed))

        // A restored backup, here in key file mode as well.
        val backup = java.io.File(plainDir, "vault.json").readBytes()
        val restoreDir = Files.createTempDirectory("dirl-sealed-restore").toFile()
        val restored = createDirl(keyConfig.copy(dataDir = restoreDir.absolutePath), restoreDir).also { assertEquals(null, it.vault.restore(backup, actor)) }
        val restoredPage = unlockPage(restored)
        assertTrue(restoredPage.contains("The vault was restored from a backup."), restoredPage)
        assertTrue(restoredPage.contains("Unlock and add key file"), "a passphrase backup has no key file wrap yet")
        assertFalse(restoredPage.contains(restarted))
        assertFalse(restoredPage.contains(keyFileFailed))
        listOf(plainDir, keyDir, restoreDir).forEach { it.deleteRecursively() }
    }

    @Test
    fun `a left over key file is only retired by the explicit unlock button`(): Unit = testApplication {
        val actor = Actor("user-1", "Ada")
        val passphrase = "correct horse battery staple extra"
        val dataDir = Files.createTempDirectory("dirl-keyfile-web").toFile()
        val keyFile = java.io.File(dataDir, "kek").apply { writeBytes(ByteArray(32) { 7 }) }
        val keyConfig = config.copy(dataDir = dataDir.absolutePath, unlockMode = UnlockMode.KEYFILE, keyFile = keyFile.absolutePath)
        createDirl(keyConfig, dataDir).vault.setup(passphrase.toCharArray(), actor)

        // The operator switched to passphrase mode.
        val switched = createDirl(config.copy(dataDir = dataDir.absolutePath), dataDir)
        application { dirlModule(switched) }
        val client = noRedirects()
        val cookie = "$SESSION_COOKIE=${switched.sessions.create(actor).token}"
        val page = client.get("/unlock") { header(HttpHeaders.Cookie, cookie) }.bodyAsText()
        assertTrue(page.contains("a key file from before still opens this vault"), page)
        assertTrue(page.contains("Nothing is lost as long as you know the passphrase."))
        // Enter presses the first submit button, which must be the one that changes nothing.
        val keep = page.indexOf(">Only unlock</button>")
        assertTrue(keep >= 0 && keep < page.indexOf(">Unlock and re-encrypt</button>"), page)

        suspend fun unlock(fix: Boolean) = client.submitForm("/unlock", parameters {
            append("passphrase", passphrase)
            if (fix) append("keyfile", "fix")
        }) {
            header(HttpHeaders.Cookie, cookie)
            header(HttpHeaders.Origin, "https://ssh.example.com")
        }

        assertEquals("/", unlock(fix = false).headers[HttpHeaders.Location])
        assertEquals(KeyFileWrap.LEFT_OVER, switched.vault.keyFileWrap())
        switched.vault.seal(actor)

        assertEquals("/?done=rekeyed", unlock(fix = true).headers[HttpHeaders.Location])
        assertEquals(KeyFileWrap.FITS, switched.vault.keyFileWrap())
        assertTrue(client.get("/?done=rekeyed") { header(HttpHeaders.Cookie, cookie) }.bodyAsText().contains("Unlocked and re-encrypted."))
        dataDir.deleteRecursively()
    }
}
