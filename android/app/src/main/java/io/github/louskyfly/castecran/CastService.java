package io.github.louskyfly.castecran;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.projection.MediaProjection;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.view.WindowManager;

import org.eclipse.paho.client.mqttv3.IMqttActionListener;
import org.eclipse.paho.client.mqttv3.IMqttDeliveryToken;
import org.eclipse.paho.client.mqttv3.IMqttToken;
import org.eclipse.paho.client.mqttv3.MqttAsyncClient;
import org.eclipse.paho.client.mqttv3.MqttCallback;
import org.eclipse.paho.client.mqttv3.MqttConnectOptions;
import org.eclipse.paho.client.mqttv3.MqttMessage;
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence;
import org.json.JSONObject;
import org.webrtc.DataChannel;
import org.webrtc.DefaultVideoDecoderFactory;
import org.webrtc.DefaultVideoEncoderFactory;
import org.webrtc.EglBase;
import org.webrtc.IceCandidate;
import org.webrtc.MediaConstraints;
import org.webrtc.MediaStream;
import org.webrtc.PeerConnection;
import org.webrtc.PeerConnectionFactory;
import org.webrtc.RtpParameters;
import org.webrtc.RtpReceiver;
import org.webrtc.RtpSender;
import org.webrtc.ScreenCapturerAndroid;
import org.webrtc.SdpObserver;
import org.webrtc.SessionDescription;
import org.webrtc.SurfaceTextureHelper;
import org.webrtc.CapturerObserver;
import org.webrtc.VideoFrame;
import org.webrtc.VideoSource;
import org.webrtc.VideoTrack;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Service au premier plan (type mediaProjection) : capture l'écran via
 * MediaProjection + ScreenCapturerAndroid, l'envoie en WebRTC vers la
 * tablette. Signalisation (offer/answer/ICE) par MQTT public gratuit :
 *   lou-cast-ecran/<code>/to-tablet   (téléphone -> tablette)
 *   lou-cast-ecran/<code>/to-phone    (tablette -> téléphone)
 */
public class CastService extends Service {

    public static final String EXTRA_CODE = "code";
    public static final String EXTRA_RESULT_CODE = "resultCode";
    public static final String EXTRA_DATA = "data";
    public static final String ACTION_STOP = "io.github.louskyfly.castecran.STOP";
    public static final String ACTION_BLACK_ON = "io.github.louskyfly.castecran.BLACK_ON";
    public static final String ACTION_BLACK_OFF = "io.github.louskyfly.castecran.BLACK_OFF";

    private static volatile boolean running = false;
    private static volatile boolean blackTotal = false;

    public static boolean isRunning() { return running; }
    public static boolean isBlackTotal() { return blackTotal; }

    // Deux brokers en parallèle (EMQX 8084 + Eclipse 443 pour les pare-feux
    // d'école) : on publie sur les deux, on dédoublonne par id à la réception.
    private static final String[] BROKERS = {
            "wss://broker.emqx.io:8084/mqtt",
            "wss://mqtt.eclipseprojects.io:443/mqtt"
    };
    private static final int NOTIFICATION_ID = 42;
    private static final String CHANNEL_ID = "cast-ecran";

    public interface StatusListener {
        void onStatus(String text);
    }

    private static volatile StatusListener statusListener;

    public static void setStatusListener(StatusListener listener) {
        statusListener = listener;
    }

    private String code;
    private String topicToTablet;
    private String topicToPhone;

