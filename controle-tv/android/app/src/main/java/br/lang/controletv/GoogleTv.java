package br.lang.controletv;

import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.Principal;
import java.security.PrivateKey;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509KeyManager;

/**
 * Google TV e Android TV (Sony, TCL, Philips, Semp, Xiaomi, Chromecast...): o mesmo protocolo do app
 * Google TV. O pareamento usa um código de 6 letras e números que aparece na tela da TV.
 */
final class GoogleTv implements TvDriver {

    private static final int REMOTE_PORT = 6466;
    private static final int PAIRING_PORT = 6467;
    /** Recursos usados: ping, teclas, texto, energia, volume e abrir apps. */
    private static final int FEATURES = 1 | 2 | 4 | 32 | 64 | 512;
    private static final Map<String, Integer> KEYS = new HashMap<>();
    private static final Map<String, String> APPS = new HashMap<>();

    static {
        Object[] pairs = {"UP", 19, "DOWN", 20, "LEFT", 21, "RIGHT", 22, "ENTER", 23, "BACK", 4, "HOME", 3,
                "EXIT", 3, "MENU", 176, "INFO", 165, "INPUT", 178, "VOLUMEUP", 24, "VOLUMEDOWN", 25, "MUTE", 164,
                "CHANNELUP", 166, "CHANNELDOWN", 167, "PLAY", 126, "PAUSE", 127, "POWER", 26};
        for (int i = 0; i < pairs.length; i += 2) {
            KEYS.put((String) pairs[i], (Integer) pairs[i + 1]);
        }
        for (int i = 0; i <= 9; i++) {
            KEYS.put(String.valueOf(i), 7 + i);
        }
        APPS.put("netflix", "https://www.netflix.com/title");
        APPS.put("youtube", "https://www.youtube.com");
        APPS.put("prime", "https://app.primevideo.com");
        APPS.put("disney", "https://www.disneyplus.com");
        APPS.put("globoplay", "https://globoplay.globo.com");
    }

    private final SharedPreferences prefs;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService writer = Executors.newSingleThreadExecutor();
    private final LinkedBlockingQueue<String> codes = new LinkedBlockingQueue<>();

    private SSLSocket socket;
    private boolean busy;
    private boolean ready;
    private int generation;
    private volatile int imeCounter;
    private volatile int fieldCounter;

    GoogleTv(SharedPreferences prefs, Listener listener) {
        this.prefs = prefs;
        this.listener = listener;
    }

    @Override
    public synchronized boolean isConnected() {
        return ready;
    }

    @Override
    public synchronized void connect(String address) {
        close();
        prefs.edit().putString("ip", address).apply();
        state("connecting", address);
        final int gen = generation;
        busy = true;
        new Thread(() -> run(gen, address), "google-tv").start();
    }

    @Override
    public synchronized void reconnectIfNeeded() {
        String saved = prefs.getString("ip", "");
        if (!busy && !saved.isEmpty()) {
            connect(saved);
        }
    }

    @Override
    public synchronized void forget() {
        close();
        prefs.edit().remove("ip").remove("googlePin").apply();
        state("offline", "");
    }

    @Override
    public synchronized void close() {
        generation++;
        busy = false;
        ready = false;
        codes.clear();
        codes.offer(""); // solta quem estiver esperando o código
        final SSLSocket old = socket;
        socket = null;
        if (old != null) {
            writer.execute(() -> closeQuietly(old));
        }
    }

    /** Código que a TV mostrou na tela. */
    void submitCode(String code) {
        codes.offer(code.trim().toUpperCase());
    }

    @Override
    public boolean key(String name) {
        Integer code = KEYS.get(name);
        return code != null && send(new Pb().msg(10, new Pb().num(1, code).num(2, 3)));
    }

    @Override
    public boolean hold(String name, boolean down) {
        Integer code = KEYS.get(name);
        return code != null && send(new Pb().msg(10, new Pb().num(1, code).num(2, down ? 1 : 2)));
    }

    @Override
    public boolean app(String name) {
        String link = APPS.get(name);
        return link != null && send(new Pb().msg(90, new Pb().str(1, link)));
    }

    @Override
    public boolean text(String text) {
        int end = text.length();
        Pb value = new Pb().num(1, end).num(2, end).str(3, text);
        return send(new Pb().msg(21, new Pb().num(1, imeCounter).num(2, fieldCounter)
                .msg(3, new Pb().num(1, 1).msg(2, value))));
    }

    private synchronized boolean send(Pb message) {
        if (!ready || socket == null) {
            return false;
        }
        write(socket, message);
        return true;
    }

    private void write(final SSLSocket target, Pb message) {
        final byte[] data = message.framed();
        writer.execute(() -> {
            try {
                target.getOutputStream().write(data);
                target.getOutputStream().flush();
            } catch (IOException e) {
                closeQuietly(target); // quem está lendo percebe e avisa a tela
            }
        });
    }

