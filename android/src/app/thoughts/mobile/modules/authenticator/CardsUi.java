package app.thoughts.mobile.modules.authenticator;

import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.*;
import android.widget.*;
import app.thoughts.mobile.core.Ui;
import java.util.*;
import java.util.function.Consumer;

/** Dedicated Apple-Wallet-style UI for bank cards, independent of general recovery credentials. */
final class CardsUi {

  interface Host {
    Ui ui();

    Context context();

    void showDialog(Dialog dialog, Runnable onDismiss);

    void copySensitive(String label, String value);

    void status(String message);

    void redrawHeader();

    void renderBody();

    boolean hasNfc();

    void scanNfcCard(Consumer<EmvNfcReader.CardData> onCard);

    boolean saveCard(BankCard previous, BankCard updated);

    void moveCards(List<BankCard> visible, int from, int to);

    void requestDelete(BankCard card);

    boolean saveDocument(IdDocument previous, IdDocument updated);

    void moveDocuments(List<IdDocument> visible, int from, int to);

    void requestDeleteDocument(IdDocument doc);

    void captureDocScan();

    void pickDocScan();

    boolean canAutoRecognizeDoc();

    void saveCroppedScan(
        Bitmap source,
        RectF normRect,
        int rotationTurns,
        int enhanceMode,
        String label,
        boolean autoRecognize,
        java.util.function.BiConsumer<IdDocument.ScanAttachment, org.json.JSONObject> onSaved);

    void recognizeExistingScan(
        IdDocument.ScanAttachment scan, Consumer<org.json.JSONObject> onParsed);

    void loadScanBitmap(IdDocument.ScanAttachment scan, int maxEdge, Consumer<Bitmap> onBitmap);

    void shareWatermarkedScan(IdDocument doc, IdDocument.ScanAttachment scan, String watermarkText);

    boolean scanFileExists(IdDocument.ScanAttachment scan);

    void onDocumentDiscardOrClose();
  }

  private static final class ExtraDraft {
    String key, value;
    boolean mask;

    ExtraDraft(String key, String value, boolean mask) {
      this.key = key;
      this.value = value;
      this.mask = mask;
    }
  }

  private static final class CardDraft {
    String targetId,
        title = "",
        autoFilledTitle = "",
        bankId = "",
        network = "",
        pan = "",
        expiry = "",
        cvv = "",
        pin = "",
        phone = "",
        note = "";
    boolean dirty, panMasked = false, cvvMasked = true, pinMasked = true;
    final List<ExtraDraft> extras = new ArrayList<>();

    static CardDraft empty() {
      return new CardDraft();
    }

    static CardDraft fromCard(BankCard card) {
      CardDraft d = new CardDraft();
      d.targetId = card.id;
      d.title = card.title;
      d.bankId = card.bankId;
      d.network = card.network;
      d.pan = card.pan();
      d.expiry = card.expiry();
      d.cvv = card.cvv();
      d.pin = card.pin();
      d.phone = card.phone();
      d.note = card.note;
      for (SecretEntry.KvRow row : card.extras) {
        d.extras.add(new ExtraDraft(row.key, row.text(), row.mask));
      }
      return d;
    }
  }

  private final Host host;
  private final Ui ui;
  private final Set<String> revealedCards = new HashSet<>();
  private final List<EditText> activeInputs = new ArrayList<>();
  private final List<TextView> sensitiveTexts = new ArrayList<>();
  private final DocWalletUi docUi;

  String mode = "list"; // "list" | "form" | "doc_detail" | "doc_form"
  String activeId;
  private boolean listEditing;
  private final List<View> cardMenus = new ArrayList<>();
  private final List<View> cardEyes = new ArrayList<>();
  private EditText activeSearchInput;
  private View activeLayoutBtn, activeFinishBtn;
  private CardDraft draft;
  private boolean clearingViews;

  private View activeCardFace;
  private EditText activeTitleInput, activePanInput, activeExpiryInput;
  private TextView activeBankChip;

  CardsUi(Host host) {
    this.host = host;
    this.ui = host.ui();
    this.docUi = new DocWalletUi(host, ui, revealedCards, activeInputs, sensitiveTexts);
  }

  void clearAll() {
    clearViews();
    clearChromeRefs();
    mode = "list";
    activeId = null;
    listEditing = false;
    revealedCards.clear();
    draft = null;
    docUi.clearDraft();
  }

  void clearViews() {
    clearingViews = true;
    try {
      docUi.clearViews();
      for (EditText et : activeInputs) et.setText("");
      activeInputs.clear();
      for (TextView tv : sensitiveTexts) tv.setText("");
      sensitiveTexts.clear();
      cardMenus.clear();
      cardEyes.clear();
      activeCardFace = null;
      activeTitleInput = null;
      activePanInput = null;
      activeExpiryInput = null;
      activeBankChip = null;
    } finally {
      clearingViews = false;
    }
  }

  void bindToolbar(EditText searchInput, View layoutBtn, View finishBtn) {
    activeSearchInput = searchInput;
    activeLayoutBtn = layoutBtn;
    activeFinishBtn = finishBtn;
    syncEditChrome();
  }

  void clearChromeRefs() {
    activeSearchInput = null;
    activeLayoutBtn = null;
    activeFinishBtn = null;
  }

  boolean isListEditing() {
    return listEditing && "list".equals(mode);
  }

  void setListEditing(boolean editing) {
    listEditing = editing;
    syncEditChrome();
  }

  private void syncEditChrome() {
    if (activeLayoutBtn != null)
      activeLayoutBtn.setVisibility(listEditing ? View.GONE : View.VISIBLE);
    if (activeFinishBtn != null)
      activeFinishBtn.setVisibility(listEditing ? View.VISIBLE : View.GONE);
    for (View menu : cardMenus) menu.setVisibility(listEditing ? View.VISIBLE : View.GONE);
    for (View eye : cardEyes) eye.setVisibility(listEditing ? View.GONE : View.VISIBLE);
  }

  private void clearSubtreeViews(View view) {
    clearingViews = true;
    try {
      clearSubtreeRecursive(view);
    } finally {
      clearingViews = false;
    }
  }

  private void clearSubtreeRecursive(View view) {
    if (view == null) return;
    if (view instanceof EditText) {
      EditText et = (EditText) view;
      et.setText("");
      activeInputs.remove(et);
    } else if (view instanceof TextView) {
      TextView tv = (TextView) view;
      tv.setText("");
      sensitiveTexts.remove(tv);
    } else if (view instanceof ViewGroup) {
      ViewGroup g = (ViewGroup) view;
      for (int i = 0; i < g.getChildCount(); i++) clearSubtreeRecursive(g.getChildAt(i));
    }
  }

  boolean isEditing() {
    return (draft != null && "form".equals(mode))
        || (docUi.draft != null && "doc_form".equals(mode));
  }

  boolean isViewingDoc() {
    return "doc_detail".equals(mode) && activeId != null;
  }

  String pageTitle() {
    if ("form".equals(mode)) {
      return draft != null && draft.targetId != null ? "编辑银行卡" : "添加银行卡";
    }
    if ("doc_form".equals(mode)) {
      return docUi.draft != null && docUi.draft.targetId != null ? "编辑证件" : "添加证件";
    }
    if ("doc_detail".equals(mode)) return "证件详情";
    return "卡包";
  }

  String headerAction() {
    if ("form".equals(mode) || "doc_form".equals(mode)) return "保存";
    if ("doc_detail".equals(mode)) return "编辑";
    return "添加";
  }

  String headerIcon() {
    return "list".equals(mode) ? "add" : "";
  }

  void openCreate() {
    listEditing = false;
    docUi.clearDraft();
    draft = CardDraft.empty();
    activeId = null;
    mode = "form";
    host.redrawHeader();
  }

  void openEdit(BankCard card) {
    listEditing = false;
    docUi.clearDraft();
    draft = CardDraft.fromCard(card);
    activeId = card.id;
    mode = "form";
    host.redrawHeader();
  }

  void openCreateDoc() {
    listEditing = false;
    draft = null;
    docUi.clearDraft();
    docUi.draft = DocWalletUi.DocDraft.empty();
    activeId = null;
    mode = "doc_form";
    host.redrawHeader();
  }

