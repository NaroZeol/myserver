package app.thoughts.mobile.modules.authenticator;

import android.app.*;
import android.content.*;
import android.graphics.*;
import android.net.Uri;
import android.os.*;
import android.view.*;
import android.widget.*;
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
    SharedPreferences display = getTargetContext().getSharedPreferences("authenticator_display", 0);
    boolean previousColumns = display.getBoolean("two_columns", false);
    display.edit().putBoolean("two_columns", false).commit();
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
      runOnMainSync(
          () -> {
            check(
                app.thoughts.mobile.core.PrivacySettings.blockScreenshots(screen),
                "screenshot blocking enabled by default");
            try {
              app.thoughts.mobile.core.PrivacySettings.setBlockScreenshots(screen, false);
              app.thoughts.mobile.core.PrivacySettings.applySecureFlag(screen, screen.getWindow());
              check(
                  (screen.getWindow().getAttributes().flags
                          & WindowManager.LayoutParams.FLAG_SECURE)
                      == 0,
                  "FLAG_SECURE cleared when screenshot blocking disabled");
            } finally {
              app.thoughts.mobile.core.PrivacySettings.setBlockScreenshots(screen, true);
              app.thoughts.mobile.core.PrivacySettings.applySecureFlag(screen, screen.getWindow());
            }
          });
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
      List<SecretEntry.CheckItem> sampleCodes = SecretEntry.parseChecklist("code-1111\ncode-2222");
      List<SecretEntry.Field> sampleFields =
          Arrays.asList(
              SecretEntry.Field.secret("主密码", "secret-pass".toCharArray()),
              SecretEntry.Field.checklist("恢复码", sampleCodes));
      sample.secrets.add(SecretEntry.create("GitHub 恢复", "alice@example.com", sampleFields));
      for (SecretEntry.CheckItem c : sampleCodes) c.destroy();
      for (SecretEntry.Field f : sampleFields) f.destroy();
      sample.cards.add(
          BankCard.create(
              "CMB Salary",
              "cmb",
              "unionpay",
              "Salary card",
              "6225880123456783".toCharArray(),
              "08/29".toCharArray(),
              "987".toCharArray(),
              new char[0],
              new char[0],
              Collections.emptyList()));
      sample.documents.add(
          IdDocument.create(
              IdDocument.KIND_PASSPORT,
              "中国护照",
              "张三",
              "ZHANG SAN",
              "2020-05-01",
              "2030-05-01",
              "CHN",
              "1990-01-02",
              "",
              "E12345678".toCharArray(),
              Collections.emptyList(),
              Collections.emptyList()));
      Field controllerField = MainActivity.class.getDeclaredField("authenticator");
      controllerField.setAccessible(true);
      AuthenticatorFeature controller = (AuthenticatorFeature) controllerField.get(screen);
      Field vault = AuthenticatorFeature.class.getDeclaredField("vault");
      vault.setAccessible(true);
      Field until = AuthenticatorFeature.class.getDeclaredField("unlockedUntil");
      until.setAccessible(true);
      Field secretsAuth = AuthenticatorFeature.class.getDeclaredField("secretsAuthorized");
      secretsAuth.setAccessible(true);
      runOnMainSync(
          () -> {
            try {
              vault.set(controller, sample);
              until.setLong(controller, SystemClock.elapsedRealtime() + 240000);
              secretsAuth.setBoolean(controller, true);
              screen.redraw();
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
            View decor = screen.getWindow().getDecorView();
            check(find(decor, "切换双栏布局") instanceof ImageButton, "layout icon button");
            check(find(decor, "管理 GitHub").getVisibility() == View.GONE, "menu hidden by default");
            for (int second = 1; second <= 30; second++)
              check(find(decor, second + " 秒") == null, "TOTP shows only visual progress");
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
      if ("sort".equals(args.getString("mode"))) checkOrdering(screen, sample);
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
      // Switch to peer secrets tab and verify masked list and detail isolation.
      runOnMainSync(
          () -> {
            View secretsLabel = find(screen.getWindow().getDecorView(), "凭据");
            check(secretsLabel != null, "secrets tab visible");
            View secretsTab = secretsLabel;
            while (secretsTab != null && !secretsTab.isClickable()) {
              secretsTab =
                  secretsTab.getParent() instanceof View ? (View) secretsTab.getParent() : null;
            }
            check(secretsTab != null, "secrets tab clickable");
            secretsTab.performClick();
          });
      waitForIdleSync();
      runOnMainSync(
          () -> {
            View decor = screen.getWindow().getDecorView();
            View label = find(decor, "GitHub 恢复");
            check(label != null, "secret card rendered");
            check(find(decor, "secret-pass") == null, "secret plaintext hidden on list");
            check(find(decor, "返回") == null, "peer secrets tab has no back arrow");
            check(find(decor, "卡包") != null, "peer cards tab visible");
            View card = label;
            while (card != null && !card.isClickable()) {
              card = card.getParent() instanceof View ? (View) card.getParent() : null;
            }
            check(card != null, "secret card clickable");
            card.performClick();
          });
      waitForIdleSync();
      runOnMainSync(
          () -> {
            View decor = screen.getWindow().getDecorView();
            check(find(decor, "返回") != null, "secret detail back button reachable");
            check(find(decor, "编辑") != null, "secret detail edit action rendered");
            check(find(decor, "secret-pass") == null, "secret plaintext masked in detail");
            find(decor, "返回").performClick();
          });
      waitForIdleSync();
      runOnMainSync(
          () -> {
            View cardsLabel = find(screen.getWindow().getDecorView(), "卡包");
            check(cardsLabel != null, "cards tab visible");
            View cardsTab = cardsLabel;
            while (cardsTab != null && !cardsTab.isClickable()) {
              cardsTab = cardsTab.getParent() instanceof View ? (View) cardsTab.getParent() : null;
            }
            check(cardsTab != null, "cards tab clickable");
            cardsTab.performClick();
          });
      waitForIdleSync();
      runOnMainSync(
          () -> {
            View decor = screen.getWindow().getDecorView();
            check(find(decor, "CMB Salary") != null, "wallet card rendered in cards tab");
            View validThru = find(decor, "VALID THRU");
            View expiryView = find(decor, "08/29");
            View cvvLabel = find(decor, "CVV");
            View maskedCvv = find(decor, "•••");
            check(
                validThru != null && validThru.getWidth() > 10,
                "card expiry label visible on card face");
            check(
                expiryView != null && expiryView.getWidth() > 10,
                "card expiry value visible on card face");
            check(
                cvvLabel != null && cvvLabel.getWidth() > 10,
                "card cvv label visible on card face");
            check(
                maskedCvv != null && maskedCvv.getWidth() > 10,
                "masked cvv dots visible on card face");
            check(find(decor, "987") == null, "card cvv masked in cards tab");
            View showBtn = find(decor, "显示 CMB Salary");
            while (showBtn != null && !showBtn.isClickable()) {
              showBtn = showBtn.getParent() instanceof View ? (View) showBtn.getParent() : null;
            }
            check(showBtn != null, "explicit card reveal button visible");
            showBtn.performClick();
          });
      waitForIdleSync();
      runOnMainSync(
          () -> {
            View decor = screen.getWindow().getDecorView();
            check(find(decor, "6225 8801 2345 6783") != null, "full pan shown when revealed");
            check(find(decor, "987") != null, "card cvv shown when revealed");
            View panView = find(decor, "6225 8801 2345 6783");
            check(panView != null && panView.isClickable(), "wallet pan clickable");
            panView.performClick();
          });
      waitForIdleSync();
      runOnMainSync(
          () -> {
            View decor = screen.getWindow().getDecorView();
            check(find(decor, "已复制 卡号") != null, "floating copy notice visible");
            View hideBtn = find(decor, "隐藏 CMB Salary");
            while (hideBtn != null && !hideBtn.isClickable()) {
              hideBtn = hideBtn.getParent() instanceof View ? (View) hideBtn.getParent() : null;
            }
            check(hideBtn != null, "explicit card hide button visible");
            hideBtn.performClick();
            check(find(decor, "987") == null, "card cvv re-masked when hidden");
            check(find(decor, "银行卡") != null && find(decor, "证件") != null, "wallet sections visible");
            check(find(decor, "中国护照") != null, "document card rendered in wallet");
            check(find(decor, "E12345678") == null, "document number masked by default");
            View docShow = find(decor, "显示 中国护照");
            while (docShow != null && !docShow.isClickable()) {
              docShow = docShow.getParent() instanceof View ? (View) docShow.getParent() : null;
            }
            check(docShow != null, "document reveal button visible");
            docShow.performClick();
          });
      waitForIdleSync();
      runOnMainSync(
          () -> {
            View decor = screen.getWindow().getDecorView();
            check(find(decor, "E12345678") != null, "document number shown when revealed");
            View docNum = find(decor, "E12345678");
            check(docNum != null && docNum.isClickable(), "document number clickable");
            docNum.performClick();
          });
      waitForIdleSync();
      runOnMainSync(
          () -> {
            View decor = screen.getWindow().getDecorView();
            check(find(decor, "已复制 证件号") != null, "document copy notice visible");
            View docCard = find(decor, "中国护照");
            while (docCard != null && !docCard.isClickable()) {
              docCard = docCard.getParent() instanceof View ? (View) docCard.getParent() : null;
            }
            check(docCard != null, "document card clickable");
            docCard.performClick();
          });
      waitForIdleSync();
      runOnMainSync(
          () -> {
            View decor = screen.getWindow().getDecorView();
            check(find(decor, "证件详情") != null, "document detail page title visible");
            check(find(decor, "原件扫描件") != null, "document detail scans section visible");
            find(decor, "返回").performClick();
          });
      waitForIdleSync();
      // Verify encrypted scan media encryption, warp/crop, and watermark export roundtrip.
      Bitmap testPhoto = Bitmap.createBitmap(160, 100, Bitmap.Config.ARGB_8888);
      testPhoto.eraseColor(0xFF336699);
      DocCropView cropView = new DocCropView(getTargetContext());
      cropView.setBitmap(testPhoto);
      cropView.rotate90();
      check(cropView.rotationTurns() == 1, "crop view rotate turns updated");
      cropView.resetAll();
      android.graphics.RectF resetRect = cropView.normalizedRect();
      check(
          cropView.rotationTurns() == 0
              && Math.abs(resetRect.left - 0.06f) < 0.01f
              && Math.abs(resetRect.right - 0.94f) < 0.01f,
          "crop view reset restores default rect and rotation");
      DocImageProcessor.EncodedScan encodedScan =
          DocImageProcessor.cropEnhanceEncode(
              testPhoto,
              new android.graphics.RectF(0.05f, 0.05f, 0.95f, 0.95f),
              0,
              DocImageProcessor.ENHANCE_BRIGHT);
      testPhoto.recycle();
      IdDocument.ScanAttachment mediaAtt =
          VaultMediaStore.saveEncrypted(
              getTargetContext(), encodedScan.jpeg, "资料页", encodedScan.width, encodedScan.height);
      check(VaultMediaStore.exists(getTargetContext(), mediaAtt), "encrypted scan stored locally");
      Bitmap decryptedBmp = VaultMediaStore.decryptToBitmap(getTargetContext(), mediaAtt, 800);
      byte[] wmBytes = DocImageProcessor.createWatermarkedJpeg(decryptedBmp, "仅限测试");
      check(wmBytes.length > 100, "watermarked export generated");
      decryptedBmp.recycle();
      mediaAtt.destroy();
      VaultMediaStore.pruneUnreferenced(getTargetContext(), sample);
      // Lifecycle lock must erase all secret bytes and remove account views.
      runOnMainSync(() -> callActivityOnPause(screen));
      check(
          sample.accounts.isEmpty()
              && sample.secrets.isEmpty()
              && sample.cards.isEmpty()
              && sample.documents.isEmpty()
              && sample.key == null,
          "vault wiped on pause");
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
      display.edit().putBoolean("two_columns", previousColumns).commit();
      if (activity != null) {
        MainActivity screen = activity;
        runOnMainSync(screen::finish);
      }
    }
  }

  private void checkOrdering(MainActivity screen, Vault sample) throws Exception {
    LocalVault local = new LocalVault(getTargetContext());
    check(!local.exists(), "Sort test needs a disposable emulator without a vault");
    File file = new File(getTargetContext().getNoBackupFilesDir(), "authenticator/vault.enc");
    View decor = screen.getWindow().getDecorView();
    try {
      local.prepare(false);
      local.save(sample);
      List<OtpAccount> initial = new ArrayList<>(sample.accounts);
      holdAndDrag(card(decor, "Meta"), card(decor, "GitHub"), false);
      check(sample.accounts.equals(initial), "cancel discards reorder");
      check(find(decor, "管理 GitHub").getVisibility() == View.VISIBLE, "hold reveals menus");
      check(find(decor, "完成").isShown(), "hold offers finishing edits");

      holdAndDrag(card(decor, "Meta"), card(decor, "GitHub"), true);
      check(sample.accounts.get(0).id.equals(initial.get(2).id), "single column move persisted");
      runOnMainSync(() -> find(decor, "完成").performClick());
      check(find(decor, "管理 GitHub").getVisibility() == View.GONE, "finish hides menus");
      runOnMainSync(() -> find(decor, "切换双栏布局").performClick());
      waitForIdleSync();
      View meta = card(decor, "Meta"), github = card(decor, "GitHub");
      check(
          meta.getTop() == github.getTop() && meta.getLeft() != github.getLeft(),
          "two columns use adjacent horizontal slots");
      holdAndDrag(github, meta, true);
      check(
          sample.accounts.get(0).id.equals(initial.get(0).id),
          "two column horizontal move persisted");
      Vault reloaded = local.load();
      try {
        check(
            reloaded.accounts.get(0).id.equals(initial.get(0).id), "drag order survives reopening");
      } finally {
        reloaded.destroy();
      }
      runOnMainSync(() -> find(decor, "完成").performClick());
      check(
          getTargetContext()
              .getSharedPreferences("authenticator_display", 0)
              .getBoolean("two_columns", false),
          "two columns preference is remembered");
    } finally {
      file.delete();
      new File(file + ".bak").delete();
      new File(file + ".new").delete();
    }
  }

  private View card(View decor, String issuer) {
    View label = find(decor, issuer);
    while (label != null && !(label.getParent() instanceof AccountGrid)) {
      label = label.getParent() instanceof View ? (View) label.getParent() : null;
    }
    check(label != null, "account card " + issuer);
    return label;
  }

  private void holdAndDrag(View from, View to, boolean release) {
    Rect start = new Rect(), end = new Rect();
    runOnMainSync(
        () -> {
          int[] point = new int[2];
          check(
              from.getGlobalVisibleRect(start) && to.getGlobalVisibleRect(end),
              "visible drag endpoints");
          from.getLocationOnScreen(point);
          start.set(point[0], point[1], point[0] + from.getWidth(), point[1] + from.getHeight());
          to.getLocationOnScreen(point);
          end.set(point[0], point[1], point[0] + to.getWidth(), point[1] + to.getHeight());
        });
    long down = SystemClock.uptimeMillis();
    pointer(down, MotionEvent.ACTION_DOWN, start.centerX(), start.centerY());
    SystemClock.sleep(ViewConfiguration.getLongPressTimeout() + 200);
    for (int step = 1; step <= 12; step++) {
      float part = step / 12f;
      pointer(
          down,
          MotionEvent.ACTION_MOVE,
          start.centerX() + (end.centerX() - start.centerX()) * part,
          start.centerY() + (end.centerY() - start.centerY()) * part);
      SystemClock.sleep(18);
    }
    pointer(
        down,
        release ? MotionEvent.ACTION_UP : MotionEvent.ACTION_CANCEL,
        end.centerX(),
        end.centerY());
    waitForIdleSync();
  }

  private void pointer(long down, int action, float x, float y) {
    MotionEvent event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0);
    event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
    try {
      sendPointerSync(event);
    } finally {
      event.recycle();
    }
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