    // ---------- Conexão ----------

    private void run(int gen, String ip) {
        String problem = "";
        try {
            Identity me = identity();
            boolean paired = !prefs.getString("googlePin", "").isEmpty();
            if (!paired) {
                pair(gen, ip, me);
            }
            try {
                remote(gen, ip, me);
            } catch (Unpaired e) {
                if (!paired) {
                    throw e;
                }
                // Outra TV, ou a mesma depois de restaurada: pareia de novo.
                pair(gen, ip, me);
                remote(gen, ip, me);
            }
        } catch (IOException | GeneralSecurityException | RuntimeException e) {
            problem = String.valueOf(e.getMessage());
        }
        synchronized (this) {
            if (gen == generation) {
                socket = null;
                ready = false;
                busy = false;
                state("offline", problem);
            }
        }
    }

    private static final class Unpaired extends IOException {
        Unpaired(Throwable cause) {
            super("not paired", cause);
        }
    }

    private void remote(int gen, String ip, Identity me) throws IOException, GeneralSecurityException {
        SSLSocket s = open(gen, ip, REMOTE_PORT, me, Tls.pinned(prefs, "googlePin"));
        boolean started = false;
        try {
            s.startHandshake();
            s.setSoTimeout(20000); // a TV manda um ping a cada 5 s
            InputStream in = s.getInputStream();
            while (true) {
                Map<Integer, Object> m = Pb.read(in);
                started = true;
                if (m.containsKey(1)) {
                    int features = (int) Pb.num(Pb.msg(m, 1), 1) & FEATURES;
                    write(s, new Pb().msg(1, new Pb().num(1, features).msg(2, new Pb()
                            .num(3, 1).str(4, "1").str(5, "atvremote").str(6, "1.0.0"))));
                } else if (m.containsKey(2)) {
                    write(s, new Pb().msg(2, new Pb().num(1, FEATURES)));
                } else if (m.containsKey(8)) {
                    write(s, new Pb().msg(9, new Pb().num(1, Pb.num(Pb.msg(m, 8), 1))));
                } else if (m.containsKey(20)) {
                    Map<Integer, Object> inject = Pb.msg(m, 20);
                    imeCounter = (int) Pb.num(Pb.msg(inject, 1), 1);
                    fieldCounter = (int) Pb.num(Pb.msg(inject, 2), 1);
                } else if (m.containsKey(22)) {
                    fieldCounter = (int) Pb.num(Pb.msg(Pb.msg(m, 22), 2), 1);
                } else if (m.containsKey(40)) {
                    synchronized (this) {
                        if (gen != generation) {
                            return;
                        }
                        ready = true;
                    }
                    state("connected", ip);
                } else if (m.containsKey(50)) {
                    volume(Pb.msg(m, 50));
                }
            }
        } catch (IOException e) {
            if (!started && !(e instanceof java.net.SocketTimeoutException)) {
                throw new Unpaired(e);
            }
            throw e;
        } finally {
            closeQuietly(s);
        }
    }

    private void volume(Map<Integer, Object> v) {
        try {
            state("sub", new JSONObject().put("volume", Pb.num(v, 7)).put("maxVolume", Pb.num(v, 6))
                    .put("muted", Pb.num(v, 8) == 1).toString());
        } catch (JSONException ignored) {
            // Números simples: não há como falhar.
        }
    }

    // ---------- Pareamento ----------

    private void pair(int gen, String ip, Identity me) throws IOException, GeneralSecurityException {
        SSLSocket s = open(gen, ip, PAIRING_PORT, me, Tls.unchecked());
        try {
            s.startHandshake();
            s.setSoTimeout(10000);
            InputStream in = s.getInputStream();
            exchange(s, in, new Pb().msg(10, new Pb().str(1, "atvremote").str(2, "Controle TV")), 11);
            Pb hex = new Pb().num(1, 3).num(2, 6);
            exchange(s, in, new Pb().msg(20, new Pb().msg(1, hex).num(3, 1)), 20);
            exchange(s, in, new Pb().msg(30, new Pb().msg(1, hex).num(2, 1)), 31);

            X509Certificate tv = (X509Certificate) s.getSession().getPeerCertificates()[0];
            codes.clear();
            state("code", "");
            byte[] secret = null;
            while (secret == null) {
                String code = codes.poll(3, TimeUnit.MINUTES);
                synchronized (this) {
                    if (gen != generation) {
                        throw new IOException("cancelled");
                    }
                }
                if (code == null) {
                    throw new IOException("sem código");
                }
                secret = secret(code, me.certificate, tv);
                if (secret == null) {
                    state("codebad", "");
                }
            }
            exchange(s, in, new Pb().msg(40, new Pb().bytes(1, secret)), 41);
            prefs.edit().putString("googlePin", LgTv.sha256(tv)).apply();
            state("connecting", ip);
        } catch (InterruptedException e) {
            throw new IOException("interrupted");
        } finally {
            closeQuietly(s);
        }
    }