  void openDocDetail(IdDocument doc) {
    listEditing = false;
    draft = null;
    docUi.clearDraft();
    activeId = doc.id;
    mode = "doc_detail";
    host.redrawHeader();
  }

  void openDocEdit(IdDocument doc) {
    listEditing = false;
    draft = null;
    docUi.clearDraft();
    docUi.draft = DocWalletUi.DocDraft.fromDocument(doc);
    activeId = doc.id;
    mode = "doc_form";
    host.redrawHeader();
  }

  void openDocCropper(Bitmap source) {
    if (!"doc_form".equals(mode) || docUi.draft == null) return;
    docUi.openCropDialog(source);
  }

  void performHeaderAction(List<BankCard> cards, List<IdDocument> documents) {
    if ("list".equals(mode)) {
      Dialog d =
          new AlertDialog.Builder(host.context())
              .setTitle("添加到卡包")
              .setItems(
                  new String[] {"银行卡", "身份证件（身份证、护照、通行证等）"},
                  (dlg, which) -> {
                    if (which == 0) openCreate();
                    else openCreateDoc();
                  })
              .setNegativeButton("取消", null)
              .create();
      host.showDialog(d, null);
    } else if ("form".equals(mode)) {
      BankCard current = findCard(cards, activeId);
      saveDraft(current);
    } else if ("doc_detail".equals(mode)) {
      IdDocument current = DocWalletUi.findDoc(documents, activeId);
      if (current != null) openDocEdit(current);
    } else if ("doc_form".equals(mode)) {
      IdDocument current = DocWalletUi.findDoc(documents, activeId);
      if (docUi.saveDraft(current)) {
        listEditing = false;
        mode = current == null ? "list" : "doc_detail";
        if (current == null) activeId = null;
        host.redrawHeader();
      }
    }
  }

  boolean handleBack() {
    if ("list".equals(mode) && listEditing) {
      setListEditing(false);
      return true;
    }
    if ("doc_detail".equals(mode)) {
      activeId = null;
      mode = "list";
      docUi.clearThumbCache();
      host.redrawHeader();
      return true;
    }
    if ("doc_form".equals(mode)) {
      Runnable leave =
          () -> {
            docUi.clearDraft();
            host.onDocumentDiscardOrClose();
            mode = activeId != null ? "doc_detail" : "list";
            host.redrawHeader();
          };
      if (docUi.draft != null && docUi.draft.dirty) {
        Dialog dialog =
            new AlertDialog.Builder(host.context())
                .setTitle("放弃修改？")
                .setNegativeButton("继续编辑", null)
                .setPositiveButton("放弃", (d, w) -> leave.run())
                .create();
        host.showDialog(dialog, null);
        return true;
      }
      leave.run();
      return true;
    }
    if (!"form".equals(mode)) return false;
    if (draft != null && draft.dirty) {
      Dialog dialog =
          new AlertDialog.Builder(host.context())
              .setTitle("放弃修改？")
              .setNegativeButton("继续编辑", null)
              .setPositiveButton(
                  "放弃",
                  (d, w) -> {
                    draft = null;
                    activeId = null;
                    mode = "list";
                    host.redrawHeader();
                  })
              .create();
      host.showDialog(dialog, null);
      return true;
    }
    draft = null;
    activeId = null;
    mode = "list";
    host.redrawHeader();
    return true;
  }

  void renderPage(LinearLayout container, List<BankCard> cards, List<IdDocument> documents) {
    if ("doc_detail".equals(mode)) {
      IdDocument doc = DocWalletUi.findDoc(documents, activeId);
      if (doc == null) {
        activeId = null;
        mode = "list";
        host.redrawHeader();
        return;
      }
      docUi.renderDetail(
          container,
          doc,
          () -> openDocEdit(doc),
          () -> host.requestDeleteDocument(doc));
      return;
    }
    if ("doc_form".equals(mode)) {
      docUi.renderForm(
          container,
          documents,
          () -> {
            listEditing = false;
            mode = activeId != null ? "doc_detail" : "list";
            host.redrawHeader();
          },
          host::requestDeleteDocument);
      return;
    }
    renderForm(container, cards);
  }

  void renderList(
      LinearLayout list,
      List<BankCard> allCards,
      List<IdDocument> allDocs,
      String query,
      boolean dual) {
    clearViews();
    Context ctx = host.context();
    int screenH = ctx.getResources().getDisplayMetrics().heightPixels;
    list.setClipChildren(false);
    list.setClipToPadding(false);

    if (allCards.isEmpty() && allDocs.isEmpty()) {
      listEditing = false;
      syncEditChrome();
      LinearLayout empty = ui.column();
      empty.setGravity(Gravity.CENTER);
      empty.setMinimumHeight(Math.max(ui.dp(280), (int) (screenH * 0.50f)));
      empty.setPadding(0, 0, 0, ui.dp(40));

      LinearLayout badge = new LinearLayout(ctx);
      badge.setGravity(Gravity.CENTER);
      badge.setBackground(ui.flatBackground(0xfff4f1ea, 28));
      ImageView icon = new ImageView(ctx);
      icon.setImageDrawable(SecretIcons.get("card", 0x9979746b));
      icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
      badge.addView(icon, new LinearLayout.LayoutParams(ui.dp(24), ui.dp(24)));
      empty.addView(badge, new LinearLayout.LayoutParams(ui.dp(56), ui.dp(56)));

      ui.space(empty, 14);
      TextView label = ui.text("暂无银行卡或证件", 14, Ui.MUTED);
      label.setGravity(Gravity.CENTER);
      empty.addView(label);
      list.addView(empty, new LinearLayout.LayoutParams(-1, -2));
      return;
    }

    List<BankCard> visibleCards = new ArrayList<>();
    for (BankCard card : allCards) if (card.matches(query)) visibleCards.add(card);
    List<IdDocument> visibleDocs = new ArrayList<>();
    for (IdDocument doc : allDocs) if (doc.matches(query)) visibleDocs.add(doc);

    if (visibleCards.isEmpty() && visibleDocs.isEmpty()) {
      listEditing = false;
      syncEditChrome();
      LinearLayout none = ui.column();
      none.setGravity(Gravity.CENTER);
      none.setMinimumHeight(Math.max(ui.dp(200), (int) (screenH * 0.34f)));
      TextView empty = ui.text("无匹配卡片或证件", 14, Ui.MUTED);
      empty.setGravity(Gravity.CENTER);
      none.addView(empty);
      list.addView(none, new LinearLayout.LayoutParams(-1, -2));
      return;
    }

    boolean showSectionTitles = !visibleCards.isEmpty() && !visibleDocs.isEmpty();

    if (!visibleCards.isEmpty()) {
      if (showSectionTitles) addSectionLabel(list, "银行卡");
      AccountGrid cardGrid =
          new AccountGrid(
              ctx,
              dual ? 2 : 1,
              ui.dp(dual ? 10 : 14),
              () -> {
                if (!listEditing) {
                  setListEditing(true);
                  list.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                }
                return true;
              },
              (from, to) -> host.moveCards(visibleCards, from, to));
      cardGrid.setPadding(ui.dp(6), ui.dp(6), ui.dp(6), ui.dp(10));
      for (BankCard card : visibleCards) cardGrid.addCard(walletCardView(card, dual));
      list.addView(cardGrid, new LinearLayout.LayoutParams(-1, -2));
    }

    if (!visibleDocs.isEmpty()) {
      if (showSectionTitles) {
        ui.space(list, 6);
        addSectionLabel(list, "证件");
      }
      AccountGrid docGrid =
          new AccountGrid(
              ctx,
              dual ? 2 : 1,
              ui.dp(dual ? 10 : 14),
              () -> {
                if (!listEditing) {
                  setListEditing(true);
                  list.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                }
                return true;
              },
              (from, to) -> host.moveDocuments(visibleDocs, from, to));
      docGrid.setPadding(ui.dp(6), ui.dp(6), ui.dp(6), ui.dp(10));
      for (IdDocument doc : visibleDocs) {
        docGrid.addCard(
            docUi.walletDocView(
                doc,
                dual,
                listEditing,
                cardEyes,
                cardMenus,
                () -> openDocDetail(doc),
                () -> showDocEditMenu(doc)));
      }
      list.addView(docGrid, new LinearLayout.LayoutParams(-1, -2));
    }

    setListEditing(listEditing && (!allCards.isEmpty() || !allDocs.isEmpty()));
  }

