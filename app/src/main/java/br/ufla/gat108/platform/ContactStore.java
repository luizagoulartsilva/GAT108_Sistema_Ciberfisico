package br.ufla.gat108.platform;

import android.content.Context;
import br.ufla.gat108.safety.EmergencyContact;
import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** Contatos de segurança. A lista inteira (nomes e telefones) é serializada em JSON e cifrada (SecureStore). */
public final class ContactStore {
    private static final String KEY = "emergency_contacts";
    private final SecureStore store;

    public ContactStore(Context context) {
        this.store = new SecureStore(context);
    }

    public List<EmergencyContact> load() {
        List<EmergencyContact> out = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(store.getString(KEY, "[]"));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                try {
                    out.add(new EmergencyContact(o.getString("name"), o.getString("phone")));
                } catch (RuntimeException skipInvalid) {
                    // registro corrompido é ignorado
                }
            }
        } catch (Exception ignored) {
            // lista ilegível => vazia
        }
        return out;
    }

    public boolean save(List<EmergencyContact> contacts) {
        try {
            JSONArray arr = new JSONArray();
            for (EmergencyContact c : contacts) {
                arr.put(new JSONObject().put("name", c.name()).put("phone", c.phone()));
            }
            return store.putString(KEY, arr.toString());
        } catch (Exception e) {
            return false;
        }
    }

    public boolean add(EmergencyContact c) {
        List<EmergencyContact> all = load();
        for (EmergencyContact x : all) {
            if (x.phone().equals(c.phone())) {
                return false;
            }
        }
        all.add(c);
        return save(all);
    }

    public boolean remove(String phone) {
        List<EmergencyContact> all = load();
        all.removeIf(c -> c.phone().equals(phone));
        return save(all);
    }
}
