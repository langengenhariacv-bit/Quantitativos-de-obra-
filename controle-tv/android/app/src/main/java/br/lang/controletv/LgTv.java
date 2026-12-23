package br.lang.controletv;

import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;

/** Cliente do protocolo SSAP das TVs LG webOS (pareamento, comandos e teclas do controle). */
final class LgTv implements TvDriver {

    /** Certificados que as TVs LG apresentam na porta 3001 (intermediário e folha "LGE TV SSG"). */
    private static final Set<String> LG_FINGERPRINTS = new HashSet<>(Arrays.asList(
            "E2BD6464D3F51C1B95B7697D9D6773C33D9412EBA0299C568C34937D3FE68AA0",
            "11C5B1C5907750ABB9DA2A6665CCCE2BB288A583F45A3339E71F87BF2F808552"));

    private static final String POINTER_URI = "ssap://com.webos.service.networkinput/getPointerInputSocket";

    private final SharedPreferences prefs;
    private final Listener listener;
    private final String pairingJson;
    private final OkHttpClient http;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<String> queuedKeys = new ArrayList<>();

    private WebSocket socket;
    private WebSocket pointer;
    private boolean registered;
    private boolean registerSigned;
    private boolean pointerPending;
    private long pointerAskedAt;
    private boolean pointerDenied;
    private int pointerFails;
    private int rejections;
    private int osMajor;
    private boolean registerSent;
    private int generation;
    private int seq;
    private String ip;

    LgTv(SharedPreferences prefs, String pairingJson, Listener listener) {
        this.prefs = prefs;
        this.pairingJson = pairingJson;
        this.listener = listener;
        this.http = buildClient();
    }

    @Override
    public synchronized boolean isConnected() {
        return registered;
    }

    @Override
    public synchronized void connect(String address) {
        closeSockets();
        ip = address;
        prefs.edit().putString("ip", address).apply();
        int gen = generation;
        state("connecting", address);
        open(gen, "wss://" + address + ":3001", true);
    }

    @Override
    public synchronized void reconnectIfNeeded() {
        String saved = prefs.getString("ip", "");
        if (socket == null && !saved.isEmpty()) {
            connect(saved);
        }
    }

    @Override
    public synchronized void forget() {
        closeSockets();
        prefs.edit().remove("ip").remove("clientKey").remove("certPin").remove("unsigned").apply();
        rejections = 0;
        state("offline", "");
    }

    @Override
    public synchronized void close() {
        closeSockets();
    }

    synchronized boolean request(String uri, String payloadJson) {
        if (!registered) {
            return false;
        }
        JSONObject payload = null;
        if (payloadJson != null && !payloadJson.isEmpty()) {
            try {
                payload = new JSONObject(payloadJson);
            } catch (JSONException e) {
                return false;
            }
        }
        send("request", "req_" + (++seq), uri, payload);
        return true;
    }

    @Override
    public synchronized boolean key(String name) {
        return pointerSend("type:button\nname:" + name + "\n\n");
    }

    /** A tela abre os apps da LG direto pelo endereço ssap de cada um. */
    @Override
    public boolean app(String name) {
        return false;
    }

    @Override
    public boolean text(String text) {
        try {
            return request("ssap://com.webos.service.ime/insertText",
                    new JSONObject().put("text", text).put("replace", 0).toString());
        } catch (JSONException e) {
            return false;
        }
    }

    /** Envia uma mensagem crua pelo canal do ponteiro (teclas, mover, clicar, rolar). */
    synchronized boolean pointerSend(String raw) {
        if (!registered || pointerDenied) {
            return false;
        }
        if (pointer != null) {
            if (pointer.send(raw)) {
                return true;
            }
            pointer = null;
        }
        if (queuedKeys.size() < 64) {
            queuedKeys.add(raw);
        }
        askPointer();
        return true;
    }

    private void askPointer() {
        // Se a TV não respondeu em 5 s, pede de novo em vez de travar as setas.
        long now = System.currentTimeMillis();
        if (pointerPending && now - pointerAskedAt < 5000) {
            return;
        }
        pointerPending = true;
        pointerAskedAt = now;
        send("request", "ptr_" + (++seq), POINTER_URI, null);
    }

