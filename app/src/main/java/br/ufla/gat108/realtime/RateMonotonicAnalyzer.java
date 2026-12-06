package br.ufla.gat108.realtime;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Análise de escalonabilidade por prioridade fixa Rate Monotonic (Capacidade 6), uniprocessador, sem bloqueio:
 * R_i = C_i + Σ_{j de maior prioridade} ⌈R_i / T_j⌉ · C_j, iterado até o ponto fixo.
 * Suposição conservadora: todas as tarefas disputam um único processador.
 */
public final class RateMonotonicAnalyzer {

    public record TaskSpec(String name, double periodMs, double deadlineMs, double executionMs) {}

    public record TaskResult(TaskSpec spec, int priority, double responseMs, boolean meetsDeadline) {}

    public record Analysis(List<TaskResult> results, double utilization, double liuLaylandBound, boolean schedulable) {}

    private RateMonotonicAnalyzer() { }

    public static Analysis analyze(List<TaskSpec> specs) {
        List<TaskSpec> sorted = new ArrayList<>(specs);
        sorted.sort(Comparator.comparingDouble(TaskSpec::periodMs));
        int n = sorted.size();
        double u = 0;
        for (TaskSpec s : sorted) {
            u += s.executionMs() / s.periodMs();
        }
        double bound = n == 0 ? 1.0 : n * (Math.pow(2.0, 1.0 / n) - 1.0);

        List<TaskResult> results = new ArrayList<>();
        boolean all = true;
        for (int i = 0; i < n; i++) {
            TaskSpec si = sorted.get(i);
            double r = si.executionMs();
            for (int iter = 0; iter < 200; iter++) {
                double next = si.executionMs();
                for (int j = 0; j < i; j++) {
                    TaskSpec sj = sorted.get(j);
                    next += Math.ceil(r / sj.periodMs()) * sj.executionMs();
                }
                if (Math.abs(next - r) < 1e-9 || next > si.deadlineMs() * 10) {
                    r = next;
                    break;
                }
                r = next;
            }
            boolean ok = r <= si.deadlineMs();
            all &= ok;
            results.add(new TaskResult(si, i + 1, r, ok));
        }
        return new Analysis(results, u, bound, all);
    }
}