  private void addSectionLabel(LinearLayout list, String title) {
    TextView lbl = ui.text(title, 12, Ui.MUTED);
    lbl.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    lbl.setPadding(ui.dp(8), ui.dp(4), ui.dp(8), ui.dp(2));
    list.addView(lbl);
  }

  private void showDocEditMenu(IdDocument doc) {
    String[] labels = new String[] {"查看详情", "编辑证件", "删除证件"};
    Dialog dialog =
        new AlertDialog.Builder(host.context())
            .setTitle(doc.title)
            .setItems(
                labels,
                (d, which) -> {
                  if (which == 0) openDocDetail(doc);
                  else if (which == 1) openDocEdit(doc);
                  else host.requestDeleteDocument(doc);
                })
            .setNegativeButton("取消", null)
            .create();
    host.showDialog(dialog, null);
  }

  private LinearLayout walletCardView(BankCard card, boolean dual) {
    Context ctx = host.context();
    boolean rev = revealedCards.contains(card.id);

    LinearLayout wrap = ui.column();
    wrap.setClipChildren(false);
    wrap.setClipToPadding(false);

    LinearLayout cardView =
        createCardFaceView(
            card.bankId,
            card.title,
            card.pan(),
            card.expiry(),
            card.cvv(),
            !rev,
            card.network,
            true,
            dual);
    cardView.setClickable(false);
    cardView.setFocusable(false);
    wrap.addView(cardView, new LinearLayout.LayoutParams(-1, -2));

    Object[] holder = (Object[]) cardView.getTag();
    TextView numView = (TextView) holder[4];
    ImageButton eyeBtn = (ImageButton) holder[7];
    ImageButton menuBtn = (ImageButton) holder[9];

    cardEyes.add(eyeBtn);
    cardMenus.add(menuBtn);

    // Secondary fields live in a clean warm-paper drawer below the card face, revealed alongside PAN/CVV.
    LinearLayout extraDrawer = ui.column();
    List<Runnable> extraSyncers = new ArrayList<>();
    buildExtraStrip(card, dual, extraDrawer, extraSyncers);
    boolean hasExtrasDrawer = extraDrawer.getChildCount() > 0;
    if (hasExtrasDrawer) {
      extraDrawer.setPadding(
          ui.dp(dual ? 8 : 12), ui.dp(dual ? 6 : 9), ui.dp(dual ? 8 : 12), ui.dp(dual ? 6 : 9));
      extraDrawer.setBackground(cardDrawable(0xfff5f4f1, Ui.LINE, dual ? 10 : 12));
      extraDrawer.setClickable(true);
      LinearLayout.LayoutParams edp = new LinearLayout.LayoutParams(-1, -2);
      edp.topMargin = ui.dp(dual ? 6 : 8);
      wrap.addView(extraDrawer, edp);
    }

    Runnable syncReveal =
        () -> {
          boolean nowRev = revealedCards.contains(card.id);
          updateCardFaceView(
              cardView,
              card.bankId,
              card.title,
              card.pan(),
              card.expiry(),
              card.cvv(),
              !nowRev,
              card.network,
              dual);
          eyeBtn.setImageDrawable(SecretIcons.get(nowRev ? "eye" : "eye_off", 0xd8ffffff));
          eyeBtn.setContentDescription((nowRev ? "隐藏 " : "显示 ") + card.title);
          if (hasExtrasDrawer) extraDrawer.setVisibility(nowRev ? View.VISIBLE : View.GONE);
          for (Runnable r : extraSyncers) r.run();
        };
    syncReveal.run();

    eyeBtn.setOnClickListener(
        v -> {
          if (revealedCards.contains(card.id)) revealedCards.remove(card.id);
          else revealedCards.add(card.id);
          syncReveal.run();
        });

    menuBtn.setContentDescription("管理 " + card.title);
    menuBtn.setOnClickListener(v -> showCardEditMenu(card));

    // Only tapping the PAN text row triggers copy, preventing accidental copies on scroll/touch.
    numView.setFocusable(true);
    numView.setContentDescription(card.title + " 卡号，点按复制");
    numView.setOnClickListener(
        v -> {
          if (listEditing) showCardEditMenu(card);
          else if (!card.cleanPan().isEmpty()) host.copySensitive("卡号", card.cleanPan());
          else openEdit(card);
        });
    numView.setOnLongClickListener(v -> wrap.performLongClick());

    wrap.setContentDescription(card.title + " 银行卡，长按调整顺序");
    return wrap;
  }

  private void buildExtraStrip(
      BankCard card, boolean dual, LinearLayout container, List<Runnable> syncers) {
    boolean hasPin = !card.pin().isEmpty();
    boolean hasPhone = !card.phone().isEmpty();
    boolean hasNote = !card.note.isEmpty();
    boolean hasExtras = !card.extras.isEmpty();
    if (!hasPin && !hasPhone && !hasNote && !hasExtras) return;

    Context ctx = host.context();
    HorizontalScrollView hs = new HorizontalScrollView(ctx);
    hs.setHorizontalScrollBarEnabled(false);
    LinearLayout row = new LinearLayout(ctx);
    row.setGravity(Gravity.CENTER_VERTICAL);

    if (hasPin) addExtraPill(row, card, "PIN", card.pin(), true, dual, syncers);
    if (hasPhone) addExtraPill(row, card, "手机", card.phone(), true, dual, syncers);
    if (hasNote) addExtraPill(row, card, "备注", card.note, false, dual, syncers);
    for (SecretEntry.KvRow r : card.extras) {
      addExtraPill(row, card, r.key, r.text(), r.mask, dual, syncers);
    }

    hs.addView(row);
    container.addView(hs, new LinearLayout.LayoutParams(-1, -2));
  }

  private void addExtraPill(
      LinearLayout row,
      BankCard card,
      String label,
      String value,
      boolean sensitive,
      boolean dual,
      List<Runnable> syncers) {
    Context ctx = host.context();
    LinearLayout pill = new LinearLayout(ctx);
    pill.setOrientation(LinearLayout.HORIZONTAL);
    pill.setGravity(Gravity.CENTER_VERTICAL);
    pill.setPadding(
        ui.dp(dual ? 7 : 10), ui.dp(dual ? 4 : 5), ui.dp(dual ? 7 : 10), ui.dp(dual ? 4 : 5));
    pill.setBackground(cardDrawable(Ui.PAPER, Ui.LINE, 999));

    TextView keyTv = ui.text(label, dual ? 10 : 11, Ui.MUTED);
    keyTv.setPadding(0, 0, ui.dp(dual ? 4 : 5), 0);
    pill.addView(keyTv);

    TextView valTv = ui.text("", dual ? 11 : 12, Ui.INK);
    valTv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
    sensitiveTexts.add(valTv);
    pill.addView(valTv);

    syncers.add(
        () -> {
          boolean rev = revealedCards.contains(card.id);
          String shown;
          if (!sensitive || rev) {
            shown = value;
          } else if ("手机".equals(label) && value.length() >= 4) {
            shown = "••••" + value.substring(value.length() - 4);
          } else {
            shown = "••••";
          }
          valTv.setText(shown);
        });
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
    lp.setMarginEnd(ui.dp(dual ? 4 : 6));
    row.addView(pill, lp);
  }

  private void showCardEditMenu(BankCard card) {
    String[] labels = new String[] {"编辑卡片", "删除卡片"};
    Dialog dialog =
        new AlertDialog.Builder(host.context())
            .setTitle(card.title)
            .setItems(
                labels,
                (d, which) -> {
                  if (which == 0) openEdit(card);
                  else host.requestDelete(card);
                })
            .setNegativeButton("取消", null)
            .create();
    host.showDialog(dialog, null);
  }

