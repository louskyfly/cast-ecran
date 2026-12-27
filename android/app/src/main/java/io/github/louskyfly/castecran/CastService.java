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
import android.os.IBinder;
import android.os.PowerManager;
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
import org.webrtc.VideoSource;
import org.webrtc.VideoTrack;

import java.nio.charset.StandardCharsets;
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
    private boolean offerSent = false;
    private PowerManager.WakeLock wakeLock;
    private boolean started = false;
    private static boolean factoryInitialized = false;
    private boolean remoteSet = false;
    private final List<IceCandidate> pendingCandidates = new ArrayList<>();

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        // Android 14+ : le service au premier plan de type mediaProjection
        // doit démarrer AVANT de créer la MediaProjection.
        startForegroundWithNotification();
        if (started) return START_NOT_STICKY;
        started = true;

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
        Notification notification = builder
                .setContentTitle("Cast Écran en cours")
                .setContentText("Ton écran est envoyé vers la tablette.")
                .setSmallIcon(android.R.drawable.ic_menu_share)
                .setContentIntent(pending)
                .setOngoing(true)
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
                .setVideoEncoderFactory(new DefaultVideoEncoderFactory(
                        eglBase.getEglBaseContext(), true, true))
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
        capturer.initialize(surfaceHelper, this, videoSource.getCapturerObserver());

        DisplayMetrics metrics = new DisplayMetrics();
        WindowManager wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        wm.getDefaultDisplay().getRealMetrics(metrics);
        int width = metrics.widthPixels;
        int height = metrics.heightPixels;
        // Basse latence : on privilégie fluidité et réactivité sur la
        // netteté. Plafond 1080 px de large, capture à 60 i/s ; WebRTC
        // baisse ensuite résolution/débit tout seul si le Wi-Fi faiblit
        // (degradationPreference MAINTAIN_FRAMERATE ci-dessous).
        int maxWidth = 1080;
        if (width > maxWidth) {
            height = Math.round(height * (maxWidth / (float) width));
            width = maxWidth;
        }
        width -= width % 2;
        height -= height % 2;
        capturer.startCapture(width, height, 60);

        VideoTrack videoTrack = factory.createVideoTrack("screen", videoSource);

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
                if (state == PeerConnection.IceConnectionState.CONNECTED
                        || state == PeerConnection.IceConnectionState.COMPLETED) {
                    report("En direct sur la tablette. Tu peux passer en écran noir.");
                } else if (state == PeerConnection.IceConnectionState.DISCONNECTED
                        || state == PeerConnection.IceConnectionState.FAILED) {
                    report("Lien coupé avec la tablette. Vérifie la connexion internet "
                            + "des deux appareils, puis relance.");
                }
            }

            @Override
            public void onIceCandidate(IceCandidate candidate) {
                try {
                    JSONObject msg = new JSONObject();
                    msg.put("type", "ice");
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
        RtpSender sender = peerConnection.addTrack(videoTrack, streamIds);
        applyLowLatencyParams(sender);
    }

    /**
     * Encodage basse latence : 60 i/s visées, débit généreux mais borné,
     * et en cas de Wi-Fi faible on garde la fluidité en baissant la
     * résolution plutôt que l'inverse. L'encodeur matériel est déjà
     * préféré par DefaultVideoEncoderFactory.
     */
    private void applyLowLatencyParams(RtpSender sender) {
        try {
            RtpParameters params = sender.getParameters();
            params.degradationPreference =
                    RtpParameters.DegradationPreference.MAINTAIN_FRAMERATE;
            for (RtpParameters.Encoding encoding : params.encodings) {
                encoding.maxFramerate = 60;
                encoding.minBitrateBps = 300_000;
                encoding.maxBitrateBps = 6_000_000;
            }
            sender.setParameters(params);
        } catch (Exception ignored) {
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
            }
            if (mIndex < 0) return sdp;
            String[] parts = lines[mIndex].split(" ");
            if (parts.length < 4) return sdp;
            List<String> pts = new ArrayList<>();
            for (int i = 3; i < parts.length; i++) pts.add(parts[i]);
            pts.sort((a, b) -> Integer.compare(codecRank(codecByPt.get(a)),
                                               codecRank(codecByPt.get(b))));
            StringBuilder rebuilt = new StringBuilder();
            for (int i = 0; i < 3; i++) rebuilt.append(parts[i]).append(' ');
            rebuilt.append(String.join(" ", pts));
            lines[mIndex] = rebuilt.toString();
            return String.join("\r\n", lines) + "\r\n";
        } catch (Exception e) {
            return sdp;
        }
    }

    private int codecRank(String codec) {
        if ("H264".equals(codec)) return 0;
        if ("VP8".equals(codec)) return 1;
        if ("VP9".equals(codec)) return 2;
        if ("AV1".equals(codec)) return 3;
        return 4; // rtx, red, ulpfec... restent après les codecs vidéo
    }

    /** Dit à la tablette si le contrôle tactile est activé ici. */
    private void publishControlStatus() {
        try {
            JSONObject msg = new JSONObject();
            msg.put("type", "control-status");
            msg.put("enabled", ControlService.isEnabled());
            publish(msg);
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
                options.setKeepAliveInterval(30);
                options.setAutomaticReconnect(true);
                client.connect(options, null, new IMqttActionListener() {
                    @Override
                    public void onSuccess(IMqttToken token) {
                        try { client.subscribe(topicToPhone, 0); } catch (Exception ignored) {}
                        publishControlStatus();
                        if (!offerSent) { offerSent = true; createOffer(); }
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

    private void createOffer() {
        MediaConstraints constraints = new MediaConstraints();
        constraints.mandatory.add(
                new MediaConstraints.KeyValuePair("OfferToReceiveVideo", "false"));
        constraints.mandatory.add(
                new MediaConstraints.KeyValuePair("OfferToReceiveAudio", "false"));
        peerConnection.createOffer(new SdpObserver() {
            @Override
            public void onCreateSuccess(SessionDescription sdp) {
                peerConnection.setLocalDescription(new SimpleSdpObserver(), sdp);
                try {
                    JSONObject msg = new JSONObject();
                    msg.put("type", "offer");
                    msg.put("sdp", preferH264(sdp.description));
                    publish(msg);
                    report("Connexion à ta tablette…");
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
            if ("answer".equals(type)) {
                SessionDescription answer = new SessionDescription(
                        SessionDescription.Type.ANSWER, msg.getString("sdp"));
                peerConnection.setRemoteDescription(new SdpObserver() {
                    @Override public void onCreateSuccess(SessionDescription sdp) {}
                    @Override public void onCreateFailure(String error) {}
                    @Override
                    public void onSetSuccess() {
                        remoteSet = true;
                        synchronized (pendingCandidates) {
                            for (IceCandidate c : pendingCandidates) {
                                peerConnection.addIceCandidate(c);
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
            } else if ("hello".equals(type)) {
                publishControlStatus();
            } else if ("control".equals(type)) {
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
        super.onDestroy();
    }

    private static class SimpleSdpObserver implements SdpObserver {
        @Override public void onCreateSuccess(SessionDescription sdp) {}
        @Override public void onCreateFailure(String error) {}
        @Override public void onSetSuccess() {}
        @Override public void onSetFailure(String error) {}
    }
}
