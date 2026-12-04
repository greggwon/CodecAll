package org.wonderly.omnivox

import org.wonderly.omnivox.ui.copyOf
import org.wonderly.omnivox.ui.missing
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class AddChannelTest {
    @Test fun aNetworkAloneNeedsDetails() {
        for (p in Protocol.entries) {
            val blank = Channel(p, "", talkgroup = 0, module = "")
            if (p == Protocol.YSF) assertNull(blank.missing(), "YSF is just a host and port")
            else assertNotNull(blank.missing(), "$p with nothing entered")
        }
    }

    @Test fun completeTemplatesNeedNothing() {
        val incomplete = Channel.presets.filter { it.second.missing() != null }.map { it.first }
        assertEquals(listOf("DMR TGIF (talkgroup from TGIF Self Care)"), incomplete)
    }

    @Test fun eachAddedTemplateIsItsOwnChannel() {
        val t = Channel.presets.first().second
        val a = copyOf(t)
        assertNotEquals(t.key, a.key)
        assertEquals(t.copy(key = a.key), a)
    }
}