  void renderForm(LinearLayout container, List<BankCard> cards) {
    clearViews();
    if (draft == null) {
      mode = "list";
      host.redrawHeader();
      return;
    }
    BankCard editingCard = findCard(cards, draft.targetId);
    Context ctx = host.context();

    // 1. Live Interactive Card Face Preview
    View face =
        createCardFaceView(
            draft.bankId,
            draft.title,
            draft.pan,
            draft.expiry,
            draft.cvv,
            draft.panMasked,
            draft.network,
            false,
            false);
    activeCardFace = face;
    refreshActiveCardFace();
    container.addView(face);
    ui.space(container, 12);

    // 2. Compact Pill Actions: NFC Read + Card Brand Style Picker
    LinearLayout actionRow = new LinearLayout(ctx);
    actionRow.setGravity(Gravity.CENTER_VERTICAL);
    if (host.hasNfc()) {
      TextView nfcBtn = chipButton("贴卡读取", Ui.BLUE, 0x189b5a43);
      nfcBtn.setOnClickListener(v -> startNfcScan());
      LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(-2, -2);
      np.setMarginEnd(ui.dp(8));
      actionRow.addView(nfcBtn, np);
    }

    TextView bankChip = chipButton("", Ui.INK, 0xfff2eee6);
    activeBankChip = bankChip;
    syncBankChipText();
    bankChip.setOnClickListener(v -> showBankPicker());
    actionRow.addView(bankChip, new LinearLayout.LayoutParams(-2, -2));

    container.addView(actionRow);
    ui.space(container, 14);

    // 3. Unified Single Card Form (卡号, 有效期, 安全码, PIN, 名称, 手机, 备注)
    LinearLayout formCard = ui.column();
    formCard.setBackground(cardDrawable(Ui.PAPER, Ui.LINE, 14));

    EditText panEt = bareInput("输入或贴卡读取卡号", 15);
    panEt.setInputType(InputType.TYPE_CLASS_NUMBER);
    panEt.setTypeface(Typeface.MONOSPACE);
    panEt.setFilters(new InputFilter[] {new InputFilter.LengthFilter(24)});
    panEt.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_NEXT);
    applyMaskToInput(panEt, draft.panMasked);
    panEt.setText(draft.pan);
    activePanInput = panEt;

