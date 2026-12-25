package app.thoughts.mobile.modules.authenticator;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.ImageFormat;
import android.hardware.Camera;
import android.os.Bundle;
import android.view.*;
import android.widget.*;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/** Camera owns only preview frames; decoded secrets go straight to the in-memory import batch. */
@SuppressWarnings("deprecation")
final class QrCamera extends Dialog implements SurfaceHolder.Callback {
  private final Activity activity;
  private final Consumer<String> decoded;
  private final ExecutorService worker = Executors.newSingleThreadExecutor();
  private final AtomicBoolean decoding = new AtomicBoolean();
  private Camera camera;
  private TextView status;
  private boolean closed;
  private String last = "";
  private long nextFrame;

  QrCamera(Activity activity, Consumer<String> decoded) {
    super(activity);
    this.activity = activity;
    this.decoded = decoded;
  }

  protected void onCreate(Bundle state) {
    super.onCreate(state);
    app.thoughts.mobile.core.PrivacySettings.applySecureFlag(activity, getWindow());
    LinearLayout layout = new LinearLayout(activity);
    layout.setOrientation(LinearLayout.VERTICAL);
    layout.setBackgroundColor(0xff141414);
    SurfaceView preview = new SurfaceView(activity);
    preview.getHolder().addCallback(this);
    layout.addView(preview, new LinearLayout.LayoutParams(-1, 0, 1));
    status = new TextView(activity);
    status.setTextColor(0xffffffff);
    status.setTextSize(16);
    status.setPadding(24, 24, 24, 24);
    status.setText("对准 2FA 二维码");
    layout.addView(status);
    Button cancel = new Button(activity);
    cancel.setText("完成扫描");
    cancel.setOnClickListener(v -> dismiss());
    layout.addView(cancel);
    setContentView(layout);
    getWindow().setLayout(-1, -1);
    setOnDismissListener(d -> close());
  }

  void progress(String text) {
    if (status != null) status.setText(text);
  }

  public void surfaceCreated(SurfaceHolder holder) {
    open(holder);
  }

  public void surfaceChanged(SurfaceHolder holder, int format, int w, int h) {}

  public void surfaceDestroyed(SurfaceHolder holder) {
    release();
  }

  private void open(SurfaceHolder holder) {
    try {
      int id = 0;
      Camera.CameraInfo info = new Camera.CameraInfo();
      for (int i = 0; i < Camera.getNumberOfCameras(); i++) {
        Camera.getCameraInfo(i, info);
        if (info.facing == Camera.CameraInfo.CAMERA_FACING_BACK) {
          id = i;
          break;
        }
      }
      Camera.getCameraInfo(id, info);
      camera = Camera.open(id);
      Camera.Parameters parameters = camera.getParameters();
      List<Camera.Size> sizes = parameters.getSupportedPreviewSizes();
      Camera.Size best = null;
      for (Camera.Size size : sizes)
        if (size.width <= 1280
            && size.height <= 960
            && (best == null || size.width * size.height > best.width * best.height)) best = size;
      if (best != null) parameters.setPreviewSize(best.width, best.height);
      parameters.setPreviewFormat(ImageFormat.NV21);
      List<String> focus = parameters.getSupportedFocusModes();
      if (focus != null && focus.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE))
        parameters.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);
      camera.setParameters(parameters);
      int rotation = activity.getWindowManager().getDefaultDisplay().getRotation();
      int degrees = rotation * 90;
      camera.setDisplayOrientation(
          info.facing == Camera.CameraInfo.CAMERA_FACING_FRONT
              ? (360 - (info.orientation + degrees) % 360) % 360
              : (info.orientation - degrees + 360) % 360);
      camera.setPreviewDisplay(holder);
      camera.setPreviewCallback(
          (data, device) -> {
            long now = android.os.SystemClock.elapsedRealtime();
            if (closed || now < nextFrame || !decoding.compareAndSet(false, true)) return;
            nextFrame = now + 350;
            Camera.Size size = device.getParameters().getPreviewSize();
            byte[] y = Arrays.copyOf(data, size.width * size.height);
            worker.execute(
                () -> {
                  String text;
                  try {
                    text = QrImages.frame(y, size.width, size.height);
                  } finally {
                    Arrays.fill(y, (byte) 0);
                    decoding.set(false);
                  }
                  if (text != null)
                    activity.runOnUiThread(
                        () -> {
                          if (!closed && !text.equals(last)) {
                            last = text;
                            decoded.accept(text);
                          }
                        });
                });
          });
      camera.startPreview();
    } catch (Exception e) {
      release();
      progress("相机不可用，可改为从图片导入");
    }
  }

  private void release() {
    if (camera != null) {
      try {
        camera.setPreviewCallback(null);
        camera.stopPreview();
      } catch (Exception ignored) {
      }
      camera.release();
      camera = null;
    }
  }

  private void close() {
    closed = true;
    last = "";
    release();
    worker.shutdown();
  }
}
