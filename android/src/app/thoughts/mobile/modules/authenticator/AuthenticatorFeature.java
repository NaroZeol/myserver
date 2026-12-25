package app.thoughts.mobile.modules.authenticator;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.nfc.NfcAdapter;
import android.nfc.TagLostException;
import android.nfc.tech.IsoDep;
import android.os.*;
import android.provider.MediaStore;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.*;
import android.widget.*;
import app.thoughts.mobile.core.Feature;
import app.thoughts.mobile.core.Ui;
import app.thoughts.mobile.core.connection.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import org.json.*;

/** An isolated offline vault. Only authenticated ciphertext crosses the server boundary. */
public final class AuthenticatorFeature extends ContextWrapper implements Feature, Feature.Host {
  private final Feature.Host host;
  private boolean secureBefore, secureOwned;
  private boolean changingProtection;
  private static final int AUTH = 71, PHOTO = 72, CAMERA = 73, KEY_FILE = 74,
      DOC_PHOTO = 75, DOC_CAMERA = 76, DOC_CAMERA_PERM = 77;
  private final ExecutorService io = Executors.newSingleThreadExecutor();
  private final Handler handler = new Handler(Looper.getMainLooper());
  private final List<Dialog> dialogs = new ArrayList<>();
  private final Map<String, TextView> codeViews = new HashMap<>(), hotpActions = new HashMap<>();
  private final Map<String, ProgressBar> meters = new HashMap<>();
  private final Map<String, String> hotpCodes = new HashMap<>();
  private final Set<char[]> pendingPasswords = Collections.synchronizedSet(new HashSet<>());
  private final OtpImport.Batch batch = new OtpImport.Batch();
  private LocalVault local;
  private Vault vault;
  private Ui ui;
  private IssuerIcons issuerIcons;
  private LinearLayout content, list;
  private static final long EDIT_GRACE_MS = 10 * 60 * 1000L;
  private boolean editingAccounts, secretsAuthorized, pickingKeyFile, pickingDocMedia,
      pausedEditing, nfcReaderActive;
  private String activeTab = "totp", pausedEditTab = "";
  private View layoutButton, addAccountButton, finishEditingButton;
  private String pendingKeyTargetId, pendingKeyIcon;
  private int pendingKeyFieldIndex = -1;
  private java.io.File pendingCameraFile, pendingImportFile;
  private android.net.Uri pendingImportUri;
  private long pausedEditingAt;
  private final List<View> accountMenus = new ArrayList<>();
  private QrCamera camera;
  private Runnable afterAuth;
  private CancellationSignal nativeAuth;
  private long unlockedUntil, epoch;
  private boolean foreground, busy, backingUp;
  private String filter = "", secretFilter = "", notice = "";
  private List<OtpAccount> preview = new ArrayList<>();
  private List<OtpAccount> restoreDraft;
  private List<SecretEntry> restoreSecretsDraft;
  private List<BankCard> restoreCardsDraft;
  private List<IdDocument> restoreDocumentsDraft;
  private SecretsUi secretsUi;
  private CardsUi cardsUi;
  private BackupHistory backupHistory;
  private final Runnable expirePausedEditing =
      () -> {
        if (pausedEditing) {
          pausedEditing = false;
          pausedEditTab = "";
          if (secretsUi != null) secretsUi.clearAll();
          if (cardsUi != null) cardsUi.clearAll();
        }
      };
  private LinearLayout floatingNotice;
  private View floatingNoticeDot;
  private TextView floatingNoticeText;
  private final Runnable hideFloatingNotice = this::dismissFloatingNotice;
  private final Runnable ticker =
      new Runnable() {
        public void run() {
          if (!foreground) return;
          if (unlockedUntil > 0 && SystemClock.elapsedRealtime() >= unlockedUntil) {
            lock();
            host.redraw();
          }
          updateCodes();
          handler.postDelayed(this, 1000 - System.currentTimeMillis() % 1000);
        }
      };

  public AuthenticatorFeature(Feature.Host host) {
    super(host.activity());
    this.host = host;
    local = new LocalVault(this);
    ui = new Ui(this);
    VaultMediaStore.purgeTemp(this);
  }

  public String id() {
    return "authenticator";
  }

  public String label() {
    return "验证器";
  }

  @Override
  public String title() {
    if (vault != null) {
      if ("secrets".equals(activeTab)) return secretsUi().pageTitle(vault.secrets);
      if ("cards".equals(activeTab)) return cardsUi().pageTitle();
    }
    return "验证器";
  }

  @Override
  public View headerTitleView() {
    if (vault == null || editingAccounts) return null;
    if ("secrets".equals(activeTab) && !"list".equals(secretsUi().mode)) return null;
    if ("cards".equals(activeTab) && !"list".equals(cardsUi().mode)) return null;

    LinearLayout row = new LinearLayout(this);
    row.setGravity(Gravity.CENTER_VERTICAL);
    HorizontalScrollView tabScroll = new HorizontalScrollView(this);
    tabScroll.setHorizontalScrollBarEnabled(false);
    tabScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
    LinearLayout tabs = new LinearLayout(this);
    tabs.setGravity(Gravity.CENTER_VERTICAL);
    tabs.addView(headerTab("验证器", "totp", false));
    tabs.addView(headerTab("凭据", "secrets", false));
    tabs.addView(headerTab("卡包", "cards", true));
    tabScroll.addView(tabs, new ViewGroup.LayoutParams(-2, -2));
    row.addView(tabScroll, new LinearLayout.LayoutParams(0, -2, 1));
    if ("cards".equals(activeTab)) {
      if (!vault.cards.isEmpty() || !vault.documents.isEmpty()) {
        boolean dual = cardsTwoColumns();
        View layoutBtn =
            ui.iconButton(
                dual ? "layout_rows" : "layout_columns",
                dual ? "切换单栏布局" : "切换双栏布局",
                () -> {
                  getSharedPreferences("authenticator_display", MODE_PRIVATE)
                      .edit()
                      .putBoolean("cards_two_columns", !dual)
                      .apply();
                  host.redraw();
                });
        Button finishBtn = ui.button("完成", () -> cardsUi().setListEditing(false), false);
        finishBtn.setTextColor(Ui.BLUE);
        finishBtn.setPadding(ui.dp(8), 0, ui.dp(8), 0);
        finishBtn.setMinWidth(0);
        finishBtn.setMinimumWidth(0);
        row.addView(layoutBtn);
        row.addView(finishBtn);
        cardsUi().bindToolbar(null, layoutBtn, finishBtn);
      } else if (cardsUi != null) {
        cardsUi.clearChromeRefs();
      }
    }
    return row;
  }

  private LinearLayout headerTab(String label, String tabId, boolean last) {
    boolean active = tabId.equals(activeTab);
    LinearLayout tab = ui.column();
    tab.setGravity(Gravity.CENTER);
    tab.setMinimumHeight(ui.dp(48));
    tab.setPadding(ui.dp(3), 0, ui.dp(3), 0);

    TextView tv = ui.text(label, active ? 18 : 15, active ? Ui.INK : Ui.MUTED);
    tv.setTypeface(
        Typeface.create(active ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL));
    tv.setSingleLine(true);
    tab.addView(tv, new LinearLayout.LayoutParams(-2, -2));

    View bar = new View(this);
    if (active) bar.setBackground(ui.flatBackground(Ui.BLUE, 2));
    LinearLayout.LayoutParams bp =
        new LinearLayout.LayoutParams(ui.dp(18), Math.max(2, ui.dp(3)));
    bp.topMargin = ui.dp(4);
    tab.addView(bar, bp);

    LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(-2, ui.dp(48));
    if (!last) tp.setMarginEnd(ui.dp(8));
    tab.setLayoutParams(tp);
    tab.setFocusable(true);
    tab.setOnClickListener(v -> switchTab(tabId));
    return tab;
  }

  public String headerAction() {
    if (vault != null) {
      if ("secrets".equals(activeTab)) return secretsUi().headerAction();
      if ("cards".equals(activeTab)) return cardsUi().headerAction();
    }
    return "验证器菜单";
  }

  public String headerIcon() {
    if (vault != null) {
      if ("secrets".equals(activeTab)) return secretsUi().headerIcon();
      if ("cards".equals(activeTab)) return cardsUi().headerIcon();
    }
    return "settings";
  }

  public void performHeaderAction() {
    if (vault != null) {
      if ("secrets".equals(activeTab)) {
        secretsUi().performHeaderAction(vault.secrets);
        return;
      }
      if ("cards".equals(activeTab)) {
        cardsUi().performHeaderAction(vault.cards, vault.documents);
        return;
      }
    }
    management();
  }

  public void resume() {
    if (foreground) return;
    foreground = true;
    handler.removeCallbacks(expirePausedEditing);
    if (pausedEditing && SystemClock.elapsedRealtime() - pausedEditingAt > EDIT_GRACE_MS) {
      pausedEditing = false;
      pausedEditTab = "";
      if (secretsUi != null) secretsUi.clearAll();
      if (cardsUi != null) cardsUi.clearAll();
    }
    protectWindow();
    if (vault == null && local.exists()) {
      try {
        if (!local.protectedMode()) {
          completeUnlock(
              () -> {
                consumePausedEditing();
                host.redraw();
                consumePendingDocImport();
                retryBackup();
              });
        } else if (pendingImportUri != null || pendingImportFile != null) {
          host.redraw();
          unlock(
              () -> {
                consumePausedEditing();
                host.redraw();
                consumePendingDocImport();
                retryBackup();
              });
        } else {
          host.redraw();
        }
      } catch (Exception error) {
        notice = "本地验证器无法读取，请从备份恢复";
        host.redraw();
      }
    } else if (vault != null && (pendingImportUri != null || pendingImportFile != null)) {
      consumePendingDocImport();
    }
    handler.removeCallbacks(ticker);
    handler.post(ticker);
  }

  private void protectWindow() {
    if (app.thoughts.mobile.core.PrivacySettings.blockScreenshots(this)) {
      if (!secureOwned) {
        secureBefore =
            (activity().getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE)
                != 0;
      }
      activity().getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
      secureOwned = true;
    } else {
      activity().getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
      secureOwned = false;
      secureBefore = false;
    }
  }

  public void pause() {
    foreground = false;
    if (nativeAuth != null) {
      nativeAuth.cancel();
      nativeAuth = null;
      afterAuth = null;
      changingProtection = false;
    }
    handler.removeCallbacks(ticker);
    boolean keepSecretEdit =
        vault != null
            && "secrets".equals(activeTab)
            && secretsUi != null
            && secretsUi.isEditing();
    boolean keepCardEdit =
        vault != null
            && "cards".equals(activeTab)
            && cardsUi != null
            && (cardsUi.isEditing() || (pickingDocMedia && cardsUi.isViewingDoc()));
    lock(keepSecretEdit || keepCardEdit);
    render();
    if (secureOwned && !secureBefore)
      activity().getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
    secureOwned = false;
  }

  public void destroy() {
    afterAuth = null;
    changingProtection = false;
    pickingKeyFile = false;
    pickingDocMedia = false;
    pausedEditing = false;
    stopNfcReader();
    handler.removeCallbacks(expirePausedEditing);
    pendingKeyTargetId = null;
    pendingKeyIcon = null;
    pendingKeyFieldIndex = -1;
    clearPendingDocImport();
    lock(false);
    VaultMediaStore.purgeTemp(this);
    floatingNotice = null;
    floatingNoticeDot = null;
    floatingNoticeText = null;
    handler.removeCallbacksAndMessages(null);
    io.shutdown();
  }

  private void runOnUiThread(Runnable action) {
    activity().runOnUiThread(action);
  }

  private boolean isFinishing() {
    return activity().isFinishing();
  }

  private boolean isDestroyed() {
    return activity().isDestroyed();
  }

  private void startActivityForResult(Intent intent, int request) {
    activity().startActivityForResult(intent, request);
  }

  private void requestPermissions(String[] permissions, int request) {
    activity().requestPermissions(permissions, request);
  }

  private void lock() {
    lock(false);
  }

  private void lock(boolean keepEditingDraft) {
    epoch++;
    stopNfcReader();
    dismissFloatingNotice();
    synchronized (pendingPasswords) {
      for (char[] password : pendingPasswords) Arrays.fill(password, '\0');
      pendingPasswords.clear();
    }
    unlockedUntil = 0;
    busy = false;
    if (camera != null) {
      camera.dismiss();
      camera = null;
    }
    for (Dialog dialog : new ArrayList<>(dialogs)) dialog.dismiss();
    dialogs.clear();
    batch.destroy();
    destroy(preview);
    preview = new ArrayList<>();
    if (restoreDraft != null) destroy(restoreDraft);
    restoreDraft = null;
    if (restoreSecretsDraft != null) destroySecrets(restoreSecretsDraft);
    restoreSecretsDraft = null;
    if (restoreCardsDraft != null) destroyCards(restoreCardsDraft);
    restoreCardsDraft = null;
    if (restoreDocumentsDraft != null) destroyDocuments(restoreDocumentsDraft);
    restoreDocumentsDraft = null;
    if (vault != null) vault.destroy();
    vault = null;
    if (keepEditingDraft
        && "cards".equals(activeTab)
        && cardsUi != null
        && (cardsUi.isEditing() || (pickingDocMedia && cardsUi.isViewingDoc()))) {
      cardsUi.clearViews();
      if (secretsUi != null) secretsUi.clearAll();
      pausedEditTab = "cards";
      pausedEditing = true;
      pausedEditingAt = SystemClock.elapsedRealtime();
      handler.removeCallbacks(expirePausedEditing);
      handler.postDelayed(expirePausedEditing, EDIT_GRACE_MS);
    } else if (keepEditingDraft
        && "secrets".equals(activeTab)
        && secretsUi != null
        && secretsUi.isEditing()) {
      secretsUi.clearViews();
      if (cardsUi != null) cardsUi.clearAll();
      pausedEditTab = "secrets";
      pausedEditing = true;
      pausedEditingAt = SystemClock.elapsedRealtime();
      handler.removeCallbacks(expirePausedEditing);
      handler.postDelayed(expirePausedEditing, EDIT_GRACE_MS);
    } else {
      handler.removeCallbacks(expirePausedEditing);
      pausedEditing = false;
      pausedEditTab = "";
      if (secretsUi != null) secretsUi.clearAll();
      if (cardsUi != null) cardsUi.clearAll();
      if (!pickingDocMedia) VaultMediaStore.purgeTemp(this);
    }
    if (!pickingKeyFile) {
      pendingKeyTargetId = null;
      pendingKeyIcon = null;
      pendingKeyFieldIndex = -1;
    }
    if (list != null) list.removeAllViews();
    list = null;
    codeViews.clear();
    hotpActions.clear();
    meters.clear();
    hotpCodes.clear();
    filter = "";
    secretFilter = "";
    activeTab = "totp";
    secretsAuthorized = false;
    editingAccounts = false;
    accountMenus.clear();
    layoutButton = addAccountButton = finishEditingButton = null;
    if (content != null) content.removeAllViews();
  }

  private boolean consumePausedEditing() {
    if (!pausedEditing) return false;
    boolean validCard =
        "cards".equals(pausedEditTab)
            && cardsUi != null
            && (cardsUi.isEditing() || cardsUi.isViewingDoc());
    boolean validSecret =
        "secrets".equals(pausedEditTab) && secretsUi != null && secretsUi.isEditing();
    if (!validCard && !validSecret) {
      pausedEditing = false;
      pausedEditTab = "";
      return false;
    }
    pausedEditing = false;
    handler.removeCallbacks(expirePausedEditing);
    if (SystemClock.elapsedRealtime() - pausedEditingAt > EDIT_GRACE_MS) {
      pausedEditTab = "";
      if (secretsUi != null) secretsUi.clearAll();
      if (cardsUi != null) cardsUi.clearAll();
      return false;
    }
    activeTab = pausedEditTab;
    pausedEditTab = "";
    secretsAuthorized = true;
    return true;
  }

