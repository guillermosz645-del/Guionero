package mx.guillermo.gestos;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.Size;
import android.view.Display;
import androidx.annotation.NonNull;
import androidx.camera.core.CameraInfo;
import androidx.camera.core.CameraSelector;
import androidx.camera.core.ImageAnalysis;
import androidx.camera.core.ImageProxy;
import androidx.camera.core.resolutionselector.ResolutionSelector;
import androidx.camera.core.resolutionselector.ResolutionStrategy;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleOwner;
import androidx.lifecycle.LifecycleRegistry;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.mediapipe.framework.image.BitmapImageBuilder;
import com.google.mediapipe.framework.image.MPImage;
import com.google.mediapipe.tasks.components.containers.Landmark;
import com.google.mediapipe.tasks.components.containers.NormalizedLandmark;
import com.google.mediapipe.tasks.core.BaseOptions;
import com.google.mediapipe.tasks.vision.core.RunningMode;
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker;
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker;
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarkerResult;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import mx.guillermo.gestos.core.GazeFeatures;

/** Camara frontal y deteccion de cara y mano. Cada imagen se analiza en memoria y se descarta. */
final class Tracker implements LifecycleOwner {
    static final class Frame {
        long t; float w, h;
        boolean face;
        double closeness; // que tan cerca esta la cara
        double[][] gaze; // null si no hay cara o parpadeas
        float[][] hand;  // null si no hay mano
        float[][] world; // la misma mano en metros
        long ms;         // lo que tardo el analisis
    }
    interface Listener { void onFrame(Frame f); void onError(String msg); }

    private final Context ctx;
    private final int cameraIndex;
    private final boolean useFace, useHand;
    private final Listener out;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final LifecycleRegistry life = new LifecycleRegistry(this);
    private final Display display;
    private ProcessCameraProvider provider;
    private ImageAnalysis analysis;
    private FaceLandmarker faces;
    private HandLandmarker hands;
    private GazeNet net;
    private long lastT;
    private volatile boolean closed;

    Tracker(Context ctx, int cameraIndex, boolean useFace, boolean useHand, Listener out) {
        this.ctx = ctx; this.cameraIndex = cameraIndex; this.useFace = useFace; this.useHand = useHand; this.out = out;
        display = ctx.getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
    }

    @NonNull @Override public Lifecycle getLifecycle() { return life; }

    void start() {
        life.handleLifecycleEvent(Lifecycle.Event.ON_RESUME);
        worker.execute(() -> {
            try {
                if (useFace) faces = FaceLandmarker.createFromOptions(ctx, FaceLandmarker.FaceLandmarkerOptions.builder()
                        .setBaseOptions(BaseOptions.builder().setModelAssetPath("face_landmarker.task").build())
                        .setRunningMode(RunningMode.VIDEO).setNumFaces(1).build());
                if (useHand) hands = HandLandmarker.createFromOptions(ctx, HandLandmarker.HandLandmarkerOptions.builder()
                        .setBaseOptions(BaseOptions.builder().setModelAssetPath("hand_landmarker.task").build())
                        .setRunningMode(RunningMode.VIDEO).setNumHands(1)
                        .setMinHandDetectionConfidence(0.5f).setMinTrackingConfidence(0.5f).build());
                if (useFace) net = new GazeNet(ctx);
            } catch (Exception e) { fail("No cargo el modelo", e); }
        });
        ListenableFuture<ProcessCameraProvider> f = ProcessCameraProvider.getInstance(ctx);
        f.addListener(() -> {
            if (closed) return;
            try {
                provider = f.get();
                bind();
            } catch (Exception e) { fail("No abrio la camara", e); }
        }, ctx.getMainExecutor());
    }

    private void bind() {
        List<CameraInfo> front = new ArrayList<>();
        for (CameraInfo c : provider.getAvailableCameraInfos())
            if (c.getLensFacing() == CameraSelector.LENS_FACING_FRONT) front.add(c);
        if (front.isEmpty()) { out.onError("No encontre camara frontal"); return; }
        analysis = new ImageAnalysis.Builder()
                .setResolutionSelector(new ResolutionSelector.Builder().setResolutionStrategy(new ResolutionStrategy(
                        new Size(1280, 960), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)).build())
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setTargetRotation(display.getRotation()).build();
        analysis.setAnalyzer(worker, this::analyze);
        provider.bindToLifecycle(this, front.get(cameraIndex % front.size()).getCameraSelector(), analysis);
    }

    /** Llamar cuando gira la pantalla. */
    void updateRotation() { if (analysis != null) analysis.setTargetRotation(display.getRotation()); }

    private void analyze(ImageProxy img) {
        long now = android.os.SystemClock.uptimeMillis();
        Bitmap b;
        try (ImageProxy i = img) {
            if (closed) return;
            Bitmap raw = i.toBitmap();
            Matrix m = new Matrix();
            m.postRotate(i.getImageInfo().getRotationDegrees());
            b = Bitmap.createBitmap(raw, 0, 0, raw.getWidth(), raw.getHeight(), m, false);
        }
        try {
            MPImage mp = new BitmapImageBuilder(b).build();
            Frame f = new Frame();
            f.t = lastT = Math.max(lastT + 1, now);
            f.w = b.getWidth(); f.h = b.getHeight();
            if (faces != null) {
                float[][] p = points(faces.detectForVideo(mp, f.t).faceLandmarks(), f.w, f.h);
                f.face = p != null;
                if (p != null) f.closeness = GazeFeatures.closeness(p, f.w);
                if (p != null && p.length >= 478 && !GazeFeatures.blink(p)) {
                    double[] d = net.run(b, p);
                    if (d != null) f.gaze = new double[][]{d, GazeFeatures.summary(p, f.w, f.h), GazeFeatures.eyes(p), GazeFeatures.head(p, f.w, f.h)};
                }
            }
            if (hands != null) {
                HandLandmarkerResult r = hands.detectForVideo(mp, f.t);
                f.hand = points(r.landmarks(), f.w, f.h);
                if (f.hand != null && !r.worldLandmarks().isEmpty()) {
                    List<Landmark> l = r.worldLandmarks().get(0);
                    f.world = new float[l.size()][];
                    // Espejo: tu derecha es la derecha de la pantalla.
                    for (int i = 0; i < f.world.length; i++) f.world[i] = new float[]{-l.get(i).x(), l.get(i).y(), l.get(i).z()};
                }
                if (f.hand != null) for (float[] q : f.hand) q[0] = f.w - q[0];
            }
            f.ms = android.os.SystemClock.uptimeMillis() - now;
            main.post(() -> { if (!closed) out.onFrame(f); });
        } catch (Exception e) { fail("Fallo el analisis", e); }
    }

    private static float[][] points(List<List<NormalizedLandmark>> all, float w, float h) {
        if (all.isEmpty()) return null;
        List<NormalizedLandmark> l = all.get(0);
        float[][] p = new float[l.size()][];
        for (int i = 0; i < p.length; i++) p[i] = new float[]{l.get(i).x() * w, l.get(i).y() * h};
        return p;
    }

    private void fail(String msg, Exception e) {
        Log.e("Gestos", msg, e);
        main.post(() -> { if (!closed) out.onError(msg + ": " + e.getMessage()); });
    }

    void close() {
        if (closed) return;
        closed = true;
        if (provider != null && analysis != null) provider.unbind(analysis);
        life.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY);
        worker.execute(() -> { if (faces != null) faces.close(); if (hands != null) hands.close();
            try { if (net != null) net.close(); } catch (Exception e) { Log.w("Gestos", e); } });
        worker.shutdown();
    }
}
