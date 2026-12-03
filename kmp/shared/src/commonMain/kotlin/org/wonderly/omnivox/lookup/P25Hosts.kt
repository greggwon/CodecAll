package org.wonderly.omnivox.lookup

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import org.wonderly.omnivox.httpGet

/**
 * P25 reflector numbers to hosts. A P25Reflector carries one talkgroup
 * and is reached only by host and port, so the number alone selects
 * nothing. The list is Pi-Star's (https://www.pistar.uk/downloads/P25_Hosts.txt,
 * lines "number<TAB>host<TAB>port", # comments), fetched once per run.
 * Main thread only.
 */
object P25Hosts {
    data class Host(val host: String, val port: Int)

    private var hosts: Map<Int, Host>? = null

    /** Every listed reflector, or null if the list could not be fetched. */
    suspend fun all(): Map<Int, Host>? {
        hosts?.let { return it }
        val body = withContext(Dispatchers.IO) { httpGet("https://www.pistar.uk/downloads/P25_Hosts.txt") } ?: return null
        val list = HashMap<Int, Host>()
        for (line in body.lineSequence()) {
            if (line.startsWith("#")) continue
            val f = line.split('\t', ' ').filter { it.isNotEmpty() }
            val n = f.getOrNull(0)?.toIntOrNull() ?: continue
            val port = f.getOrNull(2)?.toIntOrNull() ?: continue
            list[n] = Host(f[1], port)
        }
        if (list.isNotEmpty()) hosts = list
        return hosts
    }

    suspend fun lookup(reflector: Int): Host? = all()?.get(reflector)
}