    private EglBase eglBase;
    private PeerConnectionFactory factory;
    private VideoSource videoSource;
    private ScreenCapturerAndroid capturer;
    private SurfaceTextureHelper surfaceHelper;
    private PeerConnection peerConnection;
    private final List<MqttAsyncClient> mqttClients = new ArrayList<>();
    private final java.util.Set<String> seenMsgIds = java.util.Collections.synchronizedSet(new java.util.HashSet<>());
    private VideoTrack videoTrack;
    private volatile int peerGeneration = 0;
    private String lastHelloSession = null;
    private long lastOfferAt = 0;
    private PowerManager.WakeLock wakeLock;
    private boolean started = false;
    private static boolean factoryInitialized = false;
    private boolean remoteSet = false;
    private final List<IceCandidate> pendingCandidates = new ArrayList<>();
    private RtpSender videoSender;
    // Batterie : images comptées, mode éco si l'écran ne bouge plus.
    private final ArrayDeque<Long> recentFrameTimes = new ArrayDeque<>();
    private volatile long lastFrameAt = 0;
    private volatile long lastControlAt = 0;
    private volatile long lastForwardedAt = 0;
    private volatile boolean idleMode = false;
    private volatile boolean forceNextFrame = true;
    private final Handler batteryHandler = new Handler(Looper.getMainLooper());
    private final Runnable batteryCheck = new Runnable() {
        @Override public void run() {
            if (!running) return;
            long now = SystemClock.uptimeMillis();
            if (!idleMode && lastFrameAt > 0
                    && now - lastFrameAt > 3500 && now - lastControlAt > 3500) {
                setIdleMode(true);
            }
            batteryHandler.postDelayed(this, 1000);
        }
    };
    // Luminosité système de secours (si pas d'accessibilité).
    private int savedBrightness = -1;
    private int savedBrightnessMode = -1;

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        // Android 14+ : le service au premier plan de type mediaProjection
        // doit démarrer AVANT de créer la MediaProjection.
        startForegroundWithNotification();
        String action = intent != null ? intent.getAction() : null;
        if (ACTION_STOP.equals(action)) {
            running = false;
            report("Cast arrêté.");
            stopSelf();
            return START_NOT_STICKY;
        }
        if (ACTION_BLACK_ON.equals(action)) { setBlackTotal(true); return START_NOT_STICKY; }
        if (ACTION_BLACK_OFF.equals(action)) { setBlackTotal(false); return START_NOT_STICKY; }
        if (started) return START_NOT_STICKY;
        started = true;
        running = true;

