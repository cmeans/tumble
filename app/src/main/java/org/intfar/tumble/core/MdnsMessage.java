package org.intfar.tumble.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/** The small part of multicast DNS (RFC 6762) needed to answer for one host name. */
final class MdnsMessage {
    static final int TYPE_A = 1;
    static final int TYPE_AAAA = 28;
    static final int TYPE_NSEC = 47;
    static final int TYPE_ANY = 255;
    private static final int CLASS_IN = 1;
    /** Marks a record as the only one with its name, so old ones are forgotten. */
    private static final int CACHE_FLUSH = 0x8000;
    private static final int RESPONSE = 0x8400;
    private static final int TTL_SECONDS = 120;
    private static final int LEGACY_TTL_SECONDS = 10;
    private static final int MAX_NAME_PARTS = 128;
    /** DNS's own limits. */
    private static final int MAX_LABEL_BYTES = 63;
    private static final int MAX_NAME_BYTES = 255;
    private static final int MAX_RECORDS = 500;

    /** Something another device wants to know. */
    static final class Question {
        final String name;
        final int type;

        Question(String name, int type) {
            this.name = name;
            this.type = type;
        }

        boolean wantsAddress() {
            return type == TYPE_A || type == TYPE_AAAA || type == TYPE_ANY;
        }
    }

    /** Another device saying which IPv4 address the name has. */
    static final class Address {
        final byte[] ipv4;

        Address(byte[] ipv4) {
            this.ipv4 = ipv4;
        }
    }

    final int id;
    final List<Question> questions = new ArrayList<>();
    final List<Address> addresses = new ArrayList<>();

    private MdnsMessage(int id) {
        this.id = id;
    }

    /**
     * Reads what a packet says about one name and skips the rest. Anything malformed is
     * an IOException, never a crash.
     */
    static MdnsMessage parse(byte[] packet, int length, String host) throws IOException {
        Reader in = new Reader(packet, length);
        MdnsMessage message = new MdnsMessage(in.number(2));
        boolean response = (in.number(2) & 0x8000) != 0;
        int questions = in.number(2);
        int answers = in.number(2);
        in.number(4); // Counts of the other sections, which we don't need.
        if ((response ? questions + answers : questions) > MAX_RECORDS) {
            throw new IOException("Too many records");
        }
        for (int i = 0; i < questions; i++) {
            String name = in.name();
            int type = in.number(2);
            in.number(2);
            if (!response && name.equals(host)) {
                message.questions.add(new Question(name, type));
            }
        }
        for (int i = 0; response && i < answers; i++) {
            String name = in.name();
            int type = in.number(2);
            in.number(2);
            int ttl = in.number(4);
            byte[] data = in.bytes(in.number(2));
            // Zero means that it's giving the name up.
            if (type == TYPE_A && data.length == 4 && ttl != 0 && name.equals(host)) {
                message.addresses.add(new Address(data));
            }
        }
        return message;
    }

    /**
     * Asks whether anyone has a name we want. Saying which address we'd give it marks this
     * as a probe, which others answer at once.
     */
    static byte[] probe(String host, byte[] ipv4) {
        Writer out = new Writer().number(0, 2).number(0, 2);
        out.number(1, 2).number(0, 2).number(1, 2).number(0, 2);
        return out.name(host).number(TYPE_ANY, 2).number(CLASS_IN, 2)
                .address(host, ipv4, CLASS_IN, TTL_SECONDS).bytes();
    }

    /** Tells everyone our address, and that we have no IPv6 one, so nobody waits for it. */
    static byte[] answer(String host, byte[] ipv4) {
        return answer(host, ipv4, TTL_SECONDS);
    }

    /** Tells everyone to forget our address, because we're giving the name up. */
    static byte[] goodbye(String host, byte[] ipv4) {
        return answer(host, ipv4, 0);
    }

