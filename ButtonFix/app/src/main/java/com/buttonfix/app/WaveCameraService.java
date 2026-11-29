package com.buttonfix.app;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.ImageFormat;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.media.Image;
import android.media.ImageReader;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Size;
import android.view.Surface;

import java.nio.ByteBuffer;
import java.util.Collections;

/**
 * Lightweight front-camera FGS: detects vertical hand waves via luminance motion,
 * notifies ScrollAccessibilityService to inject scroll gestures.
 */
public class WaveCameraService extends Service {

    public static final String ACTION_START = "com.buttonfix.app.WAVE_CAM_START";
    public static final String ACTION_STOP = "com.buttonfix.app.WAVE_CAM_STOP";

    public interface WaveListener {
        void onWave(int direction); // +1 = up (scroll up), -1 = down
    }

    private static final String CHANNEL_ID = "wave_cam";
    private static final int NOTIF_ID = 43;
    private static final int ANALYSIS_W = 40;
    private static final int ANALYSIS_H = 30;
    private static final long WAVE_COOLDOWN_MS = 900L;
    private static final float MOTION_THRESHOLD = 12f;

    public static volatile boolean isRunning = false;
    private static volatile WaveListener listener;

    public static void setListener(WaveListener l) {
        listener = l;
    }

    private HandlerThread camThread;
    private Handler camHandler;
    private CameraDevice cameraDevice;
    private CameraCaptureSession session;
    private ImageReader imageReader;
    private String cameraId;

    private float[] prevLum;
    private long lastWaveMs = 0L;
    private final Handler mainCheck = new Handler();

