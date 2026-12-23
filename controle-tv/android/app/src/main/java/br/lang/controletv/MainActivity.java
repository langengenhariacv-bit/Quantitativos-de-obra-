package br.lang.controletv;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Insets;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.widget.FrameLayout;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

/** Tela do controle (HTML em assets) ligada à TV pelo Wi-Fi e ao infravermelho e giroscópio do celular. */
public class MainActivity extends Activity {

    private WebView web;
    private volatile TvDriver tv;
    private volatile String brand;
    /** Último estado da conexão, para a tela que abriu depois de ele chegar. */
    private volatile String lastState = "[]";
    private IrBlaster ir;
    private AirMouse air;
    private TvFinder finder;
    private SharedPreferences prefs;
    /** Espera entre as tentativas de reconexão, em milissegundos. */
    private static final int[] RETRY_MS = {400, 1000, 2000, 4000, 8000, 15000};
    /** Fora da tela por mais que isso, a conexão costuma estar morta mesmo parecendo aberta. */
    private static final long STALE_MS = 4000;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Runnable retry = this::retryNow;
    private boolean foreground;
    private boolean asked;
    private long pausedAt;
    private int attempts;
    private boolean searched;
    private Vibrator vibrator;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setStatusBarColor(Color.parseColor("#111111"));
        getWindow().setNavigationBarColor(Color.parseColor("#111111"));

