package br.lang.controletv;

import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONException;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;

/** TVs Samsung com Tizen (2016 em diante): canal samsung.remote.control. */
final class SamsungTv implements TvDriver {

    private static final Map<String, String> KEYS = new HashMap<>();
    private static final Map<String, String[]> APPS = new HashMap<>();

    static {
        String[] pairs = {"UP", "KEY_UP", "DOWN", "KEY_DOWN", "LEFT", "KEY_LEFT", "RIGHT", "KEY_RIGHT",
                "ENTER", "KEY_ENTER", "BACK", "KEY_RETURN", "HOME", "KEY_HOME", "MENU", "KEY_MENU", "EXIT", "KEY_EXIT",
                "INFO", "KEY_INFO", "INPUT", "KEY_SOURCE", "VOLUMEUP", "KEY_VOLUP", "VOLUMEDOWN", "KEY_VOLDOWN",
                "MUTE", "KEY_MUTE", "CHANNELUP", "KEY_CHUP", "CHANNELDOWN", "KEY_CHDOWN", "PLAY", "KEY_PLAY",
                "PAUSE", "KEY_PAUSE", "POWER", "KEY_POWER"};
        for (int i = 0; i < pairs.length; i += 2) {
            KEYS.put(pairs[i], pairs[i + 1]);
        }
        for (int i = 0; i <= 9; i++) {
            KEYS.put(String.valueOf(i), "KEY_" + i);
        }
        // O código do mesmo app muda conforme o ano da TV; tenta na ordem.
        APPS.put("netflix", new String[]{"3201907018807", "11101200001"});
        APPS.put("youtube", new String[]{"111299001912"});
        APPS.put("prime", new String[]{"3201910019365", "3201512006785"});
        APPS.put("disney", new String[]{"3201901017640"});
        APPS.put("globoplay", new String[]{"3201908019022", "org.tizen.globoplayapp"});
    }

    private final SharedPreferences prefs;
    private final Listener listener;
    private final OkHttpClient http;
    private final Handler main = new Handler(Looper.getMainLooper());

    private WebSocket socket;
    private boolean ready;
    private int generation;
    private String ip;

    SamsungTv(SharedPreferences prefs, Listener listener) {
        this.prefs = prefs;
        this.listener = listener;
        X509TrustManager trust = Tls.pinned(prefs, "samsungPin");
        try {
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(null, new TrustManager[]{trust}, null);
            http = new OkHttpClient.Builder()
                    .sslSocketFactory(context.getSocketFactory(), trust)
                    .hostnameVerifier((host, session) -> true)
                    .connectTimeout(4, TimeUnit.SECONDS)
                    .build();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public synchronized boolean isConnected() {
        return ready;
    }

    @Override
    public synchronized void connect(String address) {
        close();
        ip = address;
        if (!address.equals(prefs.getString("ip", ""))) {
            prefs.edit().putString("ip", address).remove("samsungToken").remove("samsungPin").apply();
        }
        state("connecting", address);
        open(generation, true);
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
        close();
        prefs.edit().remove("ip").remove("samsungToken").remove("samsungPin").apply();
        state("offline", "");
    }

    @Override
    public synchronized void close() {
        generation++;
        ready = false;
        if (socket != null) {
            socket.close(1000, null);
            socket = null;
        }
    }

    @Override
    public boolean key(String name) {
        String key = KEYS.get(name);
        return key != null && send("ms.remote.control", new String[]{"Cmd", "Click", "DataOfCmd", key,
                "Option", "false", "TypeOfRemote", "SendRemoteKey"});
    }

    @Override
    public boolean hold(String name, boolean down) {
        String key = KEYS.get(name);
        return key != null && send("ms.remote.control", new String[]{"Cmd", down ? "Press" : "Release",
                "DataOfCmd", key, "Option", "false", "TypeOfRemote", "SendRemoteKey"});
    }

    @Override
    public synchronized boolean app(String name) {
        String[] ids = APPS.get(name);
        if (!ready || ids == null) {
            return false;
        }
        final String address = ip;
        new Thread(() -> {
            for (String id : ids) {
                if (Http.call("POST", "http://" + address + ":8001/api/v2/applications/" + id).ok()) {
                    return;
                }
            }
            state("error", "app não encontrado");
        }, "samsung-app").start();
        return true;
    }

    @Override
    public boolean text(String text) {
        String encoded = Base64.encode(text.getBytes(StandardCharsets.UTF_8));
        return send("ms.remote.control", new String[]{"Cmd", encoded, "DataOfCmd", "base64",
                "TypeOfRemote", "SendInputString"});
    }

    private synchronized boolean send(String method, String[] params) {
        if (!ready || socket == null) {
            return false;
        }
        try {
            JSONObject p = new JSONObject();
            for (int i = 0; i < params.length; i += 2) {
                p.put(params[i], params[i + 1]);
            }
            return socket.send(new JSONObject().put("method", method).put("params", p).toString());
        } catch (JSONException e) {
            return false;
        }
    }

    private void open(final int gen, final boolean secure) {
        String token = prefs.getString("samsungToken", "");
        String url = (secure ? "wss://" + ip + ":8002" : "ws://" + ip + ":8001")
                + "/api/v2/channels/samsung.remote.control?name="
                + Base64.encode("Controle TV".getBytes(StandardCharsets.UTF_8)).replace("=", "%3D")
                + (secure && !token.isEmpty() ? "&token=" + token : "");
        socket = http.newWebSocket(new Request.Builder().url(url).build(), new WebSocketListener() {
            private boolean opened;

            @Override
            public void onOpen(WebSocket ws, Response response) {
                synchronized (SamsungTv.this) {
                    if (gen != generation) {
                        ws.close(1000, null);
                        return;
                    }
                    opened = true;
                    if (prefs.getString("samsungToken", "").isEmpty()) {
                        state("prompt", "");
                    }
                }
            }

            @Override
            public void onMessage(WebSocket ws, String text) {
                synchronized (SamsungTv.this) {
                    if (gen == generation) {
                        handle(text);
                    }
                }
            }

            @Override
            public void onClosing(WebSocket ws, int code, String reason) {
                ws.close(1000, null);
            }

            @Override
            public void onClosed(WebSocket ws, int code, String reason) {
                dropped(gen, reason);
            }

            @Override
            public void onFailure(WebSocket ws, Throwable t, Response response) {
                synchronized (SamsungTv.this) {
                    if (gen == generation && !opened && secure) {
                        open(gen, false); // modelos de 2016 só têm a porta 8001
                        return;
                    }
                }
                dropped(gen, t.getMessage());
            }
        });
    }

    private void handle(String text) {
        JSONObject message;
        try {
            message = new JSONObject(text);
        } catch (JSONException e) {
            return;
        }
        String event = message.optString("event");
        if ("ms.channel.connect".equals(event)) {
            JSONObject data = message.optJSONObject("data");
            String token = data == null ? "" : data.optString("token", "");
            if (!token.isEmpty()) {
                prefs.edit().putString("samsungToken", token).apply();
            }
            ready = true;
            state("connected", ip);
        } else if ("ms.channel.unauthorized".equals(event) || "ms.channel.timeOut".equals(event)) {
            prefs.edit().remove("samsungToken").apply();
            state("refused", event);
        }
    }

    private synchronized void dropped(int gen, String detail) {
        if (gen != generation) {
            return;
        }
        socket = null;
        ready = false;
        state("offline", detail == null ? "" : detail);
    }

    private void state(String state, String detail) {
        main.post(() -> listener.onState(state, detail));
    }
}
