package org.intfar.tumble.core;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;

/**
 * Finds the address other devices at home can reach this phone at. Phones can have
 * several, for example one for a USB cable, so Wi-Fi and Ethernet come first.
 */
public final class LocalAddress {
    private static final String[] PREFERRED = {"wlan", "eth"};

    private LocalAddress() {
    }

    /** Returns an IPv4 address on the local network, or null. */
    public static InetAddress find() {
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            if (interfaces == null) {
                return null;
            }
            List<NetworkInterface> networks = Collections.list(interfaces);
            List<InetAddress> addresses = new ArrayList<>();
            for (String prefix : PREFERRED) {
                for (NetworkInterface network : networks) {
                    if (network.getName().startsWith(prefix)) {
                        addresses.addAll(Collections.list(network.getInetAddresses()));
                    }
                }
            }
            return choose(addresses);
        } catch (SocketException e) {
            return null;
        }
    }

    /** Prefers a private address, but some networks give out public or shared ones. */
    static InetAddress choose(List<InetAddress> addresses) {
        InetAddress other = null;
        for (InetAddress address : addresses) {
            if (!(address instanceof Inet4Address) || address.isLoopbackAddress()
                    || address.isLinkLocalAddress() || address.isAnyLocalAddress()) {
                continue;
            }
            if (address.isSiteLocalAddress()) {
                return address;
            }
            other = other == null ? address : other;
        }
        return other;
    }
}
