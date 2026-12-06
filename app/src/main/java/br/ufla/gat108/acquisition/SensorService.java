package br.ufla.gat108.acquisition;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;
import android.os.Build;
import android.hardware.Sensor;
import android.hardware.SensorManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.Process;
import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import br.ufla.gat108.domain.Fix;
import br.ufla.gat108.domain.Track;
import br.ufla.gat108.platform.AndroidMonitorCallbacks;
import br.ufla.gat108.cooperation.FleetNode;
import br.ufla.gat108.platform.AppSettings;
import br.ufla.gat108.realtime.Profiler;
import br.ufla.gat108.realtime.ThermalGovernor;
import br.ufla.gat108.safety.MonitorSnapshot;
import br.ufla.gat108.safety.SafetyRuntime;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;

/**
 * Serviço em primeiro plano (Capacidades 4 e 8). Hospeda duas tarefas periódicas, cada uma em sua thread,
 * com prioridade monotônica em taxa (Rate Monotonic, D-03):
 * <ul>
 *   <li>T1 — aquisição, T = 20 ms, thread de prioridade mais alta;</li>
 *   <li>T3 — agente (reconciliação + decisão + confirmação), T = 100 ms, prioridade padrão.</li>
 * </ul>
 * A UI (T5) roda na thread principal. Todos os Ci são MEDIDOS pelo {@link Profiler}.
 */
public class SensorService extends Service {

    private static final String CHANNEL_ID = "SensorServiceChannel";
    private static final int NOTIFICATION_ID = 101;
    private static final long T3_PERIOD_MS = 100L;
    private static final long THERMAL_PERIOD_MS = 2_000L;

    /** Período atual de T1: 20 ms nominal, reconfigurado pela malha térmica (40/50 ms ao aquecer). */
    private static volatile long t1PeriodMs = 20L;
    private ScheduledFuture<?> t1Future;
    private Runnable t1Body;

    private static volatile SensorService instance;
    private static AcquisitionStats stats = new AcquisitionStats();

    private final AndroidSensorAcquisition acquisition = new AndroidSensorAcquisition();
    private final SafetyRuntime runtime = SafetyRuntime.get();
    private ScheduledExecutorService acquisitionExecutor;
    private ScheduledExecutorService agentExecutor;
    private PowerManager.WakeLock wakeLock;
    private SensorManager sensorManager;
    private LocationManager locationManager;
    private LocationListener locationListener;
    private long lastNotificationMs;

    public static AcquisitionStats getStats() {
        return stats;
    }

    public static Track getSharedTrack() {
        return instance != null ? SafetyRuntime.get().track() : null;
    }

    public static boolean isRunning() {
        return instance != null;
    }

    public static long currentT1PeriodMs() {
        return t1PeriodMs;
    }

