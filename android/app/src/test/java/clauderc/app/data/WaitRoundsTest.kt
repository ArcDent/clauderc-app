package clauderc.app.data

import clauderc.app.chat.NextUp
import clauderc.app.machines.collectPendingOnline
import clauderc.app.protocol.SessionList
import clauderc.app.protocol.SessionState
import clauderc.app.testing.machine
import clauderc.app.testing.sampleProfiles
import clauderc.app.testing.session
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which session 「下一个」 offers in the chat of session a on machine m-1, and when. */
class WaitRoundsTest {
    private val rounds = WaitRounds()
    private var waiting = emptyList<Pair<String, String>>()
    private var online = setOf("m-1", "m-2")

    /** Exactly these sessions wait now, each written "machine/session"; the first is the one used last. */
    private fun wait(vararg keys: String) {
        waiting = keys.map { it.substringBefore('/') to it.substringAfter('/') }
        rounds.update(machines(), lists())
    }

    private fun machines() = listOf("m-1", "m-2").map { machine(it, it, online = it in online) }

    private fun lists() = listOf("m-1", "m-2").associateWith { m ->
        SessionList(
            listOf("a", "b", "c").map { id ->
                val at = waiting.indexOf(m to id)
                session(id, id, if (at >= 0) SessionState.Pending else SessionState.Idle, "default", minutesAgo = at.toLong())
            },
            sampleProfiles,
        )
    }

    private fun NextUp.look(held: Boolean = false, typing: Boolean = false, asking: Boolean = held): String? {
        val others = collectPendingOnline(machines(), lists(), machineId).filter { waitKey(it.machineId, it.session.id) != "m-1/a" }
        update(asking, held, typing, others)
        return offer?.key
    }

    private fun chat() = NextUp(rounds, "m-1", "a")

    @Test fun onlyWhatStartsAfterTheChatOpenedIsNews() {
        wait("m-1/b")
        val chat = chat()
        assertNull("it already waited", chat.look())
        wait("m-1/b", "m-2/c")
        assertEquals("m-2/c", chat.look())
        // Another one waits its turn while the bar is up.
        wait("m-2/c", "m-1/c")
        assertEquals("m-2/c", chat.look())
        // The one it names is dealt with on the computer: the bar goes first, then the next comes.
        wait("m-1/c")
        assertNull(chat.look())
        assertEquals("m-1/c", chat.look())
    }

    @Test fun onceThisChatIsDealtWithAnyWaitIsOffered() {
        wait("m-1/a", "m-1/b")
        val chat = chat()
        assertNull(chat.look(held = true))
        assertFalse(chat.done)
        // The answer is on its way, then it fails: nothing comes up.
        assertNull(chat.look(held = true))
        wait("m-1/b")
        assertEquals("m-1/b", chat.look())
        assertTrue(chat.done)
        // This chat asks again: the bar makes room.
        assertNull(chat.look(held = true))
    }

    @Test fun aReplyTheSessionAskedForCountsToo() {
        wait("m-1/a", "m-1/b")
        val chat = chat()
        assertNull(chat.look(held = false, asking = true))
        assertEquals("m-1/b", chat.look())
    }

    @Test fun nothingNewComesUpWhileTypingButTheBarStays() {
        wait()
        val chat = chat()
        wait("m-1/b")
        assertNull(chat.look(typing = true))
        assertEquals("m-1/b", chat.look())
        assertEquals("m-1/b", chat.look(typing = true))
    }

    @Test fun aWaitSwipedAwayStaysAwayUntilTheSessionWaitsAgain() {
        wait()
        val chat = chat()
        wait("m-1/b")
        assertEquals("m-1/b", chat.look())
        chat.dismiss()
        assertNull(chat.look())
        assertNull("in no chat", chat().look())
        wait()
        wait("m-1/b")
        assertEquals("m-1/b", chat.look())
    }

    @Test fun anOfferIsUsedOnce() {
        wait()
        val chat = chat()
        wait("m-1/b")
        chat.look()
        assertTrue(chat.take())
        assertFalse(chat.take())
        chat.returned()
        assertNull("back in the chat it left from", chat.look())
    }

    @Test fun aMachineThatDropsOffStartsNothingNew() {
        wait("m-2/c")
        val chat = chat()
        online = setOf("m-1")
        wait("m-2/c")
        assertNull(chat.look())
        online = setOf("m-1", "m-2")
        wait("m-2/c")
        assertNull(chat.look())
    }

    @Test fun whatIsSwipedAwayInOneChatIsGoneFromTheOthers() {
        wait()
        val chat = chat()
        val other = NextUp(rounds, "m-1", "b")
        wait("m-2/c")
        assertEquals("m-2/c", chat.look())
        assertEquals("m-2/c", other.look())
        other.dismiss()
        assertNull("the same wait", chat.look())
        wait()
        wait("m-2/c")
        assertEquals("a new one", "m-2/c", chat.look())
    }
}