  private static void destroy(List<OtpAccount> values) {
    for (OtpAccount value : values) value.destroy();
    values.clear();
  }

  private static void destroySecrets(List<SecretEntry> values) {
    for (SecretEntry value : values) value.destroy();
    values.clear();
  }

  private static void destroyCards(List<BankCard> values) {
    for (BankCard value : values) value.destroy();
    values.clear();
  }

  private static void destroyDocuments(List<IdDocument> values) {
    for (IdDocument value : values) value.destroy();
    values.clear();
  }

  private boolean live(long token) {
    return foreground && token == epoch && !isFinishing() && !isDestroyed();
  }

  private void unlock(Runnable action) {
    if (busy) {
      status("正在处理，请稍候");
      return;
    }
    if (vault != null && SystemClock.elapsedRealtime() < unlockedUntil) {
      action.run();
      return;
    }
    if (vault != null) {
      lock();
      render();
    }
    if (!protectedMode()) {
      try {
        local.prepare(false);
        completeUnlock(action);
      } catch (Exception error) {
        status("无法读取本地验证器");
        recoveryOptions();
      }
      return;
    }
    authenticate(action, true);
  }

  private void authenticate(Runnable action, boolean target) {
    authenticate(action, target, "解锁验证器", "验证身份后查看验证码");
  }

  private void authenticate(Runnable action, Boolean target, String title, String description) {
    KeyguardManager manager = (KeyguardManager) getSystemService(Context.KEYGUARD_SERVICE);
    if (!manager.isDeviceSecure()) {
      changingProtection = false;
      show(
          new AlertDialog.Builder(this)
              .setTitle("先设置手机锁屏密码")
              .setMessage(description + "。")
              .setNegativeButton("取消", null)
              .setPositiveButton(
                  "设置锁屏",
                  (d, w) ->
                      startActivity(new Intent(android.provider.Settings.ACTION_SECURITY_SETTINGS)))
              .create());
      return;
    }
    try {
      // Destructive actions already have a vault and only request a fresh identity check.
      if (target != null) local.prepare(target);
      afterAuth = action;
      if (Build.VERSION.SDK_INT >= 30) {
        CancellationSignal signal = new CancellationSignal();
        nativeAuth = signal;
        new android.hardware.biometrics.BiometricPrompt.Builder(this)
            .setTitle(title)
            .setSubtitle(description)
            .setAllowedAuthenticators(
                android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG
                    | android.hardware.biometrics.BiometricManager.Authenticators.DEVICE_CREDENTIAL)
            .build()
            .authenticate(
                signal,
                activity().getMainExecutor(),
                new android.hardware.biometrics.BiometricPrompt.AuthenticationCallback() {
                  public void onAuthenticationSucceeded(
                      android.hardware.biometrics.BiometricPrompt.AuthenticationResult result) {
                    if (nativeAuth != signal) return;
                    nativeAuth = null;
                    Runnable next = afterAuth;
                    afterAuth = null;
                    if (foreground && next != null) completeUnlock(next);
                  }

                  public void onAuthenticationError(int error, CharSequence message) {
                    if (nativeAuth != signal) return;
                    nativeAuth = null;
                    afterAuth = null;
                    changingProtection = false;
                    if (foreground) render();
                  }
                });
      } else {
        Intent confirm = manager.createConfirmDeviceCredentialIntent(title, description);
        if (confirm == null) throw new Exception();
        startActivityForResult(confirm, AUTH);
      }
    } catch (Exception error) {
      CancellationSignal signal = nativeAuth;
      nativeAuth = null;
      afterAuth = null;
      changingProtection = false;
      if (signal != null) signal.cancel();
      if (target == null) {
        status("无法启动身份验证，请重试");
      } else {
        status("无法解锁本地验证器，请保留文件并从服务器恢复");
        if (local.exists()) recoveryOptions();
      }
    }
  }

  public void onActivityResult(int request, int result, Intent data) {
    if (!host.activeFeature().equals(id())) {
      afterAuth = null;
      changingProtection = false;
      return;
    }
    if (request == AUTH) {
      Runnable next = afterAuth;
      afterAuth = null;
      if (result != Activity.RESULT_OK || next == null) {
        changingProtection = false;
        render();
        return;
      }
      completeUnlock(next);
    } else if (request == PHOTO && result == Activity.RESULT_OK && data != null) {
      List<android.net.Uri> uris = new ArrayList<>();
      if (data.getClipData() != null) {
        for (int i = 0; i < Math.min(32, data.getClipData().getItemCount()); i++)
          uris.add(data.getClipData().getItemAt(i).getUri());
      } else if (data.getData() != null) uris.add(data.getData());
      unlock(() -> readImages(uris));
    } else if (request == DOC_PHOTO) {
      pickingDocMedia = false;
      if (result == Activity.RESULT_OK && data != null) {
        android.net.Uri uri = data.getData();
        if (uri == null && data.getClipData() != null && data.getClipData().getItemCount() > 0) {
          uri = data.getClipData().getItemAt(0).getUri();
        }
        if (uri != null) {
          pendingImportUri = uri;
          pendingImportFile = null;
        }
      }
    } else if (request == DOC_CAMERA) {
      pickingDocMedia = false;
      java.io.File cap = pendingCameraFile;
      pendingCameraFile = null;
      if (result == Activity.RESULT_OK && cap != null && cap.isFile() && cap.length() > 0) {
        pendingImportFile = cap;
        pendingImportUri = null;
      } else if (cap != null) {
        cap.delete();
      }
    } else if (request == KEY_FILE) {
      String targetId = pendingKeyTargetId;
      String icon = pendingKeyIcon;
      int fieldIndex = pendingKeyFieldIndex;
      pickingKeyFile = false;
      pendingKeyTargetId = null;
      pendingKeyIcon = null;
      pendingKeyFieldIndex = -1;
      if (result != Activity.RESULT_OK || data == null || data.getData() == null) return;
      android.net.Uri uri = data.getData();
      long token = epoch;
      io.execute(
          () -> {
            String text = null;
            String err = null;
            try {
              text = readUtf8TextFile(uri, SecretEntry.MAX_TEXT);
            } catch (Exception e) {
              err = e.getMessage();
            }
            String loaded = text;
            String errorMsg = err;
            runOnUiThread(
                () -> {
                  if (token != epoch || isFinishing() || isDestroyed()) return;
                  if (loaded == null) {
                    status(errorMsg == null ? "无法读取密钥文件" : errorMsg);
                    return;
                  }
                  unlock(
                      () -> {
                        if (vault == null) return;
                        consumePausedEditing();
                        secretsAuthorized = true;
                        activeTab = "secrets";
                        if (secretsUi().isEditing())
                          secretsUi().applyKeyFileToDraft(fieldIndex, loaded);
                        else
                          secretsUi().openWithKeyFile(
                              targetId, icon, fieldIndex, vault.secrets, loaded);
                        host.redraw();
                      });
                });
          });
    }
  }

  private void completeUnlock(Runnable next) {
    try {
      if (local.exists() && vault == null) vault = local.load();
      boolean protectedAccess = protectedMode();
      unlockedUntil = protectedAccess ? SystemClock.elapsedRealtime() + 240000 : Long.MAX_VALUE;
      if (protectedAccess) secretsAuthorized = true;
      // onActivityResult can precede onResume; all secret work below remains on the main thread.
      next.run();
    } catch (android.security.keystore.UserNotAuthenticatedException error) {
      changingProtection = false;
      lock();
      notice = "请使用锁屏密码重新验证";
      render();
    } catch (Exception error) {
      changingProtection = false;
      lock();
      notice = "本地密钥无法读取。可先保留本机数据，再恢复服务器备份。";
      render();
      recoveryOptions();
    }
  }

  private void recoveryOptions() {
    show(
        new AlertDialog.Builder(this)
            .setTitle("恢复验证器")
            .setMessage("本机文件会保留。重新建立设备密钥后，可用备份口令恢复服务器备份。")
            .setNegativeButton("取消", null)
            .setPositiveButton(
                "保留文件并恢复",
                (d, w) -> {
                  try {
                    java.io.File old = new java.io.File(getNoBackupFilesDir(), "authenticator");
                    java.io.File retained =
                        new java.io.File(
                            getNoBackupFilesDir(),
                            "authenticator-unreadable-" + System.currentTimeMillis());
                    if (!old.renameTo(retained)) throw new Exception();
                    java.security.KeyStore keys =
                        java.security.KeyStore.getInstance("AndroidKeyStore");
                    keys.load(null);
                    keys.deleteEntry("myserver-authenticator-v1");
                    unlock(() -> backupAccess(this::restoreList));
                  } catch (Exception e) {
                    status("无法保留本地文件，请勿卸载应用");
                  }
                })
            .create());
  }

  private void render() {
    if (content != null) render(content);
  }

