package br.lang.controletv;

import java.util.ArrayList;
import java.util.List;

/** Transforma "PROTOCOLO:endereço:comando" (hexadecimal) nos pulsos de infravermelho de cada fabricante. */
final class IrCodec {

    static final class Signal {
        final int hz;
        final int[] pattern;

        Signal(int hz, int[] pattern) {
            this.hz = hz;
            this.pattern = pattern;
        }
    }

    private IrCodec() {
    }

    /** Pulsos em microssegundos, alternando ligado/desligado. O toggle muda a cada aperto (RC5 e RC6). */
    static Signal encode(String code, boolean toggle) {
        String[] parts = code.split(":");
        int address = Integer.parseInt(parts[1], 16);
        int command = Integer.parseInt(parts[2], 16);
        switch (parts[0]) {
            case "NEC":
                return new Signal(38000, distance(9000, 4500, 560, 560, 1690,
                        bytes(address, ~address, command, ~command), 32));
            case "NECext":
                return new Signal(38000, distance(9000, 4500, 560, 560, 1690,
                        bytes(address, address >> 8, command, command >> 8), 32));
            case "Samsung32":
                return new Signal(38000, distance(4500, 4500, 550, 550, 1650,
                        bytes(address, address, command, ~command), 32));
            case "RCA":
                return new Signal(38000, distance(4000, 4000, 500, 1000, 2000, rca(address, command), 24));
            case "Kaseikyo":
                return new Signal(37000, distance(3456, 1728, 432, 432, 1296, kaseikyo(address, command), 48));
            case "SIRC":
                return new Signal(40000, sirc(address, command, 5));
            case "SIRC15":
                return new Signal(40000, sirc(address, command, 8));
            case "SIRC20":
                return new Signal(40000, sirc(address, command, 13));
            case "RC5":
                return new Signal(36000, rc5(address, command, toggle, true));
            case "RC5X":
                return new Signal(36000, rc5(address, command, toggle, false));
            case "RC6":
                return new Signal(36000, rc6(address, command, toggle));
            default:
                throw new IllegalArgumentException(parts[0]);
        }
    }

    private static int[] bytes(int... values) {
        int[] out = new int[values.length];
        for (int i = 0; i < values.length; i++) {
            out[i] = values[i] & 0xFF;
        }
        return out;
    }

    /** Protocolos em que o tamanho da pausa diz se o bit é 0 ou 1 (bits do menor para o maior). */
    private static int[] distance(int mark0, int space0, int mark, int zero, int one, int[] data, int bits) {
        int[] out = new int[2 + bits * 2 + 1];
        int n = 0;
        out[n++] = mark0;
        out[n++] = space0;
        for (int i = 0; i < bits; i++) {
            out[n++] = mark;
            out[n++] = ((data[i / 8] >> (i % 8)) & 1) == 1 ? one : zero;
        }
        out[n] = mark;
        return out;
    }

    private static int[] rca(int address, int command) {
        int data = (address & 0xF) | (command & 0xFF) << 4 | (~address & 0xF) << 12 | (~command & 0xFF) << 16;
        return bytes(data, data >> 8, data >> 16);
    }

    private static int[] kaseikyo(int address, int command) {
        int id = (address >> 24) & 3;
        int vendor = (address >> 8) & 0xFFFF;
        int parity = (vendor & 0xFF) ^ (vendor >> 8);
        parity = (parity & 0xF) ^ (parity >> 4);
        int b2 = parity | ((address >> 4) & 0xF) << 4;
        int b3 = (address & 0xF) | (command & 0xF) << 4;
        int b4 = id << 6 | (command >> 4) & 0x3F;
        return bytes(vendor, vendor >> 8, b2, b3, b4, b2 ^ b3 ^ b4);
    }

    /** Sony: o tamanho do pulso diz o bit. A TV só obedece depois de receber o código três vezes. */
    private static int[] sirc(int address, int command, int addressBits) {
        int bits = 7 + addressBits;
        int data = (command & 0x7F) | address << 7;
        int[] out = new int[3 * (2 + bits * 2) - 1];
        int n = 0;
        for (int round = 0; round < 3; round++) {
            int total = 3000;
            out[n++] = 2400;
            out[n++] = 600;
            for (int i = 0; i < bits; i++) {
                int mark = ((data >> i) & 1) == 1 ? 1200 : 600;
                out[n++] = mark;
                total += mark;
                boolean last = i == bits - 1;
                if (!last) {
                    out[n++] = 600;
                    total += 600;
                } else if (round < 2) {
                    out[n++] = Math.max(10000, 45000 - total);
                }
            }
        }
        return out;
    }

    private static int[] rc5(int address, int command, boolean toggle, boolean secondStart) {
        Halves h = new Halves(889);
        h.bit(true, false);
        h.bit(secondStart, false);
        h.bit(toggle, false);
        for (int i = 4; i >= 0; i--) {
            h.bit(((address >> i) & 1) == 1, false);
        }
        for (int i = 5; i >= 0; i--) {
            h.bit(((command >> i) & 1) == 1, false);
        }
        return h.pattern();
    }

    private static int[] rc6(int address, int command, boolean toggle) {
        Halves h = new Halves(444);
        h.add(true, 2666);
        h.add(false, 889);
        h.bit(true, true);
        for (int i = 0; i < 3; i++) {
            h.bit(false, true);
        }
        h.add(toggle, 889);
        h.add(!toggle, 889);
        for (int i = 7; i >= 0; i--) {
            h.bit(((address >> i) & 1) == 1, true);
        }
        for (int i = 7; i >= 0; i--) {
            h.bit(((command >> i) & 1) == 1, true);
        }
        return h.pattern();
    }

    /** Junta meios-bits iguais e tira o silêncio do começo e do fim. */
    private static final class Halves {
        private final int unit;
        private final List<Integer> times = new ArrayList<>();
        private boolean level;

        Halves(int unit) {
            this.unit = unit;
        }

        void bit(boolean one, boolean markFirst) {
            add(one == markFirst, unit);
            add(one != markFirst, unit);
        }

        void add(boolean on, int time) {
            if (times.isEmpty()) {
                if (on) {
                    times.add(time);
                    level = true;
                }
            } else if (on == level) {
                times.set(times.size() - 1, times.get(times.size() - 1) + time);
            } else {
                times.add(time);
                level = on;
            }
        }

        int[] pattern() {
            int size = level ? times.size() : times.size() - 1;
            int[] out = new int[size];
            for (int i = 0; i < size; i++) {
                out[i] = times.get(i);
            }
            return out;
        }
    }
}
