package bayern.kickner.dirl.auth

import bayern.kickner.dirl.audit.Actor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

/** Session lifetimes on an injected clock: idle timeout, maximum age and the ways a session ends early. */
class SessionStoreTest {
    private var now = 1_000_000L
    private val store = SessionStore(idleTimeout = 30.minutes, maxAge = 12.hours, clock = { now })
    private val ada = Actor("user-1", "Ada")
    private val bob = Actor("user-2", "Bob")

    private fun minutes(n: Int) = n * 60_000L

    @Test
    fun `a session in use still ends at its maximum age`() {
        val session = store.create(ada)
        // A request every 20 minutes, never idle for long.
        while (now + minutes(20) < session.createdAt + 12.hours.inWholeMilliseconds) {
            now += minutes(20)
            assertNotNull(store.get(session.token), "active at ${now - session.createdAt} ms")
        }
        now = session.createdAt + 12.hours.inWholeMilliseconds + 1
        assertNull(store.get(session.token), "over the maximum age however active it is")
        assertNull(store.get(session.token), "and gone for good")
    }

    @Test
    fun `peek does not extend a session, get does`() {
        val session = store.create(ada)
        now += minutes(20)
        assertNotNull(store.peek(session.token))
        now += minutes(20)
        assertNull(store.peek(session.token), "40 minutes after the last real request, peeking did not count")

        val other = store.create(ada)
        now += minutes(20)
        assertNotNull(store.get(other.token))
        now += minutes(20)
        assertNotNull(store.peek(other.token), "20 minutes after the last real request")
        now += minutes(11)
        assertNull(store.peek(other.token), "31 minutes after it")
    }

    @Test
    fun `removing all sessions of a user leaves the sessions of others`() {
        val adaPhone = store.create(ada, "phone")
        val adaLaptop = store.create(ada, "laptop")
        val bobs = store.create(bob)
        store.removeAllFor(ada.sub)
        assertNull(store.get(adaPhone.token))
        assertNull(store.get(adaLaptop.token))
        assertNotNull(store.get(bobs.token))
    }

    @Test
    fun `a session ends by its token or its display ID, which is not the token`() {
        val first = store.create(ada)
        val second = store.create(ada)
        assertNotEquals(first.token, first.id, "the ID shown in the settings cannot be used as cookie")
        assertNull(store.get(first.id))

        store.removeById(first.id)
        assertNull(store.get(first.token))
        store.remove(second.token)
        assertNull(store.get(second.token))
        store.remove(null)
    }

    @Test
    fun `expired sessions do not show up in the list, newest first`() {
        val old = store.create(ada)
        now += minutes(25)
        val newer = store.create(bob)
        now += minutes(10)
        assertEquals(listOf(newer.id), store.list().map { it.id }, "the first one is idle for 35 minutes")
        assertNull(store.get(old.token))
        now += minutes(1)
        val newest = store.create(ada)
        assertEquals(listOf(newest.id, newer.id), store.list().map { it.id })
    }

    @Test
    fun `unknown and missing tokens are no session`() {
        store.create(ada)
        assertNull(store.get(null))
        assertNull(store.get(""))
        assertNull(store.peek("not-a-token"))
    }
}