    private static void exchange(SSLSocket s, InputStream in, Pb body, int expected) throws IOException {
        byte[] data = body.num(1, 2).num(2, 200).framed();
        s.getOutputStream().write(data);
        s.getOutputStream().flush();
        Map<Integer, Object> reply = Pb.read(in);
        if (Pb.num(reply, 2) != 200 || !reply.containsKey(expected)) {
            throw new IOException("pareamento recusado (" + Pb.num(reply, 2) + ")");
        }
    }

    /** Os dois primeiros dígitos do código conferem o resto; null se foi digitado errado. */
    static byte[] secret(String code, X509Certificate mine, X509Certificate tv) throws GeneralSecurityException {
        if (!code.matches("[0-9A-F]{6}")) {
            return null;
        }
        MessageDigest hash = MessageDigest.getInstance("SHA-256");
        for (X509Certificate c : new X509Certificate[]{mine, tv}) {
            RSAPublicKey key = (RSAPublicKey) c.getPublicKey();
            hash.update(unsigned(key.getModulus()));
            hash.update(unsigned(key.getPublicExponent()));
        }
        hash.update((byte) Integer.parseInt(code.substring(2, 4), 16));
        hash.update((byte) Integer.parseInt(code.substring(4, 6), 16));
        byte[] result = hash.digest();
        return (result[0] & 0xFF) == Integer.parseInt(code.substring(0, 2), 16) ? result : null;
    }

    private static byte[] unsigned(BigInteger n) {
        byte[] raw = n.toByteArray();
        if (raw[0] != 0) {
            return raw;
        }
        byte[] out = new byte[raw.length - 1];
        System.arraycopy(raw, 1, out, 0, out.length);
        return out;
    }

    // ---------- TLS com o certificado deste celular ----------

    private static final class Identity {
        final PrivateKey key;
        final X509Certificate certificate;

        Identity(PrivateKey key, X509Certificate certificate) {
            this.key = key;
            this.certificate = certificate;
        }
    }

    private Identity identity() throws GeneralSecurityException {
        String savedKey = prefs.getString("googleKey", "");
        String savedCert = prefs.getString("googleCert", "");
        if (!savedKey.isEmpty() && !savedCert.isEmpty()) {
            PrivateKey key = KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(unhex(savedKey)));
            return new Identity(key, (X509Certificate) CertificateFactory.getInstance("X.509")
                    .generateCertificate(new ByteArrayInputStream(unhex(savedCert))));
        }
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair keys = generator.generateKeyPair();
        X509Certificate certificate = SelfCert.create(keys, "Controle TV");
        prefs.edit().putString("googleKey", hex(keys.getPrivate().getEncoded()))
                .putString("googleCert", hex(certificate.getEncoded())).apply();
        return new Identity(keys.getPrivate(), certificate);
    }

    private SSLSocket open(int gen, String ip, int port, final Identity me, TrustManager trust)
            throws IOException, GeneralSecurityException {
        X509KeyManager keys = new X509KeyManager() {
            @Override
            public String[] getClientAliases(String type, Principal[] issuers) {
                return new String[]{"me"};
            }

            @Override
            public String chooseClientAlias(String[] types, Principal[] issuers, Socket socket) {
                return "me";
            }

            @Override
            public String[] getServerAliases(String type, Principal[] issuers) {
                return null;
            }

            @Override
            public String chooseServerAlias(String type, Principal[] issuers, Socket socket) {
                return null;
            }

            @Override
            public X509Certificate[] getCertificateChain(String alias) {
                return new X509Certificate[]{me.certificate};
            }

            @Override
            public PrivateKey getPrivateKey(String alias) {
                return me.key;
            }
        };
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(new KeyManager[]{keys}, new TrustManager[]{trust}, null);
        Socket plain = new Socket();
        try {
            plain.connect(new InetSocketAddress(ip, port), 4000);
            plain.setSoTimeout(8000);
            plain.setTcpNoDelay(true);
            SSLSocket s = (SSLSocket) context.getSocketFactory().createSocket(plain, ip, port, true);
            synchronized (this) {
                if (gen != generation) {
                    throw new IOException("cancelled");
                }
                socket = s;
            }
            return s;
        } catch (IOException e) {
            plain.close();
            throw e;
        }
    }

    private static void closeQuietly(Socket s) {
        try {
            s.close();
        } catch (IOException ignored) {
            // Já estava fechada.
        }
    }

    private static String hex(byte[] data) {
        StringBuilder out = new StringBuilder();
        for (byte b : data) {
            out.append(Character.forDigit(b >> 4 & 15, 16)).append(Character.forDigit(b & 15, 16));
        }
        return out.toString();
    }

    private static byte[] unhex(String text) {
        byte[] out = new byte[text.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(text.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }

    private void state(String state, String detail) {
        main.post(() -> listener.onState(state, detail));
    }
}
