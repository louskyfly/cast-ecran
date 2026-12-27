package io.github.louskyfly.castecran;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.graphics.Path;
import android.util.DisplayMetrics;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;

import org.json.JSONObject;

/**
 * Contrôle du téléphone depuis la tablette.
 *
 * Service d'accessibilité activé par Lou lui-même dans les réglages
 * Android (une fois). Il reçoit les commandes tactiles envoyées par la
 * tablette via MQTT (coordonnées normalisées 0-1) et les exécute :
 * tap, appui long et swipe via dispatchGesture, retour / accueil /
 * récentes via performGlobalAction.
 *
 * Il ne lit pas le contenu de l'écran (canRetrieveWindowContent=false
 * dans la config) : il ne fait qu'exécuter des gestes.
 */
public class ControlService extends AccessibilityService {

    private static volatile ControlService instance;

    public static boolean isEnabled() {
        return instance != null;
    }

    public static ControlService getInstance() {
        return instance;
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
    }

    @Override
    public boolean onUnbind(android.content.Intent intent) {
        if (instance == this) instance = null;
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        if (instance == this) instance = null;
        super.onDestroy();
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        // Rien à observer : ce service exécute des gestes, il ne lit rien.
    }

    @Override
    public void onInterrupt() {
    }

    /**
     * Exécute une commande reçue de la tablette.
     * Format : {"type":"control","action":"tap","x":0.5,"y":0.5}
     *          {"action":"longpress","x":..,"y":..}
     *          {"action":"swipe","x1":..,"y1":..,"x2":..,"y2":..,"duration":300}
     *          {"action":"back"|"home"|"recents"}
     */
    public void handleControl(JSONObject msg) {
        String action = msg.optString("action", "");
        switch (action) {
            case "back":
                performGlobalAction(GLOBAL_ACTION_BACK);
                break;
            case "home":
                performGlobalAction(GLOBAL_ACTION_HOME);
                break;
            case "recents":
                performGlobalAction(GLOBAL_ACTION_RECENTS);
                break;
            case "tap":
                gesture(msg.optDouble("x", -1), msg.optDouble("y", -1),
                        msg.optDouble("x", -1), msg.optDouble("y", -1), 60);
                break;
            case "longpress":
                // Un appui maintenu ~650 ms déclenche l'appui long Android.
                gesture(msg.optDouble("x", -1), msg.optDouble("y", -1),
                        msg.optDouble("x", -1), msg.optDouble("y", -1), 650);
                break;
            case "swipe":
                long duration = msg.optLong("duration", 300);
                if (duration < 80) duration = 80;
                if (duration > 1000) duration = 1000;
                gesture(msg.optDouble("x1", -1), msg.optDouble("y1", -1),
                        msg.optDouble("x2", -1), msg.optDouble("y2", -1), duration);
                break;
            default:
                break;
        }
    }

    private void gesture(double nx1, double ny1, double nx2, double ny2, long durationMs) {
        if (nx1 < 0 || ny1 < 0 || nx2 < 0 || ny2 < 0) return;
        DisplayMetrics metrics = new DisplayMetrics();
        WindowManager wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        if (wm == null) return;
        wm.getDefaultDisplay().getRealMetrics(metrics);
        float x1 = clamp01(nx1) * metrics.widthPixels;
        float y1 = clamp01(ny1) * metrics.heightPixels;
        float x2 = clamp01(nx2) * metrics.widthPixels;
        float y2 = clamp01(ny2) * metrics.heightPixels;

        Path path = new Path();
        path.moveTo(x1, y1);
        // lineTo même pour un tap (x1==x2) : un tracé d'un seul point
        // est parfois ignoré par dispatchGesture selon les appareils.
        path.lineTo(x2, y2);
        GestureDescription gesture = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(path, 0, durationMs))
                .build();
        // Exécution immédiate, sans regroupement ni file d'attente maison.
        dispatchGesture(gesture, null, null);
    }

    private float clamp01(double v) {
        if (v < 0) return 0f;
        if (v > 1) return 1f;
        return (float) v;
    }
}
