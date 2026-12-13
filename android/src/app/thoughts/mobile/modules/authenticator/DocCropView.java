package app.thoughts.mobile.modules.authenticator;

import android.content.Context;
import android.graphics.*;
import android.view.MotionEvent;
import android.view.View;

/** Interactive 4-corner quadrilateral crop overlay with rotation and live enhancement preview. */
final class DocCropView extends View {

  private Bitmap source;
  private Bitmap displayBitmap;
  private int rotationTurns;
  private int enhanceMode = DocImageProcessor.ENHANCE_ORIGINAL;

  // 4 normalized corners in clockwise order: TL, TR, BR, BL within current rotated displayBitmap
  private final float[] corners = {0.06f, 0.08f, 0.94f, 0.08f, 0.94f, 0.92f, 0.06f, 0.92f};
  private final RectF imageRect = new RectF();
  private final Paint imgPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
  private final Paint scrimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint handleFill = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint handleStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final float density;
  private int activeHandle = -1;

  DocCropView(Context context) {
    super(context);
    density = getResources().getDisplayMetrics().density;
    scrimPaint.setColor(0x99121417);
    scrimPaint.setStyle(Paint.Style.FILL);
    linePaint.setColor(0xffffffff);
    linePaint.setStrokeWidth(2f * density);
    linePaint.setStyle(Paint.Style.STROKE);
    handleFill.setColor(0xff2c5ea8);
    handleFill.setStyle(Paint.Style.FILL);
    handleStroke.setColor(0xffffffff);
    handleStroke.setStrokeWidth(2.5f * density);
    handleStroke.setStyle(Paint.Style.STROKE);
  }

  void setBitmap(Bitmap bmp) {
    source = bmp;
    rotationTurns = 0;
    rebuildDisplayBitmap();
    resetCorners();
    invalidate();
  }

  void rotate90() {
    if (source == null) return;
    rotationTurns = (rotationTurns + 1) % 4;
    // Rotate existing normalized crop polygon 90 deg clockwise: (x, y) -> (1 - y, x)
    float[] next = new float[8];
    for (int i = 0; i < 4; i++) {
      int srcIdx = (i + 3) % 4;
      float ox = corners[srcIdx * 2];
      float oy = corners[srcIdx * 2 + 1];
      next[i * 2] = 1f - oy;
      next[i * 2 + 1] = ox;
    }
    System.arraycopy(next, 0, corners, 0, 8);
    rebuildDisplayBitmap();
    invalidate();
  }

  void setEnhanceMode(int mode) {
    enhanceMode = mode;
    if (mode == DocImageProcessor.ENHANCE_ORIGINAL) imgPaint.setColorFilter(null);
    else imgPaint.setColorFilter(new ColorMatrixColorFilter(DocImageProcessor.enhanceColorMatrix(mode)));
    invalidate();
  }

  int enhanceMode() {
    return enhanceMode;
  }

  int rotationTurns() {
    return rotationTurns;
  }

  float[] normalizedCorners() {
    return corners.clone();
  }

  void resetCorners() {
    corners[0] = 0.05f;
    corners[1] = 0.07f;
    corners[2] = 0.95f;
    corners[3] = 0.07f;
    corners[4] = 0.95f;
    corners[5] = 0.93f;
    corners[6] = 0.05f;
    corners[7] = 0.93f;
    invalidate();
  }

  void releaseBitmaps() {
    if (displayBitmap != null && displayBitmap != source) displayBitmap.recycle();
    displayBitmap = null;
    source = null;
  }

  private void rebuildDisplayBitmap() {
    if (displayBitmap != null && displayBitmap != source) displayBitmap.recycle();
    if (source == null) {
      displayBitmap = null;
      return;
    }
    displayBitmap = DocImageProcessor.rotateQuarter(source, rotationTurns);
    updateImageRect();
  }

  private void updateImageRect() {
    if (displayBitmap == null || getWidth() <= 0 || getHeight() <= 0) return;
    float pad = 16f * density;
    float availW = Math.max(1f, getWidth() - pad * 2f);
    float availH = Math.max(1f, getHeight() - pad * 2f);
    float bw = displayBitmap.getWidth();
    float bh = displayBitmap.getHeight();
    float scale = Math.min(availW / bw, availH / bh);
    float dw = bw * scale;
    float dh = bh * scale;
    float left = (getWidth() - dw) * 0.5f;
    float top = (getHeight() - dh) * 0.5f;
    imageRect.set(left, top, left + dw, top + dh);
  }

  @Override
  protected void onSizeChanged(int w, int h, int oldw, int oldh) {
    super.onSizeChanged(w, h, oldw, oldh);
    updateImageRect();
  }

  @Override
  protected void onDraw(Canvas canvas) {
    canvas.drawColor(0xff14161a);
    if (displayBitmap == null || imageRect.isEmpty()) return;
    canvas.drawBitmap(displayBitmap, null, imageRect, imgPaint);

    float[] px = new float[8];
    for (int i = 0; i < 4; i++) {
      px[i * 2] = imageRect.left + corners[i * 2] * imageRect.width();
      px[i * 2 + 1] = imageRect.top + corners[i * 2 + 1] * imageRect.height();
    }

    Path quad = new Path();
    quad.moveTo(px[0], px[1]);
    quad.lineTo(px[2], px[3]);
    quad.lineTo(px[4], px[5]);
    quad.lineTo(px[6], px[7]);
    quad.close();

    Path outer = new Path();
    outer.addRect(imageRect, Path.Direction.CW);
    outer.op(quad, Path.Op.DIFFERENCE);
    canvas.drawPath(outer, scrimPaint);
    canvas.drawPath(quad, linePaint);

    for (int i = 0; i < 4; i++) {
      float r = (i == activeHandle ? 13f : 10f) * density;
      canvas.drawCircle(px[i * 2], px[i * 2 + 1], r, handleFill);
      canvas.drawCircle(px[i * 2], px[i * 2 + 1], r, handleStroke);
    }
  }

  @Override
  public boolean onTouchEvent(MotionEvent event) {
    if (displayBitmap == null || imageRect.isEmpty()) return false;
    int action = event.getActionMasked();
    float x = event.getX();
    float y = event.getY();
    if (action == MotionEvent.ACTION_DOWN) {
      float bestDist = 34f * density;
      activeHandle = -1;
      for (int i = 0; i < 4; i++) {
        float hx = imageRect.left + corners[i * 2] * imageRect.width();
        float hy = imageRect.top + corners[i * 2 + 1] * imageRect.height();
        float d = (float) Math.hypot(x - hx, y - hy);
        if (d < bestDist) {
          bestDist = d;
          activeHandle = i;
        }
      }
      if (activeHandle >= 0) {
        getParent().requestDisallowInterceptTouchEvent(true);
        invalidate();
        return true;
      }
      return false;
    }
    if (action == MotionEvent.ACTION_MOVE && activeHandle >= 0) {
      float nx = Math.max(0f, Math.min(1f, (x - imageRect.left) / imageRect.width()));
      float ny = Math.max(0f, Math.min(1f, (y - imageRect.top) / imageRect.height()));
      corners[activeHandle * 2] = nx;
      corners[activeHandle * 2 + 1] = ny;
      invalidate();
      return true;
    }
    if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
      activeHandle = -1;
      getParent().requestDisallowInterceptTouchEvent(false);
      invalidate();
      return true;
    }
    return super.onTouchEvent(event);
  }
}
