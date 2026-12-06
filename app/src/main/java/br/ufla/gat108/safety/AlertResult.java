package br.ufla.gat108.safety;

/** Resultado do despacho do alerta. */
public record AlertResult(int sent, int failed, String detail) {
    public static AlertResult none(String detail) {
        return new AlertResult(0, 0, detail);
    }
}
