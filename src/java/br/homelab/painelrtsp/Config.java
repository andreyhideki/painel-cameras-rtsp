package br.homelab.painelrtsp;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.List;

/**
 * Configuração persistida:
 *  - url1..url4: URLs RTSP (cada campo preenchido é uma câmera);
 *  - layout: câmeras por página (1 = tela cheia, 2/3/4 = grade);
 *  - rotate: troca automática de página em segundos (0 = desligada);
 *  - autostart: abrir o painel ao ligar o aparelho.
 */
final class Config {
    static final int MAX = 4;
    static final int[] ROTATE_OPTIONS = {0, 10, 20, 30, 60};
    private static final String PREFS = "painel";

    private Config() {}

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** URL da câmera; só aceita rtsp:// (outros esquemas passariam pelos leitores de mídia vulneráveis do Android 4.4). */
    static String url(Context c, int i) {
        String u = prefs(c).getString("url" + (i + 1), "").trim();
        return isRtsp(u) ? u : "";
    }

    static boolean isRtsp(String u) {
        return u != null && u.toLowerCase().startsWith("rtsp://") && u.length() > 7
                && u.indexOf('\r') < 0 && u.indexOf('\n') < 0;
    }

    /** Índices (0-3) das câmeras com URL preenchida, na ordem dos campos. */
    static List<Integer> cameras(Context c) {
        List<Integer> out = new ArrayList<Integer>();
        for (int i = 0; i < MAX; i++) if (url(c, i).length() > 0) out.add(i);
        return out;
    }

    /** Câmeras por página: 1 = tela cheia; 2, 3 ou 4 = grade. */
    static int layout(Context c) {
        SharedPreferences p = prefs(c);
        int v = p.contains("layout") ? p.getInt("layout", 1) : p.getInt("count", 1); // versões antigas usavam "count"
        return Math.max(1, Math.min(MAX, v));
    }

    static int rotateSeconds(Context c) {
        return Math.max(0, prefs(c).getInt("rotate", 0));
    }

    static boolean autostart(Context c) {
        return prefs(c).getBoolean("autostart", true);
    }

    static long savedAt(Context c) {
        return prefs(c).getLong("savedAt", 0);
    }

    /**
     * Aplica a configuração recebida pelo ADB (ver ConfigReceiver). Retorna true se algo mudou.
     * URLs que não sejam rtsp:// são ignoradas; "" apaga a câmera.
     */
    static boolean applyExtras(Context c, Intent it) {
        if (it == null || it.getExtras() == null) return false;
        SharedPreferences.Editor e = prefs(c).edit();
        boolean changed = false;
        if (it.hasExtra("layout") || it.hasExtra("count")) {
            int v = it.hasExtra("layout") ? it.getIntExtra("layout", 1) : it.getIntExtra("count", 1);
            e.putInt("layout", Math.max(1, Math.min(MAX, v)));
            changed = true;
        }
        if (it.hasExtra("rotate")) {
            e.putInt("rotate", Math.max(0, it.getIntExtra("rotate", 0)));
            changed = true;
        }
        for (int i = 1; i <= MAX; i++) {
            if (it.hasExtra("url" + i)) {
                String u = it.getStringExtra("url" + i);
                u = u == null ? "" : u.trim();
                if (u.length() > 0 && !isRtsp(u)) continue;
                e.putString("url" + i, u);
                changed = true;
            }
        }
        if (it.hasExtra("autostart")) {
            e.putBoolean("autostart", it.getBooleanExtra("autostart", true));
            changed = true;
        }
        if (changed) {
            e.putLong("savedAt", System.currentTimeMillis());
            e.commit();
        }
        return changed;
    }
}
