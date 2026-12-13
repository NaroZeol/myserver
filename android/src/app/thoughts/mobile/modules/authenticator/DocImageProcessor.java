package app.thoughts.mobile.modules.authenticator;

import android.content.Context;
import android.graphics.*;
import android.media.ExifInterface;
import android.net.Uri;
import java.io.*;

/** Pure Android SDK bitmap decoding, perspective warp, scan enhancement, and watermark export. */
final class DocImageProcessor {

  static final int ENHANCE_ORIGINAL = 0;
  static final int ENHANCE_BRIGHT = 1;
  static final int ENHANCE_GRAY = 2;

  static final class EncodedScan {
    final byte[] jpeg;
    final int width, height;

    EncodedScan(byte[] jpeg, int width, int height) {
      this.jpeg = jpeg;
      this.width = width;
      this.height = height;
    }
  }

  static Bitmap decodeUri(Context ctx, Uri uri, int maxEdge) throws IOException {
    int orientation = ExifInterface.ORIENTATION_NORMAL;
    try (InputStream exifIn = ctx.getContentResolver().openInputStream(uri)) {
      if (exifIn != null) {
        orientation =
            new ExifInterface(exifIn)
                .getAttributeInt(
                    ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
      }
    } catch (Exception ignored) {
    }

    BitmapFactory.Options bounds = new BitmapFactory.Options();
    bounds.inJustDecodeBounds = true;
    try (InputStream in = ctx.getContentResolver().openInputStream(uri)) {
      if (in == null) throw new FileNotFoundException("无法读取图片");
      BitmapFactory.decodeStream(in, null, bounds);
    }
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0)
      throw new IOException("不支持的图片格式");

    BitmapFactory.Options opts = new BitmapFactory.Options();
    opts.inSampleSize = computeSampleSize(bounds.outWidth, bounds.outHeight, maxEdge);
    opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
    Bitmap decoded;
    try (InputStream in = ctx.getContentResolver().openInputStream(uri)) {
      if (in == null) throw new FileNotFoundException("无法读取图片");
      decoded = BitmapFactory.decodeStream(in, null, opts);
    }
    if (decoded == null) throw new IOException("图片解码失败");
    return normalizeAndScale(decoded, orientation, maxEdge);
  }

  static Bitmap decodeFile(File file, int maxEdge) throws IOException {
    int orientation = ExifInterface.ORIENTATION_NORMAL;
    try {
      orientation =
          new ExifInterface(file.getAbsolutePath())
              .getAttributeInt(
                  ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
    } catch (Exception ignored) {
    }
    BitmapFactory.Options bounds = new BitmapFactory.Options();
    bounds.inJustDecodeBounds = true;
    BitmapFactory.decodeFile(file.getAbsolutePath(), bounds);
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0)
      throw new IOException("不支持的图片格式");
    BitmapFactory.Options opts = new BitmapFactory.Options();
    opts.inSampleSize = computeSampleSize(bounds.outWidth, bounds.outHeight, maxEdge);
    opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
    Bitmap decoded = BitmapFactory.decodeFile(file.getAbsolutePath(), opts);
    if (decoded == null) throw new IOException("图片解码失败");
    return normalizeAndScale(decoded, orientation, maxEdge);
  }

  private static int computeSampleSize(int w, int h, int maxEdge) {
    int sample = 1;
    int max = Math.max(w, h);
    while (max / sample > maxEdge * 2) sample *= 2;
    return sample;
  }

  private static Bitmap normalizeAndScale(Bitmap bmp, int orientation, int maxEdge) {
    Matrix m = new Matrix();
    switch (orientation) {
      case ExifInterface.ORIENTATION_ROTATE_90:
        m.postRotate(90);
        break;
      case ExifInterface.ORIENTATION_ROTATE_180:
        m.postRotate(180);
        break;
      case ExifInterface.ORIENTATION_ROTATE_270:
        m.postRotate(270);
        break;
      case ExifInterface.ORIENTATION_FLIP_HORIZONTAL:
        m.postScale(-1, 1);
        break;
      case ExifInterface.ORIENTATION_FLIP_VERTICAL:
        m.postScale(1, -1);
        break;
      case ExifInterface.ORIENTATION_TRANSPOSE:
        m.postRotate(90);
        m.postScale(-1, 1);
        break;
      case ExifInterface.ORIENTATION_TRANSVERSE:
        m.postRotate(270);
        m.postScale(-1, 1);
        break;
      default:
        break;
    }
    Bitmap oriented =
        m.isIdentity()
            ? bmp
            : Bitmap.createBitmap(bmp, 0, 0, bmp.getWidth(), bmp.getHeight(), m, true);
    if (oriented != bmp) bmp.recycle();
    int w = oriented.getWidth(), h = oriented.getHeight();
    int max = Math.max(w, h);
    if (max <= maxEdge) return oriented;
    float scale = maxEdge / (float) max;
    int nw = Math.max(1, Math.round(w * scale));
    int nh = Math.max(1, Math.round(h * scale));
    Bitmap scaled = Bitmap.createScaledBitmap(oriented, nw, nh, true);
    if (scaled != oriented) oriented.recycle();
    return scaled;
  }

  static Bitmap rotateQuarter(Bitmap src, int turns) {
    int normalized = ((turns % 4) + 4) % 4;
    if (normalized == 0) return src;
    Matrix m = new Matrix();
    m.postRotate(normalized * 90f);
    return Bitmap.createBitmap(src, 0, 0, src.getWidth(), src.getHeight(), m, true);
  }

