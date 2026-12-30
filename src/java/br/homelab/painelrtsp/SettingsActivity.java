package br.homelab.painelrtsp;

import android.app.Activity;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.text.InputType;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/** Tela de configuração: URLs (até 4 câmeras), layout, troca automática e início automático. */
public class SettingsActivity extends Activity {
    private static final int ID_LAYOUT = 3000;
    private static final int ID_ROTATE = 4000;

    /** Marcador exibido no lugar da senha; ao salvar, volta a ser a senha guardada. */
    private static final String MASK = "••••••";

    private final EditText[] fields = new EditText[Config.MAX];
    private final String[] originals = new String[Config.MAX];
    private RadioGroup layoutGroup;
    private RadioGroup rotateGroup;
    private CheckBox autostart;
    private int pad;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        pad = (int) (16 * getResources().getDisplayMetrics().density);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, pad, pad, pad);

        box.addView(note("Versão instalada: " + version()
                + "\nVersão mais recente: github.com/andreyhideki/painel-cameras-rtsp/releases"));

        // ---- Câmeras
        box.addView(title("Câmeras"));
        box.addView(note("Cada campo preenchido é uma câmera. Formato: rtsp://usuario:senha@IP:554/caminho\n"
                + "Prefira o substream (baixa resolução, H.264). H.265 não é suportado."));
        for (int i = 0; i < Config.MAX; i++) {
            TextView l = new TextView(this);
            l.setText("Câmera " + (i + 1) + " – URL");
            l.setTextSize(16);
            l.setPadding(0, pad / 2, 0, 0);
            box.addView(l);

            EditText e = new EditText(this);
            e.setId(2000 + i); // id fixo: o Android preserva o texto digitado se a tela for recriada
            e.setSingleLine(true);
            e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI
                    | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
            e.setHint("rtsp://  (vazio = sem câmera)");
            box.addView(e, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            fields[i] = e;
        }
        box.addView(note("Senhas salvas não são exibidas: " + MASK + " mantém a senha atual. "
                + "Ao mudar o usuário ou o endereço, digite a senha de novo."));

        // ---- Layout
        box.addView(title("Layout"));
        layoutGroup = new RadioGroup(this);
        layoutGroup.setOrientation(RadioGroup.VERTICAL);
        String[] layouts = {
                "Tela cheia (uma câmera por vez)",
                "Grade com 2 câmeras (lado a lado)",
                "Grade com 3 câmeras",
                "Grade com 4 câmeras (2 × 2)"};
        for (int n = 1; n <= Config.MAX; n++) layoutGroup.addView(radio(ID_LAYOUT + n, layouts[n - 1]));
        box.addView(layoutGroup);

        // ---- Troca de página
        box.addView(title("Troca de câmera / página"));
        box.addView(note("Deslize o dedo para a esquerda ou direita para passar para a próxima câmera "
                + "(tela cheia) ou próxima página da grade. Também pode trocar sozinho:"));
        rotateGroup = new RadioGroup(this);
        rotateGroup.setOrientation(RadioGroup.HORIZONTAL);
        for (int s : Config.ROTATE_OPTIONS) {
            rotateGroup.addView(radio(ID_ROTATE + s, s == 0 ? "Só manual" : "A cada " + s + " s"));
        }
        box.addView(rotateGroup);

        // ---- Geral
        autostart = new CheckBox(this);
        autostart.setText("Abrir o painel automaticamente ao ligar o tablet");
        autostart.setPadding(0, pad, 0, pad / 2);
        box.addView(autostart);

        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        Button save = new Button(this);
        save.setText("Salvar");
        Button cancel = new Button(this);
        cancel.setText("Cancelar");
        buttons.addView(save, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        buttons.addView(cancel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        box.addView(buttons);

        box.addView(note("\nNo painel:\n"
                + "• Deslizar para os lados: próxima/anterior câmera ou página.\n"
                + "• Deslizar para cima/baixo: lado esquerdo = brilho, lado direito = volume.\n"
                + "• Na grade, toque numa câmera para vê-la em tela cheia; toque de novo volta à grade.\n"
                + "• Botão ⚙ Configurar (canto superior direito) ou toque longo abre esta tela."));

        ScrollView scroll = new ScrollView(this);
        scroll.addView(box);
        setContentView(scroll);

        load();

        save.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                save();
            }
        });
        cancel.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
    }

    /** Versão do APK instalado, ex.: "1.0.2 (código 2)". */
    private String version() {
        try {
            PackageInfo p = getPackageManager().getPackageInfo(getPackageName(), 0);
            return p.versionName + " (código " + p.versionCode + ")";
        } catch (PackageManager.NameNotFoundException e) {
            return "desconhecida";
        }
    }

    private TextView title(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(20);
        t.setPadding(0, pad, 0, pad / 4);
        return t;
    }

    private TextView note(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setPadding(0, pad / 4, 0, pad / 4);
        return t;
    }

    private RadioButton radio(int id, String text) {
        RadioButton rb = new RadioButton(this);
        rb.setId(id);
        rb.setText(text);
        rb.setTextSize(16);
        rb.setPadding(0, 0, pad, 0);
        return rb;
    }

    private void load() {
        for (int i = 0; i < Config.MAX; i++) {
            originals[i] = Config.url(this, i);
            fields[i].setText(mask(originals[i])); // a senha salva nunca é exibida
        }
        layoutGroup.check(ID_LAYOUT + Config.layout(this));
        int rot = Config.rotateSeconds(this);
        boolean known = false;
        for (int s : Config.ROTATE_OPTIONS) if (s == rot) known = true;
        rotateGroup.check(ID_ROTATE + (known ? rot : 0));
        autostart.setChecked(Config.autostart(this));
    }

    // ------------------------------------------------------------------ senha escondida

    /**
     * Índices [início, fim) da senha em rtsp://usuario:senha@host..., ou null se não houver.
     * Usa o último '@', como o RtspProxy: a senha pode conter '/' e '@'.
     */
    private static int[] passwordRange(String url) {
        if (url == null || !url.toLowerCase().startsWith("rtsp://")) return null;
        int at = url.lastIndexOf('@');
        if (at < 7) return null;
        int colon = url.indexOf(':', 7);
        if (colon < 0 || colon > at) return null;
        return new int[]{colon + 1, at};
    }

    private static String mask(String url) {
        int[] r = passwordRange(url);
        if (r == null || r[0] == r[1]) return url;
        return url.substring(0, r[0]) + MASK + url.substring(r[1]);
    }

    /** Endereço (host:porta) que vem depois do '@' na posição at. */
    private static String hostPort(String url, int at) {
        int slash = url.indexOf('/', at);
        return url.substring(at + 1, slash < 0 ? url.length() : slash);
    }

    /**
     * Troca o marcador pela senha guardada. Retorna null se a senha precisa ser digitada: não há senha
     * guardada, ou o usuário/endereço mudou (senão bastaria trocar o IP para usar a senha em outro servidor).
     */
    private static String unmask(String text, String original) {
        int[] r = passwordRange(text);
        if (r == null || !text.substring(r[0], r[1]).equals(MASK)) return text;
        int[] o = passwordRange(original);
        if (o == null) return null;
        if (!text.substring(7, r[0]).equals(original.substring(7, o[0]))
                || !hostPort(text, r[1]).equalsIgnoreCase(hostPort(original, o[1]))) return null;
        return text.substring(0, r[0]) + original.substring(o[0], o[1]) + text.substring(r[1]);
    }

    private void save() {
        int filled = 0;
        String[] values = new String[Config.MAX];
        for (int i = 0; i < Config.MAX; i++) {
            String u = unmask(fields[i].getText().toString().trim(), originals[i]);
            if (u == null) {
                Toast.makeText(this, "Câmera " + (i + 1) + ": digite a senha de novo no lugar de " + MASK,
                        Toast.LENGTH_LONG).show();
                return;
            }
            values[i] = u;
            if (u.length() == 0) continue;
            filled++;
            if (!Config.isRtsp(u)) {
                Toast.makeText(this, "Câmera " + (i + 1) + ": a URL deve começar com rtsp://",
                        Toast.LENGTH_LONG).show();
                return;
            }
        }
        int layoutId = layoutGroup.getCheckedRadioButtonId();
        int layout = layoutId > ID_LAYOUT ? layoutId - ID_LAYOUT : 1;
        int rotateId = rotateGroup.getCheckedRadioButtonId();
        int rotate = rotateId >= ID_ROTATE ? rotateId - ID_ROTATE : 0;

        SharedPreferences.Editor e = Config.prefs(this).edit();
        for (int i = 0; i < Config.MAX; i++) {
            e.putString("url" + (i + 1), values[i]);
        }
        e.putInt("layout", layout);
        e.putInt("rotate", rotate);
        e.putBoolean("autostart", autostart.isChecked());
        e.putLong("savedAt", System.currentTimeMillis());
        e.commit();

        String msg = "Configuração salva: " + filled + (filled == 1 ? " câmera" : " câmeras");
        if (layout > 1 && filled > layout) {
            msg += " em " + (int) Math.ceil(filled / (double) layout) + " páginas";
        }
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
        finish();
    }
}
