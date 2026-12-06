package br.ufla.gat108.realtime;

import java.util.Arrays;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Instrumentação de tempo de execução (Capacidade 6): média, desvio, p95, p99, máximo e jitter por tarefa.
 * Memória constante: cada tarefa guarda um anel de {@value #RING} amostras e acumuladores de Welford.
 */
public final class Profiler {
    private static final int RING = 1024;
    private static final double NS_TO_MS = 1e-6;

    public record TaskStats(String name, long count, double meanMs, double stdMs, double p95Ms, double p99Ms,
                            double maxMs, double jitterMeanMs, double jitterMaxMs) {
        public boolean hasData() {
            return count > 0;
        }
    }

    private static final class Task {
        final double[] ring = new double[RING];
        int idx, filled;
        long count;
        double mean, m2, max;
        long lastReleaseNs;
        long jitterN;
        double jitterSum, jitterMax;
    }

    private final ConcurrentHashMap<String, Task> tasks = new ConcurrentHashMap<>();

    private Task task(String name) {
        return tasks.computeIfAbsent(name, k -> new Task());
    }

    /** Registra uma execução do corpo da tarefa, em nanossegundos (Ci). */
    public void recordExecution(String name, long nanos) {
        double ms = nanos * NS_TO_MS;
        Task t = task(name);
        synchronized (t) {
            t.ring[t.idx] = ms;
            t.idx = (t.idx + 1) % RING;
            t.filled = Math.min(t.filled + 1, RING);
            t.count++;
            double d = ms - t.mean;
            t.mean += d / t.count;
            t.m2 += d * (ms - t.mean);
            t.max = Math.max(t.max, ms);
        }
    }

    /** Registra o instante de liberação (início) de um ciclo periódico; o jitter é |Δ − período|. */
    public void recordRelease(String name, long releaseNanos, long periodNanos) {
        Task t = task(name);
        synchronized (t) {
            if (t.lastReleaseNs != 0) {
                double j = Math.abs((releaseNanos - t.lastReleaseNs) - periodNanos) * NS_TO_MS;
                t.jitterN++;
                t.jitterSum += j;
                t.jitterMax = Math.max(t.jitterMax, j);
            }
            t.lastReleaseNs = releaseNanos;
        }
    }

    public TaskStats stats(String name) {
        Task t = tasks.get(name);
        if (t == null) {
            return new TaskStats(name, 0, 0, 0, 0, 0, 0, 0, 0);
        }
        double[] copy;
        long count;
        double mean, m2, max, jMean, jMax;
        synchronized (t) {
            copy = Arrays.copyOf(t.ring, t.filled);
            count = t.count;
            mean = t.mean;
            m2 = t.m2;
            max = t.max;
            jMean = t.jitterN > 0 ? t.jitterSum / t.jitterN : 0;
            jMax = t.jitterMax;
        }
        Arrays.sort(copy);
        double std = count > 1 ? Math.sqrt(m2 / (count - 1)) : 0;
        return new TaskStats(name, count, mean, std, percentile(copy, 0.95), percentile(copy, 0.99), max, jMean, jMax);
    }

    public void reset() {
        tasks.clear();
    }

    static double percentile(double[] sorted, double p) {
        if (sorted.length == 0) {
            return 0;
        }
        int rank = (int) Math.ceil(p * sorted.length);
        return sorted[Math.min(sorted.length, Math.max(1, rank)) - 1];
    }
}
