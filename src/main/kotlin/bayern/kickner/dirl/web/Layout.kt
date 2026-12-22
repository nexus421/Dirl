package bayern.kickner.dirl.web

import bayern.kickner.dirl.RELEASES_URL
import bayern.kickner.dirl.appVersion
import bayern.kickner.dirl.auth.Session
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.html.respondHtml
import kotlinx.html.ButtonType
import kotlinx.html.asMetaDataContent
import kotlinx.html.DIV
import kotlinx.html.FlowContent
import kotlinx.html.FormMethod
import kotlinx.html.InputType
import kotlinx.html.a
import kotlinx.html.body
import kotlinx.html.button
import kotlinx.html.checkBoxInput
import kotlinx.html.dd
import kotlinx.html.div
import kotlinx.html.dl
import kotlinx.html.dt
import kotlinx.html.fileInput
import kotlinx.html.footer
import kotlinx.html.form
import kotlinx.html.h1
import kotlinx.html.h2
import kotlinx.html.head
import kotlinx.html.header
import kotlinx.html.hiddenInput
import kotlinx.html.id
import kotlinx.html.img
import kotlinx.html.input
import kotlinx.html.label
import kotlinx.html.link
import kotlinx.html.main
import kotlinx.html.meta
import kotlinx.html.noScript
import kotlinx.html.nav
import kotlinx.html.p
import kotlinx.html.pre
import kotlinx.html.script
import kotlinx.html.span
import kotlinx.html.textArea
import kotlinx.html.title
import java.util.concurrent.atomic.AtomicLong

/** Top navigation entries. */
enum class Nav(val label: String, val href: String) {
    HOSTS("Hosts", "/"),
    KEYS("Keys", "/keys"),
    SNIPPETS("Snippets", "/snippets"),
    AUDIT("Audit", "/audit"),
    SETTINGS("Settings", "/settings"),
}

/** How a page is framed. */
enum class PageFrame {
    /** App bar with navigation and a centered content column. */
    APP,

    /** App bar with navigation and full width content, for the terminal. */
    WIDE,

    /** Only a centered card, for unlock and setup. */
    CENTER,

    /** No app bar, the page lays out the whole width itself, for the login. */
    SPLIT,
}

/**
 * The logo as a neon sign that flickers on once when the page loads, for the pages before the work. The motion is CSS
 * inside the file and stops with `prefers-reduced-motion`. Everywhere else `favicon.svg` shows the same sign still.
 */
const val LOGO = "/static/logo.svg"

/**
 * Messages shown after a successful POST and redirect. The redirect only carries the key (`?done=host-saved`), so
 * no text from the URL ever ends up on the page.
 */
private val flashMessages = mapOf(
    "host-added" to "Host added. Put the authorized_keys line on the server, then connect.",
    "host-saved" to "Host saved.",
    "host-deleted" to "Host deleted.",
    "hosts-arranged" to "Order saved.",
    "pinned" to "Host key pinned.",
    "pin-removed" to "Pinned host key removed.",
    "key-generated" to "Key generated.",
    "key-imported" to "Key imported.",
    "key-renamed" to "Key renamed.",
    "key-deleted" to "Key deleted.",
    "snippet-added" to "Snippet added.",
    "snippet-saved" to "Snippet saved.",
    "snippet-deleted" to "Snippet deleted.",
    "snippets-imported" to "Snippets imported.",
    "passphrase-changed" to "Passphrase changed.",
    "user-allowed" to "Access granted.",
    "user-revoked" to "Access removed and sessions of that user ended.",
    "request-dismissed" to "Request dismissed.",
    "session-revoked" to "Session ended.",
    "settings-saved" to "Settings saved.",
    "uploaded" to "Upload complete.",
    "renamed" to "Renamed.",
    "deleted" to "Deleted.",
    "created" to "Directory created.",
    "restored" to "Backup restored. Unlock it with the passphrase it was created with.",
    "rekeyed" to "Unlocked and re-encrypted. The old key file opens nothing here any more.",
    "keyfile-added" to "Unlocked. The key file was added, Dirl unlocks itself with it at the next start.",
)

