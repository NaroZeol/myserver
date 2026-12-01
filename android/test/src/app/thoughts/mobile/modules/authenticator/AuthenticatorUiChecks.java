package app.thoughts.mobile.modules.authenticator;

import android.app.*;
import android.content.*;
import android.graphics.*;
import android.net.Uri;
import android.os.*;
import android.view.*;
import android.widget.*;
import app.thoughts.mobile.DragGesture;
import app.thoughts.mobile.MainActivity;
import com.google.zxing.*;
import com.google.zxing.common.BitMatrix;
import java.io.*;
import java.lang.reflect.*;
import java.util.*;

/** Synthetic fixtures only. Reflection keeps test seeding out of production APIs. */
public final class AuthenticatorUiChecks extends Instrumentation {
  private Bundle args;

  public void onCreate(Bundle args) {
    super.onCreate(args);
    this.args = args;
    start();
  }

  private static void check(boolean condition, String message) {
    if (!condition) throw new AssertionError(message);
  }

  private View find(View node, String text) {
    if (text.equals(node.getContentDescription())
        || (node instanceof TextView && text.contentEquals(((TextView) node).getText())))
      return node;
    if (node instanceof ViewGroup) {
      ViewGroup g = (ViewGroup) node;
      for (int i = 0; i < g.getChildCount(); i++) {
        View value = find(g.getChildAt(i), text);
        if (value != null) return value;
      }
    }
    return null;
  }

  private Bitmap qr(String text) throws Exception {
    BitMatrix matrix = new MultiFormatWriter().encode(text, BarcodeFormat.QR_CODE, 720, 720);
    Bitmap bitmap = Bitmap.createBitmap(720, 720, Bitmap.Config.ARGB_8888);
    for (int y = 0; y < 720; y++)
      for (int x = 0; x < 720; x++)
        bitmap.setPixel(x, y, matrix.get(x, y) ? Color.BLACK : Color.WHITE);
    return bitmap;
  }

