package ru.raketo4ka.ryadom;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.ImageFormat;
import android.graphics.Matrix;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.Image;
import android.media.ImageReader;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Size;
import android.view.Gravity;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Arrays;
import java.util.List;

/** Камера открыта только пока виден сканер. Кадры не записываются. */
public final class QrScanActivity extends Activity implements TextureView.SurfaceTextureListener {
    private static final String RESULT = "connection";
    private final Handler main = new Handler(Looper.getMainLooper());
    private TextureView preview;
    static final int RESULT_MANUAL = Activity.RESULT_FIRST_USER;
    private TextView message, errorTitle, errorText, retry;
    private android.widget.ScrollView problem;
    private CameraDevice camera;
    private ImageReader frames;
    private Surface surface;
    private HandlerThread worker;
    private boolean resumed, asking;
    private int generation;
    private Size size;
    private int orientation;

    static String[] result(Intent data) {
        String[] values = data.getStringArrayExtra(RESULT);
        return values != null && values.length == 3 ? values : null;
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON | WindowManager.LayoutParams.FLAG_SECURE);
        LinearLayout page = MenuUi.column(this);
        page.setBackgroundColor(Ui.BG);
        int p = Ui.dp(this, 16);
        int top = Ui.dp(this, 8);
        page.setPadding(p, top, p, p);
        Insets.listen(page, (l, t, r, b, ime) -> page.setPadding(l + p, t + top, r + p, b + p));
        MenuUi.title(page, "Сканировать QR-код", this::finish, null);
        FrameLayout area = new FrameLayout(this);
        page.addView(area, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout live = MenuUi.column(this);
        area.addView(live, new FrameLayout.LayoutParams(-1, -1));
        FrameLayout box = new FrameLayout(this);
        live.addView(box, new LinearLayout.LayoutParams(-1, 0, 1));
        FrameLayout square = new FrameLayout(this);
        square.setBackground(Ui.roundStroke(Ui.SURFACE, Ui.ACCENT, Ui.dp(this, 2), Ui.dp(this, 18)));
        square.setClipToOutline(true);
        box.addView(square, new FrameLayout.LayoutParams(1, 1, Gravity.CENTER));
        box.addOnLayoutChangeListener((v, x, y, r, b, ox, oy, or, ob) -> {
            int n = Math.max(1, Math.min(Math.min(r - x, b - y - p), Ui.dp(this, 440)));
            if (square.getLayoutParams().width != n)
                square.setLayoutParams(new FrameLayout.LayoutParams(n, n, Gravity.CENTER));
        });
        preview = new TextureView(this);
        preview.setSurfaceTextureListener(this);
        FrameLayout.LayoutParams cameraArea = new FrameLayout.LayoutParams(-1, -1);
        int edge = Ui.dp(this, 3);
        cameraArea.setMargins(edge, edge, edge, edge);
        square.addView(preview, cameraArea);
        message = Ui.text(this, "", 15, Ui.TEXT2, false);
        message.setGravity(Gravity.CENTER);
        message.setPadding(0, 0, 0, p);
        message.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        live.addView(message, MenuUi.lp(-1, -2));

        // Оставляем TextureView подключённым для повторного запуска после выдачи разрешения.
        problem = new android.widget.ScrollView(this);
        problem.setBackgroundColor(Ui.BG);
        problem.setFillViewport(true);
        problem.setVisibility(View.GONE);
        LinearLayout error = MenuUi.column(this);
        error.setGravity(Gravity.CENTER_VERTICAL);
        MenuUi.gap(error, 12);
        LinearLayout card = MenuUi.card(error);
        card.setPadding(p, p, p, p);
        errorTitle = Ui.text(this, "", 18, Ui.TEXT, true);
        errorTitle.setCompoundDrawablePadding(Ui.dp(this, 10));
        errorTitle.setCompoundDrawablesRelative(Ui.icon(this, R.drawable.ic_scan_qr, Ui.ACCENT_TEXT, Ui.dp(this, 24)), null, null, null);
        errorTitle.setGravity(Gravity.CENTER_VERTICAL);
        card.addView(errorTitle, MenuUi.lp(-1, -2));
        MenuUi.gap(card, 10);
        errorText = Ui.text(this, "", 15, Ui.TEXT2, false);
        errorText.setLineSpacing(0, 1.12f);
        errorText.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        card.addView(errorText, MenuUi.lp(-1, -2));
        MenuUi.gap(card, 16);
        retry = Ui.button(this, "Повторить", true);
        card.addView(retry, MenuUi.lp(-1, -2));
        MenuUi.gap(error, 12);
        problem.addView(error);
        area.addView(problem, new FrameLayout.LayoutParams(-1, -1));
        TextView manual = Ui.button(this, "Ввести адрес вручную", false);
        manual.setOnClickListener(v -> {
            setResult(RESULT_MANUAL);
            finish();
        });
        page.addView(manual, MenuUi.lp(-1, -2));
        setContentView(page);
        if (state == null && !permission()) ask();
    }