/**
 * Marks the part of a page that `app.js` replaces in place: it fetches the URL in this attribute after
 * [LIVE_SECONDS_ATTRIBUTE] seconds and swaps in the same part of the answer, without reloading the page. The scroll
 * position, the presence WebSocket and anything typed elsewhere on the page stay.
 */
const val LIVE_URL_ATTRIBUTE = "data-live-url"

/** Seconds until the next update of the part marked with [LIVE_URL_ATTRIBUTE]. */
const val LIVE_SECONDS_ATTRIBUTE = "data-live-seconds"

/** Counter for unique element IDs within a response, e.g. for copy buttons. */
private val elementCounter = AtomicLong()

/**
 * Renders a full page in the common layout. All text goes through kotlinx.html, which escapes it, so values from
 * the vault or from remote servers can never inject markup.
 *
 * @param title Browser tab title. The visible heading is part of [content], usually via [pageHeader].
 * @param session The logged-in user, `null` on pages before login. Controls whether navigation is shown.
 * @param nav The highlighted navigation entry.
 * @param frame Page framing, see [PageFrame].
 * @param refresh Content of a `<meta http-equiv="refresh">`, e.g. `0; url=/` to continue to another page.
 * @param scriptlessRefresh The same, but only for browsers without JavaScript (inside `<noscript>`). Pages that
 *   update themselves through `app.js` (see [LIVE_URL_ATTRIBUTE]) use it as fallback.
 * @param assets Extra script and stylesheet files from `/static`.
 * @param status HTTP status of the response.
 * @param content The page body.
 */
