package br.ufla.gat108.simulation;

public enum ScenarioKind {
    FALL("Queda real (queda livre + impacto + imobilidade)", true),
    STUMBLE("Tropeço (impacto, mas continua andando)", false),
    SPIKE("Pico isolado do sensor (erro grosseiro)", false),
    WALK("Caminhada normal", false);

    private final String label;
    private final boolean expectsAlertFlow;

    ScenarioKind(String label, boolean expectsAlertFlow) {
        this.label = label;
        this.expectsAlertFlow = expectsAlertFlow;
    }

    public String label() { return label; }
    /** Resultado esperado: abrir a confirmação "você está bem?". */
    public boolean expectsCheckIn() { return expectsAlertFlow; }
}
