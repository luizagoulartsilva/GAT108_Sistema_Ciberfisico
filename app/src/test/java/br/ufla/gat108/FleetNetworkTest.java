package br.ufla.gat108;

import br.ufla.gat108.cooperation.FleetNode;
import org.json.JSONObject;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Capacidade 9 — frota: três nós HTTP REAIS (sockets) em portas locais. O nó B tem o relógio adiantado em 3 s
 * (deriva injetada, conhecida); a estimativa pelo método de quatro carimbos precisa recuperá-la, e a fusão do
 * mesmo acidente só acontece DEPOIS da correção. Um nó C, a 5 km, não é fundido.
 */
class FleetNetworkTest {

    @Test
    @DisplayName("Deriva medida entre nós e evento fundido antes/depois da correção")
    void driftAndFusionOverHttp() throws Exception {
        long skew = 3_000;
        FleetNode a = new FleetNode("A", 0, System::currentTimeMillis);
        FleetNode b = new FleetNode("B", 0, () -> System.currentTimeMillis() + skew);
        FleetNode c = new FleetNode("C", 0, System::currentTimeMillis);
        a.start();
        b.start();
        c.start();
        try {
            FleetNode.ClockSync ab = a.syncWith("127.0.0.1", b.port(), 8);
            FleetNode.ClockSync ac = a.syncWith("127.0.0.1", c.port(), 8);
            System.out.printf("Deriva A→B medida: %+d ms (injetada %+d), atraso %d ms; A→C: %+d ms%n",
                    ab.offsetMs(), skew, ab.delayMs(), ac.offsetMs());
            assertTrue(Math.abs(ab.offsetMs() - skew) <= 50, "deriva estimada longe da injetada");
            assertTrue(Math.abs(ac.offsetMs()) <= 50);

            long accident = System.currentTimeMillis();
            a.recordLocalAlert(accident, -21.22500, -44.97800, 38.0);                 // A vê a queda
            b.recordLocalAlert(accident + skew + 400, -21.22510, -44.97790, 31.0);  // B vê 0,4 s depois, a ~15 m, no SEU relógio
            JSONObject rb = a.sendAlert(ab, new FleetNode.Alert("A", accident, -21.22500, -44.97800, 38.0));
            System.out.println("Resposta de B: " + rb);
            assertFalse(rb.getBoolean("fundido_sem_correcao"), "sem corrigir a deriva, 3 s separariam o mesmo acidente");
            assertTrue(rb.getBoolean("fundido"), "com a deriva corrigida, é um evento só");

            c.recordLocalAlert(accident, -21.27000, -44.97800, 40.0);                 // ~5 km
            JSONObject rc = a.sendAlert(ac, new FleetNode.Alert("A", accident, -21.22500, -44.97800, 38.0));
            assertFalse(rc.getBoolean("fundido"));
            assertEquals(1, b.fusions().size());
            System.out.println("Fusão em B: " + b.fusions().get(0).describe());
        } finally {
            a.stop();
            b.stop();
            c.stop();
        }
    }
}
