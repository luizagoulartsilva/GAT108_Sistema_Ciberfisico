package br.ufla.gat108.safety;

/**
 * Janela de confirmação "você está bem?" aberta após uma queda confirmada.
 * Máquina de estados pura: o tempo é sempre injetado, o que a torna determinística e testável.
 * Não é thread-safe; o {@link FallMonitor} a usa sob seu próprio lock.
 */
public final class CheckInSession {

    public enum Phase { AWAITING, SAFE, HELP_REQUESTED, TIMED_OUT }

    private final long startedAtMs;
    private final long deadlineMs;
    private final long impactAtMs;
    private final double peakMs2;
    private final boolean simulated;
    private final String reason;
    private Phase phase = Phase.AWAITING;

    public CheckInSession(long nowMs, long timeoutMs, long impactAtMs, double peakMs2, boolean simulated, String reason) {
        if (timeoutMs <= 0) {
            throw new IllegalArgumentException("timeoutMs must be positive");
        }
        this.startedAtMs = nowMs;
        this.deadlineMs = nowMs + timeoutMs;
        this.impactAtMs = impactAtMs;
        this.peakMs2 = peakMs2;
        this.simulated = simulated;
        this.reason = reason;
    }

    /** Avança o relógio: se o prazo venceu sem resposta, passa a TIMED_OUT. */
    public Phase poll(long nowMs) {
        if (phase == Phase.AWAITING && nowMs >= deadlineMs) {
            phase = Phase.TIMED_OUT;
        }
        return phase;
    }

    /** "Estou bem". Retorna false se a resposta chegou tarde demais (o alerta já é inevitável). */
    public boolean userIsSafe(long nowMs) {
        if (poll(nowMs) != Phase.AWAITING) {
            return false;
        }
        phase = Phase.SAFE;
        return true;
    }

    /** "Preciso de ajuda": dispara o alerta imediatamente, sem esperar o prazo. */
    public boolean userNeedsHelp(long nowMs) {
        if (poll(nowMs) != Phase.AWAITING) {
            return false;
        }
        phase = Phase.HELP_REQUESTED;
        return true;
    }

    public long remainingMs(long nowMs) {
        return phase == Phase.AWAITING ? Math.max(0, deadlineMs - nowMs) : 0;
    }

    public Phase phase() { return phase; }
    public long startedAtMs() { return startedAtMs; }
    public long deadlineMs() { return deadlineMs; }
    public long impactAtMs() { return impactAtMs; }
    public double peakMs2() { return peakMs2; }
    public boolean simulated() { return simulated; }
    public String reason() { return reason; }
}
