package br.homelab.painelrtsp;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Color;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.VideoView;

import java.util.List;

/**
 * Painel de até 4 câmeras RTSP usando o player nativo do Android.
 *
 * Layout: tela cheia (1 câmera por página) ou grade de 2, 3 ou 4 câmeras por página.
 * Deslizar para os lados troca de página/câmera (também pode trocar sozinho a cada X s).
 * Deslizar na vertical (como no VLC): metade esquerda = brilho, metade direita = volume.
 * Na grade, toque numa câmera: tela cheia temporária; toque de novo volta à grade.
 */
public class MainActivity extends Activity {
    private static final long RETRY_MS = 5000;
    private static final long WATCHDOG_MS = 25000;
    /** Máximo de tentativas seguidas sem sucesso por câmera, para ela não bloquear o acesso. */
    private static final int MAX_TRIES = 3;

    private final Handler handler = new Handler();

    // Células visíveis na página atual
    private VideoView[] views = new VideoView[0];
    private TextView[] labels = new TextView[0];
    private String[] urls = new String[0];
    private RtspProxy[] proxies = new RtspProxy[0];
    private int[] cams = new int[0];            // câmera (0-3) exibida em cada célula
    private long[] lastStart = new long[0];
    private boolean[] retryPending = new boolean[0];

    // Estado que sobrevive às trocas de página
    private final int[] camFails = new int[Config.MAX]; // falhas seguidas por câmera
    private long seenSavedAt = -1;
    private List<Integer> cameraList;
    private int page;          // página atual
    private int pages = 1;
    private int zoomCam = -1;  // câmera ampliada a partir da grade (-1 = nenhuma)
    private boolean running;

