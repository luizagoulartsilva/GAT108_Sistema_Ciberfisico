package br.ufla.gat108.safety;

/** Foto imutável do estado do monitor, lida pela interface sem bloquear o laço do agente. */
public record MonitorSnapshot(
        MonitorState state, String headline, String detail,
        double magnitudeNow, double peakLast5s, double speedMs,
        double residualBefore, double residualAfter, int grossErrors,
        String engineName, int bufferSize, int bufferCapacity,
        long remainingMs, long timeoutMs, boolean simulated,
        LocationEvidence lastLocation, String learning, String lastAlert) {

    public static MonitorSnapshot stopped(int capacity) {
        return new MonitorSnapshot(MonitorState.STOPPED, "Monitoramento parado",
                "Toque em \"Iniciar monitoramento\" para começar a observar o acelerômetro e o GPS.",
                0, 0, 0, 0, 0, 0, "—", 0, capacity, 0, 0, false, null, "Rotina: sem dados", "Nenhum alerta enviado");
    }
}
