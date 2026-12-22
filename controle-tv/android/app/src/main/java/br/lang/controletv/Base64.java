package br.lang.controletv;

/** Base64 em uma linha só (java.util.Base64 só existe a partir do Android 8). */
final class Base64 {

    private static final String ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";

    private Base64() {
    }

    static String encode(byte[] data) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < data.length; i += 3) {
            int left = data.length - i;
            int block = (data[i] & 0xFF) << 16 | (left > 1 ? (data[i + 1] & 0xFF) << 8 : 0) | (left > 2 ? data[i + 2] & 0xFF : 0);
            out.append(ALPHABET.charAt(block >> 18)).append(ALPHABET.charAt(block >> 12 & 63))
                    .append(left > 1 ? ALPHABET.charAt(block >> 6 & 63) : '=')
                    .append(left > 2 ? ALPHABET.charAt(block & 63) : '=');
        }
        return out.toString();
    }
}
