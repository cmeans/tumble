package org.intfar.tumble.core;

import java.io.Closeable;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.net.SocketAddress;
import java.net.SocketTimeoutException;
import java.util.Arrays;
import java.util.Random;

/**
 * Lets other devices at home find this phone as {@code <name>.local}, whatever address
 * it gets from DHCP. If the name is taken, it uses {@code <name>-2.local} and so on.
 *
 * <p>Android can't do this itself: its own service discovery announces the phone under
 * a host name that apps can't choose.
 */
public final class MdnsResponder {
    static final int PORT = 5353;
    private static final String GROUP = "224.0.0.251";
    private static final int PROBES = 3;
    private static final int PROBE_WAIT_MS = 250;
    private static final int CHECK_ADDRESS_MS = 5_000;
    /**
     * Packets get lost, so a name that seemed free may not be. The wait between checks
     * doubles from the first to the second of these.
     */
    private static final int FIRST_CHECK_MS = 1_000;
    private static final int CHECK_NAME_MS = 60_000;
    private static final int RETRY_MS = 1_000;
    private static final int MAX_SUFFIX = 20;

    /** The local network, so tests can do without one. */
    interface Network {
        /** This phone's IPv4 address, or null if it's not connected. */
        InetAddress address();

        Link open(InetAddress address) throws IOException;
    }

    /** Sends and receives multicast DNS packets. */
    interface Link extends Closeable {
        /** @param to where to, or null for everyone */
        void send(byte[] message, SocketAddress to) throws IOException;

        /** @return a packet, or null if none came in time */
        DatagramPacket receive(int timeoutMs) throws IOException;
    }

    private final String name;
    private final Network network;
    private final Random random;
    private final Thread thread;
    private volatile boolean stopped;
    private volatile String host = "";
    /** The address we gave the name, and how, while {@link #host} isn't empty. */
    private byte[] ipv4;
    private Link link;

    /** @param name the wanted host name, without {@code .local} */
    public MdnsResponder(String name) {
        this(name, new RealNetwork(), new Random());
    }

    MdnsResponder(String name, Network network, Random random) {
        this.name = name;
        this.network = network;
        this.random = random;
        thread = new Thread(this::run, "mdns");
        thread.setDaemon(true);
        thread.start();
    }

    /** The full name in use, such as {@code tumble.local}, or empty if there's none yet. */
    public String host() {
        return host;
    }

    /** Gives the name up. Uses the network, so don't call it on the main thread. */
    public synchronized void stop() {
        stopped = true;
        if (link != null) {
            try {
                if (!host.isEmpty()) {
                    link.send(MdnsMessage.goodbye(host, ipv4), null);
                }
                link.close();
            } catch (IOException | RuntimeException ignored) {
                // Others will forget the name by themselves after a while.
            }
        }
        thread.interrupt();
    }

    private void run() {
        while (!stopped) {
            try {
                InetAddress address = network.address();
                if (address != null) {
                    serve(address);
                }
            } catch (IOException | RuntimeException e) {
                // Wi-Fi went away or stop() closed the socket. Start over if needed.
            }
            synchronized (this) {
                if (!stopped) {
                    host = "";
                }
            }
            pause();
        }
        host = "";
    }

    private void pause() {
        try {
            // Random, so two phones that gave up the same name don't both try it again at once.
            Thread.sleep(stopped ? 0 : RETRY_MS + random.nextInt(RETRY_MS));
        } catch (InterruptedException e) {
            stopped = true;
        }
    }

    /** Answers until this phone's address changes or someone else claims the name. */
    private void serve(InetAddress address) throws IOException {
        try (Link open = network.open(address)) {
            synchronized (this) {
                link = open;
                ipv4 = address.getAddress();
            }
            claim(findFreeName(open));
            long addressChecked = System.nanoTime();
            long nameChecked = addressChecked;
            long nameCheckMs = FIRST_CHECK_MS;
            while (!stopped) {
                DatagramPacket packet = open.receive(FIRST_CHECK_MS);
                if (!respond(packet)) {
                    return;
                }
                long now = System.nanoTime();
                if (now - addressChecked > CHECK_ADDRESS_MS * 1_000_000L) {
                    if (!address.equals(network.address())) {
                        return;
                    }
                    addressChecked = now;
                }
                if (now - nameChecked > nameCheckMs * 1_000_000L) {
                    // If someone else has it too, the answer leads to another name.
                    send(MdnsMessage.probe(host, ipv4), null);
                    nameChecked = now;
                    nameCheckMs = Math.min(2 * nameCheckMs, CHECK_NAME_MS);
                }
            }
        }
    }

