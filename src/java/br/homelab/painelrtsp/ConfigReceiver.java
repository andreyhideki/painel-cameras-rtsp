package br.homelab.painelrtsp;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Configuração pelo ADB. Protegido no manifesto pela permissão android.permission.DUMP,
 * que só o shell do ADB e o sistema têm: outros apps instalados não conseguem trocar as URLs.
 *
 * adb shell am broadcast -n br.homelab.painelrtsp/.ConfigReceiver \
 *     --ei layout 2 --ei rotate 0 --es url1 rtsp://... --es url2 rtsp://...
 */
public class ConfigReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (!Config.applyExtras(context, intent)) {
            setResultData("nenhuma alteração (URLs devem começar com rtsp://)");
            return;
        }
        setResultData("configuração salva");
        // Reabre o painel para aplicar a configuração nova.
        Intent open = new Intent(context, MainActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        context.startActivity(open);
    }
}
