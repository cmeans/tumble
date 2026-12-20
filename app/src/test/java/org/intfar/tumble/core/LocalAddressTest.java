package org.intfar.tumble.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.net.InetAddress;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

public class LocalAddressTest {
    private static String choose(String... addresses) throws Exception {
        List<InetAddress> all = new ArrayList<>();
        for (String address : addresses) {
            all.add(InetAddress.getByName(address));
        }
        InetAddress chosen = LocalAddress.choose(all);
        return chosen == null ? null : chosen.getHostAddress();
    }

    @Test
    public void prefersAPrivateAddress() throws Exception {
        assertEquals("192.168.1.5", choose("fe80::1", "203.0.113.7", "192.168.1.5"));
    }

    @Test
    public void takesAPublicOrSharedAddressIfThatIsAllThereIs() throws Exception {
        assertEquals("203.0.113.7", choose("203.0.113.7"));
        assertEquals("100.64.3.2", choose("2001:db8::1", "100.64.3.2"));
    }

    @Test
    public void ignoresAddressesNobodyElseCanUse() throws Exception {
        assertNull(choose("127.0.0.1", "169.254.10.20", "0.0.0.0", "2001:db8::1"));
    }
}
