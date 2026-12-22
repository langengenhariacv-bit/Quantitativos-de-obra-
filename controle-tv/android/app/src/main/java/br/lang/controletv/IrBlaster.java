package br.lang.controletv;

import android.content.Context;
import android.content.SharedPreferences;
import android.hardware.ConsumerIrManager;

import org.json.JSONException;
import org.json.JSONObject;

/** Envia os códigos infravermelhos da marca escolhida (assets/ir.json) pelo emissor do celular. */
final class IrBlaster {

    private final ConsumerIrManager ir;
    private final SharedPreferences prefs;
    private final String table;
    private JSONObject data;
    private boolean toggle;

    IrBlaster(Context context, SharedPreferences prefs, String table) {
        this.ir = (ConsumerIrManager) context.getSystemService(Context.CONSUMER_IR_SERVICE);
        this.prefs = prefs;
        this.table = table;
    }

    boolean available() {
        return ir != null && ir.hasIrEmitter();
    }

    /** Marcas e a ordem de teste, para a tela montar a lista. */
    synchronized String brands() {
        try {
            return new JSONObject().put("marcas", data().getJSONObject("marcas"))
                    .put("todos", data().getJSONArray("todos")).toString();
        } catch (JSONException e) {
            return "{}";
        }
    }

    /** Conjunto de códigos em uso; sem escolha, o da LG. */
    synchronized int current() {
        int saved = prefs.getInt("irSet", -1);
        return saved >= 0 ? saved : firstOf("LG");
    }

    boolean chosen() {
        return prefs.getInt("irSet", -1) >= 0;
    }

    void use(int set) {
        prefs.edit().putInt("irSet", set).apply();
    }

    synchronized int firstOf(String brand) {
        try {
            return data().getJSONObject("marcas").getJSONArray(brand).getInt(0);
        } catch (JSONException e) {
            return 0;
        }
    }

    boolean send(String name) {
        return send(current(), name);
    }

    synchronized boolean send(int set, String name) {
        if (!available()) {
            return false;
        }
        try {
            String code = data().getJSONArray("conjuntos").getJSONObject(set).optString(name, "");
            if (code.isEmpty()) {
                return false;
            }
            toggle = !toggle;
            IrCodec.Signal signal = IrCodec.encode(code, toggle);
            ir.transmit(signal.hz, signal.pattern);
            return true;
        } catch (JSONException | RuntimeException e) {
            return false;
        }
    }

    private JSONObject data() throws JSONException {
        if (data == null) {
            data = new JSONObject(table);
        }
        return data;
    }
}