  static ColorMatrix enhanceColorMatrix(int mode) {
    ColorMatrix cm = new ColorMatrix();
    if (mode == ENHANCE_BRIGHT) {
      float contrast = 1.24f;
      float translate = (-0.5f * contrast + 0.5f) * 255f + 14f;
      cm.set(
          new float[] {
            contrast, 0, 0, 0, translate,
            0, contrast, 0, 0, translate,
            0, 0, contrast, 0, translate,
            0, 0, 0, 1, 0
          });
    } else if (mode == ENHANCE_GRAY) {
      ColorMatrix sat = new ColorMatrix();
      sat.setSaturation(0f);
      float contrast = 1.55f;
      float translate = (-0.5f * contrast + 0.5f) * 255f + 16f;
      ColorMatrix boost =
          new ColorMatrix(
              new float[] {
                contrast, 0, 0, 0, translate,
                0, contrast, 0, 0, translate,
                0, 0, contrast, 0, translate,
                0, 0, 0, 1, 0
              });
      cm.postConcat(sat);
      cm.postConcat(boost);
    }
    return cm;
  }

  static EncodedScan warpEnhanceEncode(
      Bitmap src, float[] normQuad8, int rotationTurns, int enhanceMode) {
    Bitmap rotated = rotateQuarter(src, rotationTurns);
    boolean recyleRotated = rotated != src;
    Bitmap output = null;
    try {
      int sw = rotated.getWidth();
      int sh = rotated.getHeight();
      float[] srcPts = new float[8];
      for (int i = 0; i < 4; i++) {
        srcPts[i * 2] = Math.max(0f, Math.min(1f, normQuad8[i * 2])) * sw;
        srcPts[i * 2 + 1] = Math.max(0f, Math.min(1f, normQuad8[i * 2 + 1])) * sh;
      }
      double topW = Math.hypot(srcPts[2] - srcPts[0], srcPts[3] - srcPts[1]);
      double botW = Math.hypot(srcPts[4] - srcPts[6], srcPts[5] - srcPts[7]);
      double leftH = Math.hypot(srcPts[6] - srcPts[0], srcPts[7] - srcPts[1]);
      double rightH = Math.hypot(srcPts[4] - srcPts[2], srcPts[5] - srcPts[3]);
      int outW = Math.max(64, (int) Math.round(Math.max(topW, botW)));
      int outH = Math.max(64, (int) Math.round(Math.max(leftH, rightH)));
      int maxOut = 1600;
      if (Math.max(outW, outH) > maxOut) {
        float scale = maxOut / (float) Math.max(outW, outH);
        outW = Math.max(64, Math.round(outW * scale));
        outH = Math.max(64, Math.round(outH * scale));
      }
      float[] dstPts = new float[] {0, 0, outW, 0, outW, outH, 0, outH};
      Matrix poly = new Matrix();
      if (!poly.setPolyToPoly(srcPts, 0, dstPts, 0, 4)) {
        poly.reset();
        poly.setScale(outW / (float) sw, outH / (float) sh);
      }

      output = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888);
      Canvas canvas = new Canvas(output);
      Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
      if (enhanceMode != ENHANCE_ORIGINAL) {
        paint.setColorFilter(new ColorMatrixColorFilter(enhanceColorMatrix(enhanceMode)));
      }
      canvas.drawBitmap(rotated, poly, paint);

      ByteArrayOutputStream jpegOut = new ByteArrayOutputStream();
      output.compress(Bitmap.CompressFormat.JPEG, 88, jpegOut);
      return new EncodedScan(jpegOut.toByteArray(), outW, outH);
    } finally {
      if (recyleRotated) rotated.recycle();
      if (output != null) output.recycle();
    }
  }

  static byte[] createWatermarkedJpeg(Bitmap scan, String text) {
    String label = text == null ? "" : text.trim();
    if (label.isEmpty()) label = "仅供本次核验使用 · 复印无效";
    int w = scan.getWidth();
    int h = scan.getHeight();
    Bitmap canvasBmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
    try {
      Canvas c = new Canvas(canvasBmp);
      c.drawBitmap(scan, 0, 0, null);

      float textSize = Math.max(22f, Math.min(w, h) * 0.042f);
      Paint shadow = new Paint(Paint.ANTI_ALIAS_FLAG);
      shadow.setColor(0x55222222);
      shadow.setTextSize(textSize);
      shadow.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));

      Paint fg = new Paint(Paint.ANTI_ALIAS_FLAG);
      fg.setColor(0x88FFFFFF);
      fg.setTextSize(textSize);
      fg.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));

      float tw = Math.max(textSize * 3f, fg.measureText(label));
      float stepX = tw + textSize * 3.2f;
      float stepY = textSize * 4.6f;

      c.save();
      c.rotate(-28f, w * 0.5f, h * 0.5f);
      float span = (float) Math.hypot(w, h);
      int row = 0;
      for (float y = -span * 0.5f; y < span * 1.5f; y += stepY) {
        float offset = (row++ % 2) * (stepX * 0.45f);
        for (float x = -span * 0.5f - offset; x < span * 1.5f; x += stepX) {
          c.drawText(label, x + 2f, y + 2f, shadow);
          c.drawText(label, x, y, fg);
        }
      }
      c.restore();

      ByteArrayOutputStream out = new ByteArrayOutputStream();
      canvasBmp.compress(Bitmap.CompressFormat.JPEG, 90, out);
      return out.toByteArray();
    } finally {
      canvasBmp.recycle();
    }
  }
}
