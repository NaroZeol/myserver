package app.thoughts.mobile.modules.authenticator;

import android.content.Context;
import android.graphics.*;
import android.view.MotionEvent;
import android.view.View;

/** Traditional axis-aligned rectangular crop box with corner/edge handles, pan, rotation, and reset. */
final class DocCropView extends View {

  private static final float MIN_BOX = 0.08f;

  private static final int DRAG_NONE = 0;
  private static final int DRAG_TL = 1, DRAG_TR = 2, DRAG_BR = 3, DRAG_BL = 4;
  private static final int DRAG_LEFT = 5, DRAG_TOP = 6, DRAG_RIGHT = 7, DRAG_BOTTOM = 8;
  private static final int DRAG_MOVE = 9;

  private Bitmap source;
  private Bitmap displayBitmap;
  private int rotationTurns;
  private int enhanceMode = DocImageProcessor.ENHANCE_ORIGINAL;

  private final RectF crop = new RectF(0.05f, 0.07f, 0.95f, 0.93f);
  private final RectF imageRect = new RectF();
  private final Paint imgPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
  private final Paint scrimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint bracketPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final float density;

  private int dragMode = DRAG_NONE;
  private float lastX, lastY;

  DocCropView(Context context) {
    super(context);
    density = getResources().getDisplayMetrics().density;
    scrimPaint.setColor(0x9e121417);
    scrimPaint.setStyle(Paint.Style.FILL);
    borderPaint.setColor(0xd8ffffff);
    borderPaint.setStrokeWidth(1.5f * density);
    borderPaint.setStyle(Paint.Style.STROKE);
    gridPaint.setColor(0x58ffffff);
    gridPaint.setStrokeWidth(1f * density);
    gridPaint.setStyle(Paint.Style.STROKE);
    bracketPaint.setColor(0xffffffff);
    bracketPaint.setStrokeWidth(3.5f * density);
    bracketPaint.setStrokeCap(Paint.Cap.ROUND);
    bracketPaint.setStrokeJoin(Paint.Join.ROUND);
    bracketPaint.setStyle(Paint.Style.STROKE);
  }

  void setBitmap(Bitmap bmp) {
    source = bmp;
    rotationTurns = 0;
    enhanceMode = DocImageProcessor.ENHANCE_ORIGINAL;
    imgPaint.setColorFilter(null);
    rebuildDisplayBitmap();
    resetCorners();
    invalidate();
  }

  void rotate90() {
    if (source == null) return;
    rotationTurns = (rotationTurns + 1) % 4;
    float nl = 1f - crop.bottom;
    float nt = crop.left;
    float nr = 1f - crop.top;
    float nb = crop.right;
    crop.set(nl, nt, nr, nb);
    rebuildDisplayBitmap();
    invalidate();
  }