    /**
     * A partir do webOS 26 (firmware 43) a TV aceita o pareamento antigo, mas nega o canal das
     * setas (401). Refaz o pareamento com o manifesto sem assinatura; a TV pede para aceitar de novo.
     */
    private void repair() {
        prefs.edit().remove("clientKey").putBoolean("unsigned", true).apply();
        state("repair", "");
        connect(ip);
    }

    private static boolean denied(String error) {
        String e = error.toLowerCase();
        return e.contains("401") || e.contains("insufficient permission");
    }

    /**
     * Pede um dado à TV. Com subscribe=true a TV avisa de novo a cada mudança.
     * As respostas voltam para a tela pelo estado "sub".
     */
    synchronized boolean ask(String uri, boolean subscribe) {
        if (!registered) {
            return false;
        }
        send(subscribe ? "subscribe" : "request", "sub_" + (++seq), uri, null);
        return true;
    }

    private void closeSockets() {
        generation++;
        if (socket != null) {
            socket.close(1000, null);
        }
        if (pointer != null) {
            pointer.close(1000, null);
        }
        socket = null;
        pointer = null;
        registered = false;
        pointerPending = false;
        pointerDenied = false;
        pointerFails = 0;
        registerSent = false;
        queuedKeys.clear();
    }

    private void open(final int gen, String url, final boolean secure) {
        socket = http.newWebSocket(new Request.Builder().url(url).build(), new WebSocketListener() {
            private boolean opened;

            @Override
            public void onOpen(WebSocket ws, Response response) {
                synchronized (LgTv.this) {
                    if (gen != generation) {
                        ws.close(1000, null);
                        return;
                    }
                    opened = true;
                    Diary.add(secure ? "LG: porta 3001 aberta" : "LG: porta 3000 aberta");
                    greet(gen);
                }
            }

            @Override
            public void onMessage(WebSocket ws, String text) {
                synchronized (LgTv.this) {
                    if (gen == generation) {
                        handle(text);
                    }
                }
            }

            @Override
            public void onFailure(WebSocket ws, Throwable t, Response response) {
                synchronized (LgTv.this) {
                    if (gen != generation) {
                        return;
                    }
                    if (!opened && secure) {
                        open(gen, "ws://" + ip + ":3000", false);
                        return;
                    }
                    dropped(t.getMessage());
                }
            }

            @Override
            public void onClosing(WebSocket ws, int code, String reason) {
                ws.close(1000, null); // sem isto o OkHttp nunca chama onClosed
            }

            @Override
            public void onClosed(WebSocket ws, int code, String reason) {
                synchronized (LgTv.this) {
                    if (gen == generation) {
                        dropped(reason);
                    }
                }
            }
        });
    }

    private void dropped(String detail) {
        socket = null;
        pointer = null;
        registered = false;
        pointerPending = false;
        queuedKeys.clear();
        state("offline", detail == null ? "" : detail);
    }

    /** Pergunta a versão do sistema antes de parear; se a TV não disser, segue sem ela. */
    private void greet(final int gen) {
        send("hello", "hello", null, new JSONObject());
        send("request", "info_" + (++seq), "ssap://system/getSystemInfo", null);
        main.postDelayed(() -> {
            synchronized (LgTv.this) {
                if (gen == generation) {
                    registerOnce();
                }
            }
        }, 1500);
    }

    private void registerOnce() {
        if (registerSent || socket == null) {
            return;
        }
        // No webOS 26 (versão interna 11) o pareamento assinado não dá acesso às setas. Já começa pelo
        // outro, para a TV perguntar uma vez só.
        boolean newTv = osMajor >= 11 && prefs.getString("clientKey", null) == null;
        register(!prefs.getBoolean("unsigned", false) && !newTv);
    }

