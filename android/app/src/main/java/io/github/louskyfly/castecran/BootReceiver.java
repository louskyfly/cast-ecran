package io.github.louskyfly.castecran;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Après un redémarrage du téléphone, l'écoute de réveil repart toute
 * seule si Lou l'a laissée activée et que l'appairage existe.
 * Android peut refuser le démarrage en arrière-plan sur certains
 * appareils : l'écoute repartira alors à la prochaine ouverture de l'app.
 */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        if (Intent.ACTION_BOOT_COMPLETED.equals(action)
                || "android.intent.action.QUICKBOOT_POWERON".equals(action)) {
            ListenerService.startIfEnabled(context);
        }
    }
}
