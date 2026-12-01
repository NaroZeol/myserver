package app.thoughts.mobile.modules.authenticator;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.os.*;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.*;
import android.widget.*;
import app.thoughts.mobile.core.Feature;
import app.thoughts.mobile.core.Ui;
import app.thoughts.mobile.core.connection.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import org.json.*;

/** An isolated offline vault. Only authenticated ciphertext crosses the server boundary. */
public final class AuthenticatorFeature extends ContextWrapper implements Feature, Feature.Host {
  private final Feature.Host host;
  private boolean secureBefore, secureOwned;
  private boolean changingProtection;
  private static final int AUTH = 71, PHOTO = 72, CAMERA = 73;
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
  private boolean editingAccounts;
  private View layoutButton, addAccountButton, finishEditingButton;
  private final List<View> accountMenus = new ArrayList<>();
  private QrCamera camera;
  private Runnable afterAuth;
  private CancellationSignal nativeAuth;
  private long unlockedUntil, epoch;
  private boolean foreground, busy, backingUp;
  private String filter = "", notice = "";
  private List<OtpAccount> preview = new ArrayList<>();
  private List<OtpAccount> restoreDraft;
  private BackupHistory backupHistory;
  private final Runnable ticker =
      new Runnable() {
        public void run() {
          if (!foreground) return;
          if (unlockedUntil > 0 && SystemClock.elapsedRealtime() >= unlockedUntil) {
            lock();
            render();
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
  }

  public String id() {
    return "authenticator";
  }

  public String label() {
    return "验证器";
  }

  public String headerAction() {
    return "验证器菜单";
  }

  public String headerIcon() {
    return "settings";
  }

  public void performHeaderAction() {
    management();
  }

  public void resume() {
    if (foreground) return;
    foreground = true;
    protectWindow();
    if (vault == null && local.exists()) {
      try {
        if (!local.protectedMode())
          completeUnlock(
              () -> {
                render();
                retryBackup();
              });
      } catch (Exception error) {
        notice = "本地验证器无法读取，请从备份恢复";
        render();
      }
    }
    handler.removeCallbacks(ticker);
    handler.post(ticker);
  }

  private void protectWindow() {
    if (secureOwned) return;
    secureBefore =
        (activity().getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE)
            != 0;
    activity().getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
    secureOwned = true;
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
    lock();
    render();
    if (secureOwned && !secureBefore)
      activity().getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
    secureOwned = false;
  }

  public void destroy() {
    afterAuth = null;
    changingProtection = false;
    lock();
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
    epoch++;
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
    if (vault != null) vault.destroy();
    vault = null;
    if (list != null) list.removeAllViews();
    list = null;
    codeViews.clear();
    hotpActions.clear();
    meters.clear();
    hotpCodes.clear();
    filter = "";
    editingAccounts = false;
    accountMenus.clear();
    layoutButton = addAccountButton = finishEditingButton = null;
    if (content != null) content.removeAllViews();
  }

  private static void destroy(List<OtpAccount> values) {
    for (OtpAccount value : values) value.destroy();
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
    }
  }

  private void completeUnlock(Runnable next) {
    try {
      if (local.exists() && vault == null) vault = local.load();
      unlockedUntil = protectedMode() ? SystemClock.elapsedRealtime() + 240000 : Long.MAX_VALUE;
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
    if (Build.VERSION.SDK_INT >= 26)
      content.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
    codeViews.clear();
    hotpActions.clear();
    meters.clear();
    if (vault == null) {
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
                          render();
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
    content.addView(list);
    renderList();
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

  private static String accountTitle(OtpAccount account) {
    return account.issuer.isEmpty() ? account.name : account.issuer;
  }

  private boolean twoColumns() {
    return getSharedPreferences("authenticator_display", MODE_PRIVATE)
        .getBoolean("two_columns", false);
  }

  @Override
  public boolean hasBack() {
    return editingAccounts;
  }

  @Override
  public void back() {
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
    String[] choices =
        vault == null
            ? new String[] {"生物验证 · " + (enabled ? "已启用" : "未启用")}
            : new String[] {"生物验证 · " + (enabled ? "已启用" : "未启用"), "修改备份口令"};
    show(
        new AlertDialog.Builder(this)
            .setTitle("安全设置")
            .setItems(
                choices,
                (d, which) -> {
                  if (which == 1) {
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
      ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
      ClipData clip = ClipData.newPlainText("2FA 验证码", code);
      if (Build.VERSION.SDK_INT >= 33) {
        PersistableBundle extras = new PersistableBundle();
        extras.putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true);
        clip.getDescription().setExtras(extras);
      }
      clipboard.setPrimaryClip(clip);
      status("验证码已复制");
      // Clip timestamp prevents clearing a newer clipboard item with the same text.
      long timestamp =
          clipboard.getPrimaryClipDescription() == null
              ? -1
              : clipboard.getPrimaryClipDescription().getTimestamp();
      handler.postDelayed(
          () -> {
            try {
              ClipDescription desc = clipboard.getPrimaryClipDescription();
              ClipData current = clipboard.getPrimaryClip();
              if (desc != null
                  && desc.getTimestamp() == timestamp
                  && current != null
                  && current.getItemCount() == 1
                  && code.contentEquals(current.getItemAt(0).getText())) {
                if (Build.VERSION.SDK_INT >= 28) clipboard.clearPrimaryClip();
                else clipboard.setPrimaryClip(ClipData.newPlainText("", ""));
              }
            } catch (Exception ignored) {
            }
          },
          30000);
    } catch (Exception error) {
      status("验证码未复制，请重新解锁后重试");
    }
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
    dialog.setOnDismissListener(d -> dialogs.remove(dialog));
    dialogs.add(dialog);
    dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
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
                          render();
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

  private void previewImport(List<OtpAccount> values) {
    if (vault == null) {
      destroy(values);
      return;
    }
    destroy(preview);
    preview = values;
    ImportPlan plan = new ImportPlan(vault.accounts, values);
    if (plan.choices.isEmpty()) {
      destroy(preview);
      status("这些账户已经存在");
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
    AlertDialog dialog =
        new AlertDialog.Builder(this)
            .setTitle("导入 " + labels.length + " 个账户" + (plan.duplicates > 0 ? " · 自动去重" : ""))
            .setMultiChoiceItems(labels, checked, (d, index, value) -> checked[index] = value)
            .setNegativeButton("取消", null)
            .setPositiveButton("确认导入", null)
            .create();
    show(dialog);
    dialog.setOnDismissListener(
        d -> {
          destroy(preview);
          preview = new ArrayList<>();
          dialogs.remove(dialog);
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
              if (count == 0) return;
              if (vault.accounts.size() + selected.size() > OtpImport.MAX_ACCOUNTS) {
                for (Map.Entry<OtpAccount, Long> old : previous.entrySet())
                  old.getKey().counter = old.getValue();
                status("最多保存 200 个账户");
                return;
              }
              vault.accounts.addAll(selected);
              try {
                persist();
                preview.removeAll(selected);
                dialog.dismiss();
                render();
                retryBackup();
                status("已导入 " + count + " 个账户");
              } catch (Exception error) {
                vault.accounts.removeAll(selected);
                for (Map.Entry<OtpAccount, Long> old : previous.entrySet())
                  old.getKey().counter = old.getValue();
                status("保存失败，请重新解锁，或减少本次导入数量");
              }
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
    backingUp = true;
    io.execute(
        () -> {
          boolean ok = false;
          try {
            new ServerApi(profile)
                .request(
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
          }
          boolean success = ok;
          runOnUiThread(
              () -> {
                backingUp = false;
                if (vault != null && foreground) {
                  if (live(token) && isBackupServer(profile) && explicit) {
                    if (success && snapshot) {
                      status("已创建快照");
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
                      render();
                      retryBackup();
                      status("验证器已恢复");
                    } catch (Exception e) {
                      recovered.destroy();
                      status("恢复未保存，请重新解锁再试");
                    }
                  } else {
                    List<OtpAccount> accounts = new ArrayList<>(recovered.accounts);
                    recovered.accounts.clear();
                    recovered.destroy();
                    confirmRestore(profile, accounts, versionLabel);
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
      ServerProfile profile, List<OtpAccount> accounts, String versionLabel) {
    if (restoreDraft != null) destroy(restoreDraft);
    restoreDraft = accounts;
    Vault current = vault;
    AlertDialog dialog =
        new AlertDialog.Builder(this)
            .setTitle("恢复选中的版本？")
            .setMessage(versionLabel + "\n" + accounts.size() + " 个账户。替换会移除本机上不在此版本的账户，并恢复该版本的顺序。")
            .setNegativeButton("取消", null)
            .setNeutralButton(
                "合并账户",
                (d, w) -> {
          if (vault != current || restoreDraft != accounts || !isBackupServer(profile)) return;
                  List<OtpAccount> merged = new ArrayList<>(accounts);
                  accounts.clear();
                  previewImport(merged);
                })
            .setPositiveButton("替换本机账户", null)
            .create();
    show(dialog);
    dialog.setOnDismissListener(
        d -> {
          dialogs.remove(dialog);
          destroy(accounts);
          if (restoreDraft == accounts) restoreDraft = null;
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
              current.accounts.clear();
              current.accounts.addAll(accounts);
              try {
                persist();
              } catch (Exception error) {
                current.accounts.clear();
                current.accounts.addAll(previous);
                status("恢复未保存，请重试");
                return;
              }
              accounts.clear();
              destroy(previous);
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

  public void status(String message) {
    Toast.makeText(this, message, Toast.LENGTH_LONG).show();
  }
}
