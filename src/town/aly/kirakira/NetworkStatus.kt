package town.aly.kirakira

import android.net.NetworkCapabilities
import android.net.NetworkCapabilities.*
import android.net.wifi.WifiInfo

/** A render snapshot. Small RSSI fluctuations within a signal level don't need another frame. */
internal data class NetworkStatus(
    val access: Access,
    val transport: Transport,
    val band: String = "",
    val signal: Signal? = null,
) {
    enum class Access { OFFLINE, SIGN_IN, LIMITED, ONLINE }

    enum class Transport(val label: String) {
        WIFI("Wi-Fi"), ETHERNET("Ethernet"), MOBILE("Mobile"), VPN("VPN"), OTHER("Online")
    }

    enum class Signal(val description: String, val bars: Int) {
        POOR("very weak", 0), WEAK("weak", 1), FAIR("fair", 2), STRONG("strong", 3)
    }

    val label =
        when (access) {
            Access.OFFLINE -> "Offline"
            Access.SIGN_IN -> "Sign in"
            Access.LIMITED -> "Limited"
            Access.ONLINE -> band.ifEmpty { transport.label }
        }

    val description: String
        get() = buildString {
            if (transport != Transport.OTHER) append("${transport.label}, ")
            if (band.isNotEmpty()) append("$band, ")
            if (signal != null) append("${signal.description} signal, ")
            append(
                when (access) {
                    Access.OFFLINE -> "offline"
                    Access.SIGN_IN -> "sign-in required"
                    Access.LIMITED -> "limited connectivity"
                    Access.ONLINE -> "online"
                }
            )
        }

    companion object {
        val Offline = NetworkStatus(Access.OFFLINE, Transport.OTHER)

        fun from(caps: NetworkCapabilities?): NetworkStatus {
            if (caps == null) return Offline
            val transport =
                when {
                    caps.hasTransport(TRANSPORT_VPN) -> Transport.VPN
                    caps.hasTransport(TRANSPORT_WIFI) -> Transport.WIFI
                    caps.hasTransport(TRANSPORT_ETHERNET) -> Transport.ETHERNET
                    caps.hasTransport(TRANSPORT_CELLULAR) -> Transport.MOBILE
                    else -> Transport.OTHER
                }
            val wifi = caps.transportInfo as? WifiInfo
            return connected(
                transport,
                validated = caps.hasCapability(NET_CAPABILITY_VALIDATED),
                captivePortal = caps.hasCapability(NET_CAPABILITY_CAPTIVE_PORTAL),
                frequency = wifi?.frequency ?: 0,
                rssi = wifi?.rssi ?: caps.signalStrength,
            )
        }

        fun connected(
            transport: Transport,
            validated: Boolean,
            captivePortal: Boolean,
            frequency: Int = 0,
            rssi: Int = 0,
        ): NetworkStatus {
            val access =
                when {
                    captivePortal -> Access.SIGN_IN
                    validated -> Access.ONLINE
                    else -> Access.LIMITED
                }
            if (transport != Transport.WIFI) return NetworkStatus(access, transport)
            val band =
                when (frequency) {
                    in 2400..2500 -> "2.4 GHz"
                    in 4900..5924 -> "5 GHz"
                    in 5925..7125 -> "6 GHz"
                    else -> ""
                }
            val signal =
                when (rssi) {
                    in -60..-1 -> Signal.STRONG
                    in -70..-61 -> Signal.FAIR
                    in -80..-71 -> Signal.WEAK
                    in -126..-81 -> Signal.POOR
                    else -> null
                }
            return NetworkStatus(access, transport, band, signal)
        }
    }
}
