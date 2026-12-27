package io.github.louskyfly.castecran;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.widget.FrameLayout;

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

    /** Sortie de l'écran noir total par double toucher sur le téléphone. */
    public interface BlackExitListener {
        void onBlackExitRequested();
    }

    private static volatile BlackExitListener blackExitListener;

    public static void setBlackExitListener(BlackExitListener listener) {
        blackExitListener = listener;
    }

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    // Volatile : lus depuis le fil MQTT (commandes tablette),
    // écrits depuis le fil principal (voile).
    private volatile View blackOverlay;
    private volatile WindowManager.LayoutParams blackParams;
    private volatile boolean blackOverlayOn = false;
    private long lastBlackTapAt = 0;
    private volatile int gestureGeneration = 0;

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
        setBlackOverlay(false);
        if (instance == this) instance = null;
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        setBlackOverlay(false);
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
     * Écran noir total, meilleure voie sans root : un voile d'accessibilité
     * transparent plein écran. Transparent, donc la capture MediaProjection
     * continue de voir l'appli dessous et la tablette garde l'image.
     * Mais sa fenêtre impose screenBrightness = minimum absolu au panneau
     * physique, et elle consomme toutes les touches du téléphone.
     * Pendant un geste venu de la tablette, elle devient non tactile le
     * temps du geste, puis rebloque. Double toucher téléphone = sortie.
     * Un vrai écran éteint reste impossible : Android coupe la capture.
     */
    public void setBlackOverlay(boolean on) {
        mainHandler.post(() -> {
            if (on == blackOverlayOn && (blackOverlay != null) == on) return;
            WindowManager wm = (WindowManager) getSystemService(WINDOW_SERVICE);
            if (wm == null) return;
            if (on) {
                if (blackOverlay != null) { blackOverlayOn = true; return; }
                FrameLayout view = new FrameLayout(this);
                view.setBackgroundColor(0x00000000);
                view.setOnTouchListener((v, event) -> {
                    if (event.getAction() == MotionEvent.ACTION_DOWN) {
                        long now = SystemClock.uptimeMillis();
                        if (now - lastBlackTapAt < 380) {
                            lastBlackTapAt = 0;
                            BlackExitListener listener = blackExitListener;
                            if (listener != null) listener.onBlackExitRequested();
                        } else {
                            lastBlackTapAt = now;
                        }
                    }
                    return true; // touches du téléphone ignorées
                });
                WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                        WindowManager.LayoutParams.MATCH_PARENT,
                        WindowManager.LayoutParams.MATCH_PARENT,
                        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                                | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                                | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                        PixelFormat.TRANSLUCENT);
                params.gravity = Gravity.TOP | Gravity.START;
                params.screenBrightness = 0f; // minimum absolu du panneau
                params.buttonBrightness = 0f;
                try {
                    wm.addView(view, params);
                    blackOverlay = view;
                    blackParams = params;
                    blackOverlayOn = true;
                } catch (Exception e) {
                    blackOverlay = null;
                    blackParams = null;
                    blackOverlayOn = false;
                }
            } else {
                blackOverlayOn = false;
                if (blackOverlay != null) {
                    try { wm.removeView(blackOverlay); } catch (Exception ignored) {}
                    blackOverlay = null;
                    blackParams = null;
                }
            }
        });
    }

    public boolean isBlackOverlayOn() {
        return blackOverlayOn;
    }

    /**
     * Exécute un geste de la tablette, voile noir ou pas, sans jamais
     * le perdre. Sans voile : dispatch immédiat. Avec voile : le geste
     * est dispatché dans le même passage du fil principal, APRÈS avoir
     * rendu le voile non tactile. Avant, le voile devenait non tactile
     * en asynchrone pendant que le geste partait tout de suite : le
     * geste tapait dans le voile, qui le consommait — course perdue à
     * tous les coups quand le processeur est ralenti (économie
     * d'énergie, mode éco vidéo). Aucune attente d'image : le geste
     * part dès le prochain tour du fil principal, puis le voile
     * rebloque les touches du téléphone.
     */
    private void dispatchRemoteGesture(GestureDescription gesture, long durationMs) {
        if (!blackOverlayOn || blackOverlay == null || blackParams == null) {
            dispatchGesture(gesture, null, null);
            return;
        }
        final int generation = ++gestureGeneration;
        mainHandler.post(() -> {
            WindowManager wm = (WindowManager) getSystemService(WINDOW_SERVICE);
            if (wm != null && blackOverlay != null && blackParams != null) {
                blackParams.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
                try { wm.updateViewLayout(blackOverlay, blackParams); } catch (Exception ignored) {}
            }
            // Geste dispatché seulement une fois le voile traversable,
            // dans le même passage : impossible qu'il tape dans le voile.
            dispatchGesture(gesture, null, null);
            mainHandler.postDelayed(() -> {
                if (generation != gestureGeneration) return;
                if (!blackOverlayOn || blackOverlay == null || blackParams == null) return;
                WindowManager wm2 = (WindowManager) getSystemService(WINDOW_SERVICE);
                if (wm2 == null) return;
                blackParams.flags &= ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
                try { wm2.updateViewLayout(blackOverlay, blackParams); } catch (Exception ignored) {}
            }, durationMs + 140);
        });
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
        // Écran noir total : le voile est rendu traversable avant le
        // dispatch, dans le même passage, puis rebloque (voir ci-dessus).
        dispatchRemoteGesture(gesture, durationMs);
    }

    private float clamp01(double v) {
        if (v < 0) return 0f;
        if (v > 1) return 1f;
        return (float) v;
    }
}
