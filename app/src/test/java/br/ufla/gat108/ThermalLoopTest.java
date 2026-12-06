package br.ufla.gat108;

import br.ufla.gat108.realtime.ThermalGovernor;
import br.ufla.gat108.realtime.ThermalGovernor.Level;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Malha térmica: lei de controle com histerese e efeito em malha fechada (planta simulada). */
class ThermalLoopTest {

    @Test
    @DisplayName("Histerese: sobe em 39/42 °C, desce em 40,5/37,5 °C, sem oscilar na fronteira")
    void hysteresis() {
        assertEquals(Level.NORMAL, ThermalGovernor.next(Level.NORMAL, 38.9));
        assertEquals(Level.MORNO, ThermalGovernor.next(Level.NORMAL, 39.0));
        assertEquals(Level.QUENTE, ThermalGovernor.next(Level.MORNO, 42.0));
        assertEquals(Level.QUENTE, ThermalGovernor.next(Level.QUENTE, 41.0));
        assertEquals(Level.MORNO, ThermalGovernor.next(Level.QUENTE, 40.4));
        assertEquals(Level.MORNO, ThermalGovernor.next(Level.MORNO, 38.0));
        assertEquals(Level.NORMAL, ThermalGovernor.next(Level.MORNO, 37.4));
        ThermalGovernor g = new ThermalGovernor();
        int changes = 0;
        Level last = g.level();
        for (int i = 0; i < 100; i++) {
            Level l = g.update(39.0 + (i % 2 == 0 ? 0.3 : -0.3), i);
            if (l != last) changes++;
            last = l;
        }
        assertEquals(1, changes, "ruído de ±0,3 °C na fronteira não pode fazer o período oscilar");
        assertTrue(!Level.QUENTE.modelAllowed && Level.QUENTE.t1PeriodMs > Level.NORMAL.t1PeriodMs);
    }

    @Test
    @DisplayName("Malha fechada limita a temperatura abaixo da malha aberta sob o mesmo aquecimento externo")
    void closedLoopLimitsTemperature() {
        ThermalGovernor.Plant open = new ThermalGovernor.Plant(33, 30, 120, 7.0);
        ThermalGovernor.Plant closed = new ThermalGovernor.Plant(33, 30, 120, 7.0);
        ThermalGovernor g = new ThermalGovernor();
        double maxOpen = 0, maxClosed = 0;
        for (int s = 0; s < 3600; s += 2) {
            double ext = s >= 600 && s < 2400 ? 6.0 : 0.0;          // sol/carregador entre 10 e 40 min
            open.step(2, 20, true, ext);
            Level l = g.update(closed.temp, s * 1000L);
            closed.step(2, l.t1PeriodMs, l.modelAllowed, ext);
            maxOpen = Math.max(maxOpen, open.temp);
            maxClosed = Math.max(maxClosed, closed.temp);
        }
        System.out.printf("Malha térmica (simulação): pico aberta %.1f °C, fechada %.1f °C%n", maxOpen, maxClosed);
        assertTrue(maxClosed < maxOpen - 1.0);
    }
}
