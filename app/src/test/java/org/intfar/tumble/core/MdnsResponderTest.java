package org.intfar.tumble.core;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.After;
import org.junit.Test;

/** Runs the responder on a pretend network with one other device on it. */
public class MdnsResponderTest {
    private static final byte[] OURS = {(byte) 192, (byte) 168, 1, 50};
    private static final byte[] THEIRS = {(byte) 192, (byte) 168, 1, 60};

    private static final class Sent {
        final byte[] message;
        final SocketAddress to;

        Sent(byte[] message, SocketAddress to) {
            this.message = message;
            this.to = to;
        }
    }

    private final class FakeNetwork implements MdnsResponder.Network {
        volatile InetAddress address = ours();

        @Override
        public InetAddress address() {
            return address;
        }

        @Override
        public MdnsResponder.Link open(InetAddress address) {
            return new FakeLink();
        }
    }

    private final class FakeLink implements MdnsResponder.Link {
        private volatile boolean closed;

        @Override
        public void send(byte[] message, SocketAddress to) throws IOException {
            if (closed) {
                throw new IOException("Closed");
            }
            sent.add(new Sent(message, to));
            // On a real network, too, what's sent to everyone comes back.
            arriving.add(new DatagramPacket(message, message.length,
                    new InetSocketAddress(ours(), MdnsResponder.PORT)));
            if (taken != null && isQuestion(message, taken)) {
                arriving.add(packet(MdnsMessage.answer(taken, THEIRS), MdnsResponder.PORT));
            }
        }

        @Override
        public DatagramPacket receive(int timeoutMs) throws IOException {
            try {
                DatagramPacket packet = arriving.poll(timeoutMs, TimeUnit.MILLISECONDS);
                if (closed) {
                    throw new IOException("Closed");
                }
                return packet;
            } catch (InterruptedException e) {
                throw new IOException(e);
            }
        }

        @Override
        public void close() {
            closed = true;
        }
    }

    private final BlockingQueue<Sent> sent = new LinkedBlockingQueue<>();
    private final BlockingQueue<DatagramPacket> arriving = new LinkedBlockingQueue<>();
    /** The name the other device has, or null. */
    private volatile String taken;
    private final FakeNetwork network = new FakeNetwork();
    private Random random = new Random();
    private MdnsResponder responder;

