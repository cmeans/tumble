package org.intfar.tumble.core;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.Random;
import org.junit.Test;

public class MdnsMessageTest {
    private static final String HOST = "tumble.local";
    private static final byte[] IP = {(byte) 192, (byte) 168, 1, 50};

    private static MdnsMessage parse(byte[] packet) throws IOException {
        return MdnsMessage.parse(packet, packet.length, HOST);
    }

    @Test
    public void queriesSurviveARoundTrip() throws Exception {
        MdnsMessage message = parse(MdnsMessage.probe(HOST, IP));
        assertEquals(1, message.questions.size());
        assertTrue(message.questions.get(0).wantsAddress());
    }

    @Test
    public void skipsOtherNames() throws Exception {
        assertEquals(0, parse(MdnsMessage.probe("other.local", IP)).questions.size());
        assertEquals(0, parse(MdnsMessage.answer("other.local", IP)).addresses.size());
    }

    @Test
    public void answersCarryTheAddress() throws Exception {
        MdnsMessage message = parse(MdnsMessage.answer(HOST, IP));
        assertEquals(1, message.addresses.size());
        assertArrayEquals(IP, message.addresses.get(0).ipv4);
    }

    @Test
    public void givingANameUpIsNotClaimingIt() throws Exception {
        assertEquals(0, parse(MdnsMessage.goodbye(HOST, IP)).addresses.size());
    }

    @Test
    public void probesSayWhichAddressTheyAreFor() {
        byte[] probe = MdnsMessage.probe(HOST, IP);
        assertEquals(1, probe[9]); // One record in the authority section.
        assertArrayEquals(IP, Arrays.copyOfRange(probe, probe.length - 4, probe.length));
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
        MdnsMessage a = MdnsMessage.parse(packet, packet.length, "a.local");
        assertEquals(1, a.questions.size());
        assertEquals(MdnsMessage.TYPE_A, a.questions.get(0).type);
        MdnsMessage b = MdnsMessage.parse(packet, packet.length, "b.local");
        assertEquals(1, b.questions.size());
        assertEquals(MdnsMessage.TYPE_AAAA, b.questions.get(0).type);
    }

    /** A question whose name has labels of these sizes. */
    private static byte[] question(int count, int... labels) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(new byte[] {0, 0, 0, 0, (byte) (count >> 8), (byte) count, 0, 0, 0, 0, 0, 0},
                0, 12);
        for (int size : labels) {
            out.write(size);
            for (int i = 0; i < size; i++) {
                out.write('a');
            }
        }
        out.write(new byte[] {0, 0, 1, 0, 1}, 0, 5);
        return out.toByteArray();
    }

    private static void assertRefused(String why, byte[] packet) {
        try {
            parse(packet);
            fail("Should have thrown");
        } catch (IOException expected) {
            assertEquals(why, expected.getMessage());
        }
    }

    @Test
    public void keepsToTheLimitsOfDns() throws Exception {
        parse(question(1, 63, 63, 63, 61)); // 255 bytes with the sizes and the end.
        assertRefused("The name is too long", question(1, 63, 63, 63, 62));
        assertRefused("The name is too long", question(1, 64));
        assertRefused("The name is too long", question(1, 191));
        assertRefused("Too many records", question(501, 1));
        assertRefused("Truncated packet", question(500, 1));
        assertRefused("Too many records", new byte[] {0, 0, (byte) 0x84, 0, 0, 0, 1, (byte) 0xf5,
            0, 0, 0, 0});
        assertRefused("Truncated packet", new byte[] {0, 0, (byte) 0x84, 0, 0, 0, 1, (byte) 0xf4,
            0, 0, 0, 0});
        // A question can list any number of answers it already has. They aren't read.
        byte[] query = MdnsMessage.probe(HOST, IP);
        query[6] = 2;
        assertEquals(1, parse(query).questions.size());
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
                MdnsMessage.parse(bad, random.nextInt(bad.length + 1), HOST);
            } catch (IOException expected) {
                // Anything else fails the test.
            }
        }
    }
}
