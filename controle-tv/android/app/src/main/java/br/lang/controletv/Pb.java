package br.lang.controletv;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/** O mínimo de Protocol Buffers para falar com o Google TV: números, textos e mensagens aninhadas. */
final class Pb {

    private final ByteArrayOutputStream out = new ByteArrayOutputStream();

    Pb num(int field, long value) {
        varint(out, field << 3);
        varint(out, value);
        return this;
    }

    Pb bytes(int field, byte[] value) {
        varint(out, field << 3 | 2);
        varint(out, value.length);
        out.write(value, 0, value.length);
        return this;
    }

    Pb str(int field, String value) {
        return bytes(field, value.getBytes(StandardCharsets.UTF_8));
    }

    Pb msg(int field, Pb value) {
        return bytes(field, value.out.toByteArray());
    }

    /** Mensagem com o tamanho na frente, como vai pela rede. */
    byte[] framed() {
        ByteArrayOutputStream framed = new ByteArrayOutputStream();
        varint(framed, out.size());
        byte[] body = out.toByteArray();
        framed.write(body, 0, body.length);
        return framed.toByteArray();
    }

    private static void varint(ByteArrayOutputStream out, long value) {
        while ((value & ~0x7FL) != 0) {
            out.write((int) (value & 0x7F | 0x80));
            value >>>= 7;
        }
        out.write((int) value);
    }

    /** Lê uma mensagem inteira da rede. */
    static Map<Integer, Object> read(InputStream in) throws IOException {
        long size = 0;
        for (int shift = 0; ; shift += 7) {
            int b = in.read();
            if (b < 0) {
                throw new EOFException();
            }
            size |= (long) (b & 0x7F) << shift;
            if (b < 0x80) {
                break;
            }
            if (shift > 28) {
                throw new IOException("bad length");
            }
        }
        if (size > 1 << 20) {
            throw new IOException("message too long");
        }
        byte[] body = new byte[(int) size];
        for (int n = 0; n < body.length; ) {
            int r = in.read(body, n, body.length - n);
            if (r < 0) {
                throw new EOFException();
            }
            n += r;
        }
        return parse(body);
    }

    /** Campo -> Long (número) ou byte[] (texto ou mensagem). Em repetidos, fica o último. */
    static Map<Integer, Object> parse(byte[] body) throws IOException {
        Map<Integer, Object> fields = new HashMap<>();
        int[] at = {0};
        while (at[0] < body.length) {
            int tag = (int) varint(body, at);
            int size;
            switch (tag & 7) {
                case 0:
                    fields.put(tag >>> 3, varint(body, at));
                    break;
                case 1:
                    at[0] += 8;
                    break;
                case 2:
                    size = (int) varint(body, at);
                    if (size < 0 || size > body.length - at[0]) {
                        throw new IOException("bad field");
                    }
                    byte[] value = new byte[size];
                    System.arraycopy(body, at[0], value, 0, size);
                    fields.put(tag >>> 3, value);
                    at[0] += size;
                    break;
                case 5:
                    at[0] += 4;
                    break;
                default:
                    throw new IOException("bad wire type");
            }
        }
        return fields;
    }

    private static long varint(byte[] body, int[] at) throws IOException {
        long value = 0;
        for (int shift = 0; shift < 64; shift += 7) {
            if (at[0] >= body.length) {
                throw new EOFException();
            }
            byte b = body[at[0]++];
            value |= (long) (b & 0x7F) << shift;
            if (b >= 0) {
                return value;
            }
        }
        throw new IOException("bad varint");
    }

    static long num(Map<Integer, Object> fields, int field) {
        Object value = fields.get(field);
        return value instanceof Long ? (Long) value : 0;
    }

    static Map<Integer, Object> msg(Map<Integer, Object> fields, int field) throws IOException {
        Object value = fields.get(field);
        return value instanceof byte[] ? parse((byte[]) value) : new HashMap<>();
    }
}