    private boolean permission() {
        return checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
    }

    private void ask() {
        asking = true;
        requestPermissions(new String[]{Manifest.permission.CAMERA}, 1);
    }

    @Override public void onRequestPermissionsResult(int code, String[] names, int[] results) {
        super.onRequestPermissionsResult(code, names, results);
        asking = false;
        startPreview();
    }

    @Override protected void onResume() { super.onResume(); resumed = true; startPreview(); }
    @Override protected void onPause() { resumed = false; closeCamera(); super.onPause(); }
    @Override public void onSurfaceTextureAvailable(SurfaceTexture t, int w, int h) { startPreview(); }
    @Override public void onSurfaceTextureSizeChanged(SurfaceTexture t, int w, int h) { transform(); }
    @Override public void onSurfaceTextureUpdated(SurfaceTexture t) { }
    @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture t) { closeCamera(); return true; }

    private void closeCamera() {
        generation++;
        if (camera != null) { camera.close(); camera = null; }
        if (surface != null) { surface.release(); surface = null; }
        if (frames != null) {
            ImageReader old = frames;
            frames = null;
            old.setOnImageAvailableListener(null, null);
            // Не освобождаем буфер, пока декодер читает его на своём потоке.
            new Handler(worker.getLooper()).post(old::close);
        }
        if (worker != null) { worker.quitSafely(); worker = null; }
    }

    private void fail(int id) {
        if (id != generation) return;
        closeCamera();
        problem("Камера недоступна", "Закрой другие приложения, которые используют камеру, и попробуй снова.",
                "Повторить", this::startPreview);
    }

    private static Size choose(StreamConfigurationMap map) {
        if (map == null || map.getOutputSizes(SurfaceTexture.class) == null
                || map.getOutputSizes(ImageFormat.YUV_420_888) == null) return null;
        List<Size> previewSizes = Arrays.asList(map.getOutputSizes(SurfaceTexture.class));
        Size best = null;
        for (Size s : map.getOutputSizes(ImageFormat.YUV_420_888)) {
            if (s.getWidth() > 1280 || s.getHeight() > 960 || !previewSizes.contains(s)) continue;
            if (best == null || s.getHeight() > best.getHeight()) best = s;
        }
        return best;
    }

    @SuppressWarnings("deprecation")
    private void transform() {
        if (size == null) return;
        int rotation = getWindowManager().getDefaultDisplay().getRotation() * 90;
        float shape = (float) size.getWidth() / size.getHeight();
        Matrix m = new Matrix();
        float cx = preview.getWidth() / 2f, cy = preview.getHeight() / 2f;
        m.setRotate(-rotation, cx, cy);
        if ((orientation - rotation) % 180 == 0) m.postScale(shape, 1f, cx, cy);
        else m.postScale(1f, shape, cx, cy);
        preview.setTransform(m);
    }

    private void problem(String title, String detail, String action, Runnable run) {
        errorTitle.setText(title);
        errorText.setText(detail);
        retry.setText(action);
        retry.setOnClickListener(v -> run.run());
        problem.setVisibility(View.VISIBLE);
        problem.scrollTo(0, 0);
        message.setVisibility(View.GONE);
    }

    private void startPreview() {
        if (!resumed || asking || worker != null || isFinishing()) return;
        if (!permission()) {
            boolean again = shouldShowRequestPermissionRationale(Manifest.permission.CAMERA);
            problem("Нужен доступ к камере",
                    "Разреши доступ, чтобы считать QR-код с экрана ПК. Без камеры можно ввести адрес вручную.",
                    again ? "Разрешить доступ" : "Настройки приложения", () -> {
                if (again) ask();
                else try {
                    startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName())));
                } catch (RuntimeException unavailable) {
                    errorText.setText("В настройках телефона открой «Приложения» → «Компьютер рядом» → «Разрешения» → «Камера».");
                }
            });
            return;
        }
        if (!preview.isAvailable()) return;
        problem.setVisibility(View.GONE);
        message.setVisibility(View.VISIBLE);
        message.setText("Помести QR-код из окна «Компьютер рядом» в рамку целиком.");
        int id = ++generation;
        try {
            CameraManager manager = getSystemService(CameraManager.class);
            String selected = null;
            for (String name : manager.getCameraIdList()) {
                CameraCharacteristics c = manager.getCameraCharacteristics(name);
                Size supported = choose(c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP));
                if (supported == null) continue;
                size = supported;
                selected = name;
                orientation = c.get(CameraCharacteristics.SENSOR_ORIENTATION);
                if (Integer.valueOf(CameraCharacteristics.LENS_FACING_BACK).equals(c.get(CameraCharacteristics.LENS_FACING))) break;
            }
            if (selected == null) { fail(id); return; }
            transform();
            SurfaceTexture texture = preview.getSurfaceTexture();
            texture.setDefaultBufferSize(size.getWidth(), size.getHeight());
            surface = new Surface(texture);
            worker = new HandlerThread("ryadom-qr");
            worker.start();
            frames = ImageReader.newInstance(size.getWidth(), size.getHeight(), ImageFormat.YUV_420_888, 3);
            frames.setOnImageAvailableListener(new Decode(id), new Handler(worker.getLooper()));
            manager.openCamera(selected, new CameraDevice.StateCallback() {
                @Override public void onOpened(CameraDevice device) {
                    if (generation != id) { device.close(); return; }
                    camera = device;
                    stream(id);
                }
                @Override public void onError(CameraDevice device, int error) { device.close(); fail(id); }
                @Override public void onDisconnected(CameraDevice device) { device.close(); fail(id); }
            }, main);
        } catch (CameraAccessException | RuntimeException e) { fail(id); }
    }

    @SuppressWarnings("deprecation")
    private void stream(int id) {
        try {
            Surface yuv = frames.getSurface();
            CaptureRequest.Builder b = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
            b.addTarget(surface);
            b.addTarget(yuv);
            camera.createCaptureSession(Arrays.asList(surface, yuv), new CameraCaptureSession.StateCallback() {
                @Override public void onConfigured(CameraCaptureSession session) {
                    if (id != generation) { session.close(); return; }
                    try { session.setRepeatingRequest(b.build(), null, main); }
                    catch (CameraAccessException | RuntimeException e) { fail(id); }
                }
                @Override public void onConfigureFailed(CameraCaptureSession session) { fail(id); }
            }, main);
        } catch (CameraAccessException | RuntimeException e) { fail(id); }
    }

    private final class Decode implements ImageReader.OnImageAvailableListener {
        private final int id;
        private final ScanQr decoder = new ScanQr();
        private long next;
        Decode(int id) { this.id = id; }
        @Override public void onImageAvailable(ImageReader reader) {
            try (Image frame = reader.acquireLatestImage()) {
                if (frame == null || SystemClock.elapsedRealtime() < next) return;
                next = SystemClock.elapsedRealtime() + 140;
                Image.Plane plane = frame.getPlanes()[0];
                String text = decoder.decode(plane.getBuffer(), frame.getWidth(), frame.getHeight(), plane.getRowStride());
                if (text == null) return;
                String[] link = ScanQr.parse(text);
                main.post(() -> {
                    if (id != generation || isFinishing()) return;
                    if (link == null) {
                        message.setText("Нужен QR-код для входа с экрана компьютера. Попробуй другой код.");
                        return;
                    }
                    closeCamera();
                    setResult(RESULT_OK, new Intent().putExtra(RESULT, link));
                    finish();
                });
            } catch (RuntimeException ignored) { /* Повреждённый кадр пропускаем. */ }
        }
    }
}
