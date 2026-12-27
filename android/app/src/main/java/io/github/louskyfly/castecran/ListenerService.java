package io.github.louskyfly.castecran;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.os.SystemClock;

import org.eclipse.paho.client.mqttv3.IMqttActionListener;
import org.eclipse.paho.client.mqttv3.IMqttDeliveryToken;
import org.eclipse.paho.client.mqttv3.IMqttToken;
import org.eclipse.paho.client.mqttv3.MqttAsyncClient;
import org.eclipse.paho.client.mqttv3.MqttCallback;
import org.eclipse.paho.client.mqttv3.MqttConnectOptions;
import org.eclipse.paho.client.mqttv3.MqttMessage;
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Réveil automatique : écoute légère en arrière-plan.
 *
 * Quand la tablette ouvre le site et cherche le téléphone (message
 * "hello" sur le topic d'appairage), ce service ouvre l'app et lance
 * la demande de partage d'écran. Android impose quand même de toucher
 * « Commencer » sur la fenêtre système de partage : aucune app ne peut
 * accepter à la place de Lou, et on ne contourne pas cette protection.
 *
 * Batterie : pas de WakeLock, keepalive MQTT long (120 s), aucun
 * polling. Le service s'arrête pendant le cast (CastService écoute
 * déjà) et repart tout seul à la fin si l'écoute est activée.
 */
public class ListenerService extends Service {

    public static final String ACTION_STOP_LISTENING =
            "io.github.louskyfly.castecran.STOP_LISTENING";

    public static final String PREFS = "cast-ecran";
    public static final String PREF_CODE = "code-appairage";
    public static final String PREF_LISTEN = "ecoute-automatique";

    // Mêmes brokers que le cast : EMQX 8084 + Eclipse 443 (pare-feux).
    private static final String[] BROKERS = {
            "wss://broker.emqx.io:8084/mqtt",
            "wss://mqtt.eclipseprojects.io:443/mqtt"
    };
    private static final int NOTIFICATION_ID = 43;
    private static final int WAKE_NOTIFICATION_ID = 44;
    private static final String CHANNEL_ID = "cast-ecran-ecoute";
    private static final String WAKE_CHANNEL_ID = "cast-ecran-reveil";
    // Un réveil par session tablette, et jamais plus d'un par 45 s :
    // la tablette redemande toutes les 3 s, il ne faut pas rouvrir la
    // fenêtre système en boucle si Lou a annulé.
    private static final long WAKE_COOLDOWN_MS = 45_000;

    private final List<MqttAsyncClient> mqttClients = new ArrayList<>();
    private final java.util.Set<String> seenMsgIds =
            java.util.Collections.synchronizedSet(new java.util.HashSet<>());
    private String lastWakeSession = null;
    private long lastWakeAt = 0;

    /** Écoute activée par défaut une fois appairé, coupable dans l'app. */
    public static boolean isListenEnabled(Context context) {
        return context.getSharedPreferences(PREFS, MODE_PRIVATE)
                .getBoolean(PREF_LISTEN, true);
    }

    public static void setListenEnabled(Context context, boolean enabled) {
        context.getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putBoolean(PREF_LISTEN, enabled).apply();
    }

    public static String savedCode(Context context) {
        String code = context.getSharedPreferences(PREFS, MODE_PRIVATE)
                .getString(PREF_CODE, null);
        return code != null && code.length() == 6 ? code : null;
    }

    /** Démarre l'écoute si elle est activée, appairée, et hors cast. */
    public static void startIfEnabled(Context context) {
        if (!isListenEnabled(context) || savedCode(context) == null
                || CastService.isRunning()) {
            return;
        }
        try {
            Intent service = new Intent(context, ListenerService.class);
            if (Build.VERSION.SDK_INT >= 26) {
                context.startForegroundService(service);
            } else {
                context.startService(service);
            }
        } catch (Exception ignored) {
            // Démarrage refusé en arrière-plan (règles Android) :
            // l'écoute repartira à la prochaine ouverture de l'app.
        }
    }

    public static void stop(Context context) {
        try {
            context.stopService(new Intent(context, ListenerService.class));
        } catch (Exception ignored) {
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP_LISTENING.equals(intent.getAction())) {
            setListenEnabled(this, false);
            stopSelf();
            return START_NOT_STICKY;
        }
        String code = savedCode(this);
        if (!isListenEnabled(this) || code == null || CastService.isRunning()) {
            stopSelf();
            return START_NOT_STICKY;
        }
        startForegroundWithNotification();
        if (mqttClients.isEmpty()) connectMqtt(code);
        return START_STICKY;
    }