  public void onStart() {
    Bundle result = new Bundle();
    MainActivity activity = null;
    try {
      if (args.getString("mode") == null) AuthenticatorChecks.run();
      IssuerIcons icons = new IssuerIcons(getTargetContext().getAssets());
      check(
          "authenticator/issuer-icons/github.png".equals(icons.resolve(" ＧｉｔＨｕｂ ", "")),
          "case and width normalization");
      check(
          "authenticator/issuer-icons/aws.png"
              .equals(icons.resolve("https://console.aws.amazon.com/", "")),
          "most specific domain wins");
      check(
          "finance/source-icons/binance.png".equals(icons.resolve("币安", "")),
          "Chinese issuer alias");
      check(
          "authenticator/issuer-icons/meta.png".equals(icons.resolve("Meta", ""))
              && "authenticator/issuer-icons/meta.png"
                  .equals(icons.resolve("accounts.meta.com", "")),
          "Meta issuer and domain");
      check(
          "finance/source-icons/schwab.png".equals(icons.resolve("CharlesSchwab", ""))
              && "finance/source-icons/schwab.png".equals(icons.resolve("嘉信证券", "")),
          "Charles Schwab issuer aliases");
      check(
          "authenticator/issuer-icons/openai.png".equals(icons.resolve("", "ChatGPT: account")),
          "legacy label-only issuer");
      check(icons.resolve("github.com.example.org", "") == null, "unrelated domain suffix");
      check(icons.resolve("", "someone@gmail.com") == null, "email alone is not a site");
      check(icons.resolve("Unknown", "GitHub: account") == null, "explicit issuer wins");
      String uri =
          "otpauth://totp/Example:alice?secret=GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ&issuer=Example";
      Bitmap bitmap = qr(uri);
      File image = new File(getTargetContext().getCacheDir(), "synthetic-auth-qr.png");
      try (FileOutputStream out = new FileOutputStream(image)) {
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
      }
      check(QrImages.read(getTargetContext(), Uri.fromFile(image)).contains(uri), "image decode");
      int[] pixels = new int[720 * 720];
      bitmap.getPixels(pixels, 0, 720, 0, 0, 720, 720);
      byte[] frame = new byte[pixels.length];
      for (int i = 0; i < pixels.length; i++)
        frame[i] = (byte) (pixels[i] == Color.BLACK ? 0 : 255);
      check(uri.equals(QrImages.frame(frame, 720, 720)), "camera luminance decode");
      Arrays.fill(frame, (byte) 0);
      Arrays.fill(pixels, 0);
      bitmap.recycle();
      image.delete();
      Intent launch =
          new Intent(getTargetContext(), MainActivity.class)
              .putExtra("open_feature", "authenticator")
              .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
      activity = (MainActivity) startActivitySync(launch);
      MainActivity screen = activity;
      runOnMainSync(
          () ->
              check(
                  (screen.getWindow().getAttributes().flags
                          & WindowManager.LayoutParams.FLAG_SECURE)
                      != 0,
                  "secure window"));
      // Install a synthetic in-memory vault. No production key or persisted personal data is
      // touched.
      Vault sample = new Vault();
      sample.key = new byte[32];
      sample.salt = new byte[16];
      String[] issuers = {"GitHub", "Google", "Meta", "CharlesSchwab", "Unknown", "Google"};
      for (int i = 0; i < issuers.length; i++)
        sample.accounts.add(
            OtpAccount.create(
                issuers[i],
                "sample" + i + "@example.com",
                ("test-secret-" + i).getBytes("UTF-8"),
                "totp",
                "SHA1",
                i == 5 ? 8 : 6,
                30,
                0));
      Field controllerField = MainActivity.class.getDeclaredField("authenticator");
      controllerField.setAccessible(true);
      AuthenticatorFeature controller = (AuthenticatorFeature) controllerField.get(screen);
      Field vault = AuthenticatorFeature.class.getDeclaredField("vault");
      vault.setAccessible(true);
      Field until = AuthenticatorFeature.class.getDeclaredField("unlockedUntil");
      until.setAccessible(true);
      Method render = AuthenticatorFeature.class.getDeclaredMethod("render");
      render.setAccessible(true);
      runOnMainSync(
          () -> {
            try {
              vault.set(controller, sample);
              until.setLong(controller, SystemClock.elapsedRealtime() + 240000);
              render.invoke(controller);
            } catch (Exception e) {
              throw new RuntimeException(e);
            }
          });
      waitForIdleSync();
      runOnMainSync(
          () -> {
            check(screen.activeFeature().equals("authenticator"), "inline home feature");
            check(
                find(screen.getWindow().getDecorView(), "备份") == null,
                "backup hidden from first screen");
            check(find(screen.getWindow().getDecorView(), "6 个账户") != null, "account count");
            check(
                find(screen.getWindow().getDecorView(), "sample0@example.com") != null,
                "issuer/account display");
            for (String issuer : Arrays.asList("GitHub", "Google", "Meta", "CharlesSchwab")) {
              ViewGroup names =
                  (ViewGroup) find(screen.getWindow().getDecorView(), issuer).getParent();
              ImageView badge = (ImageView) ((ViewGroup) names.getParent()).getChildAt(0);
              check(
                  badge.getDrawable() instanceof android.graphics.drawable.BitmapDrawable,
                  "bundled icon displayed for " + issuer);
            }
            ViewGroup unknown =
                (ViewGroup) find(screen.getWindow().getDecorView(), "Unknown").getParent();
            ImageView fallback = (ImageView) ((ViewGroup) unknown.getParent()).getChildAt(0);
            check(
                fallback.getDrawable() != null
                    && !(fallback.getDrawable()
                        instanceof android.graphics.drawable.BitmapDrawable),
                "unrecognized issuer has a fallback icon");
          });
      if ("sort".equals(args.getString("mode"))) checkOrdering(screen, controller, sample);
      // Snapshot only the synthetic test screen. Production always retains FLAG_SECURE.
      if (Boolean.parseBoolean(args.getString("screenshot", "false"))) {
        runOnMainSync(() -> screen.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE));
        waitForIdleSync();
        Thread.sleep(500);
        Bitmap shot = getUiAutomation().takeScreenshot();
        File target =
            new File(
                getTargetContext().getExternalFilesDir(null),
                "screenshots/authenticator" + args.getString("suffix", "") + ".png");
        target.getParentFile().mkdirs();
        try (FileOutputStream out = new FileOutputStream(target)) {
          shot.compress(Bitmap.CompressFormat.PNG, 100, out);
        }
        shot.recycle();
        runOnMainSync(() -> screen.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE));
      }
      runOnMainSync(
          () -> {
            View search = findHint(screen.getWindow().getDecorView(), "搜索账户");
            check(search instanceof EditText, "search field");
            ((EditText) search).setText("sample5");
          });
      runOnMainSync(
          () -> {
            check(
                find(screen.getWindow().getDecorView(), "sample5@example.com") != null,
                "search match");
            check(
                find(screen.getWindow().getDecorView(), "sample0@example.com") == null,
                "search filtering");
          });
      waitForIdleSync();
      runOnMainSync(
          () -> {
            TextView code = findEightDigitCode(screen.getWindow().getDecorView());
            check(code != null && code.getLayout() != null, "eight digit code visible");
            check(
                code.getLayout().getLineCount() == 1
                    && code.getLayout().getLineWidth(0)
                        <= code.getWidth() - code.getPaddingLeft() - code.getPaddingRight() + 1,
                "eight digit code fits available width");
          });
      if (Boolean.parseBoolean(args.getString("screenshot", "false"))) {
        runOnMainSync(() -> screen.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE));
        waitForIdleSync();
        Thread.sleep(300);
        Bitmap shot = getUiAutomation().takeScreenshot();
        File target =
            new File(
                getTargetContext().getExternalFilesDir(null),
                "screenshots/authenticator" + args.getString("suffix", "") + "-filtered.png");
        try (FileOutputStream out = new FileOutputStream(target)) {
          shot.compress(Bitmap.CompressFormat.PNG, 100, out);
        }
        shot.recycle();
        runOnMainSync(() -> screen.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE));
      }
      // Lifecycle lock must erase all secret bytes and remove account views.
      runOnMainSync(() -> callActivityOnPause(screen));
      check(sample.accounts.isEmpty() && sample.key == null, "vault wiped on pause");
      runOnMainSync(
          () ->
              check(
                  find(screen.getWindow().getDecorView(), "sample5@example.com") == null,
                  "locked screen removes account labels"));
      result.putString(
          "stream",
          "PASS: authenticator RFC/migration/crypto, QR image/frame, secure UI, issuer icons,"
              + " search and lifecycle wipe");
      finish(-1, result);
    } catch (Throwable e) {
      result.putString("stream", "FAIL: " + android.util.Log.getStackTraceString(e));
      finish(1, result);
    } finally {
      if (activity != null) {
        MainActivity screen = activity;
        runOnMainSync(screen::finish);
      }
    }
  }

  private void checkOrdering(MainActivity screen, AuthenticatorFeature controller, Vault sample)
      throws Exception {
    LocalVault local = new LocalVault(getTargetContext());
    check(!local.exists(), "Sort test needs a disposable emulator without a vault");
    File file = new File(getTargetContext().getNoBackupFilesDir(), "authenticator/vault.enc");
    Field field = AuthenticatorFeature.class.getDeclaredField("dialogs");
    field.setAccessible(true);
    @SuppressWarnings("unchecked")
    List<Dialog> dialogs = (List<Dialog>) field.get(controller);
    try {
      local.prepare(false);
      local.save(sample);
      List<OtpAccount> initial = new ArrayList<>(sample.accounts);
      AlertDialog draft = openSorter(screen, dialogs);
      View rows = draft.getWindow().getDecorView();
      DragGesture.between(this, find(rows, "拖动排序 Meta"), find(rows, "拖动排序 GitHub"));
      runOnMainSync(() -> draft.getButton(AlertDialog.BUTTON_NEGATIVE).performClick());
      waitForIdleSync();
      check(sample.accounts.equals(initial), "cancel discards reorder");

      AlertDialog saved = openSorter(screen, dialogs);
      View savedRows = saved.getWindow().getDecorView();
      DragGesture.between(this, find(savedRows, "拖动排序 Meta"), find(savedRows, "拖动排序 GitHub"));
      View row = (View) find(savedRows, "拖动排序 Meta").getParent();
      check(((ViewGroup) row.getParent()).indexOfChild(row) == 0, "drag moved Meta to the top");
      check(sample.accounts.equals(initial), "drag changes the draft only");
      runOnMainSync(() -> saved.getButton(AlertDialog.BUTTON_POSITIVE).performClick());
      check(sample.accounts.get(0).issuer.equals("Meta"), "drag order applied to live vault");
      Vault reloaded = local.load();
      try {
        check(
            reloaded.accounts.get(0).id.equals(initial.get(2).id), "drag order survives reopening");
      } finally {
        reloaded.destroy();
      }
      AlertDialog alphabetical = openSorter(screen, dialogs);
      runOnMainSync(
          () -> {
            alphabetical.getButton(AlertDialog.BUTTON_NEUTRAL).performClick();
            alphabetical.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
          });
      check(sample.accounts.get(0).issuer.equals("CharlesSchwab"), "sort by issuer name");
    } finally {
      file.delete();
      new File(file + ".bak").delete();
      new File(file + ".new").delete();
    }
  }

  private AlertDialog openSorter(MainActivity screen, List<Dialog> dialogs) {
    java.util.concurrent.atomic.AtomicReference<AlertDialog> result =
        new java.util.concurrent.atomic.AtomicReference<>();
    runOnMainSync(
        () -> {
          find(screen.getWindow().getDecorView(), "验证器菜单").performClick();
          AlertDialog menu = (AlertDialog) dialogs.get(dialogs.size() - 1);
          ListView choices = menu.getListView();
          for (int index = 0; index < choices.getCount(); index++) {
            if ("排序账户".equals(choices.getAdapter().getItem(index))) {
              choices.performItemClick(null, index, choices.getAdapter().getItemId(index));
              result.set((AlertDialog) dialogs.get(dialogs.size() - 1));
              return;
            }
          }
          throw new AssertionError("Missing sort entry in the authenticator menu");
        });
    return result.get();
  }

  private TextView findEightDigitCode(View node) {
    if (node instanceof TextView
        && ((TextView) node).getText().toString().matches("[0-9]{4} [0-9]{4}"))
      return (TextView) node;
    if (node instanceof ViewGroup) {
      ViewGroup group = (ViewGroup) node;
      for (int i = 0; i < group.getChildCount(); i++) {
        TextView code = findEightDigitCode(group.getChildAt(i));
        if (code != null) return code;
      }
    }
    return null;
  }

  private View findHint(View node, String hint) {
    if (node instanceof EditText && hint.contentEquals(((EditText) node).getHint())) return node;
    if (node instanceof ViewGroup) {
      ViewGroup g = (ViewGroup) node;
      for (int i = 0; i < g.getChildCount(); i++) {
        View v = findHint(g.getChildAt(i), hint);
        if (v != null) return v;
      }
    }
    return null;
  }
}