    private final Runnable screenWatch = new Runnable() {
        @Override
        public void run() {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            boolean on = pm != null && pm.isInteractive();
            if (!on) {
                // Pause analysis while screen off — keep camera closed to save power
                closeCamera();
            } else if (cameraDevice == null && isRunning) {
                openCamera();
            }
            if (isRunning) mainCheck.postDelayed(this, 1500L);
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        createChannel();
        camThread = new HandlerThread("WaveCam");
        camThread.start();
        camHandler = new Handler(camThread.getLooper());
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : ACTION_START;
        if (ACTION_STOP.equals(action)) {
            stopInternal();
            return START_NOT_STICKY;
        }
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            stopInternal();
            return START_NOT_STICKY;
        }
        Notification n = buildNotification();
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA);
        } else {
            startForeground(NOTIF_ID, n);
        }
        isRunning = true;
        openCamera();
        mainCheck.removeCallbacks(screenWatch);
        mainCheck.post(screenWatch);
        return START_STICKY;
    }

    private void stopInternal() {
        isRunning = false;
        mainCheck.removeCallbacks(screenWatch);
        closeCamera();
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    private void openCamera() {
        if (cameraDevice != null) return;
        camHandler.post(() -> {
            try {
                CameraManager cm = (CameraManager) getSystemService(CAMERA_SERVICE);
                if (cm == null) return;
                cameraId = findFrontCamera(cm);
                if (cameraId == null) return;
                Size sz = chooseSmallSize(cm, cameraId);
                imageReader = ImageReader.newInstance(sz.getWidth(), sz.getHeight(),
                        ImageFormat.YUV_420_888, 2);
                imageReader.setOnImageAvailableListener(this::onImage, camHandler);
                cm.openCamera(cameraId, new CameraDevice.StateCallback() {
                    @Override
                    public void onOpened(CameraDevice camera) {
                        cameraDevice = camera;
                        startPreviewSession();
                    }
                    @Override
                    public void onDisconnected(CameraDevice camera) {
                        closeCamera();
                    }
                    @Override
                    public void onError(CameraDevice camera, int error) {
                        closeCamera();
                    }
                }, camHandler);
            } catch (SecurityException | CameraAccessException e) {
                closeCamera();
            }
        });
    }

    private String findFrontCamera(CameraManager cm) throws CameraAccessException {
        for (String id : cm.getCameraIdList()) {
            CameraCharacteristics ch = cm.getCameraCharacteristics(id);
            Integer facing = ch.get(CameraCharacteristics.LENS_FACING);
            if (facing != null && facing == CameraCharacteristics.LENS_FACING_FRONT) {
                return id;
            }
        }
        return null;
    }

    private Size chooseSmallSize(CameraManager cm, String id) throws CameraAccessException {
        CameraCharacteristics ch = cm.getCameraCharacteristics(id);
        android.hardware.camera2.params.StreamConfigurationMap map =
                ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
        Size best = new Size(320, 240);
        if (map == null) return best;
        Size[] sizes = map.getOutputSizes(ImageFormat.YUV_420_888);
        if (sizes == null || sizes.length == 0) return best;
        Size pick = sizes[0];
        int minArea = pick.getWidth() * pick.getHeight();
        for (Size s : sizes) {
            int a = s.getWidth() * s.getHeight();
            if (a >= 160 * 120 && a < minArea) {
                minArea = a;
                pick = s;
            }
        }
        // Prefer smallest >= 160x120
        Size smallestOk = null;
        int smallestArea = Integer.MAX_VALUE;
        for (Size s : sizes) {
            int a = s.getWidth() * s.getHeight();
            if (a >= 160 * 120 && a < smallestArea) {
                smallestArea = a;
                smallestOk = s;
            }
        }
        return smallestOk != null ? smallestOk : pick;
    }

    private void startPreviewSession() {
        if (cameraDevice == null || imageReader == null) return;
        try {
            Surface surface = imageReader.getSurface();
            final CaptureRequest.Builder builder =
                    cameraDevice.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
            builder.addTarget(surface);
            cameraDevice.createCaptureSession(Collections.singletonList(surface),
                    new CameraCaptureSession.StateCallback() {
                        @Override
                        public void onConfigured(CameraCaptureSession s) {
                            session = s;
                            try {
                                builder.set(CaptureRequest.CONTROL_AF_MODE,
                                        CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
                                s.setRepeatingRequest(builder.build(), null, camHandler);
                            } catch (CameraAccessException ignored) {
                            }
                        }
                        @Override
                        public void onConfigureFailed(CameraCaptureSession session) {
                            closeCamera();
                        }
                    }, camHandler);
        } catch (CameraAccessException e) {
            closeCamera();
        }
    }

    private void onImage(ImageReader reader) {
        Image image = null;
        try {
            image = reader.acquireLatestImage();
            if (image == null) return;
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm != null && !pm.isInteractive()) return;
            analyze(image);
        } catch (Exception ignored) {
        } finally {
            if (image != null) image.close();
        }
    }

    private void analyze(Image image) {
        Image.Plane yPlane = image.getPlanes()[0];
        ByteBuffer buf = yPlane.getBuffer();
        int rowStride = yPlane.getRowStride();
        int pixelStride = yPlane.getPixelStride();
        int w = image.getWidth();
        int h = image.getHeight();

        float[] lum = new float[ANALYSIS_W * ANALYSIS_H];
        for (int ay = 0; ay < ANALYSIS_H; ay++) {
            int sy = ay * h / ANALYSIS_H;
            for (int ax = 0; ax < ANALYSIS_W; ax++) {
                int sx = ax * w / ANALYSIS_W;
                int index = sy * rowStride + sx * pixelStride;
                if (index >= buf.limit()) index = buf.limit() - 1;
                int v = buf.get(index) & 0xFF;
                lum[ay * ANALYSIS_W + ax] = v;
            }
        }

        if (prevLum == null || prevLum.length != lum.length) {
            prevLum = lum;
            return;
        }

        // Vertical motion: compare top vs bottom half motion energy, and COM shift
        float topDiff = 0, botDiff = 0;
        float sumDiff = 0, weightedY = 0;
        int mid = ANALYSIS_H / 2;
        for (int ay = 0; ay < ANALYSIS_H; ay++) {
            for (int ax = 0; ax < ANALYSIS_W; ax++) {
                int i = ay * ANALYSIS_W + ax;
                float d = Math.abs(lum[i] - prevLum[i]);
                sumDiff += d;
                weightedY += d * ay;
                if (ay < mid) topDiff += d;
                else botDiff += d;
            }
        }
        prevLum = lum;

        float avg = sumDiff / lum.length;
        if (avg < MOTION_THRESHOLD) return;

        // Direction: if motion COM moves toward smaller Y (top of image) → wave up
        // Use top/bottom imbalance as proxy for vertical swipe direction
        float imbalance = (topDiff - botDiff) / Math.max(1f, topDiff + botDiff);
        // Front camera is mirrored; hand moving up tends to increase motion in upper region first.
        // Map stronger top motion to UP (+1), stronger bottom to DOWN (-1).
        int dir = 0;
        if (imbalance > 0.12f) dir = 1;
        else if (imbalance < -0.12f) dir = -1;
        if (dir == 0) return;

        long now = SystemClock.elapsedRealtime();
        if (now - lastWaveMs < WAVE_COOLDOWN_MS) return;
        lastWaveMs = now;

        WaveListener l = listener;
        if (l != null) l.onWave(dir);
    }

    private void closeCamera() {
        try {
            if (session != null) {
                session.close();
                session = null;
            }
        } catch (Exception ignored) {
        }
        try {
            if (cameraDevice != null) {
                cameraDevice.close();
                cameraDevice = null;
            }
        } catch (Exception ignored) {
        }
        try {
            if (imageReader != null) {
                imageReader.close();
                imageReader = null;
            }
        } catch (Exception ignored) {
        }
        prevLum = null;
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        NotificationChannel ch = new NotificationChannel(
                CHANNEL_ID, "ButtonFix Wave Scroll", NotificationManager.IMPORTANCE_LOW);
        ch.setShowBadge(false);
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null) nm.createNotificationChannel(ch);
    }

    private Notification buildNotification() {
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(
                this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        return b.setContentTitle("ButtonFix Wave Scroll")
                .setContentText("Front camera watching for hand waves")
                .setSmallIcon(R.drawable.ic_battery)
                .setContentIntent(pi)
                .setOngoing(true)
                .setPriority(Notification.PRIORITY_LOW)
                .build();
    }

    @Override
    public void onDestroy() {
        isRunning = false;
        mainCheck.removeCallbacks(screenWatch);
        closeCamera();
        if (camThread != null) {
            camThread.quitSafely();
            camThread = null;
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