  public void render(LinearLayout surface) {
    if (host.activeFeature().equals(id())) protectWindow();
    content = surface;
    content.removeAllViews();
    content.setPadding(0, ui.dp(4), 0, ui.dp(24));
    layoutButton = addAccountButton = finishEditingButton = null;
    content.setSaveEnabled(false);
    content.setSaveFromParentEnabled(false);
    content.setClipChildren(false);
    content.setClipToPadding(false);
    if (Build.VERSION.SDK_INT >= 26)
      content.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
    codeViews.clear();
    hotpActions.clear();
    meters.clear();
    if (vault == null) {
      if (secretsUi != null) secretsUi.clearViews();
      if (cardsUi != null) cardsUi.clearViews();
      ui.space(content, 16);
      android.widget.ImageView emblem = new android.widget.ImageView(this);
      emblem.setImageDrawable(Ui.icon("authenticator", Ui.BLUE));
      content.addView(emblem, new LinearLayout.LayoutParams(ui.dp(44), ui.dp(44)));
      ui.space(content, 24);
      TextView title = ui.text(local.exists() ? "验证器已锁定" : "添加你的第一个账户", 24, Ui.INK);
      title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
      content.addView(title);
      ui.space(content, 12);
      content.addView(ui.text(local.exists() ? "验证身份后查看验证码" : "验证码随手可用", 14, Ui.MUTED));
      ui.space(content, 28);
      content.addView(
          ui.button(
              local.exists() ? "解锁" : "开始使用",
              () ->
                  unlock(
                      () -> {
                        if (vault == null) createVault();
                        else {
                          consumePausedEditing();
                          host.redraw();
                          consumePendingDocImport();
                          retryBackup();
                        }
                      }),
              true));
      if (!notice.isEmpty()) {
        ui.space(content, 16);
        content.addView(ui.text(notice, 14, Ui.ALERT));
      }
      return;
    }
    if ("cards".equals(activeTab)) {
      if (!"list".equals(cardsUi().mode)) {
        cardsUi().renderPage(content, vault.cards, vault.documents);
        return;
      }
      content.setPadding(0, ui.dp(8), 0, ui.dp(24));
      list = ui.column();
      list.setClipChildren(false);
      list.setClipToPadding(false);
      content.addView(list);
      renderList();
      return;
    }
    if ("secrets".equals(activeTab)) {
      if (!"list".equals(secretsUi().mode)) {
        secretsUi().renderPage(content, vault.secrets);
        return;
      }
      if (!vault.secrets.isEmpty()) {
        renderSearchToolbar("搜索凭据");
      }
      list = ui.column();
      list.setClipChildren(false);
      list.setClipToPadding(false);
      content.addView(list);
      renderList();
      return;
    }
    if (!vault.accounts.isEmpty()) {
      LinearLayout toolbar = new LinearLayout(this);
      toolbar.setGravity(Gravity.CENTER_VERTICAL);
      EditText search = field("搜索账户", false);
      search.setInputType(
          android.text.InputType.TYPE_CLASS_TEXT
              | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
      search.setText(filter);
      search.setPadding(ui.dp(12), ui.dp(6), ui.dp(12), ui.dp(6));
      search.setBackground(ui.flatBackground(0xfff3f0ea, 12));
      toolbar.addView(search, new LinearLayout.LayoutParams(0, ui.dp(40), 1));
      boolean dual = twoColumns();
      layoutButton =
          ui.iconButton(
              dual ? "layout_rows" : "layout_columns",
              dual ? "切换单栏布局" : "切换双栏布局",
              () -> {
                getSharedPreferences("authenticator_display", MODE_PRIVATE)
                    .edit()
                    .putBoolean("two_columns", !dual)
                    .apply();
                render();
              });
      toolbar.addView(layoutButton);
      addAccountButton = ui.iconButton("add", "添加账户", this::addMenu);
      toolbar.addView(addAccountButton);
      finishEditingButton = ui.button("完成", () -> setEditingAccounts(false), false);
      toolbar.addView(finishEditingButton);
      content.addView(toolbar);
      ui.space(content, 8);
      search.addTextChangedListener(
          new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int st, int c, int a) {}

            public void onTextChanged(CharSequence s, int st, int b, int c) {
              filter = s.toString();
              renderList();
            }

            public void afterTextChanged(Editable e) {}
          });
    }
    list = ui.column();
    list.setClipChildren(false);
    list.setClipToPadding(false);
    content.addView(list);
    renderList();
  }

  private void renderSearchToolbar(String hint) {
    LinearLayout toolbar = new LinearLayout(this);
    toolbar.setGravity(Gravity.CENTER_VERTICAL);
    EditText search = field(hint, false);
    search.setInputType(
        android.text.InputType.TYPE_CLASS_TEXT
            | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
    search.setText(secretFilter);
    search.setPadding(ui.dp(12), ui.dp(6), ui.dp(12), ui.dp(6));
    search.setBackground(ui.flatBackground(0xfff3f0ea, 12));
    toolbar.addView(search, new LinearLayout.LayoutParams(0, ui.dp(40), 1));
    content.addView(toolbar);
    ui.space(content, 10);
    search.addTextChangedListener(
        new TextWatcher() {
          public void beforeTextChanged(CharSequence s, int st, int c, int a) {}

          public void onTextChanged(CharSequence s, int st, int b, int c) {
            secretFilter = s.toString();
            renderList();
          }

          public void afterTextChanged(Editable e) {}
        });
  }

  private void management() {
    String[] choices =
        vault == null
            ? new String[] {"导入账户", "从服务器恢复", "安全设置"}
            : new String[] {"导入账户", "备份与恢复", "安全设置"};
    show(
        new AlertDialog.Builder(this)
            .setTitle("验证器")
            .setItems(
                choices,
                (d, which) -> {
                  if (which == 0)
                    unlock(
                        () -> {
                          if (vault == null) createVault();
                          else addMenu();
                        });
                  else if (which == 1) {
                    if (vault == null) unlock(() -> backupAccess(this::restoreList));
                    else backupMenu();
                  } else securityMenu();
                })
            .setNegativeButton("关闭", null)
            .create());
  }

  private void switchTab(String tab) {
    if (vault == null || busy || tab.equals(activeTab)) return;
    if (cardsUi != null) cardsUi.setListEditing(false);
    if ("totp".equals(tab)) {
      activeTab = "totp";
      editingAccounts = false;
      secretFilter = "";
      host.redraw();
      return;
    }
    Runnable proceed =
        () -> {
          activeTab = tab;
          editingAccounts = false;
          secretFilter = "";
          host.redraw();
        };
    if (secretsAuthorized) {
      proceed.run();
      return;
    }
    KeyguardManager manager = (KeyguardManager) getSystemService(Context.KEYGUARD_SERVICE);
    if (!manager.isDeviceSecure()) {
      secretsAuthorized = true;
      proceed.run();
      return;
    }
    authenticate(
        () -> {
          secretsAuthorized = true;
          proceed.run();
        },
        null,
        "cards".equals(tab) ? "查看卡包" : "查看私密凭据",
        "cards".equals(tab)
            ? "验证身份后查看银行卡与证件"
            : "验证身份后查看恢复码、助记词与凭据");
  }

  private static String accountTitle(OtpAccount account) {
    return account.issuer.isEmpty() ? account.name : account.issuer;
  }

  private boolean twoColumns() {
    return getSharedPreferences("authenticator_display", MODE_PRIVATE)
        .getBoolean("two_columns", false);
  }

  private boolean cardsTwoColumns() {
    return getSharedPreferences("authenticator_display", MODE_PRIVATE)
        .getBoolean("cards_two_columns", false);
  }

  @Override
  public void renderFooter(LinearLayout footer) {
    footer.removeAllViews();
    if (cardsUi != null && (vault == null || !"cards".equals(activeTab) || !"list".equals(cardsUi.mode))) {
      cardsUi.clearChromeRefs();
    }
  }

  @Override
  public boolean hasBack() {
    return editingAccounts
        || (vault != null && "secrets".equals(activeTab) && !"list".equals(secretsUi().mode))
        || (vault != null
            && "cards".equals(activeTab)
            && (!"list".equals(cardsUi().mode) || cardsUi().isListEditing()));
  }

  @Override
  public void back() {
    if (vault != null && "secrets".equals(activeTab)) {
      if (!secretsUi().handleBack()) {
        activeTab = "totp";
        secretFilter = "";
        host.redraw();
      }
      return;
    }
    if (vault != null && "cards".equals(activeTab)) {
      if (!cardsUi().handleBack()) {
        activeTab = "totp";
        secretFilter = "";
        host.redraw();
      }
      return;
    }
    setEditingAccounts(false);
  }

  private void setEditingAccounts(boolean editing) {
    editingAccounts = editing;
    if (layoutButton != null) layoutButton.setVisibility(editing ? View.GONE : View.VISIBLE);
    if (addAccountButton != null)
      addAccountButton.setVisibility(editing ? View.GONE : View.VISIBLE);
    if (finishEditingButton != null)
      finishEditingButton.setVisibility(editing ? View.VISIBLE : View.GONE);
    for (View menu : accountMenus) menu.setVisibility(editing ? View.VISIBLE : View.GONE);
  }

  private void backupMenu() {
    if (vault == null) return;
    show(
        new AlertDialog.Builder(this)
            .setTitle("备份版本")
            .setMessage(backupText())
            .setPositiveButton("创建快照", (d, w) -> backupAccess(() -> bindAndBackup(true, true)))
            .setNeutralButton("版本历史", (d, w) -> backupAccess(this::restoreList))
            .setNegativeButton("关闭", null)
            .create());
  }

  private boolean protectedMode() {
    try {
      return local.protectedMode();
    } catch (Exception error) {
      return true;
    } // A damaged header must never bypass verification.
  }

  private void securityMenu() {
    boolean enabled = protectedMode();
    String screenshotLabel =
        "禁止截图 · " + app.thoughts.mobile.core.PrivacySettings.label(this);
    String[] choices =
        vault == null
            ? new String[] {"生物验证 · " + (enabled ? "已启用" : "未启用"), screenshotLabel}
            : new String[] {
              "生物验证 · " + (enabled ? "已启用" : "未启用"), screenshotLabel, "修改备份口令"
            };
    show(
        new AlertDialog.Builder(this)
            .setTitle("安全设置")
            .setItems(
                choices,
                (d, which) -> {
                  if (which == 1) {
                    show(
                        app.thoughts.mobile.core.PrivacySettings.createToggleDialog(
                            this,
                            () -> {
                              protectWindow();
                              status(
                                  app.thoughts.mobile.core.PrivacySettings.blockScreenshots(this)
                                      ? "已开启禁止截图"
                                      : "已关闭禁止截图");
                            }));
                    return;
                  }
                  if (which == 2) {
                    changePassword();
                    return;
                  }
                  if (!local.exists()) {
                    status("请先创建或恢复验证器");
                    return;
                  }
                  show(
                      new AlertDialog.Builder(this)
                          .setTitle(enabled ? "关闭生物验证？" : "启用生物验证？")
                          .setMessage(enabled ? "关闭后，打开验证器直接显示验证码。" : "打开验证器时，使用指纹、面容或锁屏密码验证。")
                          .setNegativeButton("取消", null)
                          .setPositiveButton(
                              enabled ? "关闭" : "启用", (dialog, w) -> changeProtection(!enabled))
                          .create());
                })
            .setNegativeButton("关闭", null)
            .create());
  }

  private void changeProtection(boolean target) {
    if (busy || changingProtection) return;
    changingProtection = true;
    authenticate(
        () -> {
          try {
            if (vault == null) throw new IllegalStateException();
            local.save(vault, target);
            unlockedUntil = target ? SystemClock.elapsedRealtime() + 240000 : Long.MAX_VALUE;
            render();
            status(target ? "生物验证已启用" : "已关闭，打开即可查看验证码");
          } catch (Exception error) {
            status("设置未保存，请重试");
          } finally {
            changingProtection = false;
          }
        },
        target);
  }

  private ImageView issuerIcon(OtpAccount entry) {
    if (issuerIcons == null) issuerIcons = new IssuerIcons(getAssets());
    Bitmap image = issuerIcons.image(entry);
    ImageView icon = new ImageView(this);
    icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    icon.setBackground(ui.flatBackground(0xfff3f0eb, 10));
    int padding = ui.dp(8);
    icon.setPadding(padding, padding, padding, padding);
    icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
    if (image == null) icon.setImageDrawable(Ui.icon("authenticator", Ui.MUTED));
    else icon.setImageBitmap(image);
    return icon;
  }

  private void renderList() {
    if (list == null || vault == null) return;
    list.removeAllViews();
    codeViews.clear();
    hotpActions.clear();
    meters.clear();
    accountMenus.clear();
    if ("cards".equals(activeTab)) {
      cardsUi().renderList(list, vault.cards, vault.documents, "", cardsTwoColumns());
      return;
    }
    if ("secrets".equals(activeTab)) {
      secretsUi().renderList(
          list,
          vault.secrets,
          secretFilter.toLowerCase(Locale.ROOT).trim());
      return;
    }
    String query = filter.toLowerCase(Locale.ROOT).trim();
    List<OtpAccount> visible = visibleAccounts(query);
    if (visible.isEmpty()) {
      ui.space(list, 12);
      list.addView(ui.text(vault.accounts.isEmpty() ? "还没有账户" : "没有匹配的账户", 18, Ui.INK));
      if (vault.accounts.isEmpty()) {
        ui.space(list, 8);
        list.addView(ui.button("添加账户", this::addMenu, true));
      }
    } else {
      boolean dual = twoColumns();
      AccountGrid grid =
          new AccountGrid(
              this,
              dual ? 2 : 1,
              ui.dp(8),
              () -> {
                if (vault == null || busy) return false;
                setEditingAccounts(true);
                return true;
              },
              (from, to) -> moveAccounts(visible, from, to));
      for (OtpAccount entry : visible) grid.addCard(accountCard(entry, dual));
      list.addView(grid, new LinearLayout.LayoutParams(-1, -2));
    }
    setEditingAccounts(editingAccounts && !vault.accounts.isEmpty());
    updateCodes();
  }

  private List<OtpAccount> visibleAccounts(String query) {
    List<OtpAccount> visible = new ArrayList<>();
    for (OtpAccount entry : vault.accounts)
      if ((entry.issuer + " " + entry.name).toLowerCase(Locale.ROOT).contains(query))
        visible.add(entry);
    return visible;
  }

  private void moveAccounts(List<OtpAccount> visible, int from, int to) {
    if (vault == null || busy || from == to) return;
    List<OtpAccount> original = new ArrayList<>(vault.accounts);
    List<OtpAccount> order = new ArrayList<>(visible);
    order.add(to, order.remove(from));
    // Reorder only the visible slots so filtering does not change hidden accounts.
    Set<OtpAccount> positions = new HashSet<>(visible);
    int next = 0;
    for (int i = 0; i < original.size(); i++) {
      if (positions.contains(original.get(i))) vault.accounts.set(i, order.get(next++));
    }
    try {
      persist();
    } catch (Exception e) {
      vault.accounts.clear();
      vault.accounts.addAll(original);
      status("排序未保存，请重试");
      return;
    }
    renderList();
    retryBackup();
  }

  private LinearLayout accountCard(OtpAccount entry, boolean dual) {
    LinearLayout card = ui.column();
    card.setPadding(ui.dp(dual ? 9 : 13), ui.dp(7), ui.dp(dual ? 9 : 13), ui.dp(9));
    card.setBackground(ui.background(Ui.PAPER, 14));
    card.setSaveEnabled(false);
    LinearLayout heading = new LinearLayout(this);
    heading.setGravity(Gravity.CENTER_VERTICAL);
    heading.setMinimumHeight(ui.dp(40));
    int iconWidth = ui.dp(dual ? 27 : 32);
    LinearLayout.LayoutParams iconSize = new LinearLayout.LayoutParams(iconWidth, iconWidth);
    iconSize.setMarginEnd(ui.dp(dual ? 6 : 9));
    heading.addView(issuerIcon(entry), iconSize);
    LinearLayout names = ui.column();
    TextView brand = ui.text(accountTitle(entry), dual ? 14 : 16, Ui.INK);
    brand.setTypeface(null, Typeface.BOLD);
    brand.setMaxLines(1);
    brand.setEllipsize(android.text.TextUtils.TruncateAt.END);
    names.addView(brand);
    if (!entry.issuer.isEmpty() && !dual) names.addView(accountName(entry, 12));
    heading.addView(names, new LinearLayout.LayoutParams(0, -2, 1));
    ImageButton menu = ui.iconButton("more", "管理 " + accountTitle(entry), () -> editMenu(entry));
    menu.setPadding(ui.dp(8), ui.dp(8), ui.dp(8), ui.dp(8));
    menu.setMinimumWidth(0);
    menu.setMinimumHeight(0);
    menu.setVisibility(View.GONE);
    heading.addView(menu, new LinearLayout.LayoutParams(ui.dp(36), ui.dp(40)));
    accountMenus.add(menu);
    card.addView(heading);
    if (!entry.issuer.isEmpty() && dual) card.addView(accountName(entry, 11));

    boolean hotp = entry.type.equals("hotp");
    LinearLayout row = new LinearLayout(this);
    row.setGravity(Gravity.CENTER_VERTICAL);
    TextView code = ui.text("", dual ? 24 : 31, Ui.BLUE);
    code.setTypeface(Typeface.MONOSPACE);
    code.setLetterSpacing(.015f);
    code.setSaveEnabled(false);
    code.setMaxLines(1);
    code.setAutoSizeTextTypeUniformWithConfiguration(
        dual ? 10 : 17, dual ? 24 : 31, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
    // Include a stable text height so code changes do not move cards during a drag.
    code.setMinHeight(ui.dp(dual ? 31 : 38));
    code.setGravity(Gravity.CENTER_VERTICAL);
    code.setContentDescription("验证码，点按复制");
    codeViews.put(entry.id, code);
    row.addView(code, new LinearLayout.LayoutParams(0, -2, 1));

    if (hotp && !dual) row.addView(hotpAction(entry, false));
    card.addView(row);
    if (hotp && dual) card.addView(hotpAction(entry, true));
    if (!hotp) {
      ProgressBar meter = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
      meter.setMax(entry.period);
      meter.setProgressTintList(android.content.res.ColorStateList.valueOf(Ui.BLUE));
      meter.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(Ui.LINE));
      meter.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
      LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(-1, ui.dp(3));
      mp.topMargin = ui.dp(4);
      card.addView(meter, mp);
      meters.put(entry.id, meter);
    }
    card.setOnClickListener(
        v -> {
          if (!editingAccounts) copy(entry);
        });
    card.setFocusable(true);
    card.setContentDescription((entry.issuer + " " + entry.name).trim() + "，点按复制验证码，长按编辑");
    return card;
  }

  private TextView accountName(OtpAccount entry, int size) {
    TextView name = ui.text(entry.name, size, Ui.MUTED);
    name.setMaxLines(1);
    name.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
    return name;
  }

  private TextView hotpAction(OtpAccount entry, boolean dual) {
    TextView action = ui.text("", 12, Ui.MUTED);
    action.setMinimumHeight(ui.dp(dual ? 40 : 44));
    action.setGravity(dual ? Gravity.CENTER_VERTICAL | Gravity.END : Gravity.CENTER);
    action.setMinWidth(ui.dp(64));
    action.setContentDescription("生成下一条验证码");
    action.setOnClickListener(
        v -> {
          if (!editingAccounts) copy(entry, true);
        });
    hotpActions.put(entry.id, action);
    return action;
  }

  private void updateCodes() {
    if (vault == null) return;
    long seconds = Math.max(0, System.currentTimeMillis() / 1000);
    for (OtpAccount entry : vault.accounts) {
      TextView view = codeViews.get(entry.id);
      if (view == null) continue;
      try {
        boolean hotp = entry.type.equals("hotp");
        String value = hotp ? hotpCodes.get(entry.id) : entry.code(seconds);
        String label =
            value == null
                ? "生成并复制"
                : value.substring(0, value.length() / 2)
                    + " "
                    + value.substring(value.length() / 2);
        if (!label.contentEquals(view.getText())) view.setText(label);

        if (hotp) hotpActions.get(entry.id).setText(value == null ? "生成 ›" : "下一条 ›");
        else {
          int remaining = entry.period - (int) (seconds % entry.period);
          ProgressBar meter = meters.get(entry.id);
          if (remaining > meter.getProgress()) meter.setProgress(remaining);
          else if (remaining < meter.getProgress()) meter.setProgress(remaining, true);
        }
      } catch (Exception e) {
        view.setText("暂不可用");
      }
    }
  }

  private void copy(OtpAccount entry) {
    copy(entry, false);
  }

  private void copy(OtpAccount entry, boolean advance) {
    if (vault == null || busy) return;
    try {
      boolean generate = entry.type.equals("hotp") && (advance || !hotpCodes.containsKey(entry.id));
      String code =
          entry.type.equals("hotp") && !generate
              ? hotpCodes.get(entry.id)
              : entry.code(Math.max(0, System.currentTimeMillis() / 1000));
      if (generate) {
        if (entry.counter >= Long.MAX_VALUE - 1) throw new IllegalStateException("此账户计数已到上限");
        long previous = entry.counter;
        entry.counter++;
        try {
          persist();
        } catch (Exception error) {
          entry.counter = previous;
          throw error;
        }
        hotpCodes.put(entry.id, code);
        updateCodes();
        retryBackup();
      }
      copySensitive("2FA 验证码", code, "已复制 " + accountTitle(entry) + " 验证码");
    } catch (Exception error) {
      status("验证码未复制，请重新解锁后重试");
    }
  }

  private void copySensitive(String label, String value, String feedback) {
    ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
    ClipData clip = ClipData.newPlainText(label, value);
    if (Build.VERSION.SDK_INT >= 33) {
      PersistableBundle extras = new PersistableBundle();
      extras.putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true);
      clip.getDescription().setExtras(extras);
    }
    clipboard.setPrimaryClip(clip);
    status(feedback);
  }

  private EditText field(String hint, boolean secret) {
    EditText value = new EditText(this);
    value.setHint(hint);
    value.setSingleLine(true);
    value.setTextSize(15);
    value.setSaveEnabled(false);
    value.setInputType(
        android.text.InputType.TYPE_CLASS_TEXT
            | (secret
                ? android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
                : android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS));
    if (Build.VERSION.SDK_INT >= 26)
      value.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
    return value;
  }

  private LinearLayout form() {
    LinearLayout form = ui.column();
    form.setPadding(ui.dp(24), ui.dp(8), ui.dp(24), ui.dp(16));
    return form;
  }

  private void show(Dialog dialog) {
    show(dialog, null);
  }

  private void show(Dialog dialog, Runnable onDismiss) {
    dialog.setOnDismissListener(
        d -> {
          if (onDismiss != null) onDismiss.run();
          dialogs.remove(dialog);
        });
    dialogs.add(dialog);
    app.thoughts.mobile.core.PrivacySettings.applySecureFlag(this, dialog.getWindow());
    dialog.show();
  }

  private void password(String title, boolean confirm, Consumer<char[]> ready) {
    LinearLayout form = form();
    EditText first = field("备份口令（至少 12 个字符）", true);
    form.addView(first);
    EditText again = field("再次输入口令", true);
    if (confirm) form.addView(again);
    if (confirm) {
      ui.space(form, 12);
      form.addView(ui.text("请单独记住口令。丢失手机后，恢复备份需要它。", 13, Ui.MUTED));
    }
    AlertDialog dialog =
        new AlertDialog.Builder(this)
            .setTitle(title)
            .setView(form)
            .setNegativeButton("取消", null)
            .setPositiveButton(confirm ? "保存" : "解密", null)
            .create();
    show(dialog);
    dialog.setOnDismissListener(
        d -> {
          first.setText("");
          again.setText("");
          dialogs.remove(dialog);
        });
    dialog
        .getButton(-1)
        .setOnClickListener(
            v -> {
              if (first.length() < 12 || first.length() > 256) {
                first.setError("需要 12–256 个字符");
                return;
              }
              if (confirm && !first.getText().toString().equals(again.getText().toString())) {
                again.setError("两次口令不一致");
                return;
              }
              char[] value = new char[first.length()];
              first.getText().getChars(0, first.length(), value, 0);
              dialog.dismiss();
              pendingPasswords.add(value);
              ready.accept(value);
            });
  }

  private void createVault() {
    password(
        "设置备份口令",
        true,
        password -> {
          busy = true;
          long token = epoch;
          byte[] salt = VaultCrypto.random(16);
          status("正在保护验证器…");
          io.execute(
              () -> {
                byte[] key = null;
                try {
                  key = VaultCrypto.derive(password, salt);
                  Vault created = new Vault();
                  created.key = key;
                  created.salt = salt;
                  key = null;
                  runOnUiThread(
                      () -> {
                        if (!live(token)) {
                          created.destroy();
                          return;
                        }
                        try {
                          local.save(created);
                          vault = created;
                          busy = false;
                          host.redraw();
                          backupAccess(() -> bindAndBackup(true));
                        } catch (Exception error) {
                          created.destroy();
                          busy = false;
                          status("本地保存失败，请重新解锁后重试");
                        }
                      });
                } catch (Exception error) {
                  runOnUiThread(
                      () -> {
                        if (live(token)) {
                          busy = false;
                          status("创建失败，请重试");
                        }
                      });
                } finally {
                  Arrays.fill(password, '\0');
                  pendingPasswords.remove(password);
                  if (key != null) Arrays.fill(key, (byte) 0);
                }
              });
        });
  }

  private void changePassword() {
    if (vault == null || busy) return;
    password(
        "修改备份口令",
        true,
        password -> {
          busy = true;
          long token = epoch;
          byte[] salt = VaultCrypto.random(16);
          io.execute(
              () -> {
                try {
                  byte[] key = VaultCrypto.derive(password, salt);
                  runOnUiThread(
                      () -> {
                        if (!live(token) || vault == null) {
                          Arrays.fill(key, (byte) 0);
                          return;
                        }
                        byte[] oldKey = vault.key, oldSalt = vault.salt;
                        vault.key = key;
                        vault.salt = salt;
                        try {
                          persist();
                          Arrays.fill(oldKey, (byte) 0);
                          Arrays.fill(oldSalt, (byte) 0);
                          busy = false;
                          render();
                          retryBackup();
                          status("新备份将使用新口令，历史备份仍需原口令");
                        } catch (Exception e) {
                          vault.key = oldKey;
                          vault.salt = oldSalt;
                          Arrays.fill(key, (byte) 0);
                          busy = false;
                          status("修改失败，请重新解锁后重试");
                        }
                      });
                } catch (Exception e) {
                  runOnUiThread(
                      () -> {
                        if (live(token)) {
                          busy = false;
                          status("修改失败");
                        }
                      });
                } finally {
                  Arrays.fill(password, '\0');
                  pendingPasswords.remove(password);
                }
              });
        });
  }

  private void persist() throws Exception {
    String old = vault.revision;
    vault.revision = UUID.randomUUID().toString();
    try {
      local.save(vault);
    } catch (Exception e) {
      vault.revision = old;
      throw e;
    }
  }

  private void addMenu() {
    if (vault == null || busy) return;
    if (batch.received() > 0) {
      show(
          new AlertDialog.Builder(this)
              .setTitle("继续迁移二维码？")
              .setMessage("已扫描 " + batch.received() + " / " + batch.total() + " 张")
              .setNegativeButton(
                  "取消本批次",
                  (d, w) -> {
                    batch.destroy();
                    addMenu();
                  })
              .setPositiveButton("继续扫描", (d, w) -> scan())
              .create());
      return;
    }
    show(
        new AlertDialog.Builder(this)
            .setTitle("添加账户")
            .setItems(
                new String[] {"扫描二维码", "从二维码图片导入", "手动输入", "Google Authenticator 迁移"},
                (d, w) -> {
                  if (w == 0) scan();
                  else if (w == 1) photos();
                  else if (w == 2) manual();
                  else googleHelp();
                })
            .create());
  }

  private void googleHelp() {
    show(
        new AlertDialog.Builder(this)
            .setTitle("从 Google Authenticator 导入")
            .setMessage("在 Google Authenticator 中选择「转移账号 → 导出账号」。在这里扫描导出的二维码；有多张时，请扫描全部后确认。")
            .setNegativeButton("从图片导入", (d, w) -> photos())
            .setPositiveButton("扫描二维码", (d, w) -> scan())
            .create());
  }

  private void scan() {
    if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
      requestPermissions(new String[] {Manifest.permission.CAMERA}, CAMERA);
      return;
    }
    if (vault == null) {
      unlock(this::scan);
      return;
    }
    camera =
        new QrCamera(
            activity(),
            text -> {
              try {
                batch.add(OtpImport.parse(text));
                if (batch.complete()) {
                  camera.dismiss();
                  camera = null;
                  previewImport(batch.take());
                } else
                  camera.progress("已扫描 " + batch.received() + " / " + batch.total() + " 张，请继续");
              } catch (Exception error) {
                if (camera != null) camera.progress(error.getMessage());
              }
            });
    camera.show();
  }

  public void onRequestPermissionsResult(int request, String[] permissions, int[] grants) {
    if (!host.activeFeature().equals(id())) return;
    if (request == CAMERA) {
      if (grants.length > 0 && grants[0] == PackageManager.PERMISSION_GRANTED) unlock(this::scan);
      else status("相机权限未开启，可从二维码图片导入");
    } else if (request == DOC_CAMERA_PERM) {
      if (grants.length > 0 && grants[0] == PackageManager.PERMISSION_GRANTED) {
        launchDocCameraIntent();
      } else {
        pickingDocMedia = false;
        status("相机权限未开启，可从相册导入");
      }
    }
  }

  private void photos() {
    Intent intent =
        new Intent(Intent.ACTION_OPEN_DOCUMENT)
            .setType("image/*")
            .addCategory(Intent.CATEGORY_OPENABLE)
            .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
    startActivityForResult(intent, PHOTO);
  }

  private void readImages(List<android.net.Uri> uris) {
    if (vault == null || uris.isEmpty()) return;
    busy = true;
    long token = epoch;
    status("正在识别二维码…");
    io.execute(
        () -> {
          OtpImport.Batch imported = new OtpImport.Batch();
          List<OtpAccount> decoded = new ArrayList<>();
          try {
            // A selection may contain separate normal QR codes or one complete Google migration
            // batch.
            for (android.net.Uri uri : uris)
              for (String text : QrImages.read(this, uri)) {
                OtpImport.Part part = OtpImport.parse(text);
                if (part.migration) imported.add(part);
                else {
                  decoded.addAll(part.accounts);
                  part.accounts.clear();
                }
                if (decoded.size() + imported.count() > OtpImport.MAX_ACCOUNTS)
                  throw new IllegalArgumentException("一次最多导入 200 个账户");
              }
            if (imported.received() > 0) {
              if (!imported.complete()) throw new IllegalArgumentException("迁移二维码不完整，请一次选择全部图片");
              decoded.addAll(imported.take());
            }
            runOnUiThread(
                () -> {
                  if (!live(token) || vault == null) {
                    destroy(decoded);
                    return;
                  }
                  busy = false;
                  previewImport(decoded);
                });
          } catch (Exception error) {
            destroy(decoded);
            runOnUiThread(
                () -> {
                  if (live(token)) {
                    busy = false;
                    status(
                        error instanceof IllegalArgumentException
                            ? error.getMessage()
                            : "识别失败，请选择清晰的二维码图片");
                  }
                });
          } finally {
            imported.destroy();
          }
        });
  }

  private void manual() {
    LinearLayout form = form();
    EditText issuer = field("服务名称，如 GitHub", false),
        name = field("账号", false),
        secret = field("密钥（Base32）", true);
    form.addView(issuer);
    form.addView(name);
    form.addView(secret);
    Spinner type = new Spinner(this);
    type.setAdapter(
        new ArrayAdapter<String>(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            new String[] {"按时间（TOTP）", "按次数（HOTP）"}));
    form.addView(type);
    EditText counter = field("初始计数（HOTP，默认 0）", false);
    counter.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
    form.addView(counter);
    AlertDialog dialog =
        new AlertDialog.Builder(this)
            .setTitle("手动添加")
            .setView(form)
            .setNegativeButton("取消", null)
            .setPositiveButton("添加", null)
            .create();
    show(dialog);
    dialog.setOnDismissListener(
        d -> {
          secret.setText("");
          dialogs.remove(dialog);
        });
    dialog
        .getButton(-1)
        .setOnClickListener(
            v -> {
              byte[] raw = null;
              try {
                raw = Otp.base32(secret.getText().toString());
                OtpAccount account =
                    OtpAccount.create(
                        issuer.getText().toString(),
                        name.getText().toString(),
                        raw,
                        type.getSelectedItemPosition() == 0 ? "totp" : "hotp",
                        "SHA1",
                        6,
                        30,
                        counter.length() == 0 ? 0 : Long.parseLong(counter.getText().toString()));
                dialog.dismiss();
                previewImport(new ArrayList<>(Collections.singletonList(account)));
              } catch (Exception e) {
                secret.setError("请检查账号、密钥和计数");
              } finally {
                if (raw != null) Arrays.fill(raw, (byte) 0);
              }
            });
  }

  private SecretsUi secretsUi() {
    if (secretsUi != null) return secretsUi;
    secretsUi =
        new SecretsUi(
            new SecretsUi.Host() {
              public Ui ui() {
                return ui;
              }

              public Context context() {
                return AuthenticatorFeature.this;
              }

              public void showDialog(Dialog dialog, Runnable onDismiss) {
                show(dialog, onDismiss);
              }

              public void copySensitive(String label, String value) {
                AuthenticatorFeature.this.copySensitive(
                    label, value, formatCopyFeedback(label));
              }

              public void status(String message) {
                AuthenticatorFeature.this.status(message);
              }

              public void redrawHeader() {
                host.redraw();
              }

              public void renderBody() {
                render();
              }

              public void pickKeyFile() {
                pendingKeyTargetId = secretsUi().draftTargetId();
                pendingKeyIcon = secretsUi().draftIcon();
                pendingKeyFieldIndex = secretsUi().draftPendingFieldIndex();
                pickingKeyFile = true;
                Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("*/*");
                try {
                  startActivityForResult(intent, KEY_FILE);
                } catch (Exception e) {
                  pickingKeyFile = false;
                  pendingKeyTargetId = null;
                  pendingKeyIcon = null;
                  pendingKeyFieldIndex = -1;
                  status("无法打开文件选择器");
                }
              }

              public boolean saveEntry(SecretEntry previous, SecretEntry updated) {
                if (vault == null || busy) return false;
                if (previous == null && vault.secrets.size() >= SecretEntry.MAX_ENTRIES) {
                  status("最多保存 200 条凭据");
                  return false;
                }
                int index = previous == null ? -1 : vault.secrets.indexOf(previous);
                if (previous != null && index < 0) return false;
                if (index < 0) vault.secrets.add(0, updated);
                else vault.secrets.set(index, updated);
                try {
                  persist();
                } catch (Exception e) {
                  if (index < 0) vault.secrets.remove(updated);
                  else vault.secrets.set(index, previous);
                  status("保存失败，请检查容量或重新解锁");
                  return false;
                }
                if (previous != null) previous.destroy();
                activeTab = "secrets";
                retryBackup();
                status("凭据已保存");
                return true;
              }

              public void toggleChecklistUsed(
                  SecretEntry entry, SecretEntry.CheckItem item) {
                if (vault == null || busy) return;
                item.used = !item.used;
                try {
                  persist();
                  render();
                  retryBackup();
                } catch (Exception e) {
                  item.used = !item.used;
                  status("状态未保存，请重试");
                }
              }

              public void requestDelete(SecretEntry entry) {
                if (vault == null || busy || afterAuth != null) return;
                String secretId = entry.id;
                show(
                    new AlertDialog.Builder(AuthenticatorFeature.this)
                        .setTitle("删除这条凭据？")
                        .setMessage(entry.title + "\n删除后仅可从历史备份中恢复。")
                        .setNegativeButton("取消", null)
                        .setPositiveButton(
                            "验证后删除",
                            (d, w) -> {
                              if (vault == null || busy || afterAuth != null) return;
                              authenticate(
                                  () -> deleteVerifiedSecret(secretId),
                                  null,
                                  "确认删除凭据",
                                  "验证身份后删除该凭据");
                            })
                        .create());
              }
            });
    return secretsUi;
  }

  private void deleteVerifiedSecret(String secretId) {
    if (vault == null) return;
    for (int index = 0; index < vault.secrets.size(); index++) {
      SecretEntry entry = vault.secrets.get(index);
      if (!entry.id.equals(secretId)) continue;
      vault.secrets.remove(index);
      try {
        persist();
      } catch (Exception e) {
        vault.secrets.add(index, entry);
        render();
        status("删除未保存，请重新解锁后重试");
        return;
      }
      entry.destroy();
      if (secretsUi != null && secretId.equals(secretsUi.activeId)) {
        secretsUi.activeId = null;
        secretsUi.editing = false;
        secretsUi.mode = "list";
      }
      host.redraw();
      retryBackup();
      status("凭据已删除");
      return;
    }
    render();
  }

  private CardsUi cardsUi() {
    if (cardsUi != null) return cardsUi;
    cardsUi =
        new CardsUi(
            new CardsUi.Host() {
              public Ui ui() {
                return ui;
              }

              public Context context() {
                return AuthenticatorFeature.this;
              }

              public void showDialog(Dialog dialog, Runnable onDismiss) {
                show(dialog, onDismiss);
              }

              public void copySensitive(String label, String value) {
                AuthenticatorFeature.this.copySensitive(
                    label, value, formatCopyFeedback(label));
              }

              public void status(String message) {
                AuthenticatorFeature.this.status(message);
              }

              public void redrawHeader() {
                host.redraw();
              }

              public void renderBody() {
                render();
              }

              public boolean hasNfc() {
                return NfcAdapter.getDefaultAdapter(AuthenticatorFeature.this) != null;
              }

              public void scanNfcCard(Consumer<EmvNfcReader.CardData> onCard) {
                AuthenticatorFeature.this.scanNfcCard(onCard);
              }

              public boolean saveCard(BankCard previous, BankCard updated) {
                if (vault == null || busy) return false;
                if (previous == null && vault.cards.size() >= BankCard.MAX_CARDS) {
                  status("最多保存 100 张银行卡");
                  return false;
                }
                int index = previous == null ? -1 : vault.cards.indexOf(previous);
                if (previous != null && index < 0) return false;
                if (index < 0) vault.cards.add(0, updated);
                else vault.cards.set(index, updated);
                try {
                  persist();
                } catch (Exception e) {
                  if (index < 0) vault.cards.remove(updated);
                  else vault.cards.set(index, previous);
                  status("保存失败，请检查容量或重新解锁");
                  return false;
                }
                if (previous != null) previous.destroy();
                activeTab = "cards";
                retryBackup();
                status("银行卡已保存");
                return true;
              }

              public void moveCards(List<BankCard> visible, int from, int to) {
                AuthenticatorFeature.this.moveCards(visible, from, to);
              }

              public void requestDelete(BankCard card) {
                if (vault == null || busy || afterAuth != null) return;
                String cardId = card.id;
                show(
                    new AlertDialog.Builder(AuthenticatorFeature.this)
                        .setTitle("删除这张银行卡？")
                        .setMessage(card.title + "\n删除后仅可从历史备份中恢复。")
                        .setNegativeButton("取消", null)
                        .setPositiveButton(
                            "验证后删除",
                            (d, w) -> {
                              if (vault == null || busy || afterAuth != null) return;
                              authenticate(
                                  () -> deleteVerifiedCard(cardId),
                                  null,
                                  "确认删除银行卡",
                                  "验证身份后删除该银行卡");
                            })
                        .create());
              }

              public boolean saveDocument(IdDocument previous, IdDocument updated) {
                if (vault == null || busy) return false;
                if (previous == null && vault.documents.size() >= IdDocument.MAX_DOCS) {
                  status("最多保存 100 份证件");
                  return false;
                }
                int index = previous == null ? -1 : vault.documents.indexOf(previous);
                if (previous != null && index < 0) return false;
                if (index < 0) vault.documents.add(0, updated);
                else vault.documents.set(index, updated);
                try {
                  persist();
                } catch (Exception e) {
                  if (index < 0) vault.documents.remove(updated);
                  else vault.documents.set(index, previous);
                  status("保存失败，请检查容量或重新解锁");
                  return false;
                }
                if (previous != null) previous.destroy();
                VaultMediaStore.pruneUnreferenced(AuthenticatorFeature.this, vault);
                activeTab = "cards";
                retryBackup();
                status("证件已保存");
                return true;
              }

              public void moveDocuments(List<IdDocument> visible, int from, int to) {
                AuthenticatorFeature.this.moveDocuments(visible, from, to);
              }

              public void requestDeleteDocument(IdDocument doc) {
                if (vault == null || busy || afterAuth != null) return;
                String docId = doc.id;
                show(
                    new AlertDialog.Builder(AuthenticatorFeature.this)
                        .setTitle("删除这份证件？")
                        .setMessage(doc.title + "\n删除后仅可从历史备份中恢复。")
                        .setNegativeButton("取消", null)
                        .setPositiveButton(
                            "验证后删除",
                            (d, w) -> {
                              if (vault == null || busy || afterAuth != null) return;
                              authenticate(
                                  () -> deleteVerifiedDocument(docId),
                                  null,
                                  "确认删除证件",
                                  "验证身份后删除该证件");
                            })
                        .create());
              }

              public void captureDocScan() {
                if (checkSelfPermission(Manifest.permission.CAMERA)
                    != PackageManager.PERMISSION_GRANTED) {
                  pickingDocMedia = true;
                  requestPermissions(
                      new String[] {Manifest.permission.CAMERA}, DOC_CAMERA_PERM);
                  return;
                }
                launchDocCameraIntent();
              }

              public void pickDocScan() {
                pickingDocMedia = true;
                Intent gallery =
                    new Intent(Intent.ACTION_PICK)
                        .setDataAndType(
                            MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "image/*")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                try {
                  startActivityForResult(gallery, DOC_PHOTO);
                  return;
                } catch (ActivityNotFoundException ignored) {
                } catch (Exception ignored) {
                }
                Intent getContent =
                    new Intent(Intent.ACTION_GET_CONTENT)
                        .setType("image/*")
                        .addCategory(Intent.CATEGORY_OPENABLE)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                try {
                  startActivityForResult(getContent, DOC_PHOTO);
                  return;
                } catch (ActivityNotFoundException ignored) {
                } catch (Exception ignored) {
                }
                Intent openDoc =
                    new Intent(Intent.ACTION_OPEN_DOCUMENT)
                        .addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("image/*");
                try {
                  startActivityForResult(openDoc, DOC_PHOTO);
                } catch (Exception e) {
                  pickingDocMedia = false;
                  status("无法打开系统相册");
                }
              }

              public boolean canAutoRecognizeDoc() {
                return serverProfile() != null && account().can("authenticator.write");
              }

              public void saveCroppedScan(
                  Bitmap source,
                  RectF normRect,
                  int rotationTurns,
                  int enhanceMode,
                  String label,
                  boolean autoRecognize,
                  BiConsumer<IdDocument.ScanAttachment, JSONObject> onSaved) {
                long token = epoch;
                ServerProfile profile = serverProfile();
                boolean allowOcr =
                    autoRecognize && profile != null && account().can("authenticator.write");
                io.execute(
                    () -> {
                      IdDocument.ScanAttachment att = null;
                      JSONObject recognized = null;
                      String err = null;
                      String ocrErr = null;
                      byte[] jpeg = null;
                      try {
                        DocImageProcessor.EncodedScan encoded =
                            DocImageProcessor.cropEnhanceEncode(
                                source, normRect, rotationTurns, enhanceMode);
                        jpeg = encoded.jpeg;
                        att =
                            VaultMediaStore.saveEncrypted(
                                AuthenticatorFeature.this,
                                jpeg,
                                label,
                                encoded.width,
                                encoded.height);
                        if (allowOcr && att != null && jpeg != null && jpeg.length > 0) {
                          try (VaultMediaTransfer xfer = new VaultMediaTransfer(profile)) {
                            recognized = xfer.recognizeDocument(jpeg);
                          } catch (Exception ocrEx) {
                            ocrErr = ocrEx.getMessage();
                          }
                        }
                      } catch (Exception e) {
                        err = e.getMessage();
                      } finally {
                        if (jpeg != null) Arrays.fill(jpeg, (byte) 0);
                      }
                      IdDocument.ScanAttachment result = att;
                      JSONObject parsed = recognized;
                      String errorMsg = err;
                      String ocrErrorMsg = ocrErr;
                      runOnUiThread(
                          () -> {
                            if (token != epoch || isFinishing() || isDestroyed()) {
                              if (result != null) result.destroy();
                              return;
                            }
                            if (result == null) {
                              status(errorMsg == null ? "扫描件保存失败" : errorMsg);
                            } else if (allowOcr && parsed == null) {
                              status(
                                  ocrErrorMsg == null || ocrErrorMsg.isEmpty()
                                      ? "扫描件已保存，自动识别未完成"
                                      : "扫描件已保存，识别失败：" + ocrErrorMsg);
                            }
                            onSaved.accept(result, parsed);
                          });
                    });
              }

              public void recognizeExistingScan(
                  IdDocument.ScanAttachment scan, Consumer<JSONObject> onParsed) {
                if (scan == null) {
                  onParsed.accept(null);
                  return;
                }
                final IdDocument.ScanAttachment att = scan.copy();
                final ServerProfile profile = serverProfile();
                if (profile == null || !account().can("authenticator.write")) {
                  att.destroy();
                  status("未连接具备写入权限的服务器，无法识别");
                  onParsed.accept(null);
                  return;
                }
                long token = epoch;
                io.execute(
                    () -> {
                      JSONObject recognized = null;
                      String err = null;
                      byte[] jpeg = null;
                      try {
                        ensureScanCached(profile, att);
                        jpeg = VaultMediaStore.decryptBytes(AuthenticatorFeature.this, att);
                        try (VaultMediaTransfer xfer = new VaultMediaTransfer(profile)) {
                          recognized = xfer.recognizeDocument(jpeg);
                        }
                      } catch (Exception e) {
                        err = e.getMessage();
                      } finally {
                        if (jpeg != null) Arrays.fill(jpeg, (byte) 0);
                        att.destroy();
                      }
                      JSONObject parsed = recognized;
                      String errorMsg = err;
                      runOnUiThread(
                          () -> {
                            if (token != epoch || isFinishing() || isDestroyed()) return;
                            if (parsed == null) {
                              status(
                                  errorMsg == null || errorMsg.isEmpty()
                                      ? "证件识别失败"
                                      : "证件识别失败：" + errorMsg);
                            }
                            onParsed.accept(parsed);
                          });
                    });
              }

              public void loadScanBitmap(
                  IdDocument.ScanAttachment scan, int maxEdge, Consumer<Bitmap> onBitmap) {
                if (scan == null) {
                  onBitmap.accept(null);
                  return;
                }
                final IdDocument.ScanAttachment att = scan.copy();
                final ServerProfile profile = serverProfile();
                long token = epoch;
                io.execute(
                    () -> {
                      Bitmap bmp = null;
                      try {
                        ensureScanCached(profile, att);
                        bmp =
                            VaultMediaStore.decryptToBitmap(
                                AuthenticatorFeature.this, att, maxEdge);
                      } catch (Exception ignored) {
                      } finally {
                        att.destroy();
                      }
                      Bitmap result = bmp;
                      runOnUiThread(
                          () -> {
                            if (token != epoch || isFinishing() || isDestroyed()) {
                              if (result != null && !result.isRecycled()) result.recycle();
                              return;
                            }
                            onBitmap.accept(result);
                          });
                    });
              }

              public void shareWatermarkedScan(
                  IdDocument doc, IdDocument.ScanAttachment scan, String watermarkText) {
                if (scan == null) return;
                final IdDocument.ScanAttachment att = scan.copy();
                final ServerProfile profile = serverProfile();
                long token = epoch;
                status("正在生成水印副本...");
                io.execute(
                    () -> {
                      java.io.File out = null;
                      String err = null;
                      Bitmap bmp = null;
                      byte[] wmJpeg = null;
                      try {
                        ensureScanCached(profile, att);
                        bmp =
                            VaultMediaStore.decryptToBitmap(
                                AuthenticatorFeature.this, att, 1600);
                        wmJpeg = DocImageProcessor.createWatermarkedJpeg(bmp, watermarkText);
                        out = VaultMediaStore.prepareExportFile(AuthenticatorFeature.this, wmJpeg);
                      } catch (Exception e) {
                        err = e.getMessage();
                      } finally {
                        att.destroy();
                        if (bmp != null && !bmp.isRecycled()) bmp.recycle();
                        if (wmJpeg != null) Arrays.fill(wmJpeg, (byte) 0);
                      }
                      java.io.File exportFile = out;
                      String errorMsg = err;
                      runOnUiThread(
                          () -> {
                            if (!live(token)) {
                              if (exportFile != null) exportFile.delete();
                              return;
                            }
                            if (exportFile == null) {
                              status(errorMsg == null ? "生成水印副本失败" : errorMsg);
                              return;
                            }
                            try {
                              pickingDocMedia = true;
                              android.net.Uri uri =
                                  VaultFileProvider.exportUri(
                                      AuthenticatorFeature.this, exportFile);
                              Intent share =
                                  new Intent(Intent.ACTION_SEND)
                                      .setType("image/jpeg")
                                      .putExtra(Intent.EXTRA_STREAM, uri)
                                      .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                              startActivity(
                                  Intent.createChooser(
                                      share, doc.title + " · " + scan.label));
                            } catch (Exception e) {
                              pickingDocMedia = false;
                              exportFile.delete();
                              status("无法打开分享面板");
                            }
                          });
                    });
              }

              public boolean scanFileExists(IdDocument.ScanAttachment scan) {
                return VaultMediaStore.exists(AuthenticatorFeature.this, scan);
              }

              public void onDocumentDiscardOrClose() {
                VaultMediaStore.pruneUnreferenced(AuthenticatorFeature.this, vault);
              }
            });
    return cardsUi;
  }

  private void moveCards(List<BankCard> visible, int from, int to) {
    if (vault == null || busy || from == to) return;
    List<BankCard> original = new ArrayList<>(vault.cards);
    List<BankCard> order = new ArrayList<>(visible);
    order.add(to, order.remove(from));
    Set<BankCard> positions = new HashSet<>(visible);
    int next = 0;
    for (int i = 0; i < original.size(); i++) {
      if (positions.contains(original.get(i))) vault.cards.set(i, order.get(next++));
    }
    try {
      persist();
    } catch (Exception e) {
      vault.cards.clear();
      vault.cards.addAll(original);
      status("排序未保存，请重试");
      return;
    }
    renderList();
    retryBackup();
  }

  private void deleteVerifiedCard(String cardId) {
    if (vault == null) return;
    for (int index = 0; index < vault.cards.size(); index++) {
      BankCard card = vault.cards.get(index);
      if (!card.id.equals(cardId)) continue;
      vault.cards.remove(index);
      try {
        persist();
      } catch (Exception e) {
        vault.cards.add(index, card);
        render();
        status("删除未保存，请重新解锁后重试");
        return;
      }
      card.destroy();
      if (cardsUi != null && cardId.equals(cardsUi.activeId)) {
        cardsUi.clearAll();
      }
      host.redraw();
      retryBackup();
      status("银行卡已删除");
      return;
    }
    render();
  }

  private void moveDocuments(List<IdDocument> visible, int from, int to) {
    if (vault == null || busy || from == to) return;
    List<IdDocument> original = new ArrayList<>(vault.documents);
    List<IdDocument> order = new ArrayList<>(visible);
    order.add(to, order.remove(from));
    Set<IdDocument> positions = new HashSet<>(visible);
    int next = 0;
    for (int i = 0; i < original.size(); i++) {
      if (positions.contains(original.get(i))) vault.documents.set(i, order.get(next++));
    }
    try {
      persist();
    } catch (Exception e) {
      vault.documents.clear();
      vault.documents.addAll(original);
      status("排序未保存，请重试");
      return;
    }
    renderList();
    retryBackup();
  }

  private void deleteVerifiedDocument(String docId) {
    if (vault == null) return;
    for (int index = 0; index < vault.documents.size(); index++) {
      IdDocument doc = vault.documents.get(index);
      if (!doc.id.equals(docId)) continue;
      vault.documents.remove(index);
      try {
        persist();
      } catch (Exception e) {
        vault.documents.add(index, doc);
        render();
        status("删除未保存，请重新解锁后重试");
        return;
      }
      doc.destroy();
      VaultMediaStore.pruneUnreferenced(this, vault);
      if (cardsUi != null && docId.equals(cardsUi.activeId)) {
        cardsUi.clearAll();
      }
      host.redraw();
      retryBackup();
      status("证件已删除");
      return;
    }
    render();
  }

  private void launchDocCameraIntent() {
    java.io.File cap = VaultMediaStore.prepareCaptureFile(this);
    pendingCameraFile = cap;
    pickingDocMedia = true;
    Intent intent = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
    intent.putExtra(MediaStore.EXTRA_OUTPUT, VaultFileProvider.captureUri(this, cap));
    intent.addFlags(
        Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
    try {
      startActivityForResult(intent, DOC_CAMERA);
    } catch (Exception e) {
      pickingDocMedia = false;
      pendingCameraFile = null;
      cap.delete();
      status("无法启动相机拍照");
    }
  }

  private void clearPendingDocImport() {
    if (pendingCameraFile != null) {
      pendingCameraFile.delete();
      pendingCameraFile = null;
    }
    if (pendingImportFile != null) {
      pendingImportFile.delete();
      pendingImportFile = null;
    }
    pendingImportUri = null;
  }

  private void consumePendingDocImport() {
    final java.io.File file = pendingImportFile;
    final android.net.Uri uri = pendingImportUri;
    pendingImportFile = null;
    pendingImportUri = null;
    if (file == null && uri == null) return;
    if (vault == null || cardsUi == null || !"doc_form".equals(cardsUi.mode)) {
      if (file != null) file.delete();
      return;
    }
    long token = epoch;
    io.execute(
        () -> {
          Bitmap bmp = null;
          String err = null;
          try {
            if (file != null) bmp = DocImageProcessor.decodeFile(file, 2048);
            else bmp = DocImageProcessor.decodeUri(this, uri, 2048);
          } catch (Exception e) {
            err = e.getMessage();
          } finally {
            if (file != null) file.delete();
          }
          Bitmap loaded = bmp;
          String errorMsg = err;
          runOnUiThread(
              () -> {
                if (!live(token) || vault == null || cardsUi == null || !"doc_form".equals(cardsUi.mode)) {
                  if (loaded != null && !loaded.isRecycled()) loaded.recycle();
                  return;
                }
                if (loaded == null) {
                  status(errorMsg == null ? "无法读取扫描图片" : errorMsg);
                  return;
                }
                cardsUi.openDocCropper(loaded);
              });
        });
  }

  private void ensureScanCached(ServerProfile profile, IdDocument.ScanAttachment att)
      throws Exception {
    if (VaultMediaStore.exists(this, att)) return;
    if (profile == null || !isBackupServer(profile) || !account().can("authenticator.read"))
      throw new java.io.FileNotFoundException("扫描件未在本地缓存");
    try (VaultMediaTransfer xfer = new VaultMediaTransfer(profile)) {
      byte[] blob = xfer.download(att.cipherSha256, att.cipherBytes);
      VaultMediaStore.saveDownloadedCiphertext(this, att, blob);
    }
  }

  private void stopNfcReader() {
    if (!nfcReaderActive) return;
    nfcReaderActive = false;
    NfcAdapter adapter = NfcAdapter.getDefaultAdapter(this);
    if (adapter != null) {
      try {
        adapter.disableReaderMode(activity());
      } catch (Exception ignored) {}
    }
  }

  private void scanNfcCard(Consumer<EmvNfcReader.CardData> onCard) {
    NfcAdapter adapter = NfcAdapter.getDefaultAdapter(this);
    if (adapter == null) {
      status("当前设备不支持 NFC");
      return;
    }
    if (!adapter.isEnabled()) {
      show(
          new AlertDialog.Builder(this)
              .setTitle("NFC 未开启")
              .setMessage("开启 NFC 后可将银行卡贴近手机背面读取卡号和有效期。")
              .setNegativeButton("取消", null)
              .setPositiveButton(
                  "去开启",
                  (d, w) -> {
                    try {
                      startActivity(
                          new Intent(android.provider.Settings.ACTION_NFC_SETTINGS));
                    } catch (Exception ignored) {
                      status("请在系统设置中开启 NFC");
                    }
                  })
              .create());
      return;
    }

    Dialog sheet = new Dialog(this);
    sheet.requestWindowFeature(Window.FEATURE_NO_TITLE);

    LinearLayout root = ui.column();
    android.graphics.drawable.GradientDrawable bg =
        new android.graphics.drawable.GradientDrawable();
    bg.setColor(Ui.PAPER);
    float r = ui.dp(20);
    bg.setCornerRadii(new float[] {r, r, r, r, 0, 0, 0, 0});
    root.setBackground(bg);
    root.setGravity(Gravity.CENTER_HORIZONTAL);
    root.setPadding(ui.dp(24), ui.dp(10), ui.dp(24), ui.dp(24));

    View handle = new View(this);
    handle.setBackground(ui.flatBackground(0xffd5cfc4, 2));
    LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(ui.dp(34), ui.dp(3));
    hp.bottomMargin = ui.dp(20);
    root.addView(handle, hp);

    LinearLayout badge = ui.column();
    badge.setGravity(Gravity.CENTER);
    badge.setBackground(ui.flatBackground(0x149b5a43, 28));
    ImageView icon = new ImageView(this);
    icon.setImageDrawable(SecretIcons.get("card", Ui.BLUE));
    badge.addView(icon, new LinearLayout.LayoutParams(ui.dp(26), ui.dp(26)));
    root.addView(badge, new LinearLayout.LayoutParams(ui.dp(56), ui.dp(56)));

    ui.space(root, 14);
    TextView prompt = ui.text("将银行卡贴近手机背面", 17, Ui.INK);
    prompt.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    root.addView(prompt);

    ui.space(root, 6);
    TextView stateTv = ui.text("读取卡号与有效期", 13, Ui.MUTED);
    stateTv.setGravity(Gravity.CENTER);
    root.addView(stateTv);

    ui.space(root, 20);
    Button cancel = ui.button("取消", sheet::dismiss, false);
    root.addView(cancel, new LinearLayout.LayoutParams(-1, -2));

    sheet.setContentView(root);
    Window win = sheet.getWindow();
    if (win != null) {
      win.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0));
      win.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
      win.setGravity(Gravity.BOTTOM);
    }

    AtomicBoolean reading = new AtomicBoolean(false);
    AtomicBoolean closed = new AtomicBoolean(false);
    long token = epoch;
    Runnable finishSheet =
        () -> {
          closed.set(true);
          stopNfcReader();
        };
    show(sheet, finishSheet);

    Bundle extras = new Bundle();
    extras.putInt(NfcAdapter.EXTRA_READER_PRESENCE_CHECK_DELAY, 250);
    int flags =
        NfcAdapter.FLAG_READER_NFC_A
            | NfcAdapter.FLAG_READER_NFC_B
            | NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK
            | NfcAdapter.FLAG_READER_NO_PLATFORM_SOUNDS;

    try {
      nfcReaderActive = true;
      adapter.enableReaderMode(
          activity(),
          tag -> {
            if (closed.get() || !reading.compareAndSet(false, true)) return;
            runOnUiThread(
                () -> {
                  if (!closed.get() && live(token)) {
                    stateTv.setTextColor(Ui.BLUE);
                    stateTv.setText("正在读取…");
                  }
                });
            IsoDep iso = IsoDep.get(tag);
            if (iso == null) {
              reading.set(false);
              runOnUiThread(
                  () -> {
                    if (!closed.get() && live(token)) {
                      stateTv.setTextColor(Ui.ALERT);
                      stateTv.setText("不支持此卡片，请使用带闪付标志的芯片卡");
                    }
                  });
              return;
            }
            try {
              iso.connect();
              iso.setTimeout(3000);
              EmvNfcReader.CardData card = EmvNfcReader.read(iso);
              runOnUiThread(
                  () -> {
                    if (closed.get() || !live(token)) return;
                    closed.set(true);
                    stopNfcReader();
                    View decor = sheet.getWindow() != null ? sheet.getWindow().getDecorView() : null;
                    if (decor != null) decor.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                    sheet.dismiss();
                    onCard.accept(card);
                    status("已读取卡号" + (card.expiry.isEmpty() ? "" : "与有效期"));
                  });
            } catch (Exception e) {
              reading.set(false);
              String msg =
                  e instanceof TagLostException
                      ? "移开太快，请保持贴紧重试"
                      : "未读取到卡信息，请调整贴卡位置重试";
              runOnUiThread(
                  () -> {
                    if (!closed.get() && live(token)) {
                      stateTv.setTextColor(Ui.ALERT);
                      stateTv.setText(msg);
                    }
                  });
            } finally {
              try {
                iso.close();
              } catch (Exception ignored) {}
            }
          },
          flags,
          extras);
    } catch (Exception e) {
      stopNfcReader();
      sheet.dismiss();
      status("无法启用 NFC 读卡");
    }
  }

  private String readUtf8TextFile(android.net.Uri uri, int maxBytes) throws Exception {
    try (java.io.InputStream in = getContentResolver().openInputStream(uri)) {
      if (in == null) throw new IllegalArgumentException("无法打开文件");
      java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
      byte[] buf = new byte[2048];
      int total = 0;
      int n;
      while ((n = in.read(buf)) >= 0) {
        total += n;
        if (total > maxBytes) throw new IllegalArgumentException("文件过大（限 8KB）");
        out.write(buf, 0, n);
      }
      String text = out.toString(java.nio.charset.StandardCharsets.UTF_8.name()).trim();
      if (text.isEmpty()) throw new IllegalArgumentException("文件内容为空");
      if (text.indexOf('\0') >= 0) throw new IllegalArgumentException("仅支持文本密钥文件");
      return text;
    }
  }

  private void previewImport(List<OtpAccount> values) {
    previewImport(
        values, Collections.emptyList(), Collections.emptyList(), Collections.emptyList());
  }

  private void previewImport(
      List<OtpAccount> values,
      List<SecretEntry> extraSecrets,
      List<BankCard> extraCards,
      List<IdDocument> extraDocs) {
    if (vault == null) {
      destroy(values);
      destroySecrets(extraSecrets);
      destroyCards(extraCards);
      destroyDocuments(extraDocs);
      return;
    }
    destroy(preview);
    preview = values;
    List<SecretEntry> incomingSecrets = new ArrayList<>();
    for (SecretEntry s : extraSecrets) incomingSecrets.add(s.copy());
    List<BankCard> incomingCards = new ArrayList<>();
    for (BankCard c : extraCards) incomingCards.add(c.copy());
    List<IdDocument> incomingDocs = new ArrayList<>();
    for (IdDocument d : extraDocs) incomingDocs.add(d.copy());
    ImportPlan plan = new ImportPlan(vault.accounts, values);
    List<SecretEntry> newSecrets = filterNewSecrets(vault.secrets, incomingSecrets);
    List<BankCard> newCards = filterNewCards(vault.cards, incomingCards);
    List<IdDocument> newDocs = filterNewDocuments(vault.documents, incomingDocs);
    if (plan.choices.isEmpty() && newSecrets.isEmpty() && newCards.isEmpty() && newDocs.isEmpty()) {
      destroy(preview);
      destroySecrets(incomingSecrets);
      destroyCards(incomingCards);
      destroyDocuments(incomingDocs);
      status("这些账户、凭据、银行卡和证件已经存在");
      return;
    }
    if (plan.choices.isEmpty()) {
      destroy(preview);
      confirmMergeSecretsAndCards(
          incomingSecrets, newSecrets, incomingCards, newCards, incomingDocs, newDocs);
      return;
    }
    String[] labels = new String[plan.choices.size()];
    boolean[] checked = new boolean[labels.length];
    Arrays.fill(checked, true);
    for (int i = 0; i < labels.length; i++) {
      ImportPlan.Choice choice = plan.choices.get(i);
      OtpAccount a = choice.incoming;
      labels[i] =
          (choice.existing == null ? "" : "更新计数 · ")
              + (a.issuer.isEmpty() ? "" : a.issuer + " · ")
              + a.name;
    }
    StringBuilder titleSb = new StringBuilder("导入 ").append(labels.length).append(" 个账户");
    if (!newSecrets.isEmpty()) titleSb.append("、").append(newSecrets.size()).append(" 条凭据");
    if (!newCards.isEmpty()) titleSb.append("、").append(newCards.size()).append(" 张银行卡");
    if (!newDocs.isEmpty()) titleSb.append("、").append(newDocs.size()).append(" 份证件");
    if (plan.duplicates > 0) titleSb.append(" · 自动去重");
    AlertDialog dialog =
        new AlertDialog.Builder(this)
            .setTitle(titleSb.toString())
            .setMultiChoiceItems(labels, checked, (d, index, value) -> checked[index] = value)
            .setNegativeButton("取消", null)
            .setPositiveButton("确认导入", null)
            .create();
    show(
        dialog,
        () -> {
          destroy(preview);
          preview = new ArrayList<>();
          destroySecrets(incomingSecrets);
          destroyCards(incomingCards);
          destroyDocuments(incomingDocs);
        });
    dialog
        .getButton(-1)
        .setOnClickListener(
            v -> {
              if (vault == null) return;
              List<OtpAccount> selected = new ArrayList<>();
              Map<OtpAccount, Long> previous = new HashMap<>();
              int count = 0;
              for (int i = 0; i < checked.length; i++)
                if (checked[i]) {
                  ImportPlan.Choice choice = plan.choices.get(i);
                  count++;
                  if (choice.existing == null) selected.add(choice.incoming);
                  else {
                    previous.put(choice.existing, choice.existing.counter);
                    choice.existing.counter = choice.counter;
                  }
                }
              if (count == 0 && newSecrets.isEmpty() && newCards.isEmpty() && newDocs.isEmpty())
                return;
              if (vault.accounts.size() + selected.size() > OtpImport.MAX_ACCOUNTS) {
                for (Map.Entry<OtpAccount, Long> old : previous.entrySet())
                  old.getKey().counter = old.getValue();
                status("最多保存 200 个账户");
                return;
              }
              if (vault.secrets.size() + newSecrets.size() > SecretEntry.MAX_ENTRIES) {
                for (Map.Entry<OtpAccount, Long> old : previous.entrySet())
                  old.getKey().counter = old.getValue();
                status("最多保存 200 条凭据");
                return;
              }
              if (vault.cards.size() + newCards.size() > BankCard.MAX_CARDS) {
                for (Map.Entry<OtpAccount, Long> old : previous.entrySet())
                  old.getKey().counter = old.getValue();
                status("最多保存 100 张银行卡");
                return;
              }
              if (vault.documents.size() + newDocs.size() > IdDocument.MAX_DOCS) {
                for (Map.Entry<OtpAccount, Long> old : previous.entrySet())
                  old.getKey().counter = old.getValue();
                status("最多保存 100 份证件");
                return;
              }
              vault.accounts.addAll(selected);
              vault.secrets.addAll(newSecrets);
              vault.cards.addAll(newCards);
              vault.documents.addAll(newDocs);
              try {
                persist();
                preview.removeAll(selected);
                incomingSecrets.removeAll(newSecrets);
                incomingCards.removeAll(newCards);
                incomingDocs.removeAll(newDocs);
                dialog.dismiss();
                render();
                retryBackup();
                status("已导入 " + count + " 个账户"
                    + (newSecrets.isEmpty() ? "" : "、" + newSecrets.size() + " 条凭据")
                    + (newCards.isEmpty() ? "" : "、" + newCards.size() + " 张银行卡")
                    + (newDocs.isEmpty() ? "" : "、" + newDocs.size() + " 份证件"));
              } catch (Exception error) {
                vault.accounts.removeAll(selected);
                vault.secrets.removeAll(newSecrets);
                vault.cards.removeAll(newCards);
                vault.documents.removeAll(newDocs);
                for (Map.Entry<OtpAccount, Long> old : previous.entrySet())
                  old.getKey().counter = old.getValue();
                status("保存失败，请重新解锁，或减少本次导入数量");
              }
            });
  }

  private static List<IdDocument> filterNewDocuments(
      List<IdDocument> existing, List<IdDocument> incoming) {
    List<IdDocument> result = new ArrayList<>();
    for (IdDocument candidate : incoming) {
      boolean exists = false;
      for (IdDocument cur : existing) {
        if (cur.id.equals(candidate.id) || cur.sameContent(candidate)) {
          exists = true;
          break;
        }
      }
      if (!exists) result.add(candidate);
    }
    return result;
  }

  private static List<SecretEntry> filterNewSecrets(
      List<SecretEntry> existing, List<SecretEntry> incoming) {
    List<SecretEntry> result = new ArrayList<>();
    for (SecretEntry candidate : incoming) {
      boolean exists = false;
      for (SecretEntry cur : existing) {
        if (cur.id.equals(candidate.id) || cur.sameContent(candidate)) {
          exists = true;
          break;
        }
      }
      if (!exists) result.add(candidate);
    }
    return result;
  }

  private static List<BankCard> filterNewCards(
      List<BankCard> existing, List<BankCard> incoming) {
    List<BankCard> result = new ArrayList<>();
    for (BankCard candidate : incoming) {
      boolean exists = false;
      for (BankCard cur : existing) {
        if (cur.id.equals(candidate.id) || cur.sameContent(candidate)) {
          exists = true;
          break;
        }
      }
      if (!exists) result.add(candidate);
    }
    return result;
  }

  private void confirmMergeSecretsAndCards(
      List<SecretEntry> secretPool,
      List<SecretEntry> secretsToAdd,
      List<BankCard> cardPool,
      List<BankCard> cardsToAdd,
      List<IdDocument> docPool,
      List<IdDocument> docsToAdd) {
    StringBuilder title = new StringBuilder("合并");
    if (!secretsToAdd.isEmpty()) title.append(" ").append(secretsToAdd.size()).append(" 条凭据");
    if (!cardsToAdd.isEmpty()) {
      if (!secretsToAdd.isEmpty()) title.append("、");
      title.append(" ").append(cardsToAdd.size()).append(" 张银行卡");
    }
    if (!docsToAdd.isEmpty()) {
      if (!secretsToAdd.isEmpty() || !cardsToAdd.isEmpty()) title.append("、");
      title.append(" ").append(docsToAdd.size()).append(" 份证件");
    }
    title.append("？");
    AlertDialog dialog =
        new AlertDialog.Builder(this)
            .setTitle(title.toString())
            .setMessage("备份中的账户已存在，仅导入新增记录。")
            .setNegativeButton("取消", null)
            .setPositiveButton(
                "确认导入",
                (d, w) -> {
                  if (vault == null) return;
                  if (vault.secrets.size() + secretsToAdd.size() > SecretEntry.MAX_ENTRIES) {
                    status("最多保存 200 条凭据");
                    return;
                  }
                  if (vault.cards.size() + cardsToAdd.size() > BankCard.MAX_CARDS) {
                    status("最多保存 100 张银行卡");
                    return;
                  }
                  if (vault.documents.size() + docsToAdd.size() > IdDocument.MAX_DOCS) {
                    status("最多保存 100 份证件");
                    return;
                  }
                  vault.secrets.addAll(secretsToAdd);
                  vault.cards.addAll(cardsToAdd);
                  vault.documents.addAll(docsToAdd);
                  try {
                    persist();
                    secretPool.removeAll(secretsToAdd);
                    cardPool.removeAll(cardsToAdd);
                    docPool.removeAll(docsToAdd);
                    render();
                    retryBackup();
                    status("已合并新增记录");
                  } catch (Exception e) {
                    vault.secrets.removeAll(secretsToAdd);
                    vault.cards.removeAll(cardsToAdd);
                    vault.documents.removeAll(docsToAdd);
                    status("保存失败，请重新解锁后重试");
                  }
                })
            .create();
    show(
        dialog,
        () -> {
          destroySecrets(secretPool);
          destroyCards(cardPool);
          destroyDocuments(docPool);
        });
  }

  private void editMenu(OtpAccount entry) {
    if (vault == null || busy) return;
    List<OtpAccount> visible = visibleAccounts(filter.toLowerCase(Locale.ROOT).trim());
    int position = visible.indexOf(entry);
    if (position < 0) return;
    List<String> labels = new ArrayList<>(Arrays.asList("编辑名称", "删除账户"));
    List<Runnable> actions =
        new ArrayList<>(Arrays.asList(() -> rename(entry), () -> delete(entry)));
    // Also let TalkBack and keyboard users move a card after opening its editing menu.
    if (position > 0) {
      labels.add("前移一位");
      actions.add(() -> moveAccounts(visible, position, position - 1));
    }
    if (position + 1 < visible.size()) {
      labels.add("后移一位");
      actions.add(() -> moveAccounts(visible, position, position + 1));
    }
    show(
        new AlertDialog.Builder(this)
            .setTitle(accountTitle(entry))
            .setItems(labels.toArray(new String[0]), (d, which) -> actions.get(which).run())
            .create());
  }

  private void rename(OtpAccount entry) {
    LinearLayout form = form();
    EditText issuer = field("服务名称", false), name = field("账号", false);
    issuer.setText(entry.issuer);
    name.setText(entry.name);
    form.addView(issuer);
    form.addView(name);
    AlertDialog dialog =
        new AlertDialog.Builder(this)
            .setTitle("编辑账户")
            .setView(form)
            .setNegativeButton("取消", null)
            .setPositiveButton("保存", null)
            .create();
    show(dialog);
    dialog
        .getButton(-1)
        .setOnClickListener(
            v -> {
              if (vault == null) return;
              OtpAccount changed = null;
              int index = vault.accounts.indexOf(entry);
              try {
                changed = entry.renamed(issuer.getText().toString(), name.getText().toString());
                vault.accounts.set(index, changed);
                persist();
                entry.destroy();
                dialog.dismiss();
                render();
                retryBackup();
              } catch (Exception e) {
                if (changed != null) {
                  vault.accounts.set(index, entry);
                  changed.destroy();
                }
                name.setError("保存失败，请检查名称或重新解锁");
              }
            });
  }

  private void delete(OtpAccount entry) {
    if (vault == null || busy || afterAuth != null) return;
    String accountId = entry.id;
    show(
        new AlertDialog.Builder(this)
            .setTitle("删除这个账户？")
            .setMessage((entry.issuer + " " + entry.name).trim() + "\n请确认已在对应服务关闭两步验证，或另有恢复方式。")
            .setNegativeButton("取消", null)
            .setPositiveButton(
                "验证后删除",
                (d, w) -> {
                  if (vault == null || busy || afterAuth != null) return;
                  authenticate(
                      () -> deleteVerifiedAccount(accountId), null, "确认删除账户", "验证身份后删除该账户");
                })
            .create());
  }

  private void deleteVerifiedAccount(String accountId) {
    if (vault == null) return;
    // The system credential screen can pause the app and reload the vault on return.
    for (int index = 0; index < vault.accounts.size(); index++) {
      OtpAccount account = vault.accounts.get(index);
      if (!account.id.equals(accountId)) continue;
      vault.accounts.remove(index);
      try {
        persist();
      } catch (Exception e) {
        vault.accounts.add(index, account);
        render();
        status("删除未保存，请重新解锁后重试");
        return;
      }
      account.destroy();
      hotpCodes.remove(accountId);
      render();
      retryBackup();
      return;
    }
    render();
  }

  private String endpoint(ServerProfile profile) {
    return profile == null
        ? ""
        : profile.user
            + "@"
            + profile.host.toLowerCase(Locale.ROOT)
            + ":"
            + profile.port
            + "|"
            + profile.knownHost;
  }

  private android.content.SharedPreferences backupPrefs() {
    return getSharedPreferences("authenticator_backup_status", 0);
  }

  private String backupText() {
    if (vault == null) return "";
    if (backingUp) return "正在加密备份…";
    String endpoint = endpoint(serverProfile());
    if (endpoint.isEmpty() || vault.server.isEmpty()) return "尚未开启服务器备份";
    if (!vault.server.equals(endpoint)) return "服务器已切换 · 请确认备份位置";
    if (!backupPrefs().getString("revision", "").equals(vault.revision)
        || !backupPrefs().getString("server", "").equals(endpoint)) return "本机已保存 · 等待备份";
    long time = backupPrefs().getLong("time", 0);
    return "已备份 · " + android.text.format.DateFormat.format("MM-dd HH:mm", time);
  }

  private void backupAccess(Runnable ready) {
    if (serverProfile() == null) {
      show(
          new AlertDialog.Builder(this)
              .setTitle("先连接你的服务器")
              .setMessage("验证码可离线使用。配置服务器后即可备份和恢复。")
              .setNegativeButton("稍后", null)
              .setPositiveButton("配置服务器", (d, w) -> new ServerConfiguration(this).show())
              .create());
      return;
    }
    if (!account().can("authenticator.read") || !account().can("authenticator.write")) {
      CapabilityEnrollment.show(this, "authenticator.write", ready);
      return;
    }
    ready.run();
  }

  private void bindAndBackup(boolean explicit) {
    bindAndBackup(explicit, false);
  }

  private void bindAndBackup(boolean explicit, boolean snapshot) {
    if (vault == null) return;
    String target = endpoint(serverProfile());
    if (target.isEmpty()) return;
    Vault current = vault;
    if (!vault.server.equals(target)) {
      if (!vault.server.isEmpty()) {
        show(
            new AlertDialog.Builder(this)
                .setTitle("备份到当前服务器？")
                .setMessage(serverProfile().address())
                .setNegativeButton("取消", null)
                .setPositiveButton(
                    "确认",
                    (d, w) -> {
                      if (vault != current || !target.equals(endpoint(serverProfile()))) return;
                      String previous = vault.server;
                      vault.server = target;
                      try {
                        persist();
                        backup(true, snapshot);
                      } catch (Exception e) {
                        vault.server = previous;
                        status("保存失败，请重新解锁");
                      }
                    })
                .create());
        return;
      }
      vault.server = target;
      try {
        persist();
      } catch (Exception e) {
        vault.server = "";
        status("保存失败，请重新解锁");
        return;
      }
    }
    backup(explicit, snapshot);
  }

  private void retryBackup() {
    if (vault != null
        && serverProfile() != null
        && vault.server.equals(endpoint(serverProfile()))
        && account().can("authenticator.write")) backup(false);
  }

  private void backup(boolean explicit) {
    backup(explicit, false);
  }

  private void backup(boolean explicit, boolean snapshot) {
    if (vault == null) return;
    if (backingUp) {
      if (snapshot) status("正在备份，请稍后再创建快照");
      return;
    }
    ServerProfile profile = serverProfile();
    if (profile == null || !vault.server.equals(endpoint(profile))) return;
    if (!explicit
        && backupPrefs().getString("revision", "").equals(vault.revision)
        && backupPrefs().getString("server", "").equals(vault.server)) return;
    final JSONObject envelope;
    String revision = vault.revision, target = vault.server;
    long token = epoch;
    byte[] plain = null;
    try {
      plain = vault.accountsJson();
      envelope = VaultCrypto.seal(plain, vault.key, vault.salt);
    } catch (Exception e) {
      status("备份加密失败，本机记录仍保留");
      return;
    } finally {
      if (plain != null) Arrays.fill(plain, (byte) 0);
    }
    final List<IdDocument.ScanAttachment> mediaToSync = new ArrayList<>();
    for (IdDocument d : vault.documents) {
      for (IdDocument.ScanAttachment s : d.scans) {
        if (VaultMediaStore.exists(this, s)) mediaToSync.add(s.copy());
      }
    }
    backingUp = true;
    io.execute(
        () -> {
          boolean ok = false;
          boolean mediaSkippedUnsupported = false;
          try {
            ServerApi api = new ServerApi(profile);
            if (!mediaToSync.isEmpty()) {
              Map<String, IdDocument.ScanAttachment> byHash = new LinkedHashMap<>();
              for (IdDocument.ScanAttachment s : mediaToSync) {
                if (!byHash.containsKey(s.cipherSha256)) byHash.put(s.cipherSha256, s);
              }
              JSONArray idList = new JSONArray();
              for (String h : byHash.keySet()) idList.put(h);
              try {
                JSONObject checkRes =
                    api.request(
                        "/authenticator/media/missing", "POST", new JSONObject().put("ids", idList));
                JSONArray missing = checkRes.optJSONArray("missing");
                if (missing != null && missing.length() > 0) {
                  try (VaultMediaTransfer xfer = new VaultMediaTransfer(profile)) {
                    for (int i = 0; i < missing.length(); i++) {
                      String h = missing.getString(i);
                      IdDocument.ScanAttachment att = byHash.get(h);
                      if (att == null) continue;
                      byte[] blob = VaultMediaStore.readEncryptedBytes(this, att);
                      xfer.upload(h, blob);
                    }
                  }
                }
              } catch (ConnectionFailure cf) {
                if (cf.code == 400 || cf.code == 404) {
                  mediaSkippedUnsupported = true;
                } else {
                  throw cf;
                }
              }
            }
            api.request(
                snapshot ? "/authenticator/snapshots" : "/authenticator/backups",
                "POST",
                envelope);
            ok = true;
            backupPrefs()
                .edit()
                .putString("revision", revision)
                .putString("server", target)
                .putLong("time", System.currentTimeMillis())
                .commit();
          } catch (Exception ignored) {
          } finally {
            for (IdDocument.ScanAttachment s : mediaToSync) s.destroy();
          }
          boolean success = ok;
          boolean mediaWarning = mediaSkippedUnsupported;
          runOnUiThread(
              () -> {
                backingUp = false;
                if (vault != null && foreground) {
                  if (live(token) && isBackupServer(profile) && explicit) {
                    if (success && snapshot) {
                      status(mediaWarning ? "已创建快照（服务器暂未同步原图）" : "已创建快照");
                      restoreList();
                    } else if (!success) {
                      status(snapshot ? "创建快照失败，请重试" : "服务器备份失败，请重试");
                    }
                  }
                  if (success && !vault.revision.equals(revision)) retryBackup();
                }
              });
        });
  }

  private boolean isBackupServer(ServerProfile profile) {
    return endpoint(profile).equals(endpoint(serverProfile()));
  }

  private void restoreList() {
    if (busy) return;
    ServerProfile profile = serverProfile();
    if (profile == null) return;
    if (backupHistory != null) backupHistory.dismiss();
    long token = epoch;
    ServerApi api = new ServerApi(profile);
    BackupHistory history = new BackupHistory(
        this,
        path -> api.request(path, "GET", null),
        (id, label) -> fetchBackup(profile, id, label),
        vault == null ? null : () -> showBackupRetention(profile),
        this::show,
        () -> live(token) && isBackupServer(profile));
    backupHistory = history;
    show(history);
    history.setOnDismissListener(d -> {
      dialogs.remove(history);
      if (backupHistory == history) backupHistory = null;
    });
  }

  private void showBackupRetention(ServerProfile profile) {
    if (busy || !isBackupServer(profile)) return;
    long token = epoch;
    busy = true;
    io.execute(() -> {
      try {
        JSONObject limits = new ServerApi(profile)
            .request("/authenticator/retention", "GET", null).getJSONObject("limits");
        runOnUiThread(() -> {
          if (!live(token)) return;
          busy = false;
          if (!isBackupServer(profile) || backupHistory == null || !backupHistory.isShowing()) return;
          new BackupRetention(this, this::show).edit(limits,
              (editor, values) -> saveBackupRetention(profile, editor, values));
        });
      } catch (Exception error) {
        runOnUiThread(() -> {
          if (!live(token)) return;
          busy = false;
          if (isBackupServer(profile)) status("无法读取保留设置，请检查服务器连接");
        });
      }
    });
  }

  private void saveBackupRetention(ServerProfile profile, AlertDialog editor, JSONObject limits) {
    if (busy || !isBackupServer(profile) || !editor.isShowing()) return;
    long token = epoch;
    busy = true;
    editor.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
    io.execute(() -> {
      try {
        new ServerApi(profile).request("/authenticator/retention", "PUT", limits);
        runOnUiThread(() -> {
          if (!live(token)) return;
          busy = false;
          editor.dismiss();
          if (!isBackupServer(profile)) return;
          status("备份保留设置已保存");
          if (backupHistory != null && backupHistory.isShowing()) backupHistory.refresh();
        });
      } catch (Exception error) {
        runOnUiThread(() -> {
          if (!live(token)) return;
          busy = false;
          if (editor.isShowing()) editor.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);
          if (isBackupServer(profile)) status("保留设置未保存，请重试");
        });
      }
    });
  }

  private void fetchBackup(ServerProfile profile, String id, String versionLabel) {
    if (busy || !isBackupServer(profile)) return;
    busy = true;
    long token = epoch;
    io.execute(
        () -> {
          try {
            JSONObject envelope =
                new ServerApi(profile)
                    .request("/authenticator/backups/" + id, "GET", null)
                    .getJSONObject("envelope");
            runOnUiThread(
                () -> {
                  if (!live(token)) return;
                  busy = false;
                  if (!isBackupServer(profile)) return;
                  password(
                      "输入这个版本的备份口令",
                      false,
                      password -> decryptBackup(profile, envelope, password, versionLabel));
                });
          } catch (Exception e) {
            runOnUiThread(
                () -> {
                  if (live(token)) {
                    busy = false;
                    status("读取备份失败，请刷新重试");
                  }
                });
          }
        });
  }

  private void decryptBackup(
      ServerProfile profile, JSONObject envelope, char[] password, String versionLabel) {
    if (!isBackupServer(profile)) {
      Arrays.fill(password, '\0');
      pendingPasswords.remove(password);
      return;
    }
    busy = true;
    long token = epoch;
    status("正在解密备份…");
    io.execute(
        () -> {
          byte[] key = null, plain = null, salt = null;
          try {
            salt = VaultCrypto.salt(envelope);
            key = VaultCrypto.derive(password, salt);
            plain = VaultCrypto.open(envelope, key);
            Vault recovered = Vault.accountsFromJson(plain);
            recovered.key = key;
            recovered.salt = salt;
            recovered.server = endpoint(profile);
            key = null;
            salt = null;
            runOnUiThread(
                () -> {
                  if (!live(token)) {
                    recovered.destroy();
                    return;
                  }
                  busy = false;
                  if (!isBackupServer(profile)) {
                    recovered.destroy();
                    return;
                  }
                  if (vault == null) {
                    try {
                      local.save(recovered);
                      vault = recovered;
                      host.redraw();
                      retryBackup();
                      status("验证器已恢复");
                    } catch (Exception e) {
                      recovered.destroy();
                      status("恢复未保存，请重新解锁再试");
                    }
                  } else {
                    List<OtpAccount> accounts = new ArrayList<>(recovered.accounts);
                    recovered.accounts.clear();
                    List<SecretEntry> secrets = new ArrayList<>(recovered.secrets);
                    recovered.secrets.clear();
                    List<BankCard> cards = new ArrayList<>(recovered.cards);
                    recovered.cards.clear();
                    List<IdDocument> documents = new ArrayList<>(recovered.documents);
                    recovered.documents.clear();
                    recovered.destroy();
                    confirmRestore(profile, accounts, secrets, cards, documents, versionLabel);
                  }
                });
          } catch (Exception e) {
            runOnUiThread(
                () -> {
                  if (live(token)) {
                    busy = false;
                    status("无法解密：口令不正确，或备份已损坏");
                  }
                });
          } finally {
            Arrays.fill(password, '\0');
            pendingPasswords.remove(password);
            if (key != null) Arrays.fill(key, (byte) 0);
            if (salt != null) Arrays.fill(salt, (byte) 0);
            if (plain != null) Arrays.fill(plain, (byte) 0);
          }
        });
  }

  private void confirmRestore(
      ServerProfile profile,
      List<OtpAccount> accounts,
      List<SecretEntry> secrets,
      List<BankCard> cards,
      List<IdDocument> documents,
      String versionLabel) {
    if (restoreDraft != null) destroy(restoreDraft);
    if (restoreSecretsDraft != null) destroySecrets(restoreSecretsDraft);
    if (restoreCardsDraft != null) destroyCards(restoreCardsDraft);
    if (restoreDocumentsDraft != null) destroyDocuments(restoreDocumentsDraft);
    restoreDraft = accounts;
    restoreSecretsDraft = secrets;
    restoreCardsDraft = cards;
    restoreDocumentsDraft = documents;
    Vault current = vault;
    String counts =
        accounts.size()
            + " 个账户"
            + (secrets.isEmpty() ? "" : "、" + secrets.size() + " 条凭据")
            + (cards.isEmpty() ? "" : "、" + cards.size() + " 张银行卡")
            + (documents.isEmpty() ? "" : "、" + documents.size() + " 份证件");
    AlertDialog dialog =
        new AlertDialog.Builder(this)
            .setTitle("恢复选中的版本？")
            .setMessage(versionLabel + "\n" + counts + "。替换会移除本机上不在此版本的记录，并恢复该版本的顺序。")
            .setNegativeButton("取消", null)
            .setNeutralButton(
                "合并账户",
                (d, w) -> {
                  if (vault != current || restoreDraft != accounts || !isBackupServer(profile))
                    return;
                  List<OtpAccount> merged = new ArrayList<>(accounts);
                  accounts.clear();
                  List<SecretEntry> mergedSecrets = new ArrayList<>(secrets);
                  secrets.clear();
                  List<BankCard> mergedCards = new ArrayList<>(cards);
                  cards.clear();
                  List<IdDocument> mergedDocs = new ArrayList<>(documents);
                  documents.clear();
                  previewImport(merged, mergedSecrets, mergedCards, mergedDocs);
                })
            .setPositiveButton("替换本机账户", null)
            .create();
    show(
        dialog,
        () -> {
          destroy(accounts);
          destroySecrets(secrets);
          destroyCards(cards);
          destroyDocuments(documents);
          if (restoreDraft == accounts) restoreDraft = null;
          if (restoreSecretsDraft == secrets) restoreSecretsDraft = null;
          if (restoreCardsDraft == cards) restoreCardsDraft = null;
          if (restoreDocumentsDraft == documents) restoreDocumentsDraft = null;
        });
    dialog
        .getButton(AlertDialog.BUTTON_POSITIVE)
        .setOnClickListener(
            v -> {
              if (vault != current || restoreDraft != accounts || busy) return;
              if (!isBackupServer(profile)) {
                dialog.dismiss();
                status("服务器已切换，请重新选择备份版本");
                return;
              }
              current.preserveHotpCounters(accounts);
              List<OtpAccount> previous = new ArrayList<>(current.accounts);
              List<SecretEntry> previousSecrets = new ArrayList<>(current.secrets);
              List<BankCard> previousCards = new ArrayList<>(current.cards);
              List<IdDocument> previousDocs = new ArrayList<>(current.documents);
              current.accounts.clear();
              current.accounts.addAll(accounts);
              current.secrets.clear();
              current.secrets.addAll(secrets);
              current.cards.clear();
              current.cards.addAll(cards);
              current.documents.clear();
              current.documents.addAll(documents);
              try {
                persist();
              } catch (Exception error) {
                current.accounts.clear();
                current.accounts.addAll(previous);
                current.secrets.clear();
                current.secrets.addAll(previousSecrets);
                current.cards.clear();
                current.cards.addAll(previousCards);
                current.documents.clear();
                current.documents.addAll(previousDocs);
                status("恢复未保存，请重试");
                return;
              }
              accounts.clear();
              secrets.clear();
              cards.clear();
              documents.clear();
              destroy(previous);
              destroySecrets(previousSecrets);
              destroyCards(previousCards);
              destroyDocuments(previousDocs);
              VaultMediaStore.pruneUnreferenced(this, current);
              hotpCodes.clear();
              dialog.dismiss();
              render();
              retryBackup();
              status("已恢复这个版本");
            });
  }

  public Activity activity() {
    return host.activity();
  }

  public ServerProfile serverProfile() {
    return host.serverProfile();
  }

  public ServerApi api() {
    return host.api();
  }

  public DeviceAccount account() {
    return host.account();
  }

  public void authorizationChanged() {
    host.authorizationChanged();
  }

  public void renderFeatureSettings(LinearLayout parent) {}

  public void configure(ServerProfile profile) {
    host.configure(profile);
    render();
  }

  public ExecutorService executor() {
    return io;
  }

  public String activeFeature() {
    return "authenticator";
  }

  public void navigate(String id) {
    host.navigate(id);
  }

  public void redraw() {
    render();
  }

  private static String formatCopyFeedback(String label) {
    String name = label == null ? "" : label.trim();
    return name.isEmpty() ? "已复制" : "已复制 " + name;
  }

  public void status(String message) {
    if (message == null || message.trim().isEmpty()) return;
    if (isFinishing() || isDestroyed()) return;
    View rawRoot = activity().findViewById(android.R.id.content);
    if (!(rawRoot instanceof FrameLayout)) {
      Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
      return;
    }
    FrameLayout root = (FrameLayout) rawRoot;
    handler.removeCallbacks(hideFloatingNotice);
    if (floatingNotice == null) {
      floatingNotice = new LinearLayout(this);
      floatingNotice.setOrientation(LinearLayout.HORIZONTAL);
      floatingNotice.setGravity(Gravity.CENTER_VERTICAL);
      android.graphics.drawable.GradientDrawable bg =
          new android.graphics.drawable.GradientDrawable();
      bg.setColor(0xfaf8f5ef);
      bg.setCornerRadius(ui.dp(999));
      bg.setStroke(Math.max(1, ui.dp(1)), 0xffdcd5ca);
      floatingNotice.setBackground(bg);
      floatingNotice.setPadding(ui.dp(13), ui.dp(7), ui.dp(15), ui.dp(7));
      floatingNotice.setElevation(ui.dp(3));
      floatingNotice.setClickable(false);
      floatingNotice.setFocusable(false);

      View dot = new View(this);
      floatingNoticeDot = dot;
      dot.setBackground(ui.flatBackground(Ui.BLUE, 999));
      LinearLayout.LayoutParams dp = new LinearLayout.LayoutParams(ui.dp(6), ui.dp(6));
      dp.setMarginEnd(ui.dp(8));
      floatingNotice.addView(dot, dp);

      floatingNoticeText = ui.text("", 12, Ui.INK);
      floatingNoticeText.setTypeface(
          Typeface.create("sans-serif-medium", Typeface.NORMAL));
      floatingNoticeText.setMaxLines(2);
      floatingNoticeText.setEllipsize(android.text.TextUtils.TruncateAt.END);
      floatingNotice.addView(floatingNoticeText);
    }

    boolean warn =
        message.contains("失败")
            || message.contains("无法")
            || message.contains("请先")
            || message.contains("最多")
            || message.contains("不正确")
            || message.contains("已满")
            || message.contains("未开启")
            || message.contains("不支持")
            || message.contains("未读取")
            || message.contains("未保存");
    if (floatingNoticeDot != null) {
      floatingNoticeDot.setBackground(ui.flatBackground(warn ? Ui.ALERT : Ui.BLUE, 999));
    }
    int maxW = Math.max(ui.dp(180), getResources().getDisplayMetrics().widthPixels - ui.dp(40));
    floatingNoticeText.setTextColor(warn ? Ui.ALERT : Ui.INK);
    floatingNoticeText.setMaxWidth(maxW - ui.dp(44));
    floatingNoticeText.setText(message);
    floatingNotice.setContentDescription(message);

    if (floatingNotice.getParent() instanceof ViewGroup && floatingNotice.getParent() != root) {
      ((ViewGroup) floatingNotice.getParent()).removeView(floatingNotice);
    }
    FrameLayout.LayoutParams lp =
        floatingNotice.getLayoutParams() instanceof FrameLayout.LayoutParams
            ? (FrameLayout.LayoutParams) floatingNotice.getLayoutParams()
            : new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
    lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
    lp.topMargin = resolveFloatingTopOffset(root);
    if (floatingNotice.getParent() == null) root.addView(floatingNotice, lp);
    else floatingNotice.setLayoutParams(lp);

    floatingNotice.post(
        () -> {
          if (floatingNotice == null || floatingNotice.getParent() != root) return;
          int adjusted = resolveFloatingTopOffset(root);
          FrameLayout.LayoutParams curLp =
              (FrameLayout.LayoutParams) floatingNotice.getLayoutParams();
          if (curLp.topMargin != adjusted) {
            curLp.topMargin = adjusted;
            floatingNotice.setLayoutParams(curLp);
          }
        });

    floatingNotice.animate().cancel();
    floatingNotice.setVisibility(View.VISIBLE);
    floatingNotice.setAlpha(0f);
    floatingNotice.setTranslationY(-ui.dp(10));
    floatingNotice
        .animate()
        .alpha(1f)
        .translationY(0f)
        .setDuration(180)
        .setInterpolator(new android.view.animation.DecelerateInterpolator())
        .start();
    floatingNotice.announceForAccessibility(message);
    handler.postDelayed(hideFloatingNotice, 2200);
  }

  private int resolveFloatingTopOffset(FrameLayout root) {
    View anchor = null;
    for (ViewParent p = content != null ? content.getParent() : null;
        p instanceof View;
        p = p.getParent()) {
      if (p instanceof ScrollView) {
        anchor = (View) p;
        break;
      }
    }
    if (anchor != null && anchor.isAttachedToWindow()) {
      int[] rootLoc = new int[2];
      int[] anchorLoc = new int[2];
      root.getLocationInWindow(rootLoc);
      anchor.getLocationInWindow(anchorLoc);
      int rel = anchorLoc[1] - rootLoc[1];
      if (rel > 0) return rel + ui.dp(6);
    }
    return ui.dp(72);
  }

  private void dismissFloatingNotice() {
    handler.removeCallbacks(hideFloatingNotice);
    if (floatingNotice == null) return;
    floatingNotice.animate().cancel();
    if (floatingNotice.getVisibility() != View.VISIBLE) return;
    View pill = floatingNotice;
    pill.animate()
        .alpha(0f)
        .translationY(-ui.dp(8))
        .setDuration(150)
        .withEndAction(() -> pill.setVisibility(View.GONE))
        .start();
  }
}
