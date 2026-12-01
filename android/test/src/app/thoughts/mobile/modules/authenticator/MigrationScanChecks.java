package app.thoughts.mobile.modules.authenticator;

import android.app.Instrumentation;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Bundle;
import com.google.zxing.*;
import com.google.zxing.common.BitMatrix;
import java.io.*;
import java.util.Arrays;
import org.json.JSONObject;

/** Exercises the real migration path: independent protobuf -> QR -> camera/image -> importer. */
public final class MigrationScanChecks extends Instrumentation {
  public void onCreate(Bundle args) {
    super.onCreate(args);
    start();
  }

  public void onStart() {
    Bundle result = new Bundle();
    try {
      MigrationCompatibilityChecks.run();
      int count = 0;
      OtpImport.Batch cameraV2Batch = new OtpImport.Batch();
      for (String fixture : MigrationCompatibilityChecks.FIXTURES) {
        JSONObject test = new JSONObject(fixture);
        if (test.has("error")) continue;
        String uri = test.getString("uri");
        BitMatrix qr = new MultiFormatWriter().encode(uri, BarcodeFormat.QR_CODE, 600, 600);
        int w = 1280, h = 720;
        byte[] y = new byte[w * h];
        Arrays.fill(y, (byte) 255);
        for (int row = 0; row < 600; row++)
          for (int col = 0; col < 600; col++)
            y[(row + 60) * w + col + 340] = (byte) (qr.get(col, row) ? 0 : 255);
        String decoded = QrImages.frame(y, w, h);
        if (!uri.equals(decoded))
          throw new AssertionError(test.getString("name") + ": camera payload changed");
        MigrationCompatibilityChecks.verify(decoded, test);
        if ("v2-pages".equals(test.optString("group"))) cameraV2Batch.add(OtpImport.parse(decoded));
        byte[] rotated = new byte[y.length];
        for (int row = 0; row < h; row++)
          for (int col = 0; col < w; col++) rotated[col * h + (h - 1 - row)] = y[row * w + col];
        decoded = QrImages.frame(rotated, h, w);
        if (!uri.equals(decoded)) throw new AssertionError("rotated migration QR");
        MigrationCompatibilityChecks.verify(decoded, test);
        Arrays.fill(y, (byte) 0);
        Arrays.fill(rotated, (byte) 0);
        int[] pixels = new int[600 * 600];
        for (int row = 0; row < 600; row++)
          for (int col = 0; col < 600; col++)
            pixels[row * 600 + col] = qr.get(col, row) ? 0xff000000 : 0xffffffff;
        Bitmap image = Bitmap.createBitmap(pixels, 600, 600, Bitmap.Config.ARGB_8888);
        File file =
            File.createTempFile("migration-check-", ".png", getTargetContext().getCacheDir());
        try {
          try (FileOutputStream out = new FileOutputStream(file)) {
            image.compress(Bitmap.CompressFormat.PNG, 100, out);
          }
          java.util.List<String> values = QrImages.read(getTargetContext(), Uri.fromFile(file));
          if (values.size() != 1 || !uri.equals(values.get(0)))
            throw new AssertionError("migration image payload changed");
          MigrationCompatibilityChecks.verify(values.get(0), test);
        } finally {
          image.recycle();
          Arrays.fill(pixels, 0);
          file.delete();
        }
        count++;
      }
      if (!cameraV2Batch.complete())
        throw new AssertionError("v2 camera scans did not complete migration batch");
      java.util.List<OtpAccount> merged = cameraV2Batch.take();
      try {
        if (merged.size() != 3) throw new AssertionError("v2 camera batch account count");
        for (String fixture : MigrationCompatibilityChecks.FIXTURES) {
          JSONObject test = new JSONObject(fixture);
          if (!"v2-pages".equals(test.optString("group"))) continue;
          JSONObject expected = test.getJSONArray("accounts").getJSONObject(0);
          OtpAccount account = merged.get(test.getInt("index"));
          if (!account.name.equals(expected.getString("name"))
              || !account.code(1700000000L).equals(expected.getString("code")))
            throw new AssertionError("v2 camera batch parameters or OTP code changed");
        }
      } finally {
        for (OtpAccount account : merged) account.destroy();
        cameraV2Batch.destroy();
      }
      result.putString(
          "stream",
          "PASS: "
              + count
              + " independent migration fixtures through camera frames, rotation, images and exact"
              + " OTP comparison");
      finish(-1, result);
    } catch (Throwable error) {
      result.putString("stream", "FAIL: " + android.util.Log.getStackTraceString(error));
      finish(1, result);
    }
  }
}
