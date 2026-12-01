package app.thoughts.mobile.modules.authenticator;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import com.google.zxing.*;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.multi.qrcode.QRCodeMultiReader;
import java.io.*;
import java.util.*;

/** Local decoding only; neither QR images nor their decoded contents leave this module. */
public final class QrImages {
  private static final Map<DecodeHintType, Object> HINTS = new EnumMap<>(DecodeHintType.class);

  static {
    HINTS.put(DecodeHintType.POSSIBLE_FORMATS, Collections.singletonList(BarcodeFormat.QR_CODE));
    HINTS.put(DecodeHintType.TRY_HARDER, true);
  }

  public static List<String> read(Context context, Uri uri) throws Exception {
    byte[] data;
    try (InputStream in = context.getContentResolver().openInputStream(uri);
        ByteArrayOutputStream out = new ByteArrayOutputStream()) {
      if (in == null) throw new IOException();
      byte[] buffer = new byte[8192];
      int n;
      while ((n = in.read(buffer)) != -1) {
        if (out.size() + n > 15 * 1024 * 1024) throw new IOException("图片过大，请裁剪二维码后重试");
        out.write(buffer, 0, n);
      }
      data = out.toByteArray();
    }
    Bitmap bitmap = null;
    try {
      BitmapFactory.Options options = new BitmapFactory.Options();
      options.inJustDecodeBounds = true;
      BitmapFactory.decodeByteArray(data, 0, data.length, options);
      if (options.outWidth <= 0
          || options.outHeight <= 0
          || options.outWidth > 40000
          || options.outHeight > 40000) throw new IOException("无法读取图片");
      options.inSampleSize = 1;
      while ((long) (options.outWidth / options.inSampleSize)
              * (options.outHeight / options.inSampleSize)
          > 4000000) options.inSampleSize *= 2;
      options.inJustDecodeBounds = false;
      options.inPreferredConfig = Bitmap.Config.ARGB_8888;
      bitmap = BitmapFactory.decodeByteArray(data, 0, data.length, options);
      if (bitmap == null) throw new IOException("无法读取图片");
      int w = bitmap.getWidth(), h = bitmap.getHeight();
      int[] pixels = new int[w * h];
      try {
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h);
        LuminanceSource source = new RGBLuminanceSource(w, h, pixels);
        return decode(source);
      } finally {
        Arrays.fill(pixels, 0);
      }
    } finally {
      Arrays.fill(data, (byte) 0);
      if (bitmap != null) bitmap.recycle();
    }
  }

  private static List<String> decode(LuminanceSource source) throws Exception {
    for (int mode = 0; mode < 2; mode++) {
      try {
        Result[] results =
            new QRCodeMultiReader()
                .decodeMultiple(
                    new BinaryBitmap(new HybridBinarizer(mode == 0 ? source : source.invert())),
                    HINTS);
        List<String> values = new ArrayList<>();
        for (Result result : results)
          if (!values.contains(result.getText())) values.add(result.getText());
        if (!values.isEmpty()) return values;
      } catch (NotFoundException ignored) {
      }
    }
    throw new IOException("图片中未找到可识别的二维码");
  }

  public static String frame(byte[] y, int width, int height) {
    try {
      LuminanceSource source =
          new PlanarYUVLuminanceSource(y, width, height, 0, 0, width, height, false);
      for (int mode = 0; mode < 2; mode++) {
        try {
          return new com.google.zxing.qrcode.QRCodeReader()
              .decode(
                  new BinaryBitmap(new HybridBinarizer(mode == 0 ? source : source.invert())),
                  HINTS)
              .getText();
        } catch (ReaderException ignored) {
        }
      }
    } catch (RuntimeException ignored) {
    }
    return null;
  }
}
