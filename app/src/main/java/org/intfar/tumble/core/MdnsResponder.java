package org.intfar.tumble.core;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.net.SocketTimeoutException;
import java.util.Arrays;

/**
 * Lets other devices at home find this phone as {@code <name>.local}, whatever address
 * it gets from DHCP. If the name is taken, it uses {@code <name>-2.local} and so on.
 *
 * <p>Android can't do this itself: its own service discovery announces the phone under
 * a host name that apps can't choose.
 */
public final class MdnsResponder {
    private static final int PORT = 5353;
    private static final String GROUP = "224.0.0.251";
    private static final int PROBES = 3;
    private static final int PROBE_WAIT_MS = 250;
    private static final int CHECK_ADDRESS_MS = 5_000;
    private static final int MAX_SUFFIX = 20;

    private final String name;
    private final Thread thread;
    private volatile MulticastSocket socket;
    private volatile boolean stopped;
    private volatile String host = "";

    /** @param name the wanted host name, without {@code .local} */
    public MdnsResponder(String name) {
        this.name = name;
        thread = new Thread(this::run, "mdns");
        thread.setDaemon(true);
        thread.start();
    }

    /** The full name in use, such as {@code tumble.local}, or empty if there's none yet. */
    public String host() {
        return host;
    }

    public void stop() {
        stopped = true;
        MulticastSocket open = socket;
        if (open != null) {
            open.close();
        }
        thread.interrupt();
    }

    private void run() {
        while (!stopped) {
            try {
                InetAddress address = LocalAddress.find();
                if (address != null) {
                    serve(address);
                }
            } catch (IOException | RuntimeException e) {
                // Wi-Fi went away or stop() closed the socket. Start over if needed.
            }
            host = "";
            pause();
        }
    }

    private void pause() {
        try {
            Thread.sleep(stopped ? 0 : 1_000);
        } catch (InterruptedException e) {
            stopped = true;
        }
    }

    /** Answers until this phone's address changes or someone else claims the name. */
    private void serve(InetAddress address) throws IOException {
        try (MulticastSocket open = new MulticastSocket(PORT)) {
            socket = open;
            if (stopped) {
                return;
            }
            NetworkInterface network = NetworkInterface.getByInetAddress(address);
            open.setNetworkInterface(network);
            open.joinGroup(new InetSocketAddress(InetAddress.getByName(GROUP), PORT), network);
            open.setTimeToLive(255);

            byte[] ipv4 = address.getAddress();
            String free = findFreeName(open, ipv4);
            host = free;
            multicast(open, MdnsMessage.answer(free, ipv4));
            open.setSoTimeout(CHECK_ADDRESS_MS);
            long checked = System.nanoTime();
            while (!stopped) {
                DatagramPacket packet = receive(open);
                if (packet != null && !respond(open, packet, free, ipv4)) {
                    return;
                }
                if (System.nanoTime() - checked > CHECK_ADDRESS_MS * 1_000_000L) {
                    if (!address.equals(LocalAddress.find())) {
                        return;
                    }
                    checked = System.nanoTime();
                }
            }
        }
    }

    private String findFreeName(MulticastSocket open, byte[] ipv4) throws IOException {
        for (int suffix = 1; suffix < MAX_SUFFIX; suffix++) {
            String candidate = name + (suffix == 1 ? "" : "-" + suffix) + ".local";
            if (!isTaken(open, candidate, ipv4)) {
                return candidate;
            }
        }
        throw new IOException("Every name is taken");
    }

    private static boolean isTaken(MulticastSocket open, String candidate, byte[] ipv4)
            throws IOException {
        for (int probe = 0; probe < PROBES; probe++) {
            multicast(open, MdnsMessage.query(candidate));
            long deadline = System.nanoTime() + PROBE_WAIT_MS * 1_000_000L;
            long left;
            while ((left = (deadline - System.nanoTime()) / 1_000_000L) > 0) {
                open.setSoTimeout((int) left);
                DatagramPacket packet = receive(open);
                MdnsMessage message = packet == null ? null : parse(packet, candidate);
                if (message != null && isClaimedElsewhere(message, ipv4)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** @return false if another device is using our name */
    private static boolean respond(MulticastSocket open, DatagramPacket packet,
            String host, byte[] ipv4) throws IOException {
        MdnsMessage message = parse(packet, host);
        if (message == null) {
            return true;
        }
        for (MdnsMessage.Question question : message.questions) {
            if (question.wantsAddress()) {
                if (packet.getPort() == PORT) {
                    multicast(open, MdnsMessage.answer(host, ipv4));
                } else {
                    byte[] answer =
                            MdnsMessage.legacyAnswer(message.id, question, host, ipv4);
                    open.send(new DatagramPacket(
                            answer, answer.length, packet.getSocketAddress()));
                }
                break;
            }
        }
        return !isClaimedElsewhere(message, ipv4);
    }

    /** @param message what a packet says about our name */
    private static boolean isClaimedElsewhere(MdnsMessage message, byte[] ipv4) {
        for (MdnsMessage.Address address : message.addresses) {
            if (!Arrays.equals(address.ipv4, ipv4)) {
                return true;
            }
        }
        return false;
    }

    /** @return what a packet says about our name, or null if it's no good */
    private static MdnsMessage parse(DatagramPacket packet, String host) {
        try {
            return MdnsMessage.parse(packet.getData(), packet.getLength(), host);
        } catch (IOException | RuntimeException | Error e) {
            return null; // Someone else's bad packet is not our problem.
        }
    }

    private static DatagramPacket receive(MulticastSocket open) throws IOException {
        DatagramPacket packet = new DatagramPacket(new byte[9000], 9000);
        try {
            open.receive(packet);
            return packet;
        } catch (SocketTimeoutException e) {
            return null;
        }
    }

    private static void multicast(MulticastSocket open, byte[] message) throws IOException {
        open.send(new DatagramPacket(
                message, message.length, InetAddress.getByName(GROUP), PORT));
    }
}
