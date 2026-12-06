package br.ufla.gat108.simulation;

import br.ufla.gat108.agent.AgentLoop;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;

/**
 * Speedup MEDIDO (Capacidade 10). Carga: reprocessar o ensaio cego (N cenários × decisões a cada 100 ms pelo
 * agente "modelo + piso determinístico"). Fase serial: gerar o registro a partir de UMA cadeia de semente
 * (inerentemente sequencial) e consolidar as métricas. Fase paralela: reproduzir cada cenário, independente.
 * Cada configuração de threads roda {@code reps} vezes (após 1 aquecimento); a fração paralelizável P é
 * estimada por mínimos quadrados sobre a Lei de Amdahl e conferida pela métrica de Karp–Flatt.
 */
public final class SpeedupBenchmark {

    public record Point(int threads, double[] wallMs) {
        public double mean() {
            double s = 0;
            for (double v : wallMs) s += v;
            return s / wallMs.length;
        }

        public double std() {
            double m = mean(), s = 0;
            for (double v : wallMs) s += (v - m) * (v - m);
            return Math.sqrt(s / Math.max(1, wallMs.length - 1));
        }
    }

    public record Result(List<Point> points, double parallelFraction, double[] karpFlatt, int cores, int scenarios) {
        public double speedup(int i) {
            return points.get(0).mean() / points.get(i).mean();
        }

        /** Desvio do speedup por propagação (razão de médias). */
        public double speedupStd(int i) {
            Point b = points.get(0), p = points.get(i);
            double s = speedup(i);
            return s * Math.sqrt(Math.pow(b.std() / b.mean(), 2) + Math.pow(p.std() / p.mean(), 2));
        }

        public String table() {
            StringBuilder sb = new StringBuilder();
            sb.append(String.format(Locale.US, "Núcleos disponíveis: %d · cenários: %d · P estimado = %.3f\n", cores, scenarios, parallelFraction));
            sb.append("| threads | tempo médio (ms) | desvio (ms) | speedup | ± | Amdahl(P) | Karp-Flatt e |\n");
            sb.append("|---|---|---|---|---|---|---|\n");
            for (int i = 0; i < points.size(); i++) {
                Point p = points.get(i);
                double am = 1 / ((1 - parallelFraction) + parallelFraction / p.threads());
                sb.append(String.format(Locale.US, "| %d | %.1f | %.1f | %.2f | %.2f | %.2f | %s |\n",
                        p.threads(), p.mean(), p.std(), speedup(i), speedupStd(i), am,
                        p.threads() == 1 ? "—" : String.format(Locale.US, "%.3f", karpFlatt[i])));
            }
            return sb.toString();
        }
    }

    private SpeedupBenchmark() { }

    /** Uma execução completa: geração serial + reprodução paralela + consolidação serial. */
    public static double runOnce(int threads, int scenarios, Supplier<AgentLoop> factory) {
        long t0 = System.nanoTime();
        List<VariedScenarioGenerator.Labeled> data = BlindTrial.heldOut(scenarios);     // serial
        BlindTrial.Metrics m = BlindTrial.evaluate("bench", data, factory, threads);     // paralelo
        if (m.n() != scenarios) {
            throw new IllegalStateException("contagem inconsistente");
        }
        return (System.nanoTime() - t0) / 1e6;
    }

    public static Result measure(int[] threadCounts, int reps, int scenarios, File modelFile) {
        Supplier<AgentLoop> factory = BlindTrial.engines(modelFile).get("Modelo + piso determinístico (app)");
        runOnce(threadCounts[threadCounts.length - 1], scenarios, factory);       // aquecimento do JIT
        List<Point> pts = new ArrayList<>();
        for (int th : threadCounts) {
            double[] w = new double[reps];
            for (int r = 0; r < reps; r++) {
                w[r] = runOnce(th, scenarios, factory);
            }
            pts.add(new Point(th, w));
        }
        double base = pts.get(0).mean();
        // ajuste de P: minimiza Σ (S_med − S_amdahl(P))² por busca em grade fina
        double bestP = 0, bestErr = Double.MAX_VALUE;
        for (double p = 0; p <= 1.0000001; p += 0.0005) {
            double err = 0;
            for (Point pt : pts) {
                double s = base / pt.mean();
                double a = 1 / ((1 - p) + p / pt.threads());
                err += (s - a) * (s - a);
            }
            if (err < bestErr) {
                bestErr = err;
                bestP = p;
            }
        }
        double[] kf = new double[pts.size()];
        for (int i = 0; i < pts.size(); i++) {
            int n = pts.get(i).threads();
            double s = base / pts.get(i).mean();
            kf[i] = n == 1 ? Double.NaN : (1 / s - 1.0 / n) / (1 - 1.0 / n);
        }
        return new Result(pts, Math.min(1, bestP), kf, Runtime.getRuntime().availableProcessors(), scenarios);
    }
}