    EditText expEt = bareInput("MM/YY", 14);
    expEt.setInputType(
        InputType.TYPE_CLASS_DATETIME | InputType.TYPE_DATETIME_VARIATION_DATE);
    expEt.setKeyListener(android.text.method.DigitsKeyListener.getInstance("0123456789/"));
    expEt.setTypeface(Typeface.MONOSPACE);
    expEt.setFilters(new InputFilter[] {new InputFilter.LengthFilter(5)});
    expEt.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_NEXT);
    expEt.setText(draft.expiry);
    activeExpiryInput = expEt;

    EditText cvvEt = bareInput("CVV / CVC", 14);
    cvvEt.setInputType(InputType.TYPE_CLASS_NUMBER);
    cvvEt.setTypeface(Typeface.MONOSPACE);
    cvvEt.setFilters(new InputFilter[] {new InputFilter.LengthFilter(6)});
    cvvEt.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_NEXT);
    applyMaskToInput(cvvEt, draft.cvvMasked);
    cvvEt.setText(draft.cvv);

    EditText pinEt = bareInput("卡片密码", 14);
    pinEt.setInputType(InputType.TYPE_CLASS_NUMBER);
    pinEt.setTypeface(Typeface.MONOSPACE);
    pinEt.setFilters(new InputFilter[] {new InputFilter.LengthFilter(12)});
    pinEt.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_NEXT);
    applyMaskToInput(pinEt, draft.pinMasked);
    pinEt.setText(draft.pin);

    EditText titleEt = bareInput("银行或卡片名称（可自动识别）", 14);
    titleEt.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    titleEt.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_NEXT);
    titleEt.setText(draft.title);
    activeTitleInput = titleEt;

    EditText phoneEt = bareInput("预留手机号", 14);
    phoneEt.setInputType(InputType.TYPE_CLASS_PHONE);
    phoneEt.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_NEXT);
    phoneEt.setText(draft.phone);

    EditText noteEt = bareInput("选填", 14);
    noteEt.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
    noteEt.setText(draft.note);

    // Watchers
    panEt.addTextChangedListener(
        textWatcher(
            s -> {
              if (draft == null) return;
              draft.pan = s;
              draft.network = "";
              draft.dirty = true;
              refreshActiveCardFace();
              syncBankChipText();
            }));

    expEt.addTextChangedListener(
        new TextWatcher() {
          public void beforeTextChanged(CharSequence s, int st, int c, int a) {}

          public void onTextChanged(CharSequence s, int st, int b, int c) {}

          public void afterTextChanged(Editable e) {
            if (clearingViews || draft == null) return;
            String raw = e.toString();
            String formatted = CardBrand.formatExpiryInput(raw);
            if (!formatted.equals(raw)) {
              int sel = expEt.getSelectionStart();
              int digitsBefore = 0;
              for (int i = 0; i < Math.min(sel, raw.length()); i++) {
                char c = raw.charAt(i);
                if (c >= '0' && c <= '9') digitsBefore++;
              }
              clearingViews = true;
              try {
                expEt.setText(formatted);
                int newPos = digitsBefore;
                if (digitsBefore > 2 && formatted.length() > 2) newPos++;
                expEt.setSelection(Math.max(0, Math.min(newPos, formatted.length())));
              } finally {
                clearingViews = false;
              }
            }
            draft.expiry = formatted;
            draft.dirty = true;
            refreshActiveCardFace();
          }
        });

    cvvEt.addTextChangedListener(
        textWatcher(
            s -> {
              if (draft == null) return;
              draft.cvv = s;
              draft.dirty = true;
              refreshActiveCardFace();
            }));
    pinEt.addTextChangedListener(
        textWatcher(
            s -> {
              if (draft == null) return;
              draft.pin = s;
              draft.dirty = true;
            }));
    titleEt.addTextChangedListener(
        textWatcher(
            s -> {
              if (draft == null) return;
              draft.title = s;
              draft.dirty = true;
              refreshActiveCardFace();
              syncBankChipText();
            }));
    phoneEt.addTextChangedListener(
        textWatcher(
            s -> {
              if (draft == null) return;
              draft.phone = s;
              draft.dirty = true;
            }));
    noteEt.addTextChangedListener(
        textWatcher(
            s -> {
              if (draft == null) return;
              draft.note = s;
              draft.dirty = true;
            }));

    chainNext(panEt, expEt);
    chainNext(expEt, cvvEt);
    chainNext(cvvEt, pinEt);
    chainNext(pinEt, titleEt);
    chainNext(titleEt, phoneEt);
    chainNext(phoneEt, noteEt);

    formCard.addView(
        cardInputRow(
            "卡号",
            true,
            panEt,
            true,
            () -> draft.panMasked,
            masked -> {
              draft.panMasked = masked;
              draft.dirty = true;
              applyMaskToInput(panEt, masked);
              refreshActiveCardFace();
            }));
    addDivider(formCard);
    formCard.addView(cardInputRow("有效期", false, expEt, false, null, null));
    addDivider(formCard);
    formCard.addView(
        cardInputRow(
            "安全码",
            false,
            cvvEt,
            true,
            () -> draft.cvvMasked,
            masked -> {
              draft.cvvMasked = masked;
              draft.dirty = true;
              applyMaskToInput(cvvEt, masked);
              refreshActiveCardFace();
            }));
    addDivider(formCard);
    formCard.addView(
        cardInputRow(
            "PIN",
            false,
            pinEt,
            true,
            () -> draft.pinMasked,
            masked -> {
              draft.pinMasked = masked;
              draft.dirty = true;
              applyMaskToInput(pinEt, masked);
            }));
    addDivider(formCard);
    formCard.addView(cardInputRow("名称", false, titleEt, false, null, null));
    addDivider(formCard);
    formCard.addView(cardInputRow("手机", false, phoneEt, false, null, null));
    addDivider(formCard);
    formCard.addView(cardInputRow("备注", false, noteEt, false, null, null));

    container.addView(formCard);

    // 4. Optional Extra Key-Value Card (only displayed when extras exist)
    ui.space(container, 14);
    LinearLayout extrasCard = ui.column();
    extrasCard.setBackground(cardDrawable(Ui.PAPER, Ui.LINE, 14));
    LinearLayout.LayoutParams ecp = new LinearLayout.LayoutParams(-1, -2);
    ecp.bottomMargin = ui.dp(12);
    container.addView(extrasCard, ecp);

    TextView addExtraBtn = ui.text("＋ 添加补充信息", 13, Ui.BLUE);
    addExtraBtn.setTypeface(null, Typeface.BOLD);
    addExtraBtn.setGravity(Gravity.CENTER);
    addExtraBtn.setMinHeight(ui.dp(44));
    addExtraBtn.setPadding(ui.dp(14), ui.dp(10), ui.dp(14), ui.dp(10));
    addExtraBtn.setBackground(
        new RippleDrawable(
            ColorStateList.valueOf(0x189b5a43),
            cardDrawable(0x0d9b5a43, 0x359b5a43, 14),
            null));
    addExtraBtn.setFocusable(true);
    addExtraBtn.setOnClickListener(
        v -> {
          if (draft == null || draft.extras.size() >= BankCard.MAX_EXTRAS) return;
          draft.extras.add(new ExtraDraft("", "", true));
          draft.dirty = true;
          rebuildExtrasCard(extrasCard, addExtraBtn, true);
        });
    container.addView(addExtraBtn, new LinearLayout.LayoutParams(-1, -2));
    rebuildExtrasCard(extrasCard, addExtraBtn, false);

    if (editingCard != null) {
      ui.space(container, 18);
      Button del = ui.button("验证后删除此卡", () -> host.requestDelete(editingCard), false);
      del.setTextColor(Ui.ALERT);
      container.addView(del);
    }
  }

  private void startNfcScan() {
    host.scanNfcCard(
        scanned -> {
          if (draft == null) return;
          draft.pan = scanned.pan;
          draft.expiry = scanned.expiry;
          draft.network = scanned.network;
          String hint =
              (scanned.issuerHint + " " + scanned.label).trim();
          CardBrand.Style binStyle =
              CardBrand.detect(host.context(), "", scanned.pan, "", scanned.network);
          CardBrand.Style style =
              !binStyle.iconId.isEmpty()
                  ? binStyle
                  : CardBrand.detect(host.context(), "", scanned.pan, hint, scanned.network);
          // Persist bankId only if it was inferred from EMV chip metadata rather than PAN BIN alone.
          draft.bankId = binStyle.iconId.isEmpty() ? style.iconId : "";
          String autoTitle = buildAutoCardTitle(style, scanned);
          if (!autoTitle.isEmpty()
              && (draft.title.trim().isEmpty()
                  || draft.title.trim().equals(draft.autoFilledTitle))) {
            draft.title = autoTitle;
            draft.autoFilledTitle = autoTitle;
          }
          draft.dirty = true;
          clearingViews = true;
          try {
            if (activePanInput != null) {
              activePanInput.setText(draft.pan);
              activePanInput.setSelection(draft.pan.length());
            }
            if (activeExpiryInput != null) {
              activeExpiryInput.setText(draft.expiry);
              activeExpiryInput.setSelection(draft.expiry.length());
            }
            if (activeTitleInput != null) {
              activeTitleInput.setText(draft.title);
            }
          } finally {
            clearingViews = false;
          }
          refreshActiveCardFace();
          syncBankChipText();
          host.status(
              "已读取卡号"
                  + (scanned.pan.length() >= 4
                      ? " ·••" + scanned.pan.substring(scanned.pan.length() - 4)
                      : ""));
        });
  }

  private void showBankPicker() {
    if (draft == null) return;
    Context ctx = host.context();
    Dialog sheet = new Dialog(ctx, android.R.style.Theme_Material_Light_NoActionBar);
    sheet.requestWindowFeature(Window.FEATURE_NO_TITLE);

    LinearLayout root = ui.column();
    root.setBackgroundColor(Ui.PAPER);
    root.setPadding(ui.dp(20), ui.dp(8), ui.dp(20), ui.dp(12));

    LinearLayout header = new LinearLayout(ctx);
    header.setGravity(Gravity.CENTER_VERTICAL);
    header.addView(ui.iconButton("back", "取消", sheet::dismiss));
    TextView heading = ui.text("选择银行卡面", 20, Ui.INK);
    heading.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    heading.setSingleLine(true);
    heading.setEllipsize(android.text.TextUtils.TruncateAt.END);
    header.addView(heading, new LinearLayout.LayoutParams(0, -2, 1));
    root.addView(header);
    ui.space(root, 12);

    EditText search = bareInput("搜索银行", 14);
    search.setPadding(ui.dp(14), ui.dp(10), ui.dp(14), ui.dp(10));
    search.setBackground(ui.flatBackground(0xfff5f4f1, 12));
    root.addView(search, new LinearLayout.LayoutParams(-1, -2));
    ui.space(root, 10);

    ScrollView sv = new ScrollView(ctx);
    sv.setOverScrollMode(View.OVER_SCROLL_NEVER);
    LinearLayout listBox = ui.column();
    sv.addView(listBox);
    root.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1));

    List<CardBrand.BankOption> allBanks = CardBrand.allBanks(ctx);
    Runnable rebuild =
        () -> {
          listBox.removeAllViews();
          String q = search.getText().toString().trim();
          if (q.isEmpty()) {
            listBox.addView(
                bankPickerRow(
                    "",
                    "自动识别（按卡号）",
                    0xff756A5D,
                    draft.bankId.isEmpty(),
                    () -> {
                      draft.bankId = "";
                      draft.dirty = true;
                      refreshActiveCardFace();
                      syncBankChipText();
                      sheet.dismiss();
                    }));
          }
          for (CardBrand.BankOption opt : allBanks) {
            if (!opt.matches(q)) continue;
            listBox.addView(
                bankPickerRow(
                    opt.id,
                    opt.name,
                    opt.color,
                    opt.id.equals(draft.bankId),
                    () -> {
                      draft.bankId = opt.id;
                      if (draft.title.trim().isEmpty()
                          || draft.title.trim().equals(draft.autoFilledTitle)) {
                        draft.title = opt.name;
                        draft.autoFilledTitle = opt.name;
                        if (activeTitleInput != null) {
                          clearingViews = true;
                          try {
                            activeTitleInput.setText(draft.title);
                          } finally {
                            clearingViews = false;
                          }
                        }
                      }
                      draft.dirty = true;
                      refreshActiveCardFace();
                      syncBankChipText();
                      sheet.dismiss();
                    }));
          }
        };
    rebuild.run();

    search.addTextChangedListener(textWatcher(s -> rebuild.run()));

    sheet.setContentView(root);
    Window win = sheet.getWindow();
    if (win != null) {
      win.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
      win.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
    }
    host.showDialog(sheet, () -> activeInputs.remove(search));
  }

  private LinearLayout bankPickerRow(
      String iconId, String name, int color, boolean selected, Runnable action) {
    Context ctx = host.context();
    LinearLayout row = new LinearLayout(ctx);
    row.setGravity(Gravity.CENTER_VERTICAL);
    row.setMinimumHeight(ui.dp(48));
    row.setPadding(ui.dp(12), ui.dp(7), ui.dp(12), ui.dp(7));
    row.setBackground(
        selected ? ui.flatBackground(0xfff1e9e3, 10) : new ColorDrawable(Color.TRANSPARENT));

    LinearLayout badge = ui.column();
    badge.setGravity(Gravity.CENTER);
    Bitmap logo = iconId.isEmpty() ? null : CardBrand.loadIcon(ctx, iconId);
    if (logo != null) {
      badge.setBackground(cardDrawable(Ui.PAPER, Ui.LINE, 8));
      ImageView iv = new ImageView(ctx);
      iv.setImageBitmap(logo);
      iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
      badge.addView(iv, new LinearLayout.LayoutParams(ui.dp(20), ui.dp(20)));
    } else {
      badge.setBackground(cardDrawable(0xfff4f1ea, Ui.LINE, 8));
      ImageView iv = new ImageView(ctx);
      int tint = iconId.isEmpty() ? Ui.BLUE : (color == 0xff756A5D ? Ui.MUTED : color);
      iv.setImageDrawable(SecretIcons.get("card", tint));
      iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
      badge.addView(iv, new LinearLayout.LayoutParams(ui.dp(16), ui.dp(16)));
    }
    LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(ui.dp(28), ui.dp(28));
    bp.setMarginEnd(ui.dp(12));
    row.addView(badge, bp);

    TextView label = ui.text(name, 14, Ui.INK);
    if (selected) label.setTypeface(null, Typeface.BOLD);
    row.addView(label, new LinearLayout.LayoutParams(0, -2, 1));

    if (selected) {
      TextView check = ui.text("✓", 14, Ui.BLUE);
      check.setTypeface(null, Typeface.BOLD);
      row.addView(check);
    }
    row.setFocusable(true);
    row.setOnClickListener(v -> action.run());
    return row;
  }

  private void rebuildExtrasCard(
      LinearLayout extrasCard, View addExtraBtn, boolean focusLast) {
    clearSubtreeViews(extrasCard);
    extrasCard.removeAllViews();
    if (draft == null || draft.extras.isEmpty()) {
      extrasCard.setVisibility(View.GONE);
      addExtraBtn.setVisibility(View.VISIBLE);
      return;
    }
    extrasCard.setVisibility(View.VISIBLE);
    addExtraBtn.setVisibility(
        draft.extras.size() < BankCard.MAX_EXTRAS ? View.VISIBLE : View.GONE);

    Context ctx = host.context();
    EditText focusKey = null;
    for (int i = 0; i < draft.extras.size(); i++) {
      ExtraDraft ex = draft.extras.get(i);
      if (i > 0) addDivider(extrasCard);

      LinearLayout row = new LinearLayout(ctx);
      row.setGravity(Gravity.CENTER_VERTICAL);
      row.setMinimumHeight(ui.dp(46));
      row.setPadding(ui.dp(14), ui.dp(4), ui.dp(6), ui.dp(4));

      EditText kEt = bareInput("字段名", 13);
      kEt.setTypeface(null, Typeface.BOLD);
      kEt.setTextColor(Ui.MUTED);
      kEt.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_NEXT);
      kEt.setText(ex.key);
      if (i == draft.extras.size() - 1) focusKey = kEt;

      EditText vEt = bareInput("输入内容", 14);
      vEt.setText(ex.value);
      applyMaskToInput(vEt, ex.mask);
      kEt.setOnEditorActionListener(
          (v, a, ev) -> {
            focusAndShowKeyboard(vEt);
            return true;
          });
      kEt.addTextChangedListener(
          textWatcher(
              s -> {
                ex.key = s;
                if (draft != null) draft.dirty = true;
              }));
      vEt.addTextChangedListener(
          textWatcher(
              s -> {
                ex.value = s;
                if (draft != null) draft.dirty = true;
              }));

      row.addView(kEt, new LinearLayout.LayoutParams(ui.dp(64), -2));
      row.addView(vEt, new LinearLayout.LayoutParams(0, -2, 1));
      row.addView(
          eyeButton(
              () -> ex.mask,
              m -> {
                ex.mask = m;
                if (draft != null) draft.dirty = true;
                applyMaskToInput(vEt, m);
              }));

      int idx = i;
      TextView rm = ui.text("×", 15, Ui.MUTED);
      rm.setGravity(Gravity.CENTER);
      rm.setOnClickListener(
          v -> {
            if (draft == null) return;
            draft.extras.remove(idx);
            draft.dirty = true;
            rebuildExtrasCard(extrasCard, addExtraBtn, false);
          });
      row.addView(rm, new LinearLayout.LayoutParams(ui.dp(28), ui.dp(32)));
      extrasCard.addView(row);
    }
    if (focusLast && focusKey != null) focusAndShowKeyboard(focusKey);
  }

  private LinearLayout cardInputRow(
      String labelText,
      boolean boldLabel,
      EditText input,
      boolean hasEye,
      java.util.function.BooleanSupplier getMask,
      java.util.function.Consumer<Boolean> onToggleMask) {
    Context ctx = host.context();
    LinearLayout row = new LinearLayout(ctx);
    row.setGravity(Gravity.CENTER_VERTICAL);
    row.setMinimumHeight(ui.dp(48));
    row.setPadding(ui.dp(14), ui.dp(4), ui.dp(hasEye ? 8 : 14), ui.dp(4));

    TextView label = ui.text(labelText, 13, boldLabel ? Ui.INK : Ui.MUTED);
    if (boldLabel) label.setTypeface(null, Typeface.BOLD);
    row.addView(label, new LinearLayout.LayoutParams(ui.dp(64), -2));
    row.addView(input, new LinearLayout.LayoutParams(0, -2, 1));
    if (hasEye) row.addView(eyeButton(getMask, onToggleMask));
    row.setOnClickListener(v -> focusAndShowKeyboard(input));
    return row;
  }

  private ImageButton eyeButton(
      java.util.function.BooleanSupplier getMask,
      java.util.function.Consumer<Boolean> onToggleMask) {
    ImageButton eye = new ImageButton(host.context());
    int eyeSize = ui.dp(32), eyePad = ui.dp(7);
    eye.setLayoutParams(new LinearLayout.LayoutParams(eyeSize, eyeSize));
    eye.setPadding(eyePad, eyePad, eyePad, eyePad);
    eye.setScaleType(ImageView.ScaleType.FIT_CENTER);
    eye.setBackground(new ColorDrawable(Color.TRANSPARENT));
    Runnable syncEye =
        () -> {
          boolean m = getMask.getAsBoolean();
          eye.setImageDrawable(SecretIcons.get(m ? "eye_off" : "eye", m ? Ui.BLUE : Ui.MUTED));
          eye.setContentDescription(m ? "隐藏内容" : "显示内容");
        };
    syncEye.run();
    eye.setOnClickListener(
        v -> {
          onToggleMask.accept(!getMask.getAsBoolean());
          syncEye.run();
        });
    return eye;
  }

  private void saveDraft(BankCard replacing) {
    if (draft == null) return;
    String cleanPan = draft.pan.replaceAll("\\s+", "");
    if (cleanPan.length() < 4) {
      if (activePanInput != null) focusAndShowKeyboard(activePanInput);
      host.status("请输入或贴卡读取卡号");
      return;
    }

    CardBrand.Style style =
        CardBrand.detect(host.context(), draft.bankId, cleanPan, draft.title, draft.network);
    String title = draft.title.trim();
    if (title.isEmpty()) {
      title = !style.bankName.isEmpty() ? style.bankName : "银行卡";
    }
    String net = !draft.network.isEmpty() ? draft.network : style.network;

    char[] panChars = cleanPan.toCharArray();
    char[] expChars = draft.expiry.trim().toCharArray();
    char[] cvvChars = draft.cvv.trim().toCharArray();
    char[] pinChars = draft.pin.trim().toCharArray();
    char[] phoneChars = draft.phone.trim().toCharArray();
    List<SecretEntry.KvRow> extraRows = new ArrayList<>();
    try {
      for (ExtraDraft ex : draft.extras) {
        if (ex.value.trim().isEmpty()) continue;
        char[] valChars = ex.value.trim().toCharArray();
        try {
          extraRows.add(
              new SecretEntry.KvRow(ex.key.trim().isEmpty() ? "补充" : ex.key, valChars, ex.mask));
        } finally {
          Arrays.fill(valChars, '\0');
        }
      }
      BankCard result =
          replacing == null
              ? BankCard.create(
                  title,
                  draft.bankId,
                  net,
                  draft.note,
                  panChars,
                  expChars,
                  cvvChars,
                  pinChars,
                  phoneChars,
                  extraRows)
              : replacing.updated(
                  title,
                  draft.bankId,
                  net,
                  draft.note,
                  panChars,
                  expChars,
                  cvvChars,
                  pinChars,
                  phoneChars,
                  extraRows);
      if (host.saveCard(replacing, result)) {
        listEditing = false;
        draft = null;
        activeId = null;
        mode = "list";
        host.redrawHeader();
      } else {
        result.destroy();
      }
    } catch (Exception e) {
      host.status(e.getMessage() == null ? "请检查卡片信息" : e.getMessage());
    } finally {
      Arrays.fill(panChars, '\0');
      Arrays.fill(expChars, '\0');
      Arrays.fill(cvvChars, '\0');
      Arrays.fill(pinChars, '\0');
      Arrays.fill(phoneChars, '\0');
      for (SecretEntry.KvRow r : extraRows) r.destroy();
    }
  }

  private void refreshActiveCardFace() {
    if (activeCardFace == null || draft == null) return;
    updateCardFaceView(
        activeCardFace,
        draft.bankId,
        draft.title,
        draft.pan,
        draft.expiry,
        draft.cvv,
        draft.panMasked,
        draft.network,
        false);
    Object[] holder = (Object[]) activeCardFace.getTag();
    View cvvSlot = (View) holder[10];
    TextView cvvValTv = (TextView) holder[11];
    String cleanCvv = draft.cvv == null ? "" : draft.cvv.trim();
    if (cleanCvv.isEmpty()) {
      cvvSlot.setVisibility(View.GONE);
      cvvValTv.setText("");
    } else {
      cvvSlot.setVisibility(View.VISIBLE);
      cvvValTv.setText(draft.cvvMasked ? "•••" : cleanCvv);
      cvvValTv.setTextColor(0xf5ffffff);
    }
  }

  private void syncBankChipText() {
    if (activeBankChip == null || draft == null) return;
    CardBrand.Style style =
        CardBrand.detect(host.context(), draft.bankId, draft.pan, draft.title, draft.network);
    String name = !style.bankName.isEmpty() ? style.bankName : "自动识别";
    activeBankChip.setText("卡面 · " + name + " ▾");
  }

  private LinearLayout createCardFaceView(
      String bankId,
      String title,
      String pan,
      String expiry,
      String cvv,
      boolean masked,
      String networkHint,
      boolean showControls,
      boolean compact) {
    Context ctx = host.context();
    int radiusDp = compact ? 13 : 16;
    LinearLayout card = ui.column();
    card.setMinimumHeight(ui.dp(compact ? 118 : 188));
    card.setPadding(
        ui.dp(compact ? 12 : 18),
        ui.dp(compact ? 11 : 16),
        ui.dp(compact ? 12 : 18),
        ui.dp(compact ? 11 : 16));
    card.setElevation(ui.dp(compact ? 3 : 4));
    card.setOutlineProvider(
        new ViewOutlineProvider() {
          public void getOutline(View view, Outline outline) {
            outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), ui.dp(radiusDp));
          }
        });
    card.setClipToOutline(true);

    LinearLayout topRow = new LinearLayout(ctx);
    topRow.setGravity(Gravity.CENTER_VERTICAL);

    LinearLayout logoWrap = ui.column();
    logoWrap.setGravity(Gravity.CENTER);
    logoWrap.setBackground(ui.flatBackground(0xf4ffffff, compact ? 5 : 7));
    int logoPad = ui.dp(compact ? 3 : 4);
    logoWrap.setPadding(logoPad, logoPad, logoPad, logoPad);
    ImageView logoIv = new ImageView(ctx);
    logoIv.setScaleType(ImageView.ScaleType.FIT_CENTER);
    logoIv.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    int logoImgDp = ui.dp(compact ? 14 : 20);
    logoWrap.addView(logoIv, new LinearLayout.LayoutParams(logoImgDp, logoImgDp));
    int logoWrapDp = ui.dp(compact ? 20 : 28);
    LinearLayout.LayoutParams logoLp = new LinearLayout.LayoutParams(logoWrapDp, logoWrapDp);
    logoLp.setMarginEnd(ui.dp(compact ? 6 : 10));
    topRow.addView(logoWrap, logoLp);

    TextView headerTv = ui.text("", compact ? 12 : 15, 0xf2ffffff);
    headerTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    headerTv.setMaxLines(1);
    headerTv.setEllipsize(android.text.TextUtils.TruncateAt.END);
    topRow.addView(headerTv, new LinearLayout.LayoutParams(0, -2, 1));

    // Borderless ghost action icon prevents distracting circle rings and eliminates layout shift.
    int actionDp = ui.dp(compact ? 24 : 28);
    FrameLayout actionSlot = new FrameLayout(ctx);
    actionSlot.setVisibility(showControls ? View.VISIBLE : View.GONE);
    LinearLayout.LayoutParams asp = new LinearLayout.LayoutParams(actionDp, actionDp);
    asp.setMarginStart(ui.dp(compact ? 4 : 6));

    RippleDrawable ghostBg =
        new RippleDrawable(
            ColorStateList.valueOf(0x30ffffff), null, ui.flatBackground(Color.WHITE, 999));

    ImageButton eyeBtn = new ImageButton(ctx);
    int eyePad = ui.dp(compact ? 4 : 5);
    eyeBtn.setPadding(eyePad, eyePad, eyePad, eyePad);
    eyeBtn.setScaleType(ImageView.ScaleType.FIT_CENTER);
    eyeBtn.setBackground(ghostBg);
    actionSlot.addView(eyeBtn, new FrameLayout.LayoutParams(-1, -1));

    ImageButton menuBtn = new ImageButton(ctx);
    menuBtn.setImageDrawable(Ui.icon("more", 0xd8ffffff));
    int menuPad = ui.dp(compact ? 4 : 5);
    menuBtn.setPadding(menuPad, menuPad, menuPad, menuPad);
    menuBtn.setScaleType(ImageView.ScaleType.FIT_CENTER);
    menuBtn.setBackground(
        new RippleDrawable(
            ColorStateList.valueOf(0x30ffffff), null, ui.flatBackground(Color.WHITE, 999)));
    menuBtn.setVisibility(View.GONE);
    actionSlot.addView(menuBtn, new FrameLayout.LayoutParams(-1, -1));

    topRow.addView(actionSlot, asp);
    card.addView(topRow, new LinearLayout.LayoutParams(-1, -2));

    ui.space(card, compact ? 8 : 14);
    View chip = new View(ctx);
    chip.setBackground(CardBrand.chipDrawable());
    card.addView(chip, new LinearLayout.LayoutParams(ui.dp(compact ? 24 : 36), ui.dp(compact ? 17 : 26)));

    TextView numView = ui.text("", compact ? 10 : 19, Ui.PAPER);
    numView.setTypeface(Typeface.MONOSPACE);
    numView.setLetterSpacing(compact ? 0.02f : 0.08f);
    numView.setMaxLines(1);
    numView.setEllipsize(android.text.TextUtils.TruncateAt.END);
    numView.setShadowLayer(3f, 0f, 1.5f, 0x55000000);
    int numPadV = ui.dp(compact ? 9 : 16);
    numView.setPadding(0, numPadV, 0, numPadV);
    sensitiveTexts.add(numView);
    card.addView(numView, new LinearLayout.LayoutParams(-1, -2));

    LinearLayout bottomRow = new LinearLayout(ctx);
    bottomRow.setBaselineAligned(false);
    bottomRow.setGravity(Gravity.BOTTOM);

    int capSp = compact ? 7 : 9;
    float valSp = compact ? 10.5f : 14f;
    LinearLayout expSlot = ui.column();
    TextView expCap = ui.text("VALID THRU", capSp, 0x99ffffff);
    expCap.setTypeface(null, Typeface.BOLD);
    expCap.setLetterSpacing(0.10f);
    expCap.setMaxLines(1);
    expSlot.addView(expCap, new LinearLayout.LayoutParams(-2, -2));
    TextView expValTv = ui.text("--/--", 14, 0xf5ffffff);
    expValTv.setTextSize(valSp);
    expValTv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
    expValTv.setMaxLines(1);
    LinearLayout.LayoutParams evp = new LinearLayout.LayoutParams(-2, -2);
    evp.topMargin = ui.dp(compact ? 1 : 2);
    expSlot.addView(expValTv, evp);
    bottomRow.addView(expSlot, new LinearLayout.LayoutParams(-2, -2));

    LinearLayout cvvSlot = ui.column();
    TextView cvvCap = ui.text("CVV", capSp, 0x99ffffff);
    cvvCap.setTypeface(null, Typeface.BOLD);
    cvvCap.setLetterSpacing(0.10f);
    cvvCap.setMaxLines(1);
    cvvSlot.addView(cvvCap, new LinearLayout.LayoutParams(-2, -2));
    TextView cvvValTv = ui.text("", 14, 0xf5ffffff);
    cvvValTv.setTextSize(valSp);
    cvvValTv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
    cvvValTv.setMaxLines(1);
    sensitiveTexts.add(cvvValTv);
    LinearLayout.LayoutParams cvvp = new LinearLayout.LayoutParams(-2, -2);
    cvvp.topMargin = ui.dp(compact ? 1 : 2);
    cvvSlot.addView(cvvValTv, cvvp);
    LinearLayout.LayoutParams cvp = new LinearLayout.LayoutParams(-2, -2);
    cvp.setMarginStart(ui.dp(compact ? 7 : 24));
    bottomRow.addView(cvvSlot, cvp);

    bottomRow.addView(new View(ctx), new LinearLayout.LayoutParams(0, 1, 1));

    LinearLayout badgeSlot = new LinearLayout(ctx);
    badgeSlot.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
    bottomRow.addView(badgeSlot, new LinearLayout.LayoutParams(-2, -2));
    card.addView(bottomRow, new LinearLayout.LayoutParams(-1, -2));

    card.setTag(
        new Object[] {
          logoWrap,
          logoIv,
          headerTv,
          badgeSlot,
          numView,
          expValTv,
          expSlot,
          eyeBtn,
          actionSlot,
          menuBtn,
          cvvSlot,
          cvvValTv
        });
    updateCardFaceView(card, bankId, title, pan, expiry, cvv, masked, networkHint, compact);
    return card;
  }

  private void updateCardFaceView(
      View cardView,
      String bankId,
      String title,
      String pan,
      String expiry,
      String cvv,
      boolean masked,
      String networkHint,
      boolean compact) {
    Object[] holder = (Object[]) cardView.getTag();
    View logoWrap = (View) holder[0];
    ImageView logoIv = (ImageView) holder[1];
    TextView headerTv = (TextView) holder[2];
    LinearLayout badgeSlot = (LinearLayout) holder[3];
    TextView numView = (TextView) holder[4];
    TextView expValTv = (TextView) holder[5];
    View cvvSlot = (View) holder[10];
    TextView cvvValTv = (TextView) holder[11];

    Context ctx = host.context();
    CardBrand.Style style = CardBrand.detect(ctx, bankId, pan, title, networkHint);
    Bitmap watermark = CardBrand.loadWatermark(ctx, style.iconId);
    cardView.setBackground(
        CardBrand.cardBackground(style, watermark, ui.dp(compact ? 13 : 16)));

    Bitmap logo = CardBrand.loadIcon(ctx, style.iconId);
    if (logo != null) {
      logoIv.setImageBitmap(logo);
      logoWrap.setVisibility(View.VISIBLE);
    } else {
      logoWrap.setVisibility(View.GONE);
    }

    String displayTitle =
        !title.trim().isEmpty()
            ? title.trim()
            : (!style.bankName.isEmpty() ? style.bankName : "银行卡");
    headerTv.setText(displayTitle);

    badgeSlot.removeAllViews();
    View emblem = CardBrand.networkBadge(ctx, style.network, ui, compact);
    if (emblem != null) badgeSlot.addView(emblem);

    String formattedPan = CardBrand.formatPan(pan, masked);
    int panLen = formattedPan.length();
    if (compact) {
      numView.setTextSize(panLen <= 19 ? 10.0f : (panLen <= 21 ? 9.2f : 8.4f));
      numView.setLetterSpacing(panLen <= 19 ? 0.02f : 0.0f);
    } else {
      numView.setTextSize(panLen <= 19 ? 19f : (panLen <= 21 ? 16f : 14.5f));
      numView.setLetterSpacing(panLen <= 19 ? 0.08f : (panLen <= 21 ? 0.06f : 0.04f));
    }
    numView.setText(formattedPan);
    String cleanExp = expiry == null ? "" : expiry.trim();
    expValTv.setText(cleanExp.isEmpty() ? "--/--" : cleanExp);
    expValTv.setTextColor(cleanExp.isEmpty() ? 0x88ffffff : 0xf5ffffff);

    String cleanCvv = cvv == null ? "" : cvv.trim();
    if (cleanCvv.isEmpty()) {
      cvvSlot.setVisibility(View.GONE);
      cvvValTv.setText("");
    } else {
      cvvSlot.setVisibility(View.VISIBLE);
      cvvValTv.setText(masked ? "•••" : cleanCvv);
      cvvValTv.setTextColor(0xf5ffffff);
    }
  }

  private static String buildAutoCardTitle(CardBrand.Style style, EmvNfcReader.CardData card) {
    String bank = style.bankName;
    String lbl = card.label;
    if (!bank.isEmpty() && !lbl.isEmpty()) return bank + " · " + lbl;
    if (!bank.isEmpty()) return bank;
    return lbl;
  }

  private static BankCard findCard(List<BankCard> cards, String id) {
    if (id == null) return null;
    for (BankCard c : cards) if (c.id.equals(id)) return c;
    return null;
  }

  private static void applyMaskToInput(EditText et, boolean mask) {
    int start = et.getSelectionStart();
    int end = et.getSelectionEnd();
    et.setTransformationMethod(
        mask ? android.text.method.PasswordTransformationMethod.getInstance() : null);
    if (start >= 0 && end >= 0) {
      int len = et.length();
      et.setSelection(Math.min(start, len), Math.min(end, len));
    }
  }

  private void addDivider(LinearLayout parent) {
    View sep = new View(host.context());
    sep.setBackgroundColor(Ui.LINE);
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, ui.dp(1));
    lp.setMarginStart(ui.dp(14));
    lp.setMarginEnd(ui.dp(14));
    parent.addView(sep, lp);
  }

  private void chainNext(EditText current, EditText next) {
    current.setOnEditorActionListener(
        (v, actionId, event) -> {
          focusAndShowKeyboard(next);
          return true;
        });
  }

  private void focusAndShowKeyboard(EditText et) {
    et.requestFocus();
    et.post(
        () -> {
          android.view.inputmethod.InputMethodManager imm =
              (android.view.inputmethod.InputMethodManager)
                  host.context().getSystemService(Context.INPUT_METHOD_SERVICE);
          if (imm != null)
            imm.showSoftInput(et, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
        });
  }

  private TextView chipButton(String text, int fg, int bg) {
    TextView tv = ui.text(text, 12, fg);
    tv.setTypeface(null, Typeface.BOLD);
    tv.setPadding(ui.dp(10), ui.dp(6), ui.dp(10), ui.dp(6));
    if (bg != 0) tv.setBackground(ui.flatBackground(bg, 999));
    tv.setFocusable(true);
    return tv;
  }

  private EditText bareInput(String hint, int sizeSp) {
    EditText et = new EditText(host.context());
    et.setHint(hint);
    et.setHintTextColor(Ui.MUTED);
    et.setTextColor(Ui.INK);
    et.setTextSize(sizeSp);
    et.setSingleLine(true);
    et.setBackground(null);
    et.setSaveEnabled(false);
    et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
    if (Build.VERSION.SDK_INT >= 26)
      et.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
    activeInputs.add(et);
    return et;
  }

  private GradientDrawable cardDrawable(int fill, int stroke, int radiusDp) {
    GradientDrawable d = new GradientDrawable();
    d.setColor(fill);
    d.setCornerRadius(ui.dp(radiusDp));
    d.setStroke(Math.max(1, ui.dp(1)), stroke);
    return d;
  }

  private TextWatcher textWatcher(Consumer<String> fn) {
    return new TextWatcher() {
      public void beforeTextChanged(CharSequence s, int st, int c, int a) {}

      public void onTextChanged(CharSequence s, int st, int b, int c) {}

      public void afterTextChanged(Editable e) {
        if (clearingViews) return;
        fn.accept(e.toString());
      }
    };
  }
}
