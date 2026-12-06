package br.ufla.gat108.platform;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;
import br.ufla.gat108.security.AuthenticatedCipher;

/**
 * Preferências sensíveis cifradas em repouso (Capacidade 9): cada VALOR passa individualmente pela cifra
 * autenticada do projeto (AES-GCM, chave no Keystore) — decisão D-04, sem biblioteca que cifre tudo.
 * Se a cifra falhar, o valor NÃO é gravado em claro: perder o dado é preferível a vazá-lo.
 */
public final class SecureStore {
    private final SharedPreferences prefs;

    public SecureStore(Context context) {
        this.prefs = context.getApplicationContext().getSharedPreferences("gat108_secure", Context.MODE_PRIVATE);
    }

    public boolean putString(String key, String value) {
        try {
            prefs.edit().putString(key, AuthenticatedCipher.encryptString(value)).apply();
            return true;
        } catch (Exception e) {
            Log.e("SecureStore", "Falha ao cifrar/gravar '" + key + "' — nada foi gravado em claro", e);
            return false;
        }
    }

    public String getString(String key, String defaultValue) {
        String raw = prefs.getString(key, null);
        if (raw == null) {
            return defaultValue;
        }
        try {
            return AuthenticatedCipher.decryptString(raw);
        } catch (Exception e) {
            Log.e("SecureStore", "Falha ao ler/decifrar '" + key + "'", e);
            return defaultValue;
        }
    }
}