        code = intent != null ? intent.getStringExtra(EXTRA_CODE) : null;
        int resultCode = intent != null ? intent.getIntExtra(EXTRA_RESULT_CODE, 0) : 0;
        Intent data = intent != null ? intent.getParcelableExtra(EXTRA_DATA) : null;
        if (code == null || code.length() != 6 || data == null) {
            report("Code manquant. Rouvre l'app et recommence.");
            stopSelf();
            return START_NOT_STICKY;
        }
        topicToTablet = "lou-cast-ecran/" + code + "/to-tablet";
        topicToPhone = "lou-cast-ecran/" + code + "/to-phone";

        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "CastEcran:cast");
            wakeLock.acquire(4 * 60 * 60 * 1000L);
        } catch (Exception ignored) {
        }

        try {
            setupWebRtc(data);
            connectMqtt();
        } catch (Exception e) {
            report("Impossible de démarrer la capture : " + e.getMessage());
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    private void startForegroundWithNotification() {
        NotificationManager nm =
                (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID, "Cast Écran", NotificationManager.IMPORTANCE_LOW);
            nm.createNotificationChannel(channel);
        }
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent pending = PendingIntent.getActivity(
                this, 0, open, PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        Intent stopIntent = new Intent(this, CastService.class).setAction(ACTION_STOP);
        PendingIntent stopPending = PendingIntent.getService(
                this, 1, stopIntent, PendingIntent.FLAG_IMMUTABLE);
        Intent blackIntent = new Intent(this, CastService.class)
                .setAction(blackTotal ? ACTION_BLACK_OFF : ACTION_BLACK_ON);
        PendingIntent blackPending = PendingIntent.getService(
                this, 2, blackIntent, PendingIntent.FLAG_IMMUTABLE
                        | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification notification = builder
                .setContentTitle("Cast Écran en cours")
                .setContentText(blackTotal
                        ? "Écran noir total : luminosité au minimum, contrôle depuis la tablette."
                        : "Ton écran est envoyé vers la tablette.")
                .setSmallIcon(android.R.drawable.ic_menu_share)
                .setContentIntent(pending)
                .setOngoing(true)
                .addAction(android.R.drawable.ic_media_pause, "Arrêter", stopPending)
                .addAction(android.R.drawable.ic_lock_idle_low_battery,
                        blackTotal ? "Sortir du noir" : "Écran noir total", blackPending)
                .build();
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }
    }

    private void setupWebRtc(Intent projectionData) {
        if (!factoryInitialized) {
            PeerConnectionFactory.initialize(
                    PeerConnectionFactory.InitializationOptions.builder(this)
                            .createInitializationOptions());
            factoryInitialized = true;
        }
        eglBase = EglBase.create();
        factory = PeerConnectionFactory.builder()
                // Encodeur matériel, H.264 profil de base seulement
                // (enableH264HighProfile=false) : le plus rapide, aucune
                // image gardée en réserve par l'encodeur.
                .setVideoEncoderFactory(new DefaultVideoEncoderFactory(
                        eglBase.getEglBaseContext(), true, false))
                .setVideoDecoderFactory(new DefaultVideoDecoderFactory(
                        eglBase.getEglBaseContext()))
                .createPeerConnectionFactory();

        videoSource = factory.createVideoSource(true);
        capturer = new ScreenCapturerAndroid(projectionData, new MediaProjection.Callback() {
            @Override
            public void onStop() {
                report("Android a arrêté la capture. Relance le partage depuis l'app.");
                stopSelf();
            }
        });
        surfaceHelper = SurfaceTextureHelper.create(
                "CaptureThread", eglBase.getEglBaseContext());
        capturer.initialize(surfaceHelper, this, new BatteryFrameGate(videoSource.getCapturerObserver()));

        DisplayMetrics metrics = new DisplayMetrics();
        WindowManager wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        wm.getDefaultDisplay().getRealMetrics(metrics);
        int width = metrics.widthPixels;
        int height = metrics.heightPixels;
        // Fluidité d'abord, netteté ensuite (test réel : 1080 px / 60 i/s
        // saturait, image lente et saccadée). Plafond 720 px de large et
        // 1280 px de haut, capture à 30 i/s stables : l'encodeur suit
        // sans file d'attente, une image en retard est jetée plutôt
        // qu'affichée en retard. WebRTC baisse ensuite la résolution
        // tout seul si le réseau faiblit (MAINTAIN_FRAMERATE ci-dessous).
        float scale = Math.min(720f / width, 1280f / height);
        if (scale < 1f) {
            width = Math.round(width * scale);
            height = Math.round(height * scale);
        }
        width -= width % 2;
        height -= height % 2;
        capturer.startCapture(width, height, 30);

        videoTrack = factory.createVideoTrack("screen", videoSource);
        peerGeneration = 1;
        createPeerConnection();
        lastFrameAt = SystemClock.uptimeMillis();
        batteryHandler.removeCallbacks(batteryCheck);
        batteryHandler.postDelayed(batteryCheck, 1000);
        ControlService.setBlackExitListener(() -> setBlackTotal(false));
    }

    /**
     * (Re)crée une PeerConnection fraîche sur la même capture.
     * Reconnexion de fond : à chaque retour de la tablette, l'ancienne
     * connexion est fermée et une offre neuve part. Réutiliser l'ancienne
     * PeerConnection après fermeture/réouverture de la page tablette
     * laissait les deux côtés bloqués sur un état mort.
     */
    private synchronized void createPeerConnection() {
        List<PeerConnection.IceServer> iceServers = new ArrayList<>();
        iceServers.add(PeerConnection.IceServer.builder("stun:stun.l.google.com:19302")
                .createIceServer());
        iceServers.add(PeerConnection.IceServer.builder("stun:openrelay.metered.ca:80")
                .createIceServer());
        // Relais TURN gratuit Open Relay (ports 80/443, TCP et TLS) pour
        // traverser les NAT différents, téléphone et tablette sur des
        // réseaux séparés, pare-feu d'école compris.
        String[] turnUrls = {
                "turn:openrelay.metered.ca:80",
                "turn:openrelay.metered.ca:443",
                "turn:openrelay.metered.ca:80?transport=tcp",
                "turn:openrelay.metered.ca:443?transport=tcp",
                "turns:openrelay.metered.ca:443?transport=tcp"
        };
        for (String url : turnUrls) {
            iceServers.add(PeerConnection.IceServer.builder(url)
                    .setUsername("openrelayproject")
                    .setPassword("openrelayproject")
                    .createIceServer());
        }
        PeerConnection.RTCConfiguration config =
                new PeerConnection.RTCConfiguration(iceServers);
        config.sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN;
        // Chemin direct préféré : ICE classe naturellement les candidats
        // directs avant le relais TURN, qui ne sert que si aucun direct
        // ne passe (réseaux différents, pare-feu d'école).
        config.iceTransportsType = PeerConnection.IceTransportsType.ALL;
        config.bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE;
        config.rtcpMuxPolicy = PeerConnection.RtcpMuxPolicy.REQUIRE;

        final int generation = peerGeneration;
        peerConnection = factory.createPeerConnection(config, new PeerConnection.Observer() {
            @Override public void onSignalingChange(PeerConnection.SignalingState state) {}
            @Override public void onIceConnectionReceivingChange(boolean receiving) {}
            @Override public void onIceGatheringChange(PeerConnection.IceGatheringState state) {}
            @Override public void onAddStream(MediaStream stream) {}
            @Override public void onRemoveStream(MediaStream stream) {}
            @Override public void onDataChannel(DataChannel channel) {}
            @Override public void onRenegotiationNeeded() {}
            @Override public void onAddTrack(RtpReceiver receiver, MediaStream[] streams) {}
            @Override public void onIceCandidatesRemoved(IceCandidate[] candidates) {}

            @Override
            public void onIceConnectionChange(PeerConnection.IceConnectionState state) {
                if (generation != peerGeneration) return; // ancienne connexion fermée
                if (state == PeerConnection.IceConnectionState.CONNECTED
                        || state == PeerConnection.IceConnectionState.COMPLETED) {
                    report("En direct sur la tablette. Tu peux passer en écran noir.");
                } else if (state == PeerConnection.IceConnectionState.DISCONNECTED
                        || state == PeerConnection.IceConnectionState.FAILED) {
                    report("Lien coupé avec la tablette. Recherche de la tablette, "
                            + "reconnexion automatique dès qu'elle revient.");
                }
            }

            @Override
            public void onIceCandidate(IceCandidate candidate) {
                if (generation != peerGeneration) return;
                try {
                    JSONObject msg = new JSONObject();
                    msg.put("type", "ice");
                    msg.put("gen", generation);
                    msg.put("candidate", candidate.sdp);
                    msg.put("sdpMid", candidate.sdpMid);
                    msg.put("sdpMLineIndex", candidate.sdpMLineIndex);
                    publish(msg);
                } catch (Exception ignored) {
                }
            }
        });
        List<String> streamIds = new ArrayList<>();
        streamIds.add("cast-stream");
        videoSender = peerConnection.addTrack(videoTrack, streamIds);
        applySenderParams(idleMode);
    }

    /** Offre fraîche à chaque demande de la tablette, anti-rafale 1,5 s. */
    private synchronized void rebuildAndOffer(String session) {
        long now = SystemClock.uptimeMillis();
        boolean sameSession = session != null && session.equals(lastHelloSession);
        if (sameSession && now - lastOfferAt < 1500) return;
        if (session != null) lastHelloSession = session;
        lastOfferAt = now;
        peerGeneration++;
        remoteSet = false;
        synchronized (pendingCandidates) { pendingCandidates.clear(); }
        if (peerConnection != null) {
            try { peerConnection.close(); } catch (Exception ignored) {}
            peerConnection = null;
        }
        createPeerConnection();
        createOffer(peerGeneration, session);
    }

    /**
     * Encodage fluide d'abord, batterie ensuite.
     * Actif : 30 i/s, plafond 2,5 Mbit/s, départ bas signalé dans le SDP.
     * Éco (écran immobile) : 5 i/s max, plafond 350 kbit/s, et le filtre
     * d'images ci-dessous ne laisse passer qu'environ 2 images/s.
     * Reprise immédiate dès que les images repartent ou qu'une commande
     * tactile arrive. Résolution inchangée : pas de renégociation, pas
     * de saccade au réveil.
     */
    private void applySenderParams(boolean idle) {
        if (videoSender == null) return;
        try {
            RtpParameters params = videoSender.getParameters();
            params.degradationPreference =
                    RtpParameters.DegradationPreference.MAINTAIN_FRAMERATE;
            for (RtpParameters.Encoding encoding : params.encodings) {
                encoding.maxFramerate = idle ? 5 : 30;
                encoding.minBitrateBps = idle ? 30_000 : 50_000;
                encoding.maxBitrateBps = idle ? 350_000 : 2_500_000;
                encoding.scaleResolutionDownBy = 1.0;
            }
            videoSender.setParameters(params);
        } catch (Exception ignored) {
        }
    }

    private void setIdleMode(boolean idle) {
        if (idleMode == idle) return;
        idleMode = idle;
        if (!idle) forceNextFrame = true;
        // Réglage vidéo TOUJOURS asynchrone : applySenderParams est un
        // appel natif WebRTC qui peut bloquer, surtout processeur ralenti
        // en économie d'énergie. Il ne doit jamais retarder ni avaler
        // une commande tactile : le mode éco ne concerne que la vidéo.
        batteryHandler.post(() -> applySenderParams(idle));
    }

    /**
     * Une commande tactile réveille l'image avant même le geste, mais
     * sans jamais attendre : on lève l'éco et on force la prochaine
     * image tout de suite (volatile, instantané), le réglage encodeur
     * suit en arrière-plan, et le geste part immédiatement après.
     */
    private void wakeFromIdle() {
        lastControlAt = SystemClock.uptimeMillis();
        forceNextFrame = true;
        if (idleMode) setIdleMode(false);
    }

    /**
     * Filtre batterie entre la capture et l'encodeur. La capture
     * MediaProjection ne produit des images que quand l'écran change ;
     * si malgré tout des images identiques défilent, le mode éco n'en
     * laisse passer qu'environ 2 par seconde au lieu d'encoder pour rien.
     * On ne libère pas l'image jetée : c'est le capturer qui la libère
     * après notre retour, comme pour les images transmises.
     */
    private class BatteryFrameGate implements CapturerObserver {
        private final CapturerObserver delegate;

        BatteryFrameGate(CapturerObserver delegate) {
            this.delegate = delegate;
        }

        @Override public void onCapturerStarted(boolean success) {
            delegate.onCapturerStarted(success);
        }

        @Override public void onCapturerStopped() {
            delegate.onCapturerStopped();
        }

        @Override public void onFrameCaptured(VideoFrame frame) {
            long now = SystemClock.uptimeMillis();
            lastFrameAt = now;
            synchronized (recentFrameTimes) {
                recentFrameTimes.addLast(now);
                while (!recentFrameTimes.isEmpty()
                        && now - recentFrameTimes.peekFirst() > 1000) {
                    recentFrameTimes.removeFirst();
                }
                // L'écran repart (vidéo, défilement) : sortie d'éco immédiate.
                if (idleMode && recentFrameTimes.size() >= 8) setIdleMode(false);
            }
            if (idleMode && !forceNextFrame && now - lastForwardedAt < 500) {
                return; // image jetée : rien à encoder, rien à envoyer
            }
            forceNextFrame = false;
            lastForwardedAt = now;
            delegate.onFrameCaptured(frame);
        }
    }

    /**
     * Préférence codec : H.264 (matériel sur la plupart des téléphones,
     * le plus rapide à encoder/décoder) en premier dans l'offre SDP,
     * VP8 ensuite en secours. Réordonne les payload types de la ligne
     * m=video sans toucher au reste du SDP.
     */
    private String preferH264(String sdp) {
        try {
            String[] lines = sdp.split("\r\n");
            java.util.Map<String, String> codecByPt = new java.util.HashMap<>();
            java.util.Set<String> baselinePts = new java.util.HashSet<>();
            int mIndex = -1;
            for (int i = 0; i < lines.length; i++) {
                String line = lines[i];
                if (line.startsWith("m=video")) mIndex = i;
                if (line.startsWith("a=rtpmap:")) {
                    String rest = line.substring("a=rtpmap:".length());
                    int space = rest.indexOf(' ');
                    if (space > 0) {
                        String pt = rest.substring(0, space);
                        String codec = rest.substring(space + 1).split("/")[0];
                        codecByPt.put(pt, codec.toUpperCase());
                    }
                }
                // H.264 profil de base : profile-level-id=42xxxx
                if (line.startsWith("a=fmtp:")
                        && line.toLowerCase().contains("profile-level-id=42")) {
                    String rest = line.substring("a=fmtp:".length());
                    int space = rest.indexOf(' ');
                    if (space > 0) baselinePts.add(rest.substring(0, space));
                }
            }
            if (mIndex < 0) return sdp;
            String[] parts = lines[mIndex].split(" ");
            if (parts.length < 4) return sdp;
            List<String> pts = new ArrayList<>();
            for (int i = 3; i < parts.length; i++) pts.add(parts[i]);
            pts.sort((a, b) -> Integer.compare(
                    codecRank(codecByPt.get(a), baselinePts.contains(a)),
                    codecRank(codecByPt.get(b), baselinePts.contains(b))));
            StringBuilder rebuilt = new StringBuilder();
            for (int i = 0; i < 3; i++) rebuilt.append(parts[i]).append(' ');
            rebuilt.append(String.join(" ", pts));
            lines[mIndex] = rebuilt.toString();
            // Débit de départ bas (1,2 Mbit/s) : montée prudente ensuite
            // par le contrôle de congestion, plutôt qu'un départ qui
            // sature et crée du retard dès la première seconde.
            List<String> out = new ArrayList<>();
            for (int i = 0; i < lines.length; i++) {
                out.add(lines[i]);
                if (i == mIndex) out.add("b=AS:1200");
            }
            return String.join("\r\n", out) + "\r\n";
        } catch (Exception e) {
            return sdp;
        }
    }

    private int codecRank(String codec, boolean baseline) {
        if ("H264".equals(codec)) return baseline ? 0 : 1;
        if ("VP8".equals(codec)) return 2;
        if ("VP9".equals(codec)) return 3;
        if ("AV1".equals(codec)) return 4;
        return 5; // rtx, red, ulpfec... restent après les codecs vidéo
    }

    /**
     * Écran noir total. Vrai écran éteint impossible sans root : Android
     * coupe la capture MediaProjection quand le panneau s'éteint ou que
     * le téléphone se verrouille. Meilleure voie légale, par ordre :
     * 1. voile d'accessibilité transparent (ControlService) : luminosité
     *    physique au minimum absolu, touches du téléphone bloquées,
     *    image et contrôle tablette inchangés, double toucher = sortie ;
     * 2. sinon luminosité système au minimum si Lou a autorisé
     *    « modifier les réglages système » (restaurée à la sortie).
     * Le capteur de proximité n'est pas utilisé : faux positifs en main,
     * et il n'éteint pas le panneau non plus.
     */
    public void setBlackTotal(boolean on) {
        if (on == blackTotal && on) { publishVeilStatus(false); return; }
        if (on) {
            ControlService control = ControlService.getInstance();
            if (control != null) {
                control.setBlackOverlay(true);
                blackTotal = true;
                wakeFromIdle();
                report("Écran noir total activé. Double touche l'écran du téléphone "
                        + "ou ressors depuis la tablette.");
            } else if (dimSystemBrightness()) {
                blackTotal = true;
                wakeFromIdle();
                report("Écran noir total activé (luminosité minimum). "
                        + "Ressors depuis la tablette ou l'app.");
            } else {
                blackTotal = false;
                report("Écran noir total impossible : active le contrôle dans l'app, "
                        + "ou autorise la luminosité minimum.");
                publishVeilStatus(true);
                return;
            }
        } else {
            ControlService control = ControlService.getInstance();
            if (control != null) control.setBlackOverlay(false);
            restoreSystemBrightness();
            blackTotal = false;
            wakeFromIdle();
            report("Écran noir total désactivé.");
        }
        startForegroundWithNotification();
        publishVeilStatus(false);
    }

    private boolean dimSystemBrightness() {
        try {
            if (!Settings.System.canWrite(this)) return false;
            if (savedBrightness < 0) {
                savedBrightness = Settings.System.getInt(
                        getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, 128);
                savedBrightnessMode = Settings.System.getInt(
                        getContentResolver(), Settings.System.SCREEN_BRIGHTNESS_MODE,
                        Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC);
            }
            Settings.System.putInt(getContentResolver(),
                    Settings.System.SCREEN_BRIGHTNESS_MODE,
                    Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL);
            Settings.System.putInt(getContentResolver(),
                    Settings.System.SCREEN_BRIGHTNESS, 0);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private void restoreSystemBrightness() {
        if (savedBrightness < 0) return;
        try {
            if (Settings.System.canWrite(this)) {
                Settings.System.putInt(getContentResolver(),
                        Settings.System.SCREEN_BRIGHTNESS, savedBrightness);
                Settings.System.putInt(getContentResolver(),
                        Settings.System.SCREEN_BRIGHTNESS_MODE, savedBrightnessMode);
            }
        } catch (Exception ignored) {
        }
        savedBrightness = -1;
        savedBrightnessMode = -1;
    }

    private void publishVeilStatus(boolean error) {
        try {
            JSONObject msg = new JSONObject();
            msg.put("type", "veil-status");
            msg.put("on", blackTotal);
            if (error) msg.put("error", true);
            publish(msg);
        } catch (Exception ignored) {
        }
    }

    /** Dit à la tablette si le contrôle tactile est activé ici. */
    private void publishControlStatus() {
        try {
            JSONObject msg = new JSONObject();
            msg.put("type", "control-status");
            msg.put("enabled", ControlService.isEnabled());
            publish(msg);
            publishVeilStatus(false);
        } catch (Exception ignored) {
        }
    }

    private void connectMqtt() {
        for (String broker : BROKERS) {
            try {
                String clientId = "lou-cast-phone-" + UUID.randomUUID().toString().substring(0, 8);
                MqttAsyncClient client = new MqttAsyncClient(broker, clientId, new MemoryPersistence());
                mqttClients.add(client);
                client.setCallback(new MqttCallback() {
                    @Override
                    public void connectionLost(Throwable cause) {
                        boolean anyConnected = false;
                        for (MqttAsyncClient c : mqttClients) if (c.isConnected()) anyConnected = true;
                        if (!anyConnected) {
                            report("Connexion au service perdue. Vérifie internet, puis relance.");
                        }
                    }
                    @Override
                    public void messageArrived(String topic, MqttMessage message) {
                        handleSignal(new String(message.getPayload(), StandardCharsets.UTF_8));
                    }
                    @Override
                    public void deliveryComplete(IMqttDeliveryToken token) {}
                });
                MqttConnectOptions options = new MqttConnectOptions();
                options.setCleanSession(true);
                options.setConnectionTimeout(12);
                options.setKeepAliveInterval(60);
                options.setAutomaticReconnect(true);
                client.connect(options, null, new IMqttActionListener() {
                    @Override
                    public void onSuccess(IMqttToken token) {
                        try { client.subscribe(topicToPhone, 0); } catch (Exception ignored) {}
                        publishControlStatus();
                        if (lastOfferAt == 0) rebuildAndOffer(null);
                    }
                    @Override
                    public void onFailure(IMqttToken token, Throwable e) {
                        boolean anyConnected = false;
                        for (MqttAsyncClient c : mqttClients) if (c.isConnected()) anyConnected = true;
                        if (!anyConnected) {
                            report("Impossible de joindre le service de signalisation. "
                                    + "Vérifie la connexion internet du téléphone.");
                        }
                    }
                });
            } catch (Exception ignored) {
            }
        }
    }

    private void createOffer(final int generation, final String session) {
        MediaConstraints constraints = new MediaConstraints();
        constraints.mandatory.add(
                new MediaConstraints.KeyValuePair("OfferToReceiveVideo", "false"));
        constraints.mandatory.add(
                new MediaConstraints.KeyValuePair("OfferToReceiveAudio", "false"));
        final PeerConnection pcAtOffer = peerConnection;
        if (pcAtOffer == null) return;
        pcAtOffer.createOffer(new SdpObserver() {
            @Override
            public void onCreateSuccess(SessionDescription sdp) {
                if (generation != peerGeneration) return;
                pcAtOffer.setLocalDescription(new SimpleSdpObserver(), sdp);
                try {
                    JSONObject msg = new JSONObject();
                    msg.put("type", "offer");
                    msg.put("gen", generation);
                    if (session != null) msg.put("session", session);
                    msg.put("sdp", preferH264(sdp.description));
                    publish(msg);
                    report("Tablette trouvée, connexion en cours…");
                } catch (Exception e) {
                    report("Erreur pendant l'envoi de l'offre de connexion.");
                }
            }

            @Override
            public void onCreateFailure(String error) {
                report("Impossible de préparer la connexion vidéo : " + error);
            }

            @Override public void onSetSuccess() {}
            @Override public void onSetFailure(String error) {}
        }, constraints);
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
            String type = msg.optString("type");
            int msgGen = msg.optInt("gen", -1);
            if (("answer".equals(type) || "ice".equals(type))
                    && msgGen >= 0 && msgGen != peerGeneration) {
                return; // reste d'une ancienne connexion, ignoré
            }
            if ("answer".equals(type)) {
                final PeerConnection pcAtAnswer = peerConnection;
                final int answerGen = peerGeneration;
                if (pcAtAnswer == null) return;
                SessionDescription answer = new SessionDescription(
                        SessionDescription.Type.ANSWER, msg.getString("sdp"));
                pcAtAnswer.setRemoteDescription(new SdpObserver() {
                    @Override public void onCreateSuccess(SessionDescription sdp) {}
                    @Override public void onCreateFailure(String error) {}
                    @Override
                    public void onSetSuccess() {
                        if (answerGen != peerGeneration) return;
                        remoteSet = true;
                        synchronized (pendingCandidates) {
                            for (IceCandidate c : pendingCandidates) {
                                pcAtAnswer.addIceCandidate(c);
                            }
                            pendingCandidates.clear();
                        }
                    }
                    @Override
                    public void onSetFailure(String error) {
                        report("La tablette a répondu mais la connexion a échoué.");
                    }
                }, answer);
            } else if ("ice".equals(type)) {
                IceCandidate candidate = new IceCandidate(
                        msg.optString("sdpMid", "0"),
                        msg.optInt("sdpMLineIndex", 0),
                        msg.getString("candidate"));
                if (remoteSet) {
                    peerConnection.addIceCandidate(candidate);
                } else {
                    synchronized (pendingCandidates) {
                        pendingCandidates.add(candidate);
                    }
                }
            } else if ("bye".equals(type)) {
                report("La tablette a fermé la réception.");
            } else if ("stop".equals(type)) {
                // Bouton Éteindre de la tablette : arrêt propre des deux côtés.
                running = false;
                report("Cast arrêté depuis la tablette.");
                stopSelf();
            } else if ("veil".equals(type)) {
                setBlackTotal(msg.optBoolean("on", false));
            } else if ("open-app".equals(type)) {
                wakeFromIdle();
                openApp(msg.optString("app", ""));
            } else if ("hello".equals(type)) {
                // La tablette arrive ou revient : offre fraîche, toujours.
                publishControlStatus();
                rebuildAndOffer(msg.optString("session", null));
            } else if ("control".equals(type)) {
                wakeFromIdle();
                // Commande tactile de la tablette : exécution immédiate,
                // sans regroupement, pour un contrôle réactif.
                ControlService control = ControlService.getInstance();
                if (control != null) {
                    control.handleControl(msg);
                } else {
                    publishControlStatus();
                }
            }
        } catch (Exception ignored) {
        }
    }

    /**
     * Boutons Instagram / YouTube de la tablette : ouvre l'appli
     * officielle sur ce téléphone, repli navigateur si elle est absente.
     * Répond "app-status" pour le retour visuel sur la tablette.
     */
    private void openApp(String app) {
        String pkg;
        String label;
        String web;
        if ("instagram".equals(app)) {
            pkg = "com.instagram.android";
            label = "Instagram";
            web = "https://www.instagram.com/";
        } else if ("youtube".equals(app)) {
            pkg = "com.google.android.youtube";
            label = "YouTube";
            web = "https://www.youtube.com/";
        } else {
            return;
        }
        boolean ok = false;
        String via = null;
        Intent launch = getPackageManager().getLaunchIntentForPackage(pkg);
        if (launch != null) {
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ok = tryStartActivity(launch);
            if (ok) via = "app";
        }
        if (!ok) {
            Intent browser = new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(web));
            browser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ok = tryStartActivity(browser);
            if (ok) via = "navigateur";
        }
        report(ok
                ? label + " ouvert depuis la tablette"
                        + ("navigateur".equals(via) ? " (dans le navigateur, appli absente)." : ".")
                : "Impossible d'ouvrir " + label + " depuis la tablette. "
                        + "Active le contrôle dans l'app, puis réessaie.");
        try {
            JSONObject msg = new JSONObject();
            msg.put("type", "app-status");
            msg.put("app", app);
            msg.put("ok", ok);
            if (via != null) msg.put("via", via);
            publish(msg);
        } catch (Exception ignored) {
        }
    }

    /**
     * Ouverture d'appli au maximum légal : contexte du service
     * d'accessibilité s'il est activé (plus souvent autorisé depuis
     * l'arrière-plan), sinon ce service.
     */
    private boolean tryStartActivity(Intent intent) {
        try {
            ControlService control = ControlService.getInstance();
            if (control != null) {
                control.startActivity(intent);
            } else {
                startActivity(intent);
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private void publish(JSONObject msg) {
        try {
            msg.put("id", UUID.randomUUID().toString().substring(0, 12));
            byte[] payload = msg.toString().getBytes(StandardCharsets.UTF_8);
            for (MqttAsyncClient client : mqttClients) {
                try {
                    if (client.isConnected()) {
                        MqttMessage message = new MqttMessage(payload);
                        message.setQos(0);
                        client.publish(topicToTablet, message);
                    }
                } catch (Exception ignored) {
                }
            }
        } catch (Exception ignored) {
        }
    }

    private void report(String text) {
        StatusListener listener = statusListener;
        if (listener != null) listener.onStatus(text);
    }

    @Override
    public void onDestroy() {
        running = false;
        peerGeneration++;
        batteryHandler.removeCallbacks(batteryCheck);
        ControlService.setBlackExitListener(null);
        ControlService control = ControlService.getInstance();
        if (control != null) control.setBlackOverlay(false);
        restoreSystemBrightness();
        blackTotal = false;
        idleMode = false;
        try {
            JSONObject bye = new JSONObject();
            bye.put("type", "bye");
            publish(bye);
            for (MqttAsyncClient client : mqttClients) {
                try { if (client.isConnected()) client.disconnect(); } catch (Exception ignored) {}
                try { client.close(); } catch (Exception ignored) {}
            }
        } catch (Exception ignored) {
        }
        try { if (capturer != null) capturer.stopCapture(); } catch (Exception ignored) {}
        try { if (capturer != null) capturer.dispose(); } catch (Exception ignored) {}
        try { if (surfaceHelper != null) surfaceHelper.dispose(); } catch (Exception ignored) {}
        try { if (peerConnection != null) peerConnection.close(); } catch (Exception ignored) {}
        try { if (videoSource != null) videoSource.dispose(); } catch (Exception ignored) {}
        try { if (factory != null) factory.dispose(); } catch (Exception ignored) {}
        try { if (eglBase != null) eglBase.release(); } catch (Exception ignored) {}
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        started = false;
        // Cast fini : l'écoute de réveil repart si Lou l'a laissée activée,
        // pour que la prochaine ouverture de la tablette réveille le téléphone.
        ListenerService.startIfEnabled(this);
        super.onDestroy();
    }

    private static class SimpleSdpObserver implements SdpObserver {
        @Override public void onCreateSuccess(SessionDescription sdp) {}
        @Override public void onCreateFailure(String error) {}
        @Override public void onSetSuccess() {}
        @Override public void onSetFailure(String error) {}
    }
}