    private void startForegroundWithNotification() {
        NotificationManager nm =
                (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID, "Cast Écran — écoute", NotificationManager.IMPORTANCE_LOW);
            channel.setDescription("Écoute discrète de la demande de la tablette.");
            nm.createNotificationChannel(channel);
        }
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent pending = PendingIntent.getActivity(
                this, 10, open, PendingIntent.FLAG_IMMUTABLE);
        Intent stopIntent = new Intent(this, ListenerService.class)
                .setAction(ACTION_STOP_LISTENING);
        PendingIntent stopPending = PendingIntent.getService(
                this, 11, stopIntent, PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        Notification notification = builder
                .setContentTitle("Cast Écran prêt")
                .setContentText("En écoute : si ta tablette cherche ce téléphone, "
                        + "l'app s'ouvrira. Android demandera quand même de toucher "
                        + "« Commencer » pour partager l'écran.")
                .setSmallIcon(android.R.drawable.ic_menu_share)
                .setContentIntent(pending)
                .setOngoing(true)
                .addAction(android.R.drawable.ic_media_pause,
                        "Couper l'écoute", stopPending)
                .build();
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }
    }

    private void connectMqtt(String code) {
        String topicToPhone = "lou-cast-ecran/" + code + "/to-phone";
        for (String broker : BROKERS) {
            try {
                String clientId = "lou-cast-ecoute-"
                        + UUID.randomUUID().toString().substring(0, 8);
                MqttAsyncClient client =
                        new MqttAsyncClient(broker, clientId, new MemoryPersistence());
                mqttClients.add(client);
                client.setCallback(new MqttCallback() {
                    @Override public void connectionLost(Throwable cause) {}
                    @Override
                    public void messageArrived(String topic, MqttMessage message) {
                        handleSignal(new String(message.getPayload(),
                                StandardCharsets.UTF_8));
                    }
                    @Override public void deliveryComplete(IMqttDeliveryToken token) {}
                });
                MqttConnectOptions options = new MqttConnectOptions();
                options.setCleanSession(true);
                options.setConnectionTimeout(12);
                // Keepalive long : l'écoute doit coûter le moins de
                // batterie possible, la demande tablette n'est pas urgente
                // à la seconde près (elle redemande toutes les 3 s).
                options.setKeepAliveInterval(120);
                options.setAutomaticReconnect(true);
                client.connect(options, null, new IMqttActionListener() {
                    @Override
                    public void onSuccess(IMqttToken token) {
                        try { client.subscribe(topicToPhone, 0); }
                        catch (Exception ignored) {}
                    }
                    @Override public void onFailure(IMqttToken token, Throwable e) {}
                });
            } catch (Exception ignored) {
            }
        }
    }

    private void handleSignal(String payload) {
        try {
            JSONObject msg = new JSONObject(payload);
            String mid = msg.optString("id", "");
            if (!mid.isEmpty()) {
                if (seenMsgIds.contains(mid)) return;
                seenMsgIds.add(mid);
                if (seenMsgIds.size() > 500) seenMsgIds.clear();
            }
            if (!"hello".equals(msg.optString("type"))) return;
            // Cast déjà en cours : CastService répond lui-même, reconnexion
            // immédiate sans rien toucher, et cette écoute ne sert plus.
            if (CastService.isRunning()) {
                stopSelf();
                return;
            }
            String session = msg.optString("session", null);
            long now = SystemClock.uptimeMillis();
            boolean sameSession = session != null && session.equals(lastWakeSession);
            if (sameSession) return; // déjà réveillé pour cette ouverture tablette
            if (now - lastWakeAt < WAKE_COOLDOWN_MS) return;
            lastWakeSession = session;
            lastWakeAt = now;
            wakePhone();
        } catch (Exception ignored) {
        }
    }

    /**
     * Ouvre l'app et lance la demande de partage. Android peut refuser
     * l'ouverture directe depuis l'arrière-plan selon l'appareil et
     * l'état (téléphone verrouillé…) : dans ce cas la notification de
     * réveil reste, un toucher dessus fait la même chose.
     */
    private void wakePhone() {
        Intent open = new Intent(this, MainActivity.class);
        open.putExtra(MainActivity.EXTRA_AUTO_WAKE, true);
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_CLEAR_TOP
                | Intent.FLAG_ACTIVITY_SINGLE_TOP);

        NotificationManager nm =
                (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel channel = new NotificationChannel(
                    WAKE_CHANNEL_ID, "Cast Écran — réveil",
                    NotificationManager.IMPORTANCE_HIGH);
            channel.setDescription("Ta tablette cherche ce téléphone.");
            nm.createNotificationChannel(channel);
        }
        PendingIntent pending = PendingIntent.getActivity(
                this, 12, open, PendingIntent.FLAG_IMMUTABLE
                        | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, WAKE_CHANNEL_ID)
                : new Notification.Builder(this);
        Notification notification = builder
                .setContentTitle("Ta tablette cherche ce téléphone")
                .setContentText("Touche ici, puis « Commencer » sur la fenêtre "
                        + "Android, pour lancer le cast.")
                .setSmallIcon(android.R.drawable.ic_menu_share)
                .setContentIntent(pending)
                .setAutoCancel(true)
                .build();
        try { nm.notify(WAKE_NOTIFICATION_ID, notification); }
        catch (Exception ignored) {}

        // Ouverture directe, au maximum légal : contexte du service
        // d'accessibilité s'il est activé (plus souvent autorisé),
        // sinon ce service. Aucun contournement de la fenêtre système :
        // Lou touche « Commencer » lui-même dans tous les cas.
        try {
            ControlService control = ControlService.getInstance();
            if (control != null) {
                control.startActivity(open);
            } else {
                startActivity(open);
            }
        } catch (Exception ignored) {
            // Bloqué en arrière-plan : la notification ci-dessus prend le relais.
        }
    }

    @Override
    public void onDestroy() {
        for (MqttAsyncClient client : mqttClients) {
            try { if (client.isConnected()) client.disconnect(); }
            catch (Exception ignored) {}
            try { client.close(); } catch (Exception ignored) {}
        }
        mqttClients.clear();
        super.onDestroy();
    }
}
