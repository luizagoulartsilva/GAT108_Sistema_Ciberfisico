package br.ufla.gat108.platform;

import android.content.Context;
import android.content.SharedPreferences;

/** Ajustes não sensíveis: prazo da confirmação e modo ensaio. */
public final class AppSettings {
    private static final String FILE = "gat108_settings";
    private static final String KEY_TIMEOUT = "checkin_timeout_ms";
    private static final String KEY_DRY_RUN = "dry_run";
    private final SharedPreferences prefs;

    public AppSettings(Context context) {
        this.prefs = context.getApplicationContext().getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    public long timeoutMs() { return prefs.getLong(KEY_TIMEOUT, 30_000L); }
    public void setTimeoutMs(long ms) { prefs.edit().putLong(KEY_TIMEOUT, ms).apply(); }
    /** Modo ensaio: o fluxo completo roda, mas nenhum SMS é enviado. */
    public boolean dryRun() { return prefs.getBoolean(KEY_DRY_RUN, false); }
    public void setDryRun(boolean v) { prefs.edit().putBoolean(KEY_DRY_RUN, v).apply(); }
}