    private void register(boolean signed) {
        registerSent = true;
        Diary.add("LG: pareando " + (signed ? "com" : "sem") + " assinatura, "
                + (prefs.getString("clientKey", null) == null ? "primeira vez" : "já conhecida"));
        try {
            JSONObject pairing = new JSONObject(pairingJson);
            if (!signed) {
                // TVs com firmware recente recusam o manifesto assinado antigo.
                JSONObject manifest = pairing.getJSONObject("manifest");
                JSONArray extra = manifest.getJSONObject("signed").getJSONArray("permissions");
                for (int i = 0; i < extra.length(); i++) {
                    manifest.getJSONArray("permissions").put(extra.getString(i));
                }
                manifest.remove("signed");
                manifest.remove("signatures");
                manifest.put("appVersion", "1.0");
            }
            String key = prefs.getString("clientKey", null);
            if (key != null) {
                pairing.put("client-key", key);
            }
            registerSigned = signed;
            if (!signed) {
                prefs.edit().putBoolean("unsigned", true).apply();
            }
            send("register", "reg_" + (++seq), null, pairing);
        } catch (JSONException e) {
            state("refused", e.getMessage());
        }
    }

    private void handle(String text) {
        JSONObject message;
        try {
            message = new JSONObject(text);
        } catch (JSONException e) {
            return;
        }
        String type = message.optString("type");
        String id = message.optString("id");
        JSONObject payload = message.optJSONObject("payload");

        if ("hello".equals(id)) {
            String version = payload == null ? "" : payload.optString("deviceOSReleaseVersion", "");
            Diary.add("LG: webOS " + version);
            Matcher m = Pattern.compile("^(\\d+)").matcher(version);
            osMajor = m.find() ? Integer.parseInt(m.group(1)) : 0;
            registerOnce();
            return;
        }

        if (id.startsWith("info_")) {
            Diary.add("LG: modelo " + (payload == null ? "?" : payload.optString("modelName", "?")));
            return;
        }

        if (id.startsWith("reg_")) {
            if ("registered".equals(type)) {
                String key = payload == null ? "" : payload.optString("client-key", "");
                if (!key.isEmpty()) {
                    prefs.edit().putString("clientKey", key).apply();
                }
                registered = true;
                rejections = 0;
                state("connected", ip);
                askPointer(); // já deixa o canal das setas pronto
            } else if ("response".equals(type) && payload != null
                    && "PROMPT".equals(payload.optString("pairingType"))) {
                state("prompt", "");
            } else if ("error".equals(type)) {
                String error = message.optString("error");
                Diary.add("LG: pareamento recusado: " + error);
                if (registerSigned && error.toLowerCase().contains("blacklisted")) {
                    register(false);
                } else if (prefs.getString("clientKey", null) != null && ++rejections < 4) {
                    // TV já pareada recusa enquanto termina de ligar; a próxima tentativa costuma passar.
                    closeSockets();
                    state("offline", error);
                } else {
                    if (rejections >= 4) {
                        prefs.edit().remove("clientKey").apply(); // chave vencida: a próxima tentativa pergunta na TV
                        rejections = 0;
                    }
                    state("refused", error);
                }
            }
            return;
        }

        String failure = "error".equals(type) ? message.optString("error") : "";
        if (registerSigned && denied(failure)
                && (id.startsWith("ptr_") || failure.toLowerCase().contains("not registered"))) {
            repair();
            return;
        }

        if (id.startsWith("sub_")) {
            // Respostas de consultas (ex.: volume); erros aqui não incomodam o usuário.
            if (!"error".equals(type) && payload != null) {
                state("sub", payload.toString());
            }
            return;
        }

        if (id.startsWith("ptr_")) {
            String path = payload == null ? "" : payload.optString("socketPath", "");
            Diary.add(path.isEmpty() ? "LG: canal das setas negado: " + failure : "LG: canal das setas liberado");
            if (!path.isEmpty()) {
                openPointer(path);
            } else {
                pointerPending = false;
                queuedKeys.clear();
                if (denied(failure)) {
                    pointerDenied = true;
                    return;
                }
            }
        }

        if ("error".equals(type)) {
            state("error", failure);
        }
    }

