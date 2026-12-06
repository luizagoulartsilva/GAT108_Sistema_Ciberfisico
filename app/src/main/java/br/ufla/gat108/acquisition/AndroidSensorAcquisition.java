package br.ufla.gat108.acquisition;

import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.location.Location;
import br.ufla.gat108.contracts.AcquisitionContract;
import br.ufla.gat108.domain.Fix;
import br.ufla.gat108.domain.SensorReading;

import java.util.concurrent.atomic.AtomicReference;

/**
 * Implementação real do contrato de aquisição para Android.
 * Captura dados do acelerômetro e localização em tempo real.
 *
 * <p>Duas correções em relação à primeira versão (ver D-14):</p>
 * <ul>
 *   <li>os valores do {@link SensorEvent} são COPIADOS no callback: o Android reaproveita o objeto do evento,
 *       então guardar a referência faz o laço periódico ler valores que mudam sob seus pés;</li>
 *   <li><b>retenção de pico entre leituras</b>: o sensor entrega eventos a centenas de Hz, mas o laço lê a 50 Hz.
 *       Um impacto dura ~20–60 ms; ler só "o último evento" pode pular o pico (aliasing). Entre duas leituras,
 *       guarda-se o evento de maior |a| e é ele que {@link #acquire()} entrega.</li>
 * </ul>
 */
public class AndroidSensorAcquisition implements AcquisitionContract, SensorEventListener {

    /** Acurácia de velocidade assumida quando o GNSS não informa (conservadora: peso pequeno no WLS). */
    static final double DEFAULT_SPEED_ACCURACY = 1.0;

    private final Object lock = new Object();
    private boolean hasLast;
    private float lx, ly, lz;
    private int lAccuracy;
    private boolean hasPending;
    private float px, py, pz;
    private int pAccuracy;
    private double pMag2;

    private final AtomicReference<Location> lastLocation = new AtomicReference<>();

    /** Uma posição mais nova só substitui a atual se não for muito pior (ver {@link #isBetter}). */
    public void updateLocation(Location location) {
        if (location == null) {
            return;
        }
        lastLocation.getAndUpdate(cur -> isBetter(location, cur) ? location : cur);
    }

    /** Idade máxima de uma posição boa antes de aceitarmos qualquer posição mais nova, mesmo menos precisa. */
    static final long STALE_FIX_MS = 30_000L;

    /**
     * Critério clássico do Android: aceita a nova posição se não há posição, se a atual está velha (> 30 s),
     * ou se a nova é tão ou mais precisa. Evita que um fix de rede de ~1 km substitua um fix de GPS de 5 m.
     */
    static boolean isBetter(Location candidate, Location current) {
        if (current == null) {
            return true;
        }
        long ageDeltaMs = (candidate.getElapsedRealtimeNanos() - current.getElapsedRealtimeNanos()) / 1_000_000L;
        if (ageDeltaMs > STALE_FIX_MS) {
            return true;
        }
        if (ageDeltaMs < -STALE_FIX_MS) {
            return false;
        }
        float ca = candidate.hasAccuracy() ? candidate.getAccuracy() : Float.MAX_VALUE;
        float cu = current.hasAccuracy() ? current.getAccuracy() : Float.MAX_VALUE;
        if (ca <= cu) {
            return true;
        }
        // um pouco menos precisa, mas mais nova e do mesmo provedor: aceita (acompanha o movimento)
        return ageDeltaMs > 0 && ca <= cu * 1.5f && String.valueOf(candidate.getProvider()).equals(String.valueOf(current.getProvider()));
    }

    @Override
    public void onSensorChanged(SensorEvent event) {
        if (event.sensor.getType() != Sensor.TYPE_ACCELEROMETER) {
            return;
        }
        float x = event.values[0], y = event.values[1], z = event.values[2];
        double mag2 = (double) x * x + (double) y * y + (double) z * z;
        synchronized (lock) {
            hasLast = true;
            lx = x;
            ly = y;
            lz = z;
            lAccuracy = event.accuracy;
            if (!hasPending || mag2 >= pMag2) {
                hasPending = true;
                px = x;
                py = y;
                pz = z;
                pAccuracy = event.accuracy;
                pMag2 = mag2;
            }
        }
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {
        // Reservado para Capacidade 2 (Incerteza dinâmica)
    }

    @Override
    public Fix acquire() {
        Location loc = lastLocation.get();
        long now = System.currentTimeMillis();

        double ax = 0, ay = 0, az = 0, a_acc = 1.0;
        synchronized (lock) {
            if (hasPending) {
                ax = px;
                ay = py;
                az = pz;
                a_acc = mapSensorAccuracy(pAccuracy);
                hasPending = false;
            } else if (hasLast) {
                ax = lx;
                ay = ly;
                az = lz;
                a_acc = mapSensorAccuracy(lAccuracy);
            }
        }

        double v = 0, lat = 0, lon = 0, p_acc = 100, v_acc = 10;
        if (loc != null) {
            v = loc.getSpeed();
            lat = loc.getLatitude();
            lon = loc.getLongitude();
            p_acc = loc.getAccuracy(); // Incerteza da posição
            // getSpeedAccuracyMetersPerSecond() devolve 0 quando o GNSS NÃO informa: 0 seria "certeza absoluta"
            // e daria peso infinito ao GNSS no WLS. Sem acurácia informada, usa-se um valor conservador.
            v_acc = loc.hasSpeedAccuracy() ? loc.getSpeedAccuracyMetersPerSecond() : DEFAULT_SPEED_ACCURACY;
            if (!(v_acc > 0)) {
                v_acc = DEFAULT_SPEED_ACCURACY;
            }
        }

        SensorReading reading = new SensorReading(
            now, ax, ay, az, v, lat, lon, a_acc, p_acc, v_acc
        );

        return new Fix(now, reading);
    }

    private double mapSensorAccuracy(int accuracy) {
        // Mapeamento simples: quanto maior a precisão, menor o desvio padrão (m/s^2)
        return switch (accuracy) {
            case 3 -> 0.05; // High
            case 2 -> 0.15; // Medium
            case 1 -> 0.5;  // Low
            default -> 1.0; // Unreliable
        };
    }
}