    private static InetAddress ours() {
        try {
            return InetAddress.getByAddress(OURS);
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }

    private static boolean isQuestion(byte[] message, String host) throws IOException {
        return !MdnsMessage.parse(message, message.length, host).questions.isEmpty();
    }

    private static DatagramPacket packet(byte[] message, int port) {
        return new DatagramPacket(
                message, message.length, new InetSocketAddress("192.168.1.60", port));
    }

    /** A network that only connects the phones on it. */
    private static final class SharedNetwork {
        final List<SharedLink> links = new CopyOnWriteArrayList<>();
        volatile boolean split;

        MdnsResponder.Network phone(int lastByte) throws IOException {
            InetAddress address = InetAddress.getByAddress(
                    new byte[] {(byte) 192, (byte) 168, 1, (byte) lastByte});
            return new MdnsResponder.Network() {
                @Override
                public InetAddress address() {
                    return address;
                }

                @Override
                public MdnsResponder.Link open(InetAddress ignored) {
                    SharedLink link = new SharedLink(SharedNetwork.this, address);
                    links.add(link);
                    return link;
                }
            };
        }
    }

    private static final class SharedLink implements MdnsResponder.Link {
        private final BlockingQueue<DatagramPacket> arriving = new LinkedBlockingQueue<>();
        private final SharedNetwork network;
        private final InetAddress address;

        SharedLink(SharedNetwork network, InetAddress address) {
            this.network = network;
            this.address = address;
        }

        @Override
        public void send(byte[] message, SocketAddress to) {
            for (SharedLink link : network.links) {
                if (link == this || !network.split) {
                    link.arriving.add(new DatagramPacket(message, message.length,
                            new InetSocketAddress(address, MdnsResponder.PORT)));
                }
            }
        }

        @Override
        public DatagramPacket receive(int timeoutMs) throws IOException {
            try {
                return arriving.poll(timeoutMs, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                throw new IOException(e);
            }
        }

        @Override
        public void close() {
            network.links.remove(this);
        }
    }

    /** Two phones that both have the name, as after a router restart. */
    @Test
    public void twoPhonesEndUpWithDifferentNames() throws Exception {
        SharedNetwork shared = new SharedNetwork();
        shared.split = true;
        responder = new MdnsResponder("tumble", shared.phone(50), new Random());
        MdnsResponder other = new MdnsResponder("tumble", shared.phone(60), new Random());
        try {
            waitForHost("tumble.local");
            Thread.sleep(100);
            assertEquals("tumble.local", other.host());
            shared.split = false;
            Set<String> names = new HashSet<>();
            for (int i = 0; i < 1_000 && names.size() < 2; i++) {
                Thread.sleep(20);
                names.clear();
                names.add(responder.host());
                names.add(other.host());
                names.remove("");
            }
            assertEquals(new HashSet<>(Arrays.asList("tumble.local", "tumble-2.local")), names);
            Thread.sleep(1_500);
            assertTrue(names.contains(responder.host()) && names.contains(other.host()));
        } finally {
            other.stop();
        }
    }

    @Test
    public void announcesItsNameAndChecksItOnlyNowAndThen() throws Exception {
        start();
        waitForHost("tumble.local");
        Thread.sleep(3_500);
        int probes = 0;
        int answers = 0;
        for (Sent next : sent) {
            if (isQuestion(next.message, "tumble.local")) {
                probes++;
            } else {
                assertArrayEquals(MdnsMessage.answer("tumble.local", OURS), next.message);
                answers++;
            }
        }
        assertEquals(1, answers);
        // Three before it took the name, then after one second and after three.
        assertTrue("" + probes, probes >= 4 && probes <= 5);
    }

    @Test
    public void waitsARandomTimeBeforeTryingANameAgain() throws Exception {
        random = new Random() {
            @Override
            public int nextInt(int limit) {
                return limit - 1;
            }
        };
        start();
        waitForHost("tumble.local");
        sent.clear();
        long gaveUp = System.nanoTime();
        arriving.add(packet(MdnsMessage.answer("tumble.local", THEIRS), MdnsResponder.PORT));
        while (!isQuestion(sent.poll(10, TimeUnit.SECONDS).message, "tumble.local")) {
            // Only its next question matters.
        }
        long waited = (System.nanoTime() - gaveUp) / 1_000_000L;
        assertTrue("" + waited, waited >= 1_900);
    }

    private void start() {
        responder = new MdnsResponder("tumble", network, random);
    }

    private void waitForHost(String host) throws InterruptedException {
        for (int i = 0; i < 500 && !host.equals(responder.host()); i++) {
            Thread.sleep(20);
        }
        assertEquals(host, responder.host());
    }

    @After
    public void stop() {
        responder.stop();
    }

    @Test
    public void usesAFreeNameAndAnswersForIt() throws Exception {
        start();
        waitForHost("tumble.local");
        sent.clear();
        MdnsMessage.Question question =
                new MdnsMessage.Question("tumble.local", MdnsMessage.TYPE_A);
        byte[] asked = MdnsMessage.legacyAnswer(7, question, "tumble.local", THEIRS);
        asked[2] = 0; // Not an answer but a question.
        arriving.add(packet(asked, 40_000));
        Sent answer = sent.poll(5, TimeUnit.SECONDS);
        assertNotNull(answer);
        assertEquals(new InetSocketAddress("192.168.1.60", 40_000), answer.to);
        MdnsMessage message =
                MdnsMessage.parse(answer.message, answer.message.length, "tumble.local");
        assertEquals(7, message.id);
        assertArrayEquals(OURS, message.addresses.get(0).ipv4);
    }

    @Test
    public void usesAnotherNameIfItIsTaken() throws Exception {
        taken = "tumble.local";
        start();
        waitForHost("tumble-2.local");
    }

    @Test
    public void givesANameUpThatTurnsOutToBeTaken() throws Exception {
        start();
        waitForHost("tumble.local");
        // As if the other device's answers had been lost until now.
        taken = "tumble.local";
        waitForHost("tumble-2.local");
    }

    @Test
    public void keepsItsNameWhileNobodyElseHasIt() throws Exception {
        start();
        waitForHost("tumble.local");
        arriving.add(packet(MdnsMessage.answer("tumble.local", OURS), MdnsResponder.PORT));
        arriving.add(packet(MdnsMessage.answer("other.local", THEIRS), MdnsResponder.PORT));
        arriving.add(packet(MdnsMessage.goodbye("tumble.local", THEIRS), MdnsResponder.PORT));
        arriving.add(packet(new byte[] {1, 2, 3}, MdnsResponder.PORT));
        Thread.sleep(1_500);
        assertEquals("tumble.local", responder.host());
    }

    @Test
    public void saysGoodbyeAndThenNothingMore() throws Exception {
        start();
        waitForHost("tumble.local");
        responder.stop();
        Sent last = null;
        for (Sent next; (next = sent.poll(300, TimeUnit.MILLISECONDS)) != null;) {
            last = next;
        }
        assertNotNull(last);
        assertNull(last.to);
        assertArrayEquals(MdnsMessage.goodbye("tumble.local", OURS), last.message);
    }

    @Test
    public void startsOverWithANewAddress() throws Exception {
        start();
        waitForHost("tumble.local");
        network.address = null;
        waitForHost("");
        network.address = ours();
        waitForHost("tumble.local");
        assertTrue(sent.size() > 0);
    }
}
