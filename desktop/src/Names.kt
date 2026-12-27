package app.sonora.player

import java.net.InetAddress
import java.net.UnknownHostException
import java.net.spi.InetAddressResolver
import java.net.spi.InetAddressResolverProvider
import java.util.stream.Stream

/**
 * Java's web server asks for the name of every device that connects, before it answers. Windows looks around the
 * network for almost five seconds to find the name of a phone, and until 0.7.1 the phone had given up by then.
 * Sonora needs no such names, so the question ends here. Looking up addresses for names works as always.
 * Java finds this class through META-INF/services.
 */
class Names : InetAddressResolverProvider() {
    override fun name() = "Sonora"
    override fun get(c: Configuration): InetAddressResolver {
        val system = c.builtinResolver()
        return object : InetAddressResolver {
            override fun lookupByName(host: String, policy: InetAddressResolver.LookupPolicy): Stream<InetAddress> = system.lookupByName(host, policy)
            override fun lookupByAddress(address: ByteArray): String = throw UnknownHostException()
        }
    }
}