    private void openPointer(final String path) {
        final int gen = generation;
        http.newWebSocket(new Request.Builder().url(path).build(), new WebSocketListener() {
            @Override
            public void onOpen(WebSocket ws, Response response) {
                synchronized (LgTv.this) {
                    if (gen != generation) {
                        ws.close(1000, null);
                        return;
                    }
                    pointer = ws;
                    pointerPending = false;
                    pointerFails = 0;
                    Diary.add("LG: canal das setas aberto");
                    for (String raw : queuedKeys) {
                        ws.send(raw);
                    }
                    queuedKeys.clear();
                }
            }

            @Override
            public void onFailure(WebSocket ws, Throwable t, Response response) {
                synchronized (LgTv.this) {
                    boolean opened = pointer == ws;
                    if (opened) {
                        pointer = null;
                    }
                    if (gen == generation && !opened && path.startsWith("ws://")) {
                        // TVs novas só aceitam a porta segura, mesmo devolvendo um endereço ws://.
                        openPointer(path.replaceFirst("^ws://([^/:]+)(:\\d+)?", "wss://$1:3001"));
                        return;
                    }
                    if (gen == generation) {
                        Diary.add("LG: canal das setas caiu: " + t.getMessage());
                        if (!opened && ++pointerFails >= 3) {
                            pointerDenied = true; // desiste do Wi-Fi para as setas até a próxima conexão
                        }
                        pointerPending = false;
                        queuedKeys.clear();
                    }
                }
            }

            @Override
            public void onClosing(WebSocket ws, int code, String reason) {
                synchronized (LgTv.this) {
                    if (pointer == ws) {
                        pointer = null; // a próxima tecla abre um canal novo
                    }
                }
                ws.close(1000, null);
            }

            @Override
            public void onClosed(WebSocket ws, int code, String reason) {
                synchronized (LgTv.this) {
                    if (pointer == ws) {
                        pointer = null;
                    }
                }
            }
        });
    }

    private void send(String type, String id, String uri, JSONObject payload) {
        if (socket == null) {
            return;
        }
        try {
            JSONObject message = new JSONObject();
            message.put("type", type);
            message.put("id", id);
            if (uri != null) {
                message.put("uri", uri);
            }
            if (payload != null) {
                message.put("payload", payload);
            }
            socket.send(message.toString());
        } catch (JSONException ignored) {
            // Mensagem montada aqui mesmo; não há como falhar com dados válidos.
        }
    }

    private void state(final String state, final String detail) {
        main.post(() -> listener.onState(state, detail));
    }

    /**
     * A TV usa certificado próprio. Aceita a cadeia oficial da LG; para outros modelos,
     * guarda o certificado da primeira conexão e exige o mesmo nas próximas.
     */
    private OkHttpClient buildClient() {
        X509TrustManager trust = new X509TrustManager() {
            @Override
            public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
                throw new CertificateException("client certificates not supported");
            }

            @Override
            public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
                if (chain == null || chain.length == 0) {
                    throw new CertificateException("empty certificate chain");
                }
                for (X509Certificate cert : chain) {
                    if (LG_FINGERPRINTS.contains(sha256(cert))) {
                        return;
                    }
                }
                String leaf = sha256(chain[0]);
                String pinned = prefs.getString("certPin", null);
                if (pinned == null) {
                    prefs.edit().putString("certPin", leaf).apply();
                } else if (!pinned.equals(leaf)) {
                    throw new CertificateException("TV certificate changed");
                }
            }

            @Override
            public X509Certificate[] getAcceptedIssuers() {
                return new X509Certificate[0];
            }
        };
        try {
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(null, new TrustManager[]{trust}, null);
            return new OkHttpClient.Builder()
                    .sslSocketFactory(context.getSocketFactory(), trust)
                    // O certificado da TV não traz o IP; a confiança vem da verificação acima.
                    .hostnameVerifier((host, session) -> true)
                    .connectTimeout(4, TimeUnit.SECONDS)
                    .pingInterval(15, TimeUnit.SECONDS)
                    .build();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    static String sha256(X509Certificate cert) throws CertificateException {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(cert.getEncoded());
            StringBuilder hex = new StringBuilder();
            for (byte b : digest) {
                hex.append(String.format("%02X", b));
            }
            return hex.toString();
        } catch (GeneralSecurityException e) {
            throw new CertificateException(e);
        }
    }
}
