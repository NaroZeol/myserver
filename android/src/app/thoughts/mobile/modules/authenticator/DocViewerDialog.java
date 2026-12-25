package app.thoughts.mobile.modules.authenticator;

import android.app.Dialog;
import android.content.Context;
import android.graphics.*;
import android.view.*;
import android.widget.*;
import app.thoughts.mobile.core.Ui;

/** Full-screen FLAG_SECURE viewer with pinch/drag zoom for decrypted document scans. */
final class DocViewerDialog {

  private static final class ZoomImageView extends View {
    private final Bitmap bitmap;
    private final Matrix matrix = new Matrix();
    private final Matrix base = new Matrix();
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final android.view.ScaleGestureDetector scaler;
    private float lastX, lastY;
    private boolean dragging;
    private long lastTapAt;

    ZoomImageView(Context context, Bitmap bitmap) {
      super(context);
      this.bitmap = bitmap;
      scaler =
          new android.view.ScaleGestureDetector(
              context,
              new android.view.ScaleGestureDetector.SimpleOnScaleGestureListener() {
                public boolean onScale(android.view.ScaleGestureDetector detector) {
                  float[] vals = new float[9];
                  matrix.getValues(vals);
                  float currentScale = vals[Matrix.MSCALE_X];
                  float baseVals[] = new float[9];
                  base.getValues(baseVals);
                  float minScale = Math.max(0.1f, baseVals[Matrix.MSCALE_X]);
                  float factor = detector.getScaleFactor();
                  float target = Math.max(minScale, Math.min(minScale * 4.5f, currentScale * factor));
                  float applied = target / Math.max(0.0001f, currentScale);
                  matrix.postScale(applied, applied, detector.getFocusX(), detector.getFocusY());
                  clampTranslation();
                  invalidate();
                  return true;
                }
              });
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
      super.onSizeChanged(w, h, oldw, oldh);
      resetFit();
    }

    private void resetFit() {
      if (bitmap == null || getWidth() <= 0 || getHeight() <= 0) return;
      float vw = getWidth(), vh = getHeight();
      float bw = bitmap.getWidth(), bh = bitmap.getHeight();
      float s = Math.min(vw / bw, vh / bh);
      base.reset();
      base.postScale(s, s);
      base.postTranslate((vw - bw * s) * 0.5f, (vh - bh * s) * 0.5f);
      matrix.set(base);
      invalidate();
    }

    private void clampTranslation() {
      if (bitmap == null) return;
      RectF r = new RectF(0, 0, bitmap.getWidth(), bitmap.getHeight());
      matrix.mapRect(r);
      float dx = 0, dy = 0;
      if (r.width() <= getWidth()) dx = getWidth() * 0.5f - r.centerX();
      else if (r.left > 0) dx = -r.left;
      else if (r.right < getWidth()) dx = getWidth() - r.right;

      if (r.height() <= getHeight()) dy = getHeight() * 0.5f - r.centerY();
      else if (r.top > 0) dy = -r.top;
      else if (r.bottom < getHeight()) dy = getHeight() - r.bottom;
      matrix.postTranslate(dx, dy);
    }

    @Override
    protected void onDraw(Canvas canvas) {
      canvas.drawColor(0xff0f1115);
      if (bitmap != null && !bitmap.isRecycled()) canvas.drawBitmap(bitmap, matrix, paint);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
      scaler.onTouchEvent(event);
      int action = event.getActionMasked();
      if (action == MotionEvent.ACTION_DOWN) {
        long now = android.os.SystemClock.elapsedRealtime();
        if (now - lastTapAt < 260) {
          resetFit();
          lastTapAt = 0;
        } else {
          lastTapAt = now;
        }
        lastX = event.getX();
        lastY = event.getY();
        dragging = !scaler.isInProgress();
      } else if (action == MotionEvent.ACTION_MOVE && dragging && !scaler.isInProgress()) {
        matrix.postTranslate(event.getX() - lastX, event.getY() - lastY);
        clampTranslation();
        lastX = event.getX();
        lastY = event.getY();
        invalidate();
      } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
        dragging = false;
      }
      return true;
    }
  }

  static Dialog show(
      Context ctx,
      Ui ui,
      String title,
      Bitmap bitmap,
      Runnable onWatermarkShare,
      java.util.function.Consumer<Dialog> showHost) {
    Dialog dialog = new Dialog(ctx, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
    dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
    if (dialog.getWindow() != null) {
      app.thoughts.mobile.core.PrivacySettings.applySecureFlag(ctx, dialog.getWindow());
    }
    LinearLayout root = new LinearLayout(ctx);
    root.setOrientation(LinearLayout.VERTICAL);
    root.setBackgroundColor(0xff0f1115);

    LinearLayout bar = new LinearLayout(ctx);
    bar.setGravity(Gravity.CENTER_VERTICAL);
    bar.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10));
    bar.setBackgroundColor(0xe016181e);

    TextView closeBtn = ui.text("关闭", 14, 0xffffffff);
    closeBtn.setPadding(ui.dp(10), ui.dp(8), ui.dp(10), ui.dp(8));
    closeBtn.setOnClickListener(v -> dialog.dismiss());
    bar.addView(closeBtn);

    TextView titleTv = ui.text(title, 15, 0xffffffff);
    titleTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    titleTv.setGravity(Gravity.CENTER);
    titleTv.setSingleLine(true);
    titleTv.setEllipsize(android.text.TextUtils.TruncateAt.END);
    bar.addView(titleTv, new LinearLayout.LayoutParams(0, -2, 1));

    if (onWatermarkShare != null) {
      TextView shareBtn = ui.text("水印分享", 14, 0xff7ec8a7);
      shareBtn.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
      shareBtn.setPadding(ui.dp(10), ui.dp(8), ui.dp(10), ui.dp(8));
      shareBtn.setOnClickListener(
          v -> {
            dialog.dismiss();
            onWatermarkShare.run();
          });
      bar.addView(shareBtn);
    }

    root.addView(bar, new LinearLayout.LayoutParams(-1, -2));
    root.addView(new ZoomImageView(ctx, bitmap), new LinearLayout.LayoutParams(-1, 0, 1));
    dialog.setContentView(root);
    dialog.setOnDismissListener(
        d -> {
          if (bitmap != null && !bitmap.isRecycled()) bitmap.recycle();
        });
    showHost.accept(dialog);
    return dialog;
  }
}