suspend fun ApplicationCall.page(
    title: String,
    session: Session?,
    nav: Nav? = null,
    frame: PageFrame = PageFrame.APP,
    refresh: String? = null,
    scriptlessRefresh: String? = null,
    assets: List<String> = emptyList(),
    status: HttpStatusCode = HttpStatusCode.OK,
    content: FlowContent.() -> Unit,
) {
    val flash = request.queryParameters["done"]?.let { flashMessages[it] }
    // Only logged in users see the notice, so only their pages ask GitHub (at most once an hour).
    val updates = if (session != null) application.attributes.getOrNull(DirlKey)?.updates else null
    updates?.checkIfDue(application)
    val newer = updates?.available()
    respondHtml(status) {
        head {
            meta(charset = "utf-8")
            meta(name = "viewport", content = "width=device-width, initial-scale=1, viewport-fit=cover")
            meta(name = "color-scheme", content = "light dark")
            if (refresh != null) meta { httpEquiv = "refresh"; this.content = refresh }
            if (scriptlessRefresh != null) noScript { asMetaDataContent.meta { httpEquiv = "refresh"; this.content = scriptlessRefresh } }
            title("$title | Dirl")
            link(rel = "icon", href = "/static/favicon.svg") { attributes["type"] = "image/svg+xml" }
            // Installable as an app from the browser menu, without a service worker and so without any cache.
            link(rel = "manifest", href = "/static/manifest.json")
            link(rel = "apple-touch-icon", href = "/static/icons/app-180.png")
            meta(name = "theme-color", content = "#f4f5f7") { attributes["media"] = "(prefers-color-scheme: light)" }
            meta(name = "theme-color", content = "#0f1115") { attributes["media"] = "(prefers-color-scheme: dark)" }
            link(rel = "stylesheet", href = "/static/app.css")
            assets.filter { it.endsWith(".css") }.forEach { link(rel = "stylesheet", href = it) }
        }
        body(if (frame == PageFrame.WIDE) "fill" else null) {
            // App pages keep the presence WebSocket open (app.js), so the SSH connections stay while they are open.
            // Login, unlock and setup do not: there is nothing to keep connected.
            // Pages before the work (login, unlock, setup) have no app bar.
            val bare = frame == PageFrame.CENTER || frame == PageFrame.SPLIT
            if (session != null && bare.not()) attributes["data-presence"] = PRESENCE_PATH
            if (bare.not()) header("appbar") {
                a(href = "/", classes = "brand") {
                    // Still, every click loads a new page and LOGO would light up again each time.
                    img(alt = "", src = "/static/favicon.svg", classes = "logo")
                    +"Dirl"
                }
                if (session != null) {
                    nav("nav") {
                        Nav.entries.forEach { entry ->
                            a(href = entry.href, classes = if (entry == nav) "active" else null) { +entry.label }
                        }
                    }
                    div("user") {
                        span("name") { +session.actor.name }
                        form(action = "/logout", method = FormMethod.post, classes = "inline") {
                            button(type = ButtonType.submit, classes = "btn ghost sm") { +"Log out" }
                        }
                    }
                }
            }
            val containerClass = when (frame) {
                PageFrame.APP -> "container"
                PageFrame.WIDE -> "container wide"
                PageFrame.CENTER -> "center-wrap"
                PageFrame.SPLIT -> "split-wrap"
            }
            main(containerClass) {
                if (flash != null && bare.not()) notice("success", flash)
                if (frame == PageFrame.CENTER) div("center-card") {
                    a(href = "/", classes = "brand") {
                        img(alt = "", src = LOGO, classes = "logo")
                        +"Dirl"
                    }
                    if (flash != null) notice("success", flash)
                    content()
                    if (session != null) form(action = "/logout", method = FormMethod.post, classes = "center-logout") {
                        span("muted small") { +"Signed in as ${session.actor.name}. " }
                        button(type = ButtonType.submit, classes = "btn ghost sm") { +"Log out" }
                    }
                } else content()
            }
            // The version is nobody's business before the login, so pages without a session have no footer.
            if (frame != PageFrame.WIDE && session != null) footer {
                +"Dirl $appVersion"
                if (newer != null) {
                    +" · "
                    // Only a version that matched v1.2.3 gets here, the link is built from the fixed release URL.
                    a(href = "$RELEASES_URL/tag/v$newer") {
                        attributes["rel"] = "noopener noreferrer"
                        +"$newer available"
                    }
                }
            }
            script(src = "/static/app.js") {}
            assets.filter { it.endsWith(".js") }.forEach { script(src = it) {} }
        }
    }
}

/** Page title with optional subtitle and action buttons on the right. */
fun FlowContent.pageHeader(title: String, subtitle: String? = null, actions: (DIV.() -> Unit)? = null) =
    div("page-header") {
        div {
            h1 { +title }
            if (subtitle != null) p("subtitle") { +subtitle }
        }
        if (actions != null) div("actions") { actions() }
    }

/** A card with an optional heading. */
fun FlowContent.card(title: String? = null, classes: String = "", content: DIV.() -> Unit) =
    div("card $classes".trim()) {
        if (title != null) h2 { +title }
        content()
    }

/** A message box. [kind] is `success`, `info`, `warn` or `error`. */
fun FlowContent.notice(kind: String, text: String) = div("notice $kind") { +text }

/** A colored status pill. [kind] is `ok`, `warn`, `error` or empty for neutral. */
fun FlowContent.pill(kind: String, text: String) = span("pill $kind".trim()) { +text }

/** A link styled as button. [kind] adds `primary`, `danger`, `ghost` or `sm`. */
fun FlowContent.linkButton(href: String, label: String, kind: String = "") =
    a(href = href, classes = "btn $kind".trim()) { +label }

/**
 * A small POST form with a single button, for actions like delete or reconnect. With [confirm] the browser asks
 * before submitting (through `app.js`).
 */
