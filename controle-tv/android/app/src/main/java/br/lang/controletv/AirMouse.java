package br.lang.controletv;

import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;

import java.util.Locale;

/**
 * Lê o giroscópio para a varinha. Soma o giro (radianos) e entrega à tela a cada 16 ms, junto com a
 * direção "para cima"; a tela transforma isso em movimento do ponteiro.
 */
final class AirMouse implements SensorEventListener {

    interface Callback {
        void onTurn(String args);
    }

    private static final long BATCH_NS = 16_000_000L;

    private final SensorManager manager;
    private final Sensor gyro;
    private final Sensor gravity;
    private final Callback callback;
    private final float[] turn = new float[3];
    private final float[] up = {0, 0, 9.8f};
    private long last;
    private long sent;
    private boolean running;

    AirMouse(Context context, Callback callback) {
        this.callback = callback;
        manager = (SensorManager) context.getSystemService(Context.SENSOR_SERVICE);
        gyro = manager == null ? null : manager.getDefaultSensor(Sensor.TYPE_GYROSCOPE);
        Sensor g = manager == null ? null : manager.getDefaultSensor(Sensor.TYPE_GRAVITY);
        gravity = g != null || manager == null ? g : manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
    }

    boolean available() {
        return gyro != null;
    }

    void start() {
        if (running || gyro == null) {
            return;
        }
        running = true;
        last = 0;
        sent = 0;
        turn[0] = turn[1] = turn[2] = 0;
        manager.registerListener(this, gyro, 8000);
        if (gravity != null) {
            manager.registerListener(this, gravity, SensorManager.SENSOR_DELAY_GAME);
        }
    }

    void stop() {
        if (running) {
            running = false;
            manager.unregisterListener(this);
        }
    }

    @Override
    public void onSensorChanged(SensorEvent event) {
        if (!running) {
            return;
        }
        if (event.sensor.getType() != Sensor.TYPE_GYROSCOPE) {
            for (int i = 0; i < 3; i++) {
                up[i] += (event.values[i] - up[i]) * 0.2f;
            }
            return;
        }
        if (last != 0) {
            float dt = Math.min((event.timestamp - last) * 1e-9f, 0.1f);
            for (int i = 0; i < 3; i++) {
                turn[i] += event.values[i] * dt;
            }
        } else {
            sent = event.timestamp;
        }
        last = event.timestamp;
        long elapsed = event.timestamp - sent;
        if (elapsed >= BATCH_NS) {
            sent = event.timestamp;
            callback.onTurn(String.format(Locale.US, "%.5f,%.5f,%.5f,%.2f,%.2f,%.2f,%.4f",
                    turn[0], turn[1], turn[2], up[0], up[1], up[2], elapsed * 1e-9));
            turn[0] = turn[1] = turn[2] = 0;
        }
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {
        // Não muda nada para a varinha.
    }
}