    private static byte[] answer(String host, byte[] ipv4, int ttl) {
        Writer out = new Writer().number(0, 2).number(RESPONSE, 2);
        out.number(0, 2).number(2, 2).number(0, 4);
        return out.address(host, ipv4, CLASS_IN | CACHE_FLUSH, ttl)
                .onlyIpv4(host, CLASS_IN | CACHE_FLUSH, ttl).bytes();
    }

    /** Answers a plain DNS client, which expects its own ID and question back. */
    static byte[] legacyAnswer(int id, Question question, String host, byte[] ipv4) {
        Writer out = new Writer().number(id, 2).number(RESPONSE, 2);
        out.number(1, 2).number(question.type == TYPE_AAAA ? 0 : 1, 2).number(0, 4);
        out.name(question.name).number(question.type, 2).number(CLASS_IN, 2);
        if (question.type != TYPE_AAAA) {
            out.address(host, ipv4, CLASS_IN, LEGACY_TTL_SECONDS);
        }
        return out.bytes();
    }

    private static final class Reader {
        private final byte[] data;
        private final int length;
        private int at;

        Reader(byte[] data, int length) {
            this.data = data;
            this.length = length;
        }

        private int byteAt(int index) throws IOException {
            if (index >= length) {
                throw new IOException("Truncated packet");
            }
            return data[index] & 0xff;
        }

        int number(int size) throws IOException {
            int value = 0;
            for (int i = 0; i < size; i++) {
                value = value << 8 | byteAt(at++);
            }
            return value;
        }

        byte[] bytes(int count) throws IOException {
            if (count > length - at) {
                throw new IOException("Truncated packet");
            }
            at += count;
            return Arrays.copyOfRange(data, at - count, at);
        }

        /** Reads a name, following the pointers DNS uses to avoid repeating itself. */
        String name() throws IOException {
            StringBuilder name = new StringBuilder();
            int position = at;
            int bytes = 1; // The zero at the end counts too.
            boolean jumped = false;
            for (int parts = 0; parts < MAX_NAME_PARTS; parts++) {
                int size = byteAt(position++);
                if (size >= 0xc0) {
                    int target = (size & 0x3f) << 8 | byteAt(position++);
                    if (!jumped) {
                        at = position;
                        jumped = true;
                    }
                    position = target;
                } else if (size == 0) {
                    if (!jumped) {
                        at = position;
                    }
                    return name.toString().toLowerCase(Locale.ROOT);
                } else {
                    bytes += size + 1;
                    if (size > MAX_LABEL_BYTES || bytes > MAX_NAME_BYTES) {
                        throw new IOException("The name is too long");
                    }
                    byteAt(position + size - 1);
                    if (name.length() > 0) {
                        name.append('.');
                    }
                    name.append(new String(data, position, size, Text.UTF_8));
                    position += size;
                }
            }
            throw new IOException("Endless name");
        }
    }

    private static final class Writer {
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();

        Writer number(int value, int size) {
            for (int shift = 8 * (size - 1); shift >= 0; shift -= 8) {
                out.write(value >> shift);
            }
            return this;
        }

        Writer name(String name) {
            for (String part : name.split("\\.")) {
                byte[] bytes = part.getBytes(Text.UTF_8);
                out.write(bytes.length);
                out.write(bytes, 0, bytes.length);
            }
            out.write(0);
            return this;
        }

        Writer address(String host, byte[] ipv4, int recordClass, int ttl) {
            name(host).number(TYPE_A, 2).number(recordClass, 2).number(ttl, 4);
            number(ipv4.length, 2);
            out.write(ipv4, 0, ipv4.length);
            return this;
        }

        /** An NSEC record listing A as the only type this name has. */
        Writer onlyIpv4(String host, int recordClass, int ttl) {
            byte[] next = new Writer().name(host).bytes();
            name(host).number(TYPE_NSEC, 2).number(recordClass, 2).number(ttl, 4);
            number(next.length + 3, 2);
            out.write(next, 0, next.length);
            return number(0, 1).number(1, 1).number(0x80 >> TYPE_A, 1);
        }

        byte[] bytes() {
            return out.toByteArray();
        }
    }
}