        prefs = getSharedPreferences("controle_tv", Context.MODE_PRIVATE);
        ir = new IrBlaster(this, prefs, readAsset("ir.json"));
        air = new AirMouse(this, turn -> web.evaluateJavascript("window.tvTurn && window.tvTurn(" + turn + ")", null));
        finder = new TvFinder(this);
        use(prefs.getString("brand", "lg"));
        vibrator = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);

        web = new WebView(this);
        web.setBackgroundColor(Color.parseColor("#111111"));
        WebSettings settings = web.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        web.setWebChromeClient(new WebChromeClient());
        web.addJavascriptInterface(new Bridge(), "TV");
        web.loadUrl("file:///android_asset/index.html");

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.parseColor("#111111"));
        root.addView(web);
        if (Build.VERSION.SDK_INT >= 35) {
            // A partir do Android 15 o app ocupa a tela inteira; afasta o conteúdo das barras.
            root.setOnApplyWindowInsetsListener((view, insets) -> {
                Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.ime());
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
                return WindowInsets.CONSUMED;
            });
        }
        setContentView(root);
    }

    @Override
    protected void onResume() {
        super.onResume();
        foreground = true;
        attempts = 0;
        searched = false;
        boolean stale = pausedAt != 0 && SystemClock.elapsedRealtime() - pausedAt > STALE_MS;
        if (stale && !asked && paired()) {
            Diary.add("voltou para a tela: reconectando");
            tv.connect(prefs.getString("ip", ""));
        } else {
            tv.reconnectIfNeeded();
        }
    }

    /** Já conectou nesta TV antes, então reconectar não faz a TV perguntar nada. */
    private boolean paired() {
        String ip = prefs.getString("ip", "");
        return !ip.isEmpty() && ip.equals(prefs.getString("pairedIp", ""))
                && (!"lg".equals(brand) || !prefs.getString("clientKey", "").isEmpty())
                && (!"google".equals(brand) || !prefs.getString("googlePin", "").isEmpty());
    }

    private void retryNow() {
        if (foreground && !asked && !tv.isConnected() && paired()) {
            tv.connect(prefs.getString("ip", ""));
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        foreground = false;
        pausedAt = SystemClock.elapsedRealtime();
        ui.removeCallbacks(retry);
        air.stop();
        web.evaluateJavascript("window.tvPaused && window.tvPaused()", null);
    }

    @Override
    protected void onDestroy() {
        air.stop();
        tv.close();
        web.destroy();
        super.onDestroy();
    }

    /** Troca o controle para o sistema da TV: lg, samsung, roku ou google. */
    private synchronized void use(String name) {
        if (tv != null && name.equals(brand)) {
            return;
        }
        if (tv != null) {
            tv.close();
        }
        brand = name;
        final TvDriver[] self = new TvDriver[1];
        TvDriver.Listener listener = (state, detail) -> {
            if (self[0] == tv) {
                onTvState(state, detail);
            }
        };
        switch (name) {
            case "samsung":
                self[0] = new SamsungTv(prefs, listener);
                break;
            case "roku":
                self[0] = new RokuTv(prefs, listener);
                break;
            case "google":
                self[0] = new GoogleTv(prefs, listener);
                break;
            default:
                self[0] = new LgTv(prefs, readAsset("pairing.json"), listener);
                break;
        }
        tv = self[0];
    }

    private void onTvState(String state, String detail) {
        boolean quiet = attempts > 1;
        if (!"sub".equals(state)) {
            Diary.add(brand + ": " + state + ("connecting".equals(state) || "connected".equals(state) ? "" : " " + detail));
        }
        switch (state) {
            case "connected":
                attempts = 0;
                asked = false;
                ui.removeCallbacks(retry);
                prefs.edit().putString("pairedIp", detail).apply();
                break;
            case "prompt":
            case "code":
                asked = true;
                break;
            case "offline":
                if (foreground && !asked && paired()) {
                    ui.removeCallbacks(retry);
                    ui.postDelayed(retry, RETRY_MS[Math.min(attempts, RETRY_MS.length - 1)]);
                    attempts++;
                    if (attempts == 4 && !searched && !"samsung".equals(brand)) {
                        searched = true;
                        finder.search(this::followTv);
                    }
                }
                break;
            default:
                break;
        }
        if (quiet && ("connecting".equals(state) || "offline".equals(state))) {
            return; // tentando de novo em segundo plano: não fica piscando na tela
        }
        if (!"sub".equals(state) && !"error".equals(state) && !"limited".equals(state) && !"repair".equals(state)) {
            lastState = new JSONArray().put(state).put(detail).toString();
        }
        web.evaluateJavascript("window.tvState && window.tvState("
                + JSONObject.quote(state) + "," + JSONObject.quote(detail) + ")", null);
    }

    /** O roteador pode ter trocado o endereço da TV; se só há uma do mesmo sistema, é ela. */
    private void followTv(List<TvFinder.Found> tvs) {
        runOnUiThread(() -> {
            String ip = null;
            int same = 0;
            for (TvFinder.Found found : tvs) {
                if (found.brand.equals(brand)) {
                    same++;
                    ip = found.ip;
                }
            }
            if (same == 1 && foreground && !asked && !tv.isConnected() && !ip.equals(prefs.getString("ip", ""))) {
                Diary.add("a TV mudou de endereço");
                prefs.edit().putString("pairedIp", ip).apply();
                tv.connect(ip);
            }
        });
    }

    private void onTvsFound(List<TvFinder.Found> tvs) {
        JSONArray list = new JSONArray();
        for (TvFinder.Found found : tvs) {
            try {
                list.put(new JSONObject().put("ip", found.ip).put("brand", found.brand).put("name", found.name));
            } catch (JSONException ignored) {
                // Só textos: não há como falhar.
            }
        }
        runOnUiThread(() -> web.evaluateJavascript("window.tvFound && window.tvFound(" + list + ")", null));
    }

    private void connectTo(String ip, String name) {
        use(name);
        prefs.edit().putString("brand", name).apply();
        tv.connect(ip);
    }

    private String readAsset(String name) {
        try (InputStream in = getAssets().open(name)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int n;
            while ((n = in.read(buffer)) > 0) {
                out.write(buffer, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Métodos chamados pelo JavaScript da tela (objeto window.TV). */
    private final class Bridge {
        @JavascriptInterface
        public boolean hasIr() {
            return ir.available();
        }

        @JavascriptInterface
        public boolean ir(String name) {
            return ir.send(name);
        }

        @JavascriptInterface
        public boolean connected() {
            return tv.isConnected();
        }

        @JavascriptInterface
        public void connect(String ip) {
            final String address = ip.trim();
            onUi("connecting", address);
            new Thread(() -> connectTo(address, TvFinder.brandOf(address, brand)), "tv-brand").start();
        }

        @JavascriptInterface
        public void connectTo(String ip, String name) {
            MainActivity.this.connectTo(ip.trim(), name);
        }

        /** Apertaram um botão sem conexão: tenta já, em vez de esperar a próxima tentativa. */
        @JavascriptInterface
        public void wake() {
            runOnUiThread(() -> {
                if (!tv.isConnected() && attempts > 0) {
                    attempts = 0;
                    ui.removeCallbacks(retry);
                    retryNow();
                }
            });
        }

        @JavascriptInterface
        public boolean hold(String name, boolean down) {
            return tv.hold(name, down);
        }

        /** Abre o compartilhamento do Android com o registro da conexão. */
        @JavascriptInterface
        public void shareDiagnostic(String screen) {
            String text = "Controle TV " + BuildConfig.VERSION_NAME + " | " + Build.MANUFACTURER + " " + Build.MODEL
                    + " | Android " + Build.VERSION.RELEASE + "\n" + screen + "\n" + Diary.text();
            Intent send = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text);
            startActivity(Intent.createChooser(send, "Enviar diagnóstico"));
        }

        @JavascriptInterface
        public String lastState() {
            return lastState;
        }

        @JavascriptInterface
        public String brand() {
            return brand;
        }

        @JavascriptInterface
        public void submitCode(String code) {
            TvDriver current = tv;
            if (current instanceof GoogleTv) {
                ((GoogleTv) current).submitCode(code);
            }
        }

        private void onUi(String state, String detail) {
            runOnUiThread(() -> onTvState(state, detail));
        }

        @JavascriptInterface
        public void findTv() {
            finder.search(MainActivity.this::onTvsFound);
        }

        @JavascriptInterface
        public void forget() {
            tv.forget();
            prefs.edit().remove("brand").remove("pairedIp").apply();
        }

        @JavascriptInterface
        public boolean request(String uri, String payload) {
            TvDriver current = tv;
            return current instanceof LgTv && ((LgTv) current).request(uri, payload);
        }

        @JavascriptInterface
        public boolean key(String name) {
            return tv.key(name);
        }

        @JavascriptInterface
        public boolean app(String name) {
            return tv.app(name);
        }

        @JavascriptInterface
        public boolean text(String text) {
            return tv.text(text);
        }

        @JavascriptInterface
        public String irBrands() {
            return ir.brands();
        }

        @JavascriptInterface
        public int irSet() {
            return ir.current();
        }

        @JavascriptInterface
        public boolean irChosen() {
            return ir.chosen();
        }

        @JavascriptInterface
        public void irUse(int set) {
            ir.use(set);
        }

        @JavascriptInterface
        public boolean irTry(int set, String name) {
            return ir.send(set, name);
        }

        @JavascriptInterface
        public boolean hasGyro() {
            return air.available();
        }

        /** Liga ou desliga a varinha; com ela ligada, a tela não apaga. */
        @JavascriptInterface
        public void gyro(boolean on) {
            runOnUiThread(() -> {
                if (on) {
                    air.start();
                    getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                } else {
                    air.stop();
                    getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                }
            });
        }

        @JavascriptInterface
        public boolean pointer(String raw) {
            TvDriver current = tv;
            return current instanceof LgTv && ((LgTv) current).pointerSend(raw);
        }

        @JavascriptInterface
        public boolean subscribe(String uri) {
            TvDriver current = tv;
            return current instanceof LgTv && ((LgTv) current).ask(uri, true);
        }

        @JavascriptInterface
        public boolean query(String uri) {
            TvDriver current = tv;
            return current instanceof LgTv && ((LgTv) current).ask(uri, false);
        }

        @JavascriptInterface
        public String getPref(String name) {
            return prefs.getString("ui_" + name, "");
        }

        @JavascriptInterface
        public void setPref(String name, String value) {
            prefs.edit().putString("ui_" + name, value).apply();
        }

        @JavascriptInterface
        public String savedIp() {
            return prefs.getString("ip", "");
        }

        @JavascriptInterface
        public void vibrate() {
            if (vibrator == null || !vibrator.hasVibrator()) {
                return;
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(VibrationEffect.createOneShot(12, VibrationEffect.DEFAULT_AMPLITUDE));
            } else {
                vibrator.vibrate(12);
            }
        }
    }
}
