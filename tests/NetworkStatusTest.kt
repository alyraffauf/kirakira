package town.aly.kirakira

import town.aly.kirakira.NetworkStatus.Signal
import town.aly.kirakira.NetworkStatus.Transport

object NetworkStatusTest {
    @JvmStatic
    fun main(args: Array<String>) {
        check(NetworkStatus.from(null).label == "Offline")
        val limited = NetworkStatus.connected(Transport.WIFI, false, false, 5180, -54)
        check(limited.label == "Limited")
        check(limited.description == "Wi-Fi, 5 GHz, strong signal, limited connectivity")
        val portal = NetworkStatus.connected(Transport.WIFI, false, true, 5180, -54)
        check(portal.label == "Sign in")
        check(portal.description.contains("sign-in required"))

        fun wifi(mhz: Int, rssi: Int) = NetworkStatus.connected(Transport.WIFI, true, false, mhz, rssi)
        check(wifi(2412, -80).label == "2.4 GHz")
        check(wifi(5180, -54).label == "5 GHz")
        check(wifi(5955, -72).label == "6 GHz")
        check(wifi(0, -127).label == "Wi-Fi")
        check(wifi(0, -127).signal == null)
        check(wifi(0, Int.MIN_VALUE).signal == null)
        check(wifi(0, 0).signal == null)
        check(wifi(2412, -81).signal == Signal.POOR)
        check(wifi(2412, -80).signal == Signal.WEAK)
        check(wifi(2412, -70).signal == Signal.FAIR)
        check(wifi(2412, -60).signal == Signal.STRONG)
        check(wifi(5180, -54) == wifi(5200, -56))

        for (transport in listOf(Transport.MOBILE, Transport.ETHERNET, Transport.VPN, Transport.OTHER)) {
            val status = NetworkStatus.connected(transport, true, false, 5180, -54)
            check(status.label == transport.label && status.signal == null)
        }
    }
}
