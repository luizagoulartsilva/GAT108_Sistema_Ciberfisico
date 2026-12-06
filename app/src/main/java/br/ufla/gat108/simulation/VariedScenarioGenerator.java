package br.ufla.gat108.simulation;

import br.ufla.gat108.domain.Fix;
import br.ufla.gat108.domain.SensorReading;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Gerador de cenários ROTULADOS com parâmetros sorteados (Capacidade 10). Diferente do
 * {@link ScenarioGenerator} do laboratório (um caso fixo por botão), aqui cada semente sorteia amplitude do
 * impacto, duração da queda livre, cadência, postura final e tremor — inclusive casos difíceis que a regra
 * por limiar não separa: queda lenta/desmaio (impacto fraco, sem queda livre) e sentar com força (impacto
 * moderado e imobilidade, com pouca mudança de postura) e deitar-se de propósito (indistinguível de uma
 * queda lenta só pelo acelerômetro — deve gerar falso positivo nos dois motores). Continua sendo simulação, não queda real.
 */
public final class VariedScenarioGenerator {

    public enum Kind {
        QUEDA(true), QUEDA_LENTA(true), QUEDA_COM_TREMOR(true),
        TROPECO(false), PULO(false), SENTAR_FORTE(false), DEITAR_RAPIDO(false), PICO_ISOLADO(false), CAMINHADA(false);

        public final boolean fall;

        Kind(boolean fall) {
            this.fall = fall;
        }
    }

    public record Labeled(Kind kind, boolean fall, long impactAtMs, List<Fix> samples, long seed) { }

    private static final double G = 9.81;

    private VariedScenarioGenerator() { }

    /** Sorteia o tipo pela semente (≈ 35 % quedas) e gera o cenário. */
    public static Labeled generate(long seed, long startMs, long periodMs) {
        Random r = new Random(seed * 7919L + 17L);
        double u = r.nextDouble();
        Kind k;
        if (u < 0.17) k = Kind.QUEDA;
        else if (u < 0.27) k = Kind.QUEDA_LENTA;
        else if (u < 0.35) k = Kind.QUEDA_COM_TREMOR;
        else if (u < 0.48) k = Kind.TROPECO;
        else if (u < 0.57) k = Kind.PULO;
        else if (u < 0.69) k = Kind.SENTAR_FORTE;
        else if (u < 0.75) k = Kind.DEITAR_RAPIDO;
        else if (u < 0.84) k = Kind.PICO_ISOLADO;
        else k = Kind.CAMINHADA;
        return generate(k, seed, startMs, periodMs);
    }

    public static Labeled generate(Kind kind, long seed, long startMs, long periodMs) {
        B b = new B(startMs, periodMs, new Random(seed));
        Random r = b.rnd;
        double cad = 1.5 + r.nextDouble() * 0.7;          // passos/s
        double amp = 2.2 + r.nextDouble() * 2.0;          // m/s²
        b.walk(2.5 + r.nextDouble() * 1.5, cad, amp);
        long impact = -1;
        switch (kind) {
            case QUEDA -> {
                b.stumble(0.2 + r.nextDouble() * 0.2);
                b.freeFall(0.15 + r.nextDouble() * 0.30);
                impact = b.impact(22 + r.nextDouble() * 28);
                b.lie(20 + r.nextDouble() * 75, 0.05 + r.nextDouble() * 0.25, 6.0);
            }
            case QUEDA_LENTA -> {
                b.stumble(0.3 + r.nextDouble() * 0.3);
                impact = b.impact(16 + r.nextDouble() * 10);
                b.lie(15 + r.nextDouble() * 75, 0.05 + r.nextDouble() * 0.25, 6.0);
            }
            case QUEDA_COM_TREMOR -> {
                b.stumble(0.2 + r.nextDouble() * 0.2);
                b.freeFall(r.nextDouble() * 0.25);
                impact = b.impact(20 + r.nextDouble() * 22);
                b.lie(20 + r.nextDouble() * 70, 0.45 + r.nextDouble() * 0.5, 6.0);
            }
            case TROPECO -> {
                b.stumble(0.2 + r.nextDouble() * 0.2);
                b.impact(18 + r.nextDouble() * 22);
                b.walk(5.5, cad, amp);
            }
            case PULO -> {
                b.freeFall(0.20 + r.nextDouble() * 0.15);
                b.impact(24 + r.nextDouble() * 18);
                b.walk(5.5, cad, amp);
            }
            case SENTAR_FORTE -> {
                b.stumble(0.2);
                b.impact(15 + r.nextDouble() * 12);
                b.lie(r.nextDouble() * 45, 0.05 + r.nextDouble() * 0.35, 6.0);   // aparelho no bolso: postura muda pouco
            }
            case DEITAR_RAPIDO -> {
                // deitar-se de propósito na cama/banco: fisicamente parecido com queda lenta (caso-limite honesto)
                b.stumble(0.2);
                b.impact(14 + r.nextDouble() * 8);
                b.lie(60 + r.nextDouble() * 30, 0.05 + r.nextDouble() * 0.2, 6.0);
            }
            case PICO_ISOLADO -> {
                b.still(2.0);
                b.spike(30 + r.nextDouble() * 30);
                b.still(5.0);
            }
            case CAMINHADA -> b.walk(7.0, cad, amp * 1.15);
        }
        return new Labeled(kind, kind.fall, impact, b.out, seed);
    }

