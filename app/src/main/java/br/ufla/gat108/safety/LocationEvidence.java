package br.ufla.gat108.safety;

/** Última posição GNSS válida observada, com a acurácia que o sensor informou. */
public record LocationEvidence(double latitude, double longitude, double accuracyMeters, long timestampMillis) {
    /** O domínio usa (0,0) como "sem fix": coordenada nula não é posição. */
    public static boolean isValid(double latitude, double longitude) {
        return !(latitude == 0.0 && longitude == 0.0);
    }
}