fun FlowContent.postButton(
    action: String,
    label: String,
    kind: String = "",
    confirm: String? = null,
    hidden: Map<String, String> = emptyMap(),
) = form(action = action, method = FormMethod.post, classes = "inline") {
    if (confirm != null) attributes["data-confirm"] = confirm
    hidden.forEach { (name, value) -> hiddenInput(name = name) { this.value = value } }
    button(type = ButtonType.submit, classes = "btn $kind".trim()) { +label }
}

/** A preformatted block with a copy button. */
fun FlowContent.copyBlock(text: String) = div("code") {
    val elementId = "copy-${elementCounter.incrementAndGet()}"
    pre { id = elementId; +text }
    button(type = ButtonType.button, classes = "btn sm") {
        attributes["data-copy"] = elementId
        +"Copy"
    }
}

/**
 * A file input shown as an area to drop files on or to click: the whole area is the label of a visually hidden input,
 * so a click opens the file chooser without JavaScript. Dropping files and naming the chosen ones is `app.js`
 * (`data-drop`).
 *
 * @param name Field name of the input.
 * @param ariaLabel What the input is for, read by screen readers.
 * @param main The line in the middle before anything is chosen, e.g. "Drop a JSON file here".
 * @param choose The link-like words of the line below, e.g. "choose one".
 * @param hint The rest of the line below, after [choose].
 */
fun FlowContent.dropZone(
    name: String,
    ariaLabel: String,
    main: String,
    choose: String,
    hint: String,
    accept: String? = null,
    multiple: Boolean = false,
    required: Boolean = false,
) = label("drop-zone") {
    attributes["data-drop"] = ""
    fileInput(name = name, classes = "drop-input") {
        if (accept != null) this.accept = accept
        if (multiple) this.multiple = true
        if (required) this.required = true
        attributes["aria-label"] = ariaLabel
    }
    span("icon icon-upload") { }
    span("drop-main") { +main }
    span("drop-sub") {
        +"or "
        span("drop-link") { +choose }
        +hint
    }
}

/** A definition list of label and value pairs. */
fun FlowContent.keyValues(vararg rows: Pair<String, String>) = dl("kv") {
    rows.forEach { (label, value) ->
        dt { +label }
        dd { +value }
    }
}

/** A labeled text input with an optional hint below. [list] names a `<datalist>` with suggestions. */
fun FlowContent.textField(
    label: String,
    name: String,
    value: String = "",
    hint: String? = null,
    required: Boolean = true,
    placeholder: String? = null,
    list: String? = null,
) = label("field") {
    span { +label }
    input(type = InputType.text, name = name) {
        this.value = value
        this.required = required
        attributes["aria-label"] = label
        if (placeholder != null) this.placeholder = placeholder
        if (list != null) attributes["list"] = list
        attributes["autocomplete"] = "off"
        attributes["spellcheck"] = "false"
    }
    if (hint != null) span("hint") { +hint }
}

/** A labeled password input. */
fun FlowContent.passwordField(label: String, name: String, autocomplete: String, hint: String? = null) = label("field") {
    span { +label }
    input(type = InputType.password, name = name) {
        required = true
        attributes["aria-label"] = label
        attributes["autocomplete"] = autocomplete
    }
    if (hint != null) span("hint") { +hint }
}

/** A labeled multi-line input. */
fun FlowContent.textAreaField(label: String, name: String, value: String = "", rows: Int = 4, hint: String? = null, required: Boolean = true) = label("field") {
    span { +label }
    textArea(rows = rows.toString()) {
        this.name = name
        this.required = required
        attributes["aria-label"] = label
        attributes["spellcheck"] = "false"
        attributes["autocomplete"] = "off"
        +value
    }
    if (hint != null) span("hint") { +hint }
}

/** A checkbox with its label text. */
fun FlowContent.checkField(label: String, name: String, checked: Boolean) = label("check") {
    checkBoxInput(name = name) { this.checked = checked }
    span { +label }
}

/** A plain primary submit button. */
fun FlowContent.submit(label: String, kind: String = "primary") =
    button(type = ButtonType.submit, classes = "btn $kind".trim()) { +label }
