package br.ufla.gat108.acquisition;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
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
import br.ufla.gat108.platform.AppSettings;
import br.ufla.gat108.realtime.Profiler;
import br.ufla.gat108.safety.MonitorSnapshot;
import br.ufla.gat108.safety.SafetyRuntime;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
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
    private static final long T1_PERIOD_MS = 20L;
    private static final long T3_PERIOD_MS = 100L;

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
                locationManager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000, 0, locationListener);
            } catch (SecurityException ignored) {
                // Permissão deve ser concedida pela UI
            }
        }

        final Profiler profiler = runtime.profiler();

        // T1 — aquisição a 50 Hz. scheduleAtFixedRate mantém o período nominal (o "WithFixedDelay" original
        // somava o tempo de execução ao período e derivava).
        acquisitionExecutor = Executors.newSingleThreadScheduledExecutor(factory("T1-acquisition", Process.THREAD_PRIORITY_URGENT_DISPLAY));
        acquisitionExecutor.scheduleAtFixedRate(() -> {
            long start = System.nanoTime();
            try {
                profiler.recordRelease("T1 Aquisição", start, T1_PERIOD_MS * 1_000_000L);
                Fix fix = acquisition.acquire();
                if (runtime.appendReal(fix)) {
                    stats.recordSample(fix.timestampMillis());
                }
            } catch (Throwable ignored) {
                // Previne queda do thread do executor
            } finally {
                profiler.recordExecution("T1 Aquisição", System.nanoTime() - start);
            }
        }, 0, T1_PERIOD_MS, TimeUnit.MILLISECONDS);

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
        return buildNotification("Monitoramento 50 Hz ativo", stats.getFormattedSummary());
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