    private synchronized void claim(String free) throws IOException {
        if (!stopped) {
            host = free;
            send(MdnsMessage.answer(free, ipv4), null);
        }
    }

    /** Sends something, unless the name has been given up. */
    private synchronized void send(byte[] message, SocketAddress to) throws IOException {
        if (!stopped) {
            link.send(message, to);
        }
    }

    private String findFreeName(Link open) throws IOException {
        for (int suffix = 1; suffix < MAX_SUFFIX; suffix++) {
            String candidate = name + (suffix == 1 ? "" : "-" + suffix) + ".local";
            if (!isTaken(open, candidate)) {
                return candidate;
            }
        }
        throw new IOException("Every name is taken");
    }

    private boolean isTaken(Link open, String candidate) throws IOException {
        for (int probe = 0; probe < PROBES; probe++) {
            send(MdnsMessage.probe(candidate, ipv4), null);
            long deadline = System.nanoTime() + PROBE_WAIT_MS * 1_000_000L;
            long left;
            while ((left = (deadline - System.nanoTime()) / 1_000_000L) > 0) {
                DatagramPacket packet = open.receive((int) left);
                MdnsMessage message = parse(packet, candidate);
                if (message != null && isClaimedElsewhere(message)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** @return false if another device is using our name */
    private boolean respond(DatagramPacket packet) throws IOException {
        MdnsMessage message = parse(packet, host);
        if (message == null) {
            return true;
        }
        for (MdnsMessage.Question question : message.questions) {
            if (question.wantsAddress()) {
                if (packet.getPort() == PORT) {
                    send(MdnsMessage.answer(host, ipv4), null);
                } else {
                    send(MdnsMessage.legacyAnswer(message.id, question, host, ipv4),
                            packet.getSocketAddress());
                }
                break;
            }
        }
        return !isClaimedElsewhere(message);
    }

    /** @param message what a packet says about our name */
    private boolean isClaimedElsewhere(MdnsMessage message) {
        for (MdnsMessage.Address address : message.addresses) {
            if (!Arrays.equals(address.ipv4, ipv4)) {
                return true;
            }
        }
        return false;
    }

    /** @return what a packet says about our name, or null if it's no good, or from us */
    private MdnsMessage parse(DatagramPacket packet, String host) {
        // What we send to everyone comes back to us too.
        if (packet == null || Arrays.equals(packet.getAddress().getAddress(), ipv4)) {
            return null;
        }
        try {
            return MdnsMessage.parse(packet.getData(), packet.getLength(), host);
        } catch (IOException | RuntimeException | Error e) {
            return null; // Someone else's bad packet is not our problem.
        }
    }

    private static final class RealNetwork implements Network {
        @Override
        public InetAddress address() {
            return LocalAddress.find();
        }

        @Override
        public Link open(InetAddress address) throws IOException {
            return new RealLink(address);
        }
    }

    private static final class RealLink implements Link {
        private final InetAddress group = InetAddress.getByName(GROUP);
        private final MulticastSocket socket = new MulticastSocket(PORT);

        RealLink(InetAddress address) throws IOException {
            try {
                NetworkInterface network = NetworkInterface.getByInetAddress(address);
                socket.setNetworkInterface(network);
                socket.joinGroup(new InetSocketAddress(group, PORT), network);
                socket.setTimeToLive(255);
            } catch (IOException | RuntimeException e) {
                socket.close();
                throw e;
            }
        }

        @Override
        public void send(byte[] message, SocketAddress to) throws IOException {
            socket.send(to == null
                    ? new DatagramPacket(message, message.length, group, PORT)
                    : new DatagramPacket(message, message.length, to));
        }

        @Override
        public DatagramPacket receive(int timeoutMs) throws IOException {
            socket.setSoTimeout(timeoutMs);
            DatagramPacket packet = new DatagramPacket(new byte[9000], 9000);
            try {
                socket.receive(packet);
                return packet;
            } catch (SocketTimeoutException e) {
                return null;
            }
        }

        @Override
        public void close() {
            socket.close();
        }
    }
}