    private static ThreadFactory factory(String name, int androidPriority) {
        return r -> new Thread(() -> {
            try {
                Process.setThreadPriority(androidPriority);
            } catch (RuntimeException ignored) {
                // prioridade é uma dica ao escalonador; falhar em ajustá-la não impede a execução
            }
            r.run();
        }, name);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        stats = new AcquisitionStats(); // Reinicia métricas no início do serviço
        runtime.profiler().reset();

        // WakeLock sem prazo: um detector de queda precisa seguir ativo com a tela apagada o tempo todo.
        // É liberado em onDestroy. (Custo de bateria declarado no relatório; PowerPolicy é extensão do Anexo H.)
        PowerManager powerManager = (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (powerManager != null) {
            wakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "GAT108:SensorServiceWakeLock");
            wakeLock.acquire();
        }

        createNotificationChannel();
        startForeground(NOTIFICATION_ID, createNotification());

        runtime.init(getFilesDir(), Build.MODEL);
        t1PeriodMs = ThermalGovernor.Level.NORMAL.t1PeriodMs;
        runtime.monitor().setCallbacks(new AndroidMonitorCallbacks(this));
        runtime.monitor().setTimeoutMs(new AppSettings(this).timeoutMs());
        runtime.monitor().start(System.currentTimeMillis());

        // Registro de sensores inerciais
        sensorManager = (SensorManager) getSystemService(Context.SENSOR_SERVICE);
        if (sensorManager != null) {
            Sensor accelerometer = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
            if (accelerometer != null) {
                sensorManager.registerListener(acquisition, accelerometer, SensorManager.SENSOR_DELAY_FASTEST);
            }
        }

        // Registro de localização GNSS/GPS
        locationManager = (LocationManager) getSystemService(Context.LOCATION_SERVICE);
        if (locationManager != null) {
            locationListener = new LocationListener() {
                @Override
                public void onLocationChanged(Location location) {
                    acquisition.updateLocation(location);
                }
            };
            try {
                // Semente: última posição conhecida recente (o GPS a frio leva de segundos a minutos para o 1º fix).
                for (String p : new String[]{LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER}) {
                    try {
                        Location last = locationManager.getLastKnownLocation(p);
                        if (last != null && android.os.SystemClock.elapsedRealtimeNanos() - last.getElapsedRealtimeNanos() < 120_000_000_000L) {
                            acquisition.updateLocation(last);
                        }
                    } catch (IllegalArgumentException ignored) {
                        // provedor inexistente no aparelho
                    }
                }
                locationManager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000, 0, locationListener);
                // Rede (Wi-Fi/células) como reserva em ambiente fechado, onde o GPS não tem fix.
                // A seleção em AndroidSensorAcquisition nunca deixa um fix de rede pior substituir um GPS bom.
                if (locationManager.getAllProviders().contains(LocationManager.NETWORK_PROVIDER)) {
                    locationManager.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 5000, 0, locationListener);
                }
            } catch (SecurityException ignored) {
                // Permissão deve ser concedida pela UI
            }
        }

        final Profiler profiler = runtime.profiler();

        // T1 — aquisição a 50 Hz. scheduleAtFixedRate mantém o período nominal (o "WithFixedDelay" original
        // somava o tempo de execução ao período e derivava). O período é reconfigurado pela malha térmica.
        acquisitionExecutor = Executors.newSingleThreadScheduledExecutor(factory("T1-acquisition", Process.THREAD_PRIORITY_URGENT_DISPLAY));
        t1Body = () -> {
            long start = System.nanoTime();
            try {
                profiler.recordRelease("T1 Aquisição", start, t1PeriodMs * 1_000_000L);
                Fix fix = acquisition.acquire();
                if (runtime.appendReal(fix)) {
                    stats.recordSample(fix.timestampMillis());
                }
            } catch (Throwable ignored) {
                // Previne queda do thread do executor
            } finally {
                profiler.recordExecution("T1 Aquisição", System.nanoTime() - start);
            }
        };
        t1Future = acquisitionExecutor.scheduleAtFixedRate(t1Body, 0, t1PeriodMs, TimeUnit.MILLISECONDS);

        // T3 — agente a 10 Hz.
        agentExecutor = Executors.newSingleThreadScheduledExecutor(factory("T3-agent", Process.THREAD_PRIORITY_DEFAULT));
        agentExecutor.scheduleAtFixedRate(() -> {
            long start = System.nanoTime();
            try {
                profiler.recordRelease("T3 Agente", start, T3_PERIOD_MS * 1_000_000L);
                MonitorSnapshot s = runtime.monitor().tick(System.currentTimeMillis());
                long nowMs = System.currentTimeMillis();
                if (nowMs - lastNotificationMs >= 1000) {
                    lastNotificationMs = nowMs;
                    updateNotification(s);
                }
            } catch (Throwable ignored) {
                // o monitor já isola falhas; isto protege o executor
            }
        }, 0, T3_PERIOD_MS, TimeUnit.MILLISECONDS);

        // Malha térmica: lê a temperatura da bateria a cada 2 s e reconfigura T1 e o modelo.
        agentExecutor.scheduleAtFixedRate(this::thermalTick, 1_000, THERMAL_PERIOD_MS, TimeUnit.MILLISECONDS);

        // Nó da frota (servidor HTTP local). Fora da thread principal.
        FleetNode fleet = runtime.fleet();
        if (fleet != null) {
            new Thread(() -> {
                try {
                    fleet.start();
                } catch (Exception e) {
                    runtime.monitor().note("Frota: não foi possível abrir a porta " + FleetNode.DEFAULT_PORT + " (" + e.getMessage() + ")",
                            System.currentTimeMillis());
                }
            }, "fleet-start").start();
        }
    }

    private void thermalTick() {
        try {
            Intent battery = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            int tenths = battery != null ? battery.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Integer.MIN_VALUE) : Integer.MIN_VALUE;
            if (tenths == Integer.MIN_VALUE) {
                return;
            }
            ThermalGovernor.Level lv = runtime.thermalStep(tenths / 10.0, System.currentTimeMillis());
            if (lv.t1PeriodMs != t1PeriodMs) {
                reschedulT1(lv.t1PeriodMs);
            }
        } catch (Throwable ignored) {
            // a malha térmica é proteção; sua falha não pode parar a aquisição
        }
    }

    private synchronized void reschedulT1(long periodMs) {
        if (acquisitionExecutor == null || acquisitionExecutor.isShutdown() || t1Body == null) {
            return;
        }
        if (t1Future != null) {
            t1Future.cancel(false);
        }
        t1PeriodMs = periodMs;
        t1Future = acquisitionExecutor.scheduleAtFixedRate(t1Body, periodMs, periodMs, TimeUnit.MILLISECONDS);
    }

    private void createNotificationChannel() {
        NotificationChannel serviceChannel = new NotificationChannel(
                CHANNEL_ID, "Monitoramento do Trabalhador Isolado",
                NotificationManager.IMPORTANCE_LOW
        );
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (manager != null) {
            manager.createNotificationChannel(serviceChannel);
        }
    }

    private Notification createNotification() {
        return buildNotification("Monitoramento ativo", stats.getFormattedSummary());
    }

    private Notification buildNotification(String title, String text) {
        return new NotificationCompat.Builder(this, CHANNEL_ID)
                .setContentTitle(title)
                .setContentText(text)
                .setSmallIcon(android.R.drawable.ic_menu_compass)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .build();
    }

    private void updateNotification(MonitorSnapshot s) {
        NotificationManager manager = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager != null) {
            manager.notify(NOTIFICATION_ID, buildNotification("Segurança ativa — " + s.headline(), stats.getFormattedSummary()));
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        // Antes, o listener do acelerômetro e o do GPS nunca eram removidos: a aquisição "parava" mas os
        // sensores seguiam ligados, drenando bateria.
        if (sensorManager != null) {
            sensorManager.unregisterListener(acquisition);
        }
        if (locationManager != null && locationListener != null) {
            locationManager.removeUpdates(locationListener);
        }
        if (acquisitionExecutor != null) {
            acquisitionExecutor.shutdownNow();
        }
        if (agentExecutor != null) {
            agentExecutor.shutdownNow();
        }
        if (runtime.fleet() != null) {
            runtime.fleet().stop();
        }
        runtime.modelEngine().setPaused(false, "");
        runtime.stopScenario();
        runtime.monitor().stop(System.currentTimeMillis());
        if (wakeLock != null && wakeLock.isHeld()) {
            wakeLock.release();
        }
        instance = null;
        super.onDestroy();
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