  void resetAll() {
    rotationTurns = 0;
    enhanceMode = DocImageProcessor.ENHANCE_ORIGINAL;
    imgPaint.setColorFilter(null);
    rebuildDisplayBitmap();
    resetCorners();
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

  RectF normalizedRect() {
    return new RectF(crop);
  }

  void resetCorners() {
    crop.set(0.05f, 0.07f, 0.95f, 0.93f);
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

    float l = imageRect.left + crop.left * imageRect.width();
    float t = imageRect.top + crop.top * imageRect.height();
    float r = imageRect.left + crop.right * imageRect.width();
    float b = imageRect.top + crop.bottom * imageRect.height();

    // Scrim outside the crop rectangle
    canvas.drawRect(imageRect.left, imageRect.top, imageRect.right, t, scrimPaint);
    canvas.drawRect(imageRect.left, b, imageRect.right, imageRect.bottom, scrimPaint);
    canvas.drawRect(imageRect.left, t, l, b, scrimPaint);
    canvas.drawRect(r, t, imageRect.right, b, scrimPaint);

    // Subtle 3x3 guide lines inside the rectangle
    float w = r - l, h = b - t;
    canvas.drawLine(l + w / 3f, t, l + w / 3f, b, gridPaint);
    canvas.drawLine(l + 2f * w / 3f, t, l + 2f * w / 3f, b, gridPaint);
    canvas.drawLine(l, t + h / 3f, r, t + h / 3f, gridPaint);
    canvas.drawLine(l, t + 2f * h / 3f, r, t + 2f * h / 3f, gridPaint);

    canvas.drawRect(l, t, r, b, borderPaint);

    // Crisp corner L-brackets
    float arm = Math.min(20f * density, Math.min(w, h) * 0.35f);
    canvas.drawLine(l, t + arm, l, t, bracketPaint);
    canvas.drawLine(l, t, l + arm, t, bracketPaint);
    canvas.drawLine(r - arm, t, r, t, bracketPaint);
    canvas.drawLine(r, t, r, t + arm, bracketPaint);
    canvas.drawLine(r, b - arm, r, b, bracketPaint);
    canvas.drawLine(r - arm, b, r, b, bracketPaint);
    canvas.drawLine(l, b - arm, l, b, bracketPaint);
    canvas.drawLine(l, b, l + arm, b, bracketPaint);
  }

  @Override
  public boolean onTouchEvent(MotionEvent event) {
    if (displayBitmap == null || imageRect.isEmpty()) return false;
    int action = event.getActionMasked();
    float x = event.getX();
    float y = event.getY();

    float l = imageRect.left + crop.left * imageRect.width();
    float t = imageRect.top + crop.top * imageRect.height();
    float r = imageRect.left + crop.right * imageRect.width();
    float b = imageRect.top + crop.bottom * imageRect.height();

    if (action == MotionEvent.ACTION_DOWN) {
      float hit = 28f * density;
      dragMode = detectHit(x, y, l, t, r, b, hit);
      if (dragMode != DRAG_NONE) {
        lastX = x;
        lastY = y;
        getParent().requestDisallowInterceptTouchEvent(true);
        invalidate();
        return true;
      }
      return false;
    }
    if (action == MotionEvent.ACTION_MOVE && dragMode != DRAG_NONE) {
      float dx = (x - lastX) / imageRect.width();
      float dy = (y - lastY) / imageRect.height();
      lastX = x;
      lastY = y;
      applyDelta(dx, dy);
      invalidate();
      return true;
    }
    if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
      dragMode = DRAG_NONE;
      getParent().requestDisallowInterceptTouchEvent(false);
      invalidate();
      return true;
    }
    return super.onTouchEvent(event);
  }

  private static int detectHit(
      float x, float y, float l, float t, float r, float b, float hit) {
    if (Math.hypot(x - l, y - t) <= hit) return DRAG_TL;
    if (Math.hypot(x - r, y - t) <= hit) return DRAG_TR;
    if (Math.hypot(x - r, y - b) <= hit) return DRAG_BR;
    if (Math.hypot(x - l, y - b) <= hit) return DRAG_BL;
    if (Math.abs(x - l) <= hit && y >= t - hit && y <= b + hit) return DRAG_LEFT;
    if (Math.abs(x - r) <= hit && y >= t - hit && y <= b + hit) return DRAG_RIGHT;
    if (Math.abs(y - t) <= hit && x >= l - hit && x <= r + hit) return DRAG_TOP;
    if (Math.abs(y - b) <= hit && x >= l - hit && x <= r + hit) return DRAG_BOTTOM;
    if (x > l && x < r && y > t && y < b) return DRAG_MOVE;
    return DRAG_NONE;
  }

  private void applyDelta(float dx, float dy) {
    float nl = crop.left, nt = crop.top, nr = crop.right, nb = crop.bottom;
    if (dragMode == DRAG_MOVE) {
      float w = nr - nl, h = nb - nt;
      nl = Math.max(0f, Math.min(1f - w, nl + dx));
      nt = Math.max(0f, Math.min(1f - h, nt + dy));
      nr = nl + w;
      nb = nt + h;
    } else {
      if (dragMode == DRAG_TL || dragMode == DRAG_BL || dragMode == DRAG_LEFT) {
        nl = Math.max(0f, Math.min(nr - MIN_BOX, nl + dx));
      }
      if (dragMode == DRAG_TR || dragMode == DRAG_BR || dragMode == DRAG_RIGHT) {
        nr = Math.min(1f, Math.max(nl + MIN_BOX, nr + dx));
      }
      if (dragMode == DRAG_TL || dragMode == DRAG_TR || dragMode == DRAG_TOP) {
        nt = Math.max(0f, Math.min(nb - MIN_BOX, nt + dy));
      }
      if (dragMode == DRAG_BL || dragMode == DRAG_BR || dragMode == DRAG_BOTTOM) {
        nb = Math.min(1f, Math.max(nt + MIN_BOX, nb + dy));
      }
    }
    crop.set(nl, nt, nr, nb);
  }
}
