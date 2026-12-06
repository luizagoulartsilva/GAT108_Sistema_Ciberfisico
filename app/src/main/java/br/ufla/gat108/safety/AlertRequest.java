package br.ufla.gat108.safety;

/** Pedido de alerta aos contatos. {@code location} pode ser nula (sem GNSS). */
public record AlertRequest(Cause cause, long impactAtMillis, double peakMs2, LocationEvidence location,
                           long createdAtMillis, boolean simulated) {
    public enum Cause { TIMEOUT, MANUAL_HELP }
}
