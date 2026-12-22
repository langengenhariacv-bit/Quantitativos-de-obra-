package br.lang.controletv;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/** Pedidos HTTP curtos às TVs da rede local. */
final class Http {

    static final class Reply {
        final int code;
        final String body;

        Reply(int code, String body) {
            this.code = code;
            this.body = body;
        }

        boolean ok() {
            return code >= 200 && code < 300;
        }
    }

    private Http() {
    }

    /** Código 0 quando a TV não responde. */
    static Reply call(String method, String url) {
        return call(method, url, 3000);
    }

    static Reply call(String method, String url, int timeoutMs) {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(url).openConnection();
            connection.setConnectTimeout(timeoutMs);
            connection.setReadTimeout(timeoutMs);
            connection.setRequestMethod(method);
            if ("POST".equals(method)) {
                connection.setDoOutput(true);
                connection.setFixedLengthStreamingMode(0);
                connection.getOutputStream().close();
            }
            int code = connection.getResponseCode();
            InputStream in = code < 400 ? connection.getInputStream() : connection.getErrorStream();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            if (in != null) {
                byte[] buffer = new byte[4096];
                int n;
                while ((n = in.read(buffer)) > 0 && out.size() < 512 * 1024) {
                    out.write(buffer, 0, n);
                }
                in.close();
            }
            return new Reply(code, new String(out.toByteArray(), StandardCharsets.UTF_8));
        } catch (IOException | RuntimeException e) {
            return new Reply(0, "");
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }
}
