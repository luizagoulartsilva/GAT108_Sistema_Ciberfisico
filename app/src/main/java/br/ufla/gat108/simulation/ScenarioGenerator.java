package br.ufla.gat108.simulation;

import br.ufla.gat108.domain.Fix;
import br.ufla.gat108.domain.SensorReading;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Gera sinais sintéticos de acelerômetro (50 Hz) para ensaiar o fluxo de queda de forma determinística
 * (semente fixa — Capacidade 5). Os cenários são aproximações físicas, NÃO dados reais: servem para
 * exercitar o caminho completo dado → motor → confirmação → alerta, e devem ser rotulados como simulação.
 * O gerador devolve instantes relativos a {@code startMs}; quem reproduz decide o relógio.
 */
public final class ScenarioGenerator {
    public static final int RATE_HZ = 50;
    public static final long PERIOD_MS = 1000L / RATE_HZ;
    private static final double G = 9.81;

    private ScenarioGenerator() { }

    public static List<Fix> generate(ScenarioKind kind, long startMs, double lat, double lon, long seed) {
        Builder b = new Builder(startMs, lat, lon, seed);
        switch (kind) {
            case FALL -> {
                b.walk(3.0);
                b.stumble(0.30);
                b.freeFall(0.30);
                b.impact(41.0);
                b.lyingStill(7.0);
            }
            case STUMBLE -> {
                b.walk(3.0);
                b.stumble(0.30);
                b.impact(31.0);
                b.walk(7.0);
            }
            case SPIKE -> {
                b.still(3.0);
                b.spike(45.0);
                b.still(5.0);
            }
            case WALK -> b.walk(12.0);
        }
        return b.samples;
    }

    /** Duração nominal do cenário, em segundos (para a barra de progresso). */
    public static double durationSeconds(ScenarioKind kind) {
        return switch (kind) {
            case FALL -> 3.0 + 0.30 + 0.30 + 0.6 + 7.0;
            case STUMBLE -> 3.0 + 0.30 + 0.6 + 7.0;
            case SPIKE -> 8.0 + PERIOD_MS / 1000.0;
            case WALK -> 12.0;
        };
    }

    private static final class Builder {
        final List<Fix> samples = new ArrayList<>();
        final Random rnd;
        final double lon;
        long t;
        double lat;
        double speed;
        double[] dir = norm(0.25, 0.35, 0.90);   // aparelho no bolso
        int k;

        Builder(long startMs, double lat, double lon, long seed) {
            this.t = startMs;
            this.lat = lat;
            this.lon = lon;
            this.rnd = new Random(seed);
        }

        void walk(double seconds) {
            speed = 1.3;
            int n = (int) Math.round(seconds * RATE_HZ);
            for (int i = 0; i < n; i++, k++) {
                double ts = k * PERIOD_MS / 1000.0;
                double mag = G + 3.2 * Math.sin(2 * Math.PI * 1.8 * ts) + 1.3 * Math.sin(2 * Math.PI * 3.6 * ts + 0.7)
                        + rnd.nextGaussian() * 0.15;
                lat += 1.3 * (PERIOD_MS / 1000.0) / 111_320.0;
                emit(mag, 1.3);
            }
        }

        void stumble(double seconds) {
            int n = (int) Math.round(seconds * RATE_HZ);
            for (int i = 0; i < n; i++, k++) {
                double mag = G + 5.5 * Math.sin(2 * Math.PI * 4.0 * i * PERIOD_MS / 1000.0) + rnd.nextGaussian() * 0.4;
                emit(Math.max(4.5, Math.min(16.0, mag)), 1.0);
            }
        }

        void freeFall(double seconds) {
            int n = (int) Math.round(seconds * RATE_HZ);
            for (int i = 0; i < n; i++, k++) {
                emit(Math.abs(0.8 + rnd.nextGaussian() * 0.5), 0.5);
            }
        }

        /** Impacto de ~3 amostras (60 ms) seguido de oscilação amortecida de ~0,6 s. */
        void impact(double peak) {
            emit(peak * 0.72, 0.2);
            emit(peak, 0.0);
            emit(peak * 0.55, 0.0);
            int decay = (int) Math.round(0.6 * RATE_HZ);
            for (int i = 0; i < decay; i++) {
                double env = Math.exp(-i / 8.0);
                emit(G + 9.0 * env * Math.sin(i * 1.1) + rnd.nextGaussian() * 0.1, 0.0);
            }
            speed = 0.0;
        }

        void lyingStill(double seconds) {
            dir = norm(0.88, 0.10, 0.46);      // aparelho deitado, orientação mudou
            still(seconds);
        }

        void still(double seconds) {
            speed = 0.0;
            int n = (int) Math.round(seconds * RATE_HZ);
            for (int i = 0; i < n; i++, k++) {
                emit(G + rnd.nextGaussian() * 0.06, 0.0);
            }
        }

        void spike(double peak) {
            emit(peak, 0.0);
        }

        void emit(double mag, double v) {
            double ax = mag * dir[0] + rnd.nextGaussian() * 0.03;
            double ay = mag * dir[1] + rnd.nextGaussian() * 0.03;
            double az = mag * dir[2] + rnd.nextGaussian() * 0.03;
            // acurácias típicas informadas por GNSS/IMU de celular (valores do sensor, não arbitrados pelo motor)
            SensorReading r = new SensorReading(t, ax, ay, az, v, lat, lon, 0.15, 6.0, 0.10);
            samples.add(new Fix(t, r));
            t += PERIOD_MS;
        }

        static double[] norm(double x, double y, double z) {
            double n = Math.sqrt(x * x + y * y + z * z);
            return new double[]{x / n, y / n, z / n};
        }
    }
}
