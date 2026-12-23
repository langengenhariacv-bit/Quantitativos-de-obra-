package br.lang.controletv;

import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** TVs e aparelhos com Roku (AOC, Philco, TCL, Semp, Philips...): protocolo ECP, porta 8060. */
final class RokuTv implements TvDriver {

    private static final Map<String, String> KEYS = new HashMap<>();
    private static final Map<String, String> APPS = new HashMap<>();
    private static final Pattern POWER_MODE = Pattern.compile("<power-mode>([^<]*)<");
    private static final Pattern APP = Pattern.compile("<app id=\"([^\"]+)\"[^>]*>([^<]*)</app>");

    static {
        String[] pairs = {"UP", "Up", "DOWN", "Down", "LEFT", "Left", "RIGHT", "Right", "ENTER", "Select",
                "BACK", "Back", "HOME", "Home", "EXIT", "Home", "MENU", "Info", "INFO", "Info",
                "VOLUMEUP", "VolumeUp", "VOLUMEDOWN", "VolumeDown", "MUTE", "VolumeMute",
                "CHANNELUP", "ChannelUp", "CHANNELDOWN", "ChannelDown", "PLAY", "Play", "PAUSE", "Play"};
        for (int i = 0; i < pairs.length; i += 2) {
            KEYS.put(pairs[i], pairs[i + 1]);
        }
        for (int i = 0; i <= 9; i++) {
            KEYS.put(String.valueOf(i), "Lit_" + i);
        }
        APPS.put("netflix", "netflix");
        APPS.put("youtube", "youtube");
        APPS.put("prime", "prime video");
        APPS.put("disney", "disney");
        APPS.put("globoplay", "globoplay");
    }

    private final SharedPreferences prefs;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();

    private volatile boolean ready;
    private volatile int generation;
    private volatile String ip;

    RokuTv(SharedPreferences prefs, Listener listener) {
        this.prefs = prefs;
        this.listener = listener;
    }

    @Override
    public boolean isConnected() {
        return ready;
    }

    @Override
    public void connect(String address) {
        close();
        ip = address;
        prefs.edit().putString("ip", address).apply();
        state("connecting", address);
        final int gen = generation;
        io.execute(() -> {
            boolean found = Http.call("GET", base() + "query/device-info").body.contains("<device-info");
            if (gen == generation) {
                ready = found;
                state(found ? "connected" : "offline", found ? address : "");
            }
        });
    }

    @Override
    public void reconnectIfNeeded() {
        String saved = prefs.getString("ip", "");
        if (!ready && !saved.isEmpty()) {
            connect(saved);
        }
    }

    @Override
    public void forget() {
        close();
        prefs.edit().remove("ip").apply();
        state("offline", "");
    }

    @Override
    public void close() {
        generation++;
        ready = false;
    }

    @Override
    public boolean key(String name) {
        if (!ready) {
            return false;
        }
        if ("POWER".equals(name)) {
            io.execute(() -> {
                Matcher m = POWER_MODE.matcher(Http.call("GET", base() + "query/device-info").body);
                boolean on = !m.find() || "PowerOn".equals(m.group(1));
                press(on ? "PowerOff" : "PowerOn");
            });
            return true;
        }
        String key = KEYS.get(name);
        if (key == null) {
            return false;
        }
        io.execute(() -> press(key));
        return true;
    }

    @Override
    public boolean hold(String name, boolean down) {
        String key = KEYS.get(name);
        if (!ready || key == null) {
            return false;
        }
        io.execute(() -> press(down ? "keydown/" : "keyup/", key));
        return true;
    }

    @Override
    public boolean app(String name) {
        String wanted = APPS.get(name);
        if (!ready || wanted == null) {
            return false;
        }
        io.execute(() -> {
            // O número do app varia por país; procura pelo nome na lista da própria TV.
            Matcher m = APP.matcher(Http.call("GET", base() + "query/apps").body);
            while (m.find()) {
                if (m.group(2).toLowerCase(Locale.ROOT).contains(wanted)) {
                    Http.call("POST", base() + "launch/" + m.group(1));
                    return;
                }
            }
            state("error", "app não instalado");
        });
        return true;
    }

    @Override
    public boolean text(String text) {
        if (!ready) {
            return false;
        }
        io.execute(() -> text.codePoints().forEach(c -> {
            try {
                press("Lit_" + URLEncoder.encode(new String(Character.toChars(c)), "UTF-8").replace("+", "%20"));
            } catch (UnsupportedEncodingException ignored) {
                // UTF-8 sempre existe.
            }
        }));
        return true;
    }

    private void press(String key) {
        press("keypress/", key);
    }

    private void press(String how, String key) {
        int gen = generation;
        Http.Reply reply = Http.call("POST", base() + how + key);
        if (gen != generation || reply.ok()) {
            return;
        }
        if (reply.code == 401 || reply.code == 403) {
            state("limited", "");
        } else if (reply.code == 0) {
            ready = false;
            state("offline", "");
        }
    }

    private String base() {
        return "http://" + ip + ":8060/";
    }

    private void state(String state, String detail) {
        main.post(() -> listener.onState(state, detail));
    }
}
