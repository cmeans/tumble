package org.intfar.tumble.core;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.util.Random;
import org.junit.Test;

public class MdnsMessageTest {
    private static final String HOST = "tumble.local";
    private static final byte[] IP = {(byte) 192, (byte) 168, 1, 50};

    private static MdnsMessage parse(byte[] packet) throws IOException {
        return MdnsMessage.parse(packet, packet.length);
    }

    @Test
    public void queriesSurviveARoundTrip() throws Exception {
        MdnsMessage message = parse(MdnsMessage.query(HOST));
        assertEquals(1, message.questions.size());
        assertTrue(message.questions.get(0).isAbout(HOST));
        assertFalse(message.questions.get(0).isAbout("other.local"));
    }

    @Test
    public void answersCarryTheAddress() throws Exception {
        MdnsMessage message = parse(MdnsMessage.answer(HOST, IP));
        assertEquals(1, message.addresses.size());
        assertEquals(HOST, message.addresses.get(0).name);
        assertArrayEquals(IP, message.addresses.get(0).ipv4);
    }

    @Test
    public void plainDnsClientsGetTheirIdBack() throws Exception {
        MdnsMessage.Question question = new MdnsMessage.Question(HOST, MdnsMessage.TYPE_A);
        MdnsMessage message = parse(MdnsMessage.legacyAnswer(0xBEEF, question, HOST, IP));
        assertEquals(0xBEEF, message.id);
        assertArrayEquals(IP, message.addresses.get(0).ipv4);
    }

    @Test
    public void followsPointersAndIgnoresCase() throws Exception {
        byte[] packet = {0, 0, 0, 0, 0, 2, 0, 0, 0, 0, 0, 0,
            1, 'A', 5, 'L', 'o', 'c', 'a', 'l', 0, 0, 1, 0, 1,
            1, 'b', (byte) 0xc0, 14, 0, 28, 0, 1};
        MdnsMessage message = parse(packet);
        assertEquals("a.local", message.questions.get(0).name);
        assertEquals("b.local", message.questions.get(1).name);
        assertEquals(MdnsMessage.TYPE_AAAA, message.questions.get(1).type);
    }

    @Test(expected = IOException.class, timeout = 5_000)
    public void refusesAPointerToItself() throws Exception {
        parse(new byte[] {0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0, (byte) 0xc0, 12, 0, 1, 0, 1});
    }

    @Test(timeout = 30_000)
    public void damagedPacketsOnlyEverCauseAnIoException() {
        Random random = new Random(1);
        byte[] good = MdnsMessage.answer(HOST, IP);
        for (int i = 0; i < 50_000; i++) {
            byte[] bad = good.clone();
            for (int j = 0; j < 4; j++) {
                bad[random.nextInt(bad.length)] = (byte) random.nextInt();
            }
            try {
                MdnsMessage.parse(bad, random.nextInt(bad.length + 1));
            } catch (IOException expected) {
                // Anything else fails the test.
            }
        }
    }
}