    // Gestos
    private static final int G_NONE = 0, G_BRIGHT = 1, G_VOLUME = 2, G_PAGE = 3;
    private int gesture = G_NONE;
    private float downX, downY, gestureStart;
    private TextView overlay;
    private AudioManager audio;
    private TextView batteryChip;
    private String batteryText = "Bateria --%";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN
                | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                | WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD
                | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);
        audio = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        setVolumeControlStream(AudioManager.STREAM_MUSIC); // botões de volume controlam o áudio das câmeras
        float saved = Config.prefs(this).getFloat("brightness", -1f);
        if (saved > 0) setBrightness(saved);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
    }

    @Override
    protected void onResume() {
        super.onResume();
        running = true;
        hideSystemUi();
        long savedAt = Config.savedAt(this);
        if (savedAt != seenSavedAt) {
            // Configuração nova: zera contadores de falha e volta à primeira página.
            seenSavedAt = savedAt;
            for (int i = 0; i < camFails.length; i++) camFails[i] = 0;
            page = 0;
            zoomCam = -1;
        }
        build();
        registerReceiver(batteryReceiver, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
    }

    private final BroadcastReceiver batteryReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            int level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
            int scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
            int status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
            int plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
            if (level < 0 || scale <= 0) return;
            batteryText = "Bateria " + (level * 100 / scale) + "% · " + chargeState(status, plugged != 0);
            if (batteryChip != null) batteryChip.setText(batteryText);
        }
    };

    private static String chargeState(int status, boolean plugged) {
        if (status == BatteryManager.BATTERY_STATUS_CHARGING) return "Carregando";
        if (plugged && status == BatteryManager.BATTERY_STATUS_FULL) return "Carregada";
        // Ex.: porta USB fraca demais para carregar com a tela ligada.
        return plugged ? "Conectada, sem carregar" : "Não está carregando";
    }

    /** Resolução e qualidade do vídeo, ex.: "1280×720 (HD)"; "" se ainda não for conhecida. */
    private static String resolution(int w, int h) {
        if (w <= 0 || h <= 0) return "";
        int lines = Math.min(w, h);
        String quality = lines >= 2160 ? "4K" : lines >= 1440 ? "Quad HD" : lines >= 1080 ? "Full HD"
                : lines >= 720 ? "HD" : "SD";
        return w + "×" + h + " (" + quality + ")";
    }

    private static String cameraLabel(String name, MediaPlayer mp) {
        String res = resolution(mp.getVideoWidth(), mp.getVideoHeight());
        return res.length() == 0 ? name : name + " · " + res;
    }

    @Override
    protected void onPause() {
        try {
            unregisterReceiver(batteryReceiver);
        } catch (Exception ignored) {
        }
        running = false;
        stopAll();
        super.onPause();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideSystemUi();
    }

    private void hideSystemUi() {
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
    }

    // ------------------------------------------------------------------ montagem da tela

    private int perPage() {
        return zoomCam >= 0 ? 1 : Config.layout(this);
    }

    private void build() {
        stopAll();
        cameraList = Config.cameras(this);
        if (cameraList.isEmpty()) {
            showEmpty();
            return;
        }
        if (zoomCam >= 0 && !cameraList.contains(zoomCam)) zoomCam = -1;

        int per = perPage();
        int[] show;
        if (zoomCam >= 0) {
            pages = cameraList.size();
            page = cameraList.indexOf(zoomCam);
            show = new int[]{zoomCam};
        } else {
            pages = (cameraList.size() + per - 1) / per;
            page = ((page % pages) + pages) % pages;
            int from = page * per;
            int to = Math.min(cameraList.size(), from + per);
            show = new int[to - from];
            for (int k = from; k < to; k++) show[k - from] = cameraList.get(k);
        }

        int cells = show.length;
        views = new VideoView[cells];
        labels = new TextView[cells];
        urls = new String[cells];
        proxies = new RtspProxy[cells];
        cams = show;
        lastStart = new long[cells];
        retryPending = new boolean[cells];

        // Formato da grade conforme o layout escolhido (e não só as câmeras desta página),
        // para a última página manter o mesmo tamanho de célula.
        int[] rowSizes;
        switch (per) {
            case 1: rowSizes = new int[]{1}; break;
            case 2: rowSizes = new int[]{2}; break;
            case 3: rowSizes = new int[]{2, 1}; break;
            default: rowSizes = new int[]{2, 2}; break;
        }

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.BLACK);
        int k = 0;
        for (int rs : rowSizes) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_HORIZONTAL);
            row.setWeightSum(2f); // células sempre com meia largura na grade (linha de 1 fica centralizada)
            if (rs == 1 && per == 1) row.setWeightSum(1f);
            root.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
            for (int c = 0; c < rs; c++) {
                FrameLayout cell = new FrameLayout(this);
                cell.setBackgroundColor(Color.BLACK);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
                lp.setMargins(1, 1, 1, 1);
                row.addView(cell, lp);
                if (k < cells) setupCell(cell, k, show[k]);
                else setupEmptyCell(cell);
                k++;
            }
        }

        FrameLayout frame = new FrameLayout(this);
        frame.addView(root, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        int gp = (int) (10 * getResources().getDisplayMetrics().density);

        // Botão para voltar à tela de URLs.
        TextView gear = chip("⚙ Configurar");
        gear.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                openSettings();
            }
        });
        FrameLayout.LayoutParams glp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.RIGHT);
        glp.setMargins(gp, gp, gp, gp);
        frame.addView(gear, glp);

        // Bateria do aparelho no canto inferior direito: no superior esquerdo as câmeras gravam data e hora.
        batteryChip = chip(batteryText);
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.RIGHT);
        blp.setMargins(gp, gp, gp, gp);
        frame.addView(batteryChip, blp);

        // Indicador de página.
        if (pages > 1) {
            String txt = zoomCam >= 0
                    ? "◀  Câmera " + (zoomCam + 1) + "  (" + (page + 1) + "/" + pages + ")  ▶"
                    : "◀  Página " + (page + 1) + "/" + pages + "  ▶";
            TextView ind = chip(txt);
            FrameLayout.LayoutParams ilp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            ilp.setMargins(gp, gp, gp, gp);
            frame.addView(ind, ilp);
        }

        setContentView(frame);
        attachOverlay();
        for (int i = 0; i < cells; i++) start(i);
        handler.postDelayed(watchdog, WATCHDOG_MS);
        scheduleRotate();
    }

    private TextView chip(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(Color.WHITE);
        t.setTextSize(16);
        t.setBackgroundColor(Color.argb(140, 0, 0, 0));
        int gp = (int) (10 * getResources().getDisplayMetrics().density);
        t.setPadding(gp, gp / 2, gp, gp / 2);
        return t;
    }

    private void setupCell(FrameLayout cell, final int idx, final int cam) {
        urls[idx] = Config.url(this, cam);

        // MATCH_PARENT faz o VideoView ampliar o vídeo até a célula, mantendo a proporção.
        VideoView v = new VideoView(this);
        cell.addView(v, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));
        views[idx] = v;

        TextView label = new TextView(this);
        label.setTextColor(Color.WHITE);
        label.setTextSize(14);
        label.setShadowLayer(3, 1, 1, Color.BLACK);
        label.setPadding(12, 8, 12, 8);
        cell.addView(label, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.LEFT | Gravity.BOTTOM));
        labels[idx] = label;

        cell.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                // Câmera parada após as tentativas: o toque só tenta de novo.
                if (camFails[cam] >= MAX_TRIES) {
                    camFails[cam] = 0;
                    retryPending[idx] = false;
                    start(idx);
                    return;
                }
                // Na grade: amplia / volta. Em tela cheia (layout 1) o toque não faz nada.
                if (Config.layout(MainActivity.this) > 1) {
                    zoomCam = zoomCam >= 0 ? -1 : cam;
                    if (zoomCam < 0) page = cameraList.indexOf(cam) / Config.layout(MainActivity.this);
                    build();
                }
            }
        });
        addSettingsGesture(cell);
    }

    private void setupEmptyCell(FrameLayout cell) {
        TextView t = new TextView(this);
        t.setText("(sem câmera)");
        t.setTextColor(Color.GRAY);
        t.setGravity(Gravity.CENTER);
        cell.addView(t, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        addSettingsGesture(cell);
    }

    private void addSettingsGesture(View cell) {
        cell.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View view) {
                openSettings();
                return true;
            }
        });
    }

    private void showEmpty() {
        TextView t = new TextView(this);
        t.setText("Nenhuma câmera configurada.\n\nToque para configurar.");
        t.setTextColor(Color.WHITE);
        t.setTextSize(22);
        t.setGravity(Gravity.CENTER);
        t.setBackgroundColor(Color.BLACK);
        t.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                openSettings();
            }
        });
        setContentView(t);
        attachOverlay();
    }

    private void openSettings() {
        startActivity(new Intent(this, SettingsActivity.class));
    }

    // ------------------------------------------------------------------ troca de página

    private void changePage(int delta) {
        if (cameraList == null || pages <= 1) return;
        if (zoomCam >= 0) {
            int pos = cameraList.indexOf(zoomCam);
            pos = ((pos + delta) % cameraList.size() + cameraList.size()) % cameraList.size();
            zoomCam = cameraList.get(pos);
        } else {
            page = ((page + delta) % pages + pages) % pages;
        }
        build();
    }

    private void scheduleRotate() {
        handler.removeCallbacks(rotate);
        int secs = Config.rotateSeconds(this);
        if (secs > 0 && pages > 1 && zoomCam < 0) handler.postDelayed(rotate, secs * 1000L);
    }

    private final Runnable rotate = new Runnable() {
        @Override
        public void run() {
            if (running) changePage(1);
        }
    };

    // ------------------------------------------------------------------ reprodução

    private void start(final int i) {
        if (!running || i >= views.length) return;
        final VideoView v = views[i];
        final String url = urls[i];
        final int cam = cams[i];
        final String name = "Câmera " + (cam + 1);
        if (url == null || url.length() == 0) return;
        if (camFails[cam] >= MAX_TRIES) {
            // Já desistiu dessa câmera (ex.: voltou a ela trocando de página): não tenta de novo sozinho.
            giveUp(i, "sem conexão");
            return;
        }
        lastStart[i] = SystemClock.elapsedRealtime();
        retryPending[i] = false;
        labels[i].setText(name + ": conectando…");
        labels[i].setVisibility(View.VISIBLE);

        v.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
            @Override
            public void onPrepared(MediaPlayer mp) {
                camFails[cam] = 0;
                labels[i].setText(cameraLabel(name, mp));
                v.start();
            }
        });
        // Em RTSP o tamanho pode só ser conhecido no primeiro quadro. Não usar setOnVideoSizeChangedListener:
        // substituiria o listener interno com que o VideoView ajusta o vídeo à célula.
        v.setOnInfoListener(new MediaPlayer.OnInfoListener() {
            @Override
            public boolean onInfo(MediaPlayer mp, int what, int extra) {
                if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START && i < labels.length && views[i] == v) {
                    labels[i].setText(cameraLabel(name, mp));
                }
                return false;
            }
        });
        v.setOnErrorListener(new MediaPlayer.OnErrorListener() {
            @Override
            public boolean onError(MediaPlayer mp, int what, int extra) {
                fail(i, "erro (" + what + "/" + extra + ")");
                return true;
            }
        });
        v.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
            @Override
            public void onCompletion(MediaPlayer mp) {
                fail(i, "stream encerrado");
            }
        });
        // Com usuário/senha, o vídeo passa pelo proxy local que autentica corretamente na câmera.
        String playUrl = url;
        if (proxies[i] == null) proxies[i] = RtspProxy.forUrl(url);
        if (proxies[i] != null) {
            try {
                playUrl = proxies[i].start();
            } catch (Exception e) {
                fail(i, "falha no proxy");
                return;
            }
        }
        v.setVideoURI(Uri.parse(playUrl));
    }

    /** Conta uma falha; tenta de novo com intervalo crescente (5 s, 10 s) até MAX_TRIES. */
    private void fail(int i, String reason) {
        if (i >= cams.length) return;
        int cam = cams[i];
        camFails[cam]++;
        if (camFails[cam] >= MAX_TRIES) {
            giveUp(i, reason);
            return;
        }
        long delay = Math.min(RETRY_MS << (camFails[cam] - 1), 120000L);
        labels[i].setText("Câmera " + (cam + 1) + ": " + reason + ", tentativa "
                + (camFails[cam] + 1) + " de " + MAX_TRIES + " em " + (delay / 1000) + " s");
        retryLater(i, delay);
    }

    private void giveUp(int i, String reason) {
        retryPending[i] = true; // impede novas tentativas automáticas
        try {
            views[i].stopPlayback();
        } catch (Exception ignored) {
        }
        labels[i].setText("Câmera " + (cams[i] + 1) + ": " + reason + "\nParado após " + MAX_TRIES
                + " tentativas. Toque para tentar de novo.");
    }

    private void retryLater(final int i, long delay) {
        if (i < retryPending.length) {
            if (retryPending[i]) return;
            retryPending[i] = true;
        }
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!running || i >= views.length || i >= proxies.length) return;
                try {
                    views[i].stopPlayback();
                } catch (Exception ignored) {
                }
                start(i);
            }
        }, delay);
    }

    /** Conta como falha uma câmera que ficou 40 s sem imagem. */
    private final Runnable watchdog = new Runnable() {
        @Override
        public void run() {
            if (!running) return;
            for (int i = 0; i < views.length; i++) {
                if (urls[i] == null || urls[i].length() == 0 || retryPending[i]) continue;
                boolean playing = false;
                try {
                    playing = views[i].isPlaying();
                } catch (Exception ignored) {
                }
                if (!playing && SystemClock.elapsedRealtime() - lastStart[i] > 40000) fail(i, "sem imagem");
            }
            handler.postDelayed(this, WATCHDOG_MS);
        }
    };

    // ------------------------------------------------------------------ gestos

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        View root = getWindow().getDecorView();
        int w = root.getWidth(), h = root.getHeight();
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = ev.getX();
                downY = ev.getY();
                gesture = G_NONE;
                break;
            case MotionEvent.ACTION_MOVE: {
                float dx = ev.getX() - downX, dy = ev.getY() - downY;
                if (gesture == G_NONE && h > 0) {
                    float slop = ViewConfiguration.get(this).getScaledTouchSlop() * 2f;
                    if (Math.abs(dy) > slop && Math.abs(dy) > Math.abs(dx) * 1.5f) {
                        gesture = downX < w / 2f ? G_BRIGHT : G_VOLUME;
                        gestureStart = gesture == G_BRIGHT ? currentBrightness() : currentVolume();
                        cancelChildren(ev);
                    } else if (Math.abs(dx) > slop && Math.abs(dx) > Math.abs(dy) * 1.5f) {
                        gesture = G_PAGE;
                        cancelChildren(ev);
                    }
                }
                if (gesture == G_BRIGHT || gesture == G_VOLUME) {
                    // Deslizar 70% da altura da tela vai de 0 a 100%.
                    float value = clamp(gestureStart - dy / (h * 0.7f));
                    if (gesture == G_BRIGHT) applyBrightnessGesture(value);
                    else applyVolumeGesture(value);
                    return true;
                }
                if (gesture == G_PAGE) return true;
                break;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (gesture == G_PAGE) {
                    gesture = G_NONE;
                    float dx = ev.getX() - downX;
                    if (ev.getActionMasked() == MotionEvent.ACTION_UP && Math.abs(dx) > w * 0.12f) {
                        changePage(dx < 0 ? 1 : -1); // dedo para a esquerda = próxima
                    }
                    return true;
                }
                if (gesture != G_NONE) {
                    if (gesture == G_BRIGHT) {
                        Config.prefs(this).edit().putFloat("brightness", currentBrightness()).commit();
                    }
                    gesture = G_NONE;
                    handler.removeCallbacks(hideOverlay);
                    handler.postDelayed(hideOverlay, 1000);
                    return true;
                }
                break;
        }
        return super.dispatchTouchEvent(ev);
    }

    /** Cancela o toque nas câmeras para o gesto não virar clique/toque longo. */
    private void cancelChildren(MotionEvent ev) {
        MotionEvent cancel = MotionEvent.obtain(ev);
        cancel.setAction(MotionEvent.ACTION_CANCEL);
        super.dispatchTouchEvent(cancel);
        cancel.recycle();
    }

    private static float clamp(float v) {
        return Math.max(0f, Math.min(1f, v));
    }

    private float currentBrightness() {
        float b = getWindow().getAttributes().screenBrightness;
        if (b >= 0) return b;
        try {
            return Settings.System.getInt(getContentResolver(), Settings.System.SCREEN_BRIGHTNESS) / 255f;
        } catch (Exception e) {
            return 0.5f;
        }
    }

    private void setBrightness(float v) {
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        lp.screenBrightness = Math.max(0.02f, Math.min(1f, v)); // 0 apagaria a tela
        getWindow().setAttributes(lp);
    }

    private void applyBrightnessGesture(float v) {
        setBrightness(v);
        showOverlay("☀ Brilho " + Math.round(Math.max(0.02f, v) * 100) + "%");
    }

    private float currentVolume() {
        int max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        return max > 0 ? audio.getStreamVolume(AudioManager.STREAM_MUSIC) / (float) max : 0f;
    }

    private void applyVolumeGesture(float v) {
        int max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        int idx = Math.round(v * max);
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, idx, 0);
        showOverlay(idx == 0 ? "🔇 Mudo" : "🔊 Volume " + Math.round(idx * 100f / max) + "%");
    }

    private void attachOverlay() {
        if (overlay == null) {
            overlay = new TextView(this);
            overlay.setTextColor(Color.WHITE);
            overlay.setTextSize(28);
            overlay.setGravity(Gravity.CENTER);
            overlay.setBackgroundColor(Color.argb(170, 0, 0, 0));
            int p = (int) (16 * getResources().getDisplayMetrics().density);
            overlay.setPadding(p * 2, p, p * 2, p);
            overlay.setVisibility(View.GONE);
        }
        if (overlay.getParent() != null) ((ViewGroup) overlay.getParent()).removeView(overlay);
        addContentView(overlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
    }

    private void showOverlay(String text) {
        if (overlay == null) return;
        handler.removeCallbacks(hideOverlay);
        overlay.setText(text);
        overlay.setVisibility(View.VISIBLE);
        overlay.bringToFront();
    }

    private final Runnable hideOverlay = new Runnable() {
        @Override
        public void run() {
            if (overlay != null) overlay.setVisibility(View.GONE);
        }
    };

    private void stopAll() {
        handler.removeCallbacksAndMessages(null);
        for (VideoView v : views) {
            if (v == null) continue;
            try {
                v.stopPlayback();
            } catch (Exception ignored) {
            }
        }
        for (RtspProxy p : proxies) {
            if (p != null) p.close();
        }
        proxies = new RtspProxy[0];
    }
}