    private static final class B {
        final List<Fix> out = new ArrayList<>();
        final Random rnd;
        final long period;
        long t;
        int k;
        double lat = -21.2250, lon = -44.9780;
        double[] dir = norm(0.25, 0.35, 0.90);

        B(long start, long period, Random rnd) {
            this.t = start;
            this.period = period;
            this.rnd = rnd;
        }

        int n(double s) {
            return (int) Math.round(s * 1000.0 / period);
        }

        void walk(double s, double cad, double amp) {
            for (int i = 0, n = n(s); i < n; i++, k++) {
                double ts = k * period / 1000.0;
                double m = G + amp * Math.sin(2 * Math.PI * cad * ts) + 0.4 * amp * Math.sin(2 * Math.PI * 2 * cad * ts + 0.7)
                        + rnd.nextGaussian() * 0.2;
                lat += 1.3 * (period / 1000.0) / 111_320.0;
                emit(m, 1.2 + rnd.nextGaussian() * 0.05);
            }
        }

        void stumble(double s) {
            for (int i = 0, n = n(s); i < n; i++, k++) {
                double m = G + 5.5 * Math.sin(2 * Math.PI * 4.0 * i * period / 1000.0) + rnd.nextGaussian() * 0.4;
                emit(Math.max(4.5, Math.min(15.5, m)), 1.0);
            }
        }

        void freeFall(double s) {
            for (int i = 0, n = n(s); i < n; i++, k++) {
                emit(Math.abs(0.8 + rnd.nextGaussian() * 0.6), 0.5);
            }
        }

        long impact(double peak) {
            emit(peak * (0.6 + rnd.nextDouble() * 0.2), 0.2);
            long at = t;
            emit(peak, 0.0);
            emit(peak * (0.45 + rnd.nextDouble() * 0.2), 0.0);
            for (int i = 0, n = n(0.6); i < n; i++) {
                double env = Math.exp(-i * period / 160.0);
                emit(G + 8.0 * env * Math.sin(i * 1.1) + rnd.nextGaussian() * 0.1, 0.0);
            }
            return at;
        }

        /** Deitado/sentado: {@code tiltDeg} = mudança de orientação; {@code tremor} = desvio do |a|. */
        void lie(double tiltDeg, double tremor, double s) {
            double a = Math.toRadians(tiltDeg);
            // gira o vetor gravidade de "dir" em torno de um eixo perpendicular
            double[] axis = norm(dir[1], -dir[0], 0.3);
            dir = rotate(dir, axis, a);
            for (int i = 0, n = n(s); i < n; i++, k++) {
                emit(G + rnd.nextGaussian() * tremor, Math.abs(rnd.nextGaussian() * 0.05));
            }
        }

        void still(double s) {
            for (int i = 0, n = n(s); i < n; i++, k++) {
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
            SensorReading r = new SensorReading(t, ax, ay, az, Math.max(0, v), lat, lon, 0.15, 6.0, 0.10);
            out.add(new Fix(t, r));
            t += period;
        }

        static double[] norm(double x, double y, double z) {
            double n = Math.sqrt(x * x + y * y + z * z);
            return new double[]{x / n, y / n, z / n};
        }

        static double[] rotate(double[] v, double[] k, double a) {
            // fórmula de Rodrigues
            double c = Math.cos(a), s = Math.sin(a);
            double dot = k[0] * v[0] + k[1] * v[1] + k[2] * v[2];
            double[] cr = {k[1] * v[2] - k[2] * v[1], k[2] * v[0] - k[0] * v[2], k[0] * v[1] - k[1] * v[0]};
            double[] r = new double[3];
            for (int i = 0; i < 3; i++) {
                r[i] = v[i] * c + cr[i] * s + k[i] * dot * (1 - c);
            }
            return norm(r[0], r[1], r[2]);
        }
    }
}
