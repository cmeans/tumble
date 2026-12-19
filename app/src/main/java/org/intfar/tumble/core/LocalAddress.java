package org.intfar.tumble.core;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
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
            for (String prefix : PREFERRED) {
                for (NetworkInterface network : networks) {
                    InetAddress address = network.getName().startsWith(prefix)
                            ? addressOf(network) : null;
                    if (address != null) {
                        return address;
                    }
                }
            }
        } catch (SocketException e) {
            return null;
        }
        return null;
    }

    private static InetAddress addressOf(NetworkInterface network) {
        for (InetAddress address : Collections.list(network.getInetAddresses())) {
            if (address instanceof Inet4Address && address.isSiteLocalAddress()) {
                return address;
            }
        }
        return null;
    }
}
