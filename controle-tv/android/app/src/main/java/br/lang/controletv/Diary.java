package br.lang.controletv;

import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Locale;

/** Guarda os últimos acontecimentos da conexão para o botão de diagnóstico. Nunca recebe chaves nem códigos. */
final class Diary {

    private static final int LIMIT = 80;
    private static final ArrayDeque<String> LINES = new ArrayDeque<>();

    private Diary() {
    }

    static synchronized void add(String line) {
        if (LINES.size() >= LIMIT) {
            LINES.removeFirst();
        }
        LINES.addLast(new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date()) + " " + line);
    }

    static synchronized String text() {
        StringBuilder out = new StringBuilder();
        for (String line : LINES) {
            out.append(line).append('\n');
        }
        return out.toString();
    }
}
