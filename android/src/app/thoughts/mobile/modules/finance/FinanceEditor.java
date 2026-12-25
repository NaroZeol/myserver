package app.thoughts.mobile.modules.finance;

import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.*;
import app.thoughts.mobile.core.connection.ServerProfile;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.json.JSONArray;
import org.json.JSONObject;

/** A cancellable in-memory form. Only a confirmed server write closes it as saved. */
final class FinanceEditor extends FinanceUi {
  private final FinanceFeature feature;
  private final JSONObject state, editing;
  private final String selectedSource;
  private final ServerProfile target;
  private final FinanceSources sourceIcons;
  private final List<SourceFields> blocks = new ArrayList<>();
  private final LinearLayout sourceFields, accountFields, totalFields, preview;
  private final EditText date, assets, liabilities;
  private final TextView error, dateNote;
  private final Button totalMode, sourceMode;
  private AlertDialog dialog;
  private boolean bySource, ready;
  private JSONObject quotes;
  private String quotesDay = "";
  private boolean quotesLoading;
  private int quotesGeneration;
  private Button addAccount, confirmOthers;

  FinanceEditor(
      FinanceFeature feature,
      JSONObject state,
      JSONObject editing,
      String requestedSource,
      String requestedDate)
      throws Exception {
    super(feature.host());
    this.feature = feature;
    target = feature.host().serverProfile();
    sourceIcons = new FinanceSources(activity);
    this.state = FinanceModel.copy(state);
    this.editing = editing;
    this.selectedSource =
        requestedSource == null || requestedSource.isEmpty() ? null : requestedSource;
    bySource = editing == null || "sources".equals(editing.optString("mode"));
    JSONObject base = editing != null ? editing : state.optJSONObject("latest");
    LinearLayout form = column();
    form.setPadding(dp(22), dp(8), dp(22), dp(16));
    date =
        dateInput(
            editing == null
                ? (requestedDate == null ? FinanceModel.today() : requestedDate)
                : editing.getString("date"),
            this::dateChanged);
    if (selectedSource == null) field(form, "日期", date);
    else {
      LinearLayout dateRow = new LinearLayout(activity);
      dateRow.setGravity(Gravity.CENTER_VERTICAL);
      TextView label = text("日期", 13, MUTED);
      label.setLabelFor(date.getId());
      dateRow.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
      date.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
      dateRow.addView(date);
      form.addView(dateRow);
    }
    LinearLayout tabs = new LinearLayout(activity);
    totalMode =
        button(
            "只记总额",
            () -> {
              bySource = false;
              update();
            },
            false);
    sourceMode =
        button(
            "按账户更新",
            () -> {
              bySource = true;
              requestRates();
              update();
            },
            false);
    tabs.addView(totalMode, new LinearLayout.LayoutParams(0, -2, 1));
    tabs.addView(sourceMode, new LinearLayout.LayoutParams(0, -2, 1));
    if (selectedSource == null) {
      space(form, 8);
      form.addView(tabs);
    }
    totalFields = column();
    assets =
        amountInput(
            "总资产（元）", Money.decimal(base == null ? 0 : base.optLong("assets")), this::update);
    liabilities =
        amountInput(
            "总负债（元）", Money.decimal(base == null ? 0 : base.optLong("liabilities")), this::update);
    field(totalFields, "总资产（元）", assets);
    space(totalFields, 12);
    field(totalFields, "负债（元）", liabilities);
    space(form, 12);
    form.addView(totalFields);
    sourceFields = column();
    accountFields = column();
    sourceFields.addView(accountFields);
    JSONArray rows = FinanceModel.rows(state, editing);
    for (int i = 0; i < rows.length(); i++) {
      SourceFields block = new SourceFields(rows.getJSONObject(i));
      blocks.add(block);
      if (block.editable && block.activated) appendAccount(block);
    }
    if (selectedSource == null) {
      addAccount = button("添加账户", this::chooseAccount, false);
      sourceFields.addView(addAccount);
      updateAccountPicker();
    }
    if (selectedSource == null) {
      confirmOthers =
          button(
              "其余余额未变",
              () -> {
                for (SourceFields block : blocks)
                  if (block.activated) block.checked.setChecked(true);
                update();
              },
              false);
      sourceFields.addView(confirmOthers);
      updateAccountPicker();
    }
    form.addView(sourceFields);
    if (selectedSource == null) {
      preview = column();
      preview.setPadding(dp(16), dp(16), dp(16), dp(16));
      preview.setBackground(flatBackground(SELECTED, 12));
      space(form, 14);
      form.addView(preview);
    } else preview = null;
    dateNote = text("", 12, MUTED);
    space(form, 10);
    if (selectedSource == null) form.addView(dateNote);
    error = text("", 12, ALERT);
    error.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
    form.addView(error);
    ScrollView scroll = new ScrollView(activity);
    scroll.setFillViewport(true);
    scroll.addView(form);
    String title = editing == null ? (requestedDate == null ? "批量更新" : "补记记录") : "编辑记录";
    if (selectedSource != null)
      for (SourceFields block : blocks)
        if (selectedSource.equals(block.original.optString("sourceId")))
          title = block.original.optString("name");
    dialog =
        new AlertDialog.Builder(activity)
            .setTitle(title)
            .setView(scroll)
            .setNegativeButton("取消", null)
            .setPositiveButton("保存", null)
            .create();
    // Install the controls and size the window before its first attachment to WindowManager.
    dialog.create();
    Window window = dialog.getWindow();
    window.setBackgroundDrawable(new ColorDrawable(PAPER));
    window.setLayout(-1, -1);
    window.setSoftInputMode(
        WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
            | WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
    app.thoughts.mobile.core.PrivacySettings.applySecureFlag(activity, window);
    form.setFocusableInTouchMode(true);
    form.requestFocus();
    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> save());
    ready = true;
    configureInputs();
    update();
    dialog.show();
    if (bySource) requestRates();
  }

  private void appendAccount(SourceFields block) {
    accountFields.addView(block.view);
    space(accountFields, 12);
  }

  private void updateAccountPicker() {
    boolean available = false;
    for (SourceFields block : blocks) if (block.editable && !block.activated) available = true;
    if (addAccount != null) addAccount.setVisibility(available ? View.VISIBLE : View.GONE);
    if (confirmOthers != null)
      confirmOthers.setVisibility(accountFields.getChildCount() > 0 ? View.VISIBLE : View.GONE);
  }

  private void chooseAccount() {
    List<SourceFields> available = new ArrayList<>();
    for (SourceFields block : blocks) if (block.editable && !block.activated) available.add(block);
    JSONArray choices = new JSONArray();
    for (SourceFields block : available) {
      JSONObject choice = FinanceModel.copy(block.original);
      try {
        choice.put("id", choice.optString("sourceId"));
      } catch (Exception ignored) {
      }
      choices.put(choice);
    }
    new FinanceAccountPicker(
        host,
        "添加到账户更新",
        choices,
        true,
        chosen -> {
          if (!dialog.isShowing() || !FinanceReminder.same(target, host.serverProfile())) return;
          for (JSONObject choice : chosen)
            for (SourceFields block : available)
              if (block.original.optString("sourceId").equals(choice.optString("id"))) {
                block.activate();
                appendAccount(block);
              }
          updateAccountPicker();
          configureInputs();
          requestRates();
          update();
        });
  }

  private void field(LinearLayout parent, String label, EditText input) {
    TextView name = text(label, 12, MUTED);
    name.setLabelFor(input.getId());
    parent.addView(name);
    space(parent, 7);
    parent.addView(input, new LinearLayout.LayoutParams(-1, -2));
  }

  private void configureInputs() {
    if (!ready) return;
    List<EditText> inputs = new ArrayList<>();
    for (SourceFields block : blocks) {
      if (!block.editable || !block.activated) continue;
      if (block.parts.isEmpty()) {
        if (block.total != null) inputs.add(block.total);
      } else
        for (Part part : block.parts) if (part.amountInput != null) inputs.add(part.amountInput);
      if (block.debtOpen) inputs.add(block.debt);
    }
    for (int i = 0; i < inputs.size(); i++) {
      EditText current = inputs.get(i);
      boolean last = i + 1 == inputs.size();
      current.setImeOptions(
          last
              ? android.view.inputmethod.EditorInfo.IME_ACTION_DONE
              : android.view.inputmethod.EditorInfo.IME_ACTION_NEXT);
      current.setNextFocusForwardId(last ? View.NO_ID : inputs.get(i + 1).getId());
    }
  }

  private EditText amountInput(String label, String value, Runnable changed) {
    EditText input = input("0.00", false);
    input.setSingleLine(true);
    input.setId(View.generateViewId());
    input.setContentDescription(label);
    input.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
    input.setSelectAllOnFocus(true);
    input.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_NEXT);
    input.setFilters(new InputFilter[] {new InputFilter.LengthFilter(18)});
    input.setText(value);
    input.addTextChangedListener(watcher(changed));
    return input;
  }

  private EditText dateInput(String value, Runnable changed) {
    EditText input = input("YYYY-MM-DD", false);
    input.setId(View.generateViewId());
    input.setSingleLine(true);
    input.setFocusable(false);
    input.setText(value);
    input.setContentDescription("记录日期");
    input.setOnClickListener(
        v -> {
          LocalDate initial = LocalDate.parse(input.getText().toString());
          DatePickerDialog picker =
              new DatePickerDialog(
                  activity,
                  (d, year, month, day) -> {
                    input.setText(LocalDate.of(year, month + 1, day).toString());
                    changed.run();
                  },
                  initial.getYear(),
                  initial.getMonthValue() - 1,
                  initial.getDayOfMonth());
          picker
              .getDatePicker()
              .setMaxDate(
                  LocalDate.parse(FinanceModel.today())
                          .plusDays(1)
                          .atStartOfDay(java.time.ZoneId.systemDefault())
                          .toInstant()
                          .toEpochMilli()
                      - 1);
          picker.show();
        });
    return input;
  }

  private void update() {
    if (!ready) return;
    totalFields.setVisibility(bySource ? View.GONE : View.VISIBLE);
    sourceFields.setVisibility(bySource ? View.VISIBLE : View.GONE);
    totalMode.setTextColor(bySource ? MUTED : BLUE);
    sourceMode.setTextColor(bySource ? BLUE : MUTED);
    Button save = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
    save.setEnabled(!pendingRates() && !feature.saving());
    String day = date.getText().toString();
    boolean replacing =
        editing == null && FinanceModel.find(state.optJSONArray("snapshots"), "date", day) != null;
    save.setText(replacing ? "更新当日记录" : "保存");
    if (preview == null) {
      error.setText("");
      return;
    }
    dateNote.setText(replacing ? "将更新 " + day + " 的记录" : "");
    preview.removeAllViews();
    preview.addView(text("保存后净资产 · 人民币", 12, MUTED));
    try {
      JSONObject record = record(false);
      TextView value = text(Money.format(FinanceModel.net(record)), 26, INK);
      value.setTypeface(Typeface.create("sans-serif-medium", 0));
      value.setAutoSizeTextTypeUniformWithConfiguration(
          16, 26, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
      value.setMaxLines(1);
      space(preview, 8);
      preview.addView(value);
      if (bySource) {
        int remaining = 0;
        JSONArray rows = record.getJSONArray("rows");
        for (int i = 0; i < rows.length(); i++)
          if (FinanceModel.hasBalance(rows.getJSONObject(i))
              && !date.getText().toString().equals(rows.getJSONObject(i).optString("checkedOn")))
            remaining++;
        preview.addView(text(remaining == 0 ? "账户已确认" : remaining + " 个账户沿用上次余额", 11, MUTED));
      }
      error.setText("");
    } catch (Exception ignored) {
      preview.addView(text("—", 26, MUTED));
    }
  }

  private JSONObject record(boolean validateNames) throws Exception {
    String day = LocalDate.parse(date.getText().toString()).toString();
    if (day.compareTo(FinanceModel.today()) > 0) throw new IllegalArgumentException("记录日期不能晚于今天");
    JSONObject previous = editing == null
        ? FinanceModel.find(state.optJSONArray("snapshots"), "date", day) : editing;
    JSONObject value =
        new JSONObject()
            .put("date", day)
            .put("mode", bySource ? "sources" : "total")
            .put("fx_version", 1)
            .put("revision", state.getLong("revision"))
            .put("note", previous == null ? "" : previous.optString("note"));
    if (bySource) {
      JSONArray rows = new JSONArray();
      long sum = 0, owed = 0;
      for (SourceFields block : blocks) {
        JSONObject row = block.read(day, validateNames);
        rows.put(row);
        sum = Math.addExact(sum, row.getLong("assets"));
        owed = Math.addExact(owed, row.getLong("liabilities"));
      }
      value.put("rows", rows).put("assets", sum).put("liabilities", owed);
    } else
      value
          .put("assets", Money.parse(assets.getText().toString(), true))
          .put("liabilities", Money.parse(liabilities.getText().toString(), true));
    return value;
  }

  private void save() {
    try {
      if (pendingRates()) throw new IllegalArgumentException("正在获取汇率，请稍候");
      JSONObject payload = record(true);
      JSONObject sameDate =
          FinanceModel.find(state.optJSONArray("snapshots"), "date", payload.getString("date"));
      if (editing != null
          && sameDate != null
          && !sameDate.getString("id").equals(editing.getString("id")))
        throw new IllegalArgumentException("这个日期已有记录，请编辑当日记录");
      String id =
          editing != null
              ? editing.getString("id")
              : sameDate == null ? UUID.randomUUID().toString() : sameDate.getString("id");
      if (payload.toString().getBytes("UTF-8").length > 130 * 1024)
        throw new IllegalArgumentException("本次细分内容过多，请减少细分项");
      feature.write(target, "/finance/snapshots/" + id, "PUT", payload, dialog, error, () -> {});
    } catch (Exception failure) {
      error.setText(failure.getMessage() == null ? "请检查金额和日期" : failure.getMessage());
    }
  }

  private List<FxFields> currencies() {
    List<FxFields> result = new ArrayList<>();
    for (SourceFields block : blocks) {
      if (!block.editable || block.initialZero && !block.activated) continue;
      result.add(block.fx);
      for (Part part : block.parts) result.add(part.fx);
    }
    return result;
  }

  private boolean pendingRates() {
    if (bySource) for (FxFields fx : currencies()) if (fx.pending) return true;
    return false;
  }

  private void dateChanged() {
    quotes = null;
    quotesDay = "";
    quotesLoading = false;
    quotesGeneration++;
    String day = date.getText().toString();
    for (FxFields fx : currencies())
      if (!fx.code.equals("CNY") && (fx.automatic || fx.source.equals("Frankfurter"))) {
        fx.automatic = fx.pending = true;
        if (fx.quotedOn.compareTo(day) > 0) fx.setRate("");
        fx.info.setText("正在获取…");
      }
    if (bySource) requestRates();
    update();
  }

  private void ratesChanged() {
    for (SourceFields block : blocks) block.updateSubtotal();
    update();
  }

  private void requestRates() {
    if (!ready || !dialog.isShowing() || !pendingRates()) return;
    String day = date.getText().toString();
    if (quotes != null && quotesDay.equals(day)) {
      for (FxFields fx : currencies()) fx.apply(quotes);
      ratesChanged();
      return;
    }
    if (quotesLoading) return;
    quotesLoading = true;
    int token = ++quotesGeneration;
    feature.rates(
        target,
        day,
        value -> {
          if (!dialog.isShowing() || token != quotesGeneration) return;
          quotesLoading = false;
          quotes = value;
          quotesDay = day;
          for (FxFields fx : currencies()) fx.apply(value);
          ratesChanged();
        },
        message -> {
          if (!dialog.isShowing() || token != quotesGeneration) return;
          quotesLoading = false;
          for (FxFields fx : currencies()) if (fx.pending) fx.failed();
          ratesChanged();
        });
  }

  private void detach(View view) {
    if (view.getParent() instanceof ViewGroup) ((ViewGroup) view.getParent()).removeView(view);
  }

  private final class FxFields {
    final Button currency;
    final EditText rateInput;
    final TextView info = text("", 10, MUTED);
    final Runnable changed;
    String code, source, quotedOn;
    boolean automatic, pending, applying;

    FxFields(JSONObject initial, String defaultCode, String defaultRate, Runnable changed) {
      this.changed = changed;
      code = initial.optString("currency", defaultCode);
      source = initial.optString("rate_source", "manual");
      quotedOn = initial.isNull("rate_date") ? "" : initial.optString("rate_date", "");
      automatic = pending = editing == null && !code.equals("CNY");
      currency = button(code + " ▾", this::chooseCurrency, false);
      currency.setTextSize(13);
      currency.setContentDescription("币种");
      currency.setPadding(dp(8), 0, dp(8), 0);
      rateInput = input("1 原币折合人民币", false);
      rateInput.setSingleLine(true);
      rateInput.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
      rateInput.setContentDescription("汇率：1 原币折合人民币");
      rateInput.setText(initial.optString("rate", defaultRate));
      info.setText(pending ? "获取汇率…" : source.equals("Frankfurter") ? "自动 · " + quotedOn : "手动汇率");
      info.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
      info.setMinHeight(dp(44));
      info.setContentDescription("汇率设置");
      info.setOnClickListener(v -> rateDialog());
      info.setFocusable(true);
      visibility();
      rateInput.addTextChangedListener(
          watcher(
              () -> {
                if (applying) return;
                automatic = pending = false;
                source = "manual";
                quotedOn = "";
                info.setText("手动汇率");
                changed.run();
              }));
    }

    void chooseCurrency() {
      String[] labels = {
        "人民币 CNY",
        "美元 USD",
        "港元 HKD",
        "欧元 EUR",
        "英镑 GBP",
        "日元 JPY",
        "新加坡元 SGD",
        "澳元 AUD",
        "加元 CAD",
        "瑞士法郎 CHF",
        "USDT",
        "USDC"
      };
      ListPopupWindow picker = new ListPopupWindow(activity);
      picker.setAnchorView(currency);
      picker.setDropDownGravity(Gravity.END);
      picker.setWidth(dp(182));
      picker.setModal(true);
      picker.setAdapter(new ArrayAdapter<>(activity, android.R.layout.simple_list_item_1, labels));
      picker.setOnItemClickListener((parent, view, index, id) -> {
        picker.dismiss();
        String selected = Money.CURRENCIES[index];
        if (selected.equals(code)) return;
        code = selected;
        source = "manual";
        quotedOn = "";
        automatic = pending = !code.equals("CNY");
        setRate(code.equals("CNY") ? "1" : "");
        visibility();
        info.setText(pending ? "获取汇率…" : "");
        requestRates();
        changed.run();
      });
      picker.show();
      picker.setSelection(java.util.Arrays.asList(Money.CURRENCIES).indexOf(code));
    }

    void rateDialog() {
      LinearLayout form = column();
      form.setPadding(dp(22), dp(12), dp(22), dp(16));
      form.addView(text("1 " + code + " 折合人民币", 13, MUTED));
      space(form, 12);
      detach(rateInput);
      form.addView(rateInput);
      form.addView(
          button(
              "使用自动汇率",
              () -> {
                automatic = pending = true;
                info.setText("获取汇率…");
                quotes = null;
                requestRates();
                changed.run();
              },
              false));
      AlertDialog settings =
          new AlertDialog.Builder(activity)
              .setTitle("汇率 · " + code)
              .setView(form)
              .setPositiveButton("完成", null)
              .create();
      app.thoughts.mobile.core.PrivacySettings.applySecureFlag(activity, settings.getWindow());
      settings.setOnDismissListener(ignored -> detach(rateInput));
      settings.show();
    }

    void visibility() {
      currency.setText(code + " ▾");
      info.setVisibility(code.equals("CNY") ? View.GONE : View.VISIBLE);
    }

    void setRate(String value) {
      applying = true;
      rateInput.setText(value);
      applying = false;
    }

    void apply(JSONObject response) {
      if (!pending || !automatic) return;
      try {
        JSONObject quote = response.getJSONObject("rates").getJSONObject(code);
        String value = Money.rate(code, quote.getString("rate"));
        String day = LocalDate.parse(quote.getString("date")).toString();
        if (day.compareTo(date.getText().toString()) > 0) throw new IllegalArgumentException();
        setRate(value);
        quotedOn = day;
        source = "Frankfurter";
        pending = false;
        info.setText((response.optBoolean("stale") ? "缓存 · " : "自动 · ") + day);
      } catch (Exception failure) {
        failed();
      }
    }

    void failed() {
      pending = false;
      info.setText(rateInput.getText().toString().isEmpty() ? "获取失败，请重试或填写" : "获取失败 · 沿用原汇率");
      if (quotedOn.compareTo(date.getText().toString()) > 0) {
        source = "manual";
        quotedOn = "";
      }
    }

    void metadata(JSONObject value) throws Exception {
      value
          .put("rate_source", source)
          .put("rate_date", source.equals("Frankfurter") ? quotedOn : JSONObject.NULL);
    }

    String rate() {
      return Money.rate(code, rateInput.getText().toString().trim());
    }

    long convert(long value) {
      return Money.convert(value, code, rate());
    }

    void resetCny() {
      code = "CNY";
      automatic = pending = false;
      source = "manual";
      quotedOn = "";
      setRate("1");
      visibility();
    }
  }

  private final class Part {
    final String id;
    String name, value;
    EditText nameInput, amountInput;
    FxFields fx;
    boolean newName;

    Part(String id, String name, String value) {
      this.id = id;
      this.name = name;
      this.value = value;
    }

    void capture() {
      if (nameInput != null) name = nameInput.getText().toString();
      if (amountInput != null) value = amountInput.getText().toString();
    }
  }

  private final class SourceFields {
    final JSONObject original;
    final LinearLayout view = column(),
        moneyFields = new LinearLayout(activity),
        assetArea = column(),
        debtArea = column();
    final CheckBox checked = new CheckBox(activity);
    final boolean editable, initialZero;
    boolean activated, managing, debtOpen;
    final TextView accountTotal = text("", 13, INK);
    final TextView checkpoint = text("", 10, MUTED);
    final LinearLayout actions = new LinearLayout(activity);
    Button confirm, manageItems;
    TextView debtLabel;
    final EditText debt;
    final List<Part> parts = new ArrayList<>();
    EditText total;
    TextView subtotal;
    final TextView conversion = text("", 12, MUTED);
    String totalValue;
    final FxFields fx;
    boolean rebuilding;

    SourceFields(JSONObject row) throws Exception {
      original = row;
      editable = selectedSource == null || selectedSource.equals(row.optString("sourceId"));
      initialZero = !FinanceModel.hasBalance(row);
      activated = !initialZero || selectedSource != null;
      totalValue = Money.decimal(row.optLong("native_assets", row.optLong("assets")));
      fx = new FxFields(row, "CNY", "1", this::changed);
      view.setPadding(dp(14), dp(12), dp(14), dp(12));
      view.setBackground(flatBackground(SURFACE, 14));
      LinearLayout heading = new LinearLayout(activity);
      heading.setGravity(Gravity.CENTER_VERTICAL);
      ImageView icon = sourceIcons.icon(row);
      LinearLayout.LayoutParams iconSize = new LinearLayout.LayoutParams(dp(28), dp(28));
      iconSize.setMargins(0, 0, dp(10), 0);
      heading.addView(icon, iconSize);
      accountTotal.setMaxLines(1);
      if (selectedSource == null) {
        TextView title = text(row.optString("name"), 15, INK);
        title.setTypeface(Typeface.create("sans-serif-medium", 0));
        title.setSingleLine(true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        heading.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        accountTotal.setContentDescription("账户净值（人民币）");
        accountTotal.setMaxWidth(dp(160));
        accountTotal.setAutoSizeTextTypeUniformWithConfiguration(
            10, 13, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
        heading.addView(accountTotal);
      } else {
        accountTotal.setTypeface(Typeface.create("sans-serif-medium", 0));
        accountTotal.setAutoSizeTextTypeUniformWithConfiguration(
            12, 18, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
        heading.addView(accountTotal, new LinearLayout.LayoutParams(0, -2, 1));
      }
      heading.addView(iconButton("more", "账户操作" + row.optString("name"), this::openActions));
      view.addView(heading);
      space(view, 12);
      JSONArray items = row.optJSONArray("items");
      if (items != null)
        for (int i = 0; i < items.length(); i++) {
          JSONObject part = items.getJSONObject(i);
          parts.add(
              new Part(
                  part.getString("id"),
                  part.getString("name"),
                  Money.decimal(part.optLong("native_assets", part.getLong("assets")))));
          parts.get(parts.size() - 1).fx =
              new FxFields(
                  part,
                  row.optString("currency", "CNY"),
                  row.optString("rate", "1"),
                  this::changed);
        }
      debt =
          amountInput(
              row.optString("name") + "负债（元）",
              Money.decimal(row.optLong("native_liabilities", row.optLong("liabilities"))),
              this::changed);
      debtOpen = row.optLong("native_liabilities", row.optLong("liabilities")) > 0;
      moneyFields.setOrientation(LinearLayout.VERTICAL);
      moneyFields.addView(assetArea, new LinearLayout.LayoutParams(-1, -2));
      moneyFields.addView(debtArea, new LinearLayout.LayoutParams(-1, -2));
      view.addView(moneyFields);
      view.addView(conversion);
      checked.setChecked(
          selectedSource != null && editable
              || date.getText().toString().equals(row.optString("checkedOn")));
      checked.setOnCheckedChangeListener(
          (button, value) -> {
            if (confirm != null) confirm.setText(value ? "已确认" : "余额未变");
            checkpoint.setText(value ? "已确认" : "沿用上次");
            update();
          });
      if (selectedSource == null) {
        checkpoint.setText(checked.isChecked() ? "已确认" : initialZero ? "待填写" : "沿用上次");
        checkpoint.setGravity(Gravity.END);
        view.addView(checkpoint);
        confirm = button(checked.isChecked() ? "已确认" : "余额未变", () -> checked.setChecked(true), false);
        confirm.setTextSize(11);
        actions.addView(confirm, new LinearLayout.LayoutParams(0, -2, 1));
      } else actions.setGravity(Gravity.END);
      manageItems =
          button(
              "管理资产项",
              () -> {
                capture();
                managing = !managing;
                manageItems.setText(managing ? "完成管理" : "管理资产项");
                actions.setVisibility(managing ? View.VISIBLE : View.GONE);
                renderAssets();
              },
              false);
      manageItems.setTextSize(11);
      actions.addView(manageItems);
      actions.setVisibility(View.GONE);
      view.addView(actions);
      if (!activated || !editable) {
        fx.automatic = fx.pending = false;
        for (Part part : parts) part.fx.automatic = part.fx.pending = false;
      }
      renderAssets();
    }

    void openActions() {
      AlertDialog menu =
          new AlertDialog.Builder(activity)
              .setTitle(original.optString("name"))
              .setItems(
                  selectedSource == null
                      ? new String[] {"添加资产项", "管理资产项", "添加负债", "余额未变"}
                      : new String[] {"添加资产项", "管理资产项"},
                  (dialog, which) -> {
                    if (which == 0) add();
                    else if (which == 1) manageItems.performClick();
                    else if (which == 2) openDebt();
                    else checked.setChecked(true);
                  })
              .create();
      app.thoughts.mobile.core.PrivacySettings.applySecureFlag(activity, menu.getWindow());
      menu.show();
    }

    void descriptions() {
      String unit = fx.code.equals("CNY") ? "元" : fx.code;
      if (debtLabel != null) debtLabel.setText("负债 · " + fx.code);
      if (total != null)
        total.setContentDescription(original.optString("name") + "资产（" + unit + "）");
      if (debt != null) debt.setContentDescription(original.optString("name") + "负债（" + unit + "）");
      for (Part part : parts)
        if (part.amountInput != null && part.fx != null)
          part.amountInput.setContentDescription(
              "细分金额（" + (part.fx.code.equals("CNY") ? "元" : part.fx.code) + "）");
    }

    void changed() {
      if (rebuilding) return;
      activated = true;
      descriptions();
      checked.setChecked(true);
      updateSubtotal();
      update();
    }

    void capture() {
      if (parts.isEmpty()) {
        if (total != null) totalValue = total.getText().toString();
      } else for (Part part : parts) part.capture();
    }

    void activate() {
      if (activated || !editable) return;
      activated = true;
      if (editing == null) {
        if (!fx.code.equals("CNY")) fx.automatic = fx.pending = true;
        for (Part part : parts)
          if (!part.fx.code.equals("CNY")) part.fx.automatic = part.fx.pending = true;
      }
    }

    void amountRow(LinearLayout parent, EditText value, FxFields exchange) {
      LinearLayout line = new LinearLayout(activity);
      line.setGravity(Gravity.CENTER_VERTICAL);
      line.setBackground(flatBackground(PAPER, 10));
      detach(value);
      line.addView(value, new LinearLayout.LayoutParams(0, -2, 1));
      detach(exchange.currency);
      line.addView(exchange.currency, new LinearLayout.LayoutParams(dp(82), dp(48)));
      parent.addView(line);
      detach(exchange.info);
      exchange.info.setPadding(0, 0, dp(8), 0);
      parent.addView(exchange.info);
    }

    void openDebt() {
      debtOpen = true;
      activate();
      renderDebt();
      configureInputs();
      requestRates();
      debt.requestFocus();
      if (selectedSource != null)
        ((android.view.inputmethod.InputMethodManager)
            activity.getSystemService(android.content.Context.INPUT_METHOD_SERVICE))
            .showSoftInput(debt, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
    }

    void renderDebt() {
      debtArea.removeAllViews();
      if (!debtOpen) {
        debtLabel = null;
        if (selectedSource != null) {
          Button add = button("＋ 添加负债", this::openDebt, false);
          add.setTextColor(BLUE);
          debtArea.addView(add, new LinearLayout.LayoutParams(-2, dp(44)));
        }
        return;
      }
      LinearLayout labelLine = new LinearLayout(activity);
      labelLine.setGravity(Gravity.CENTER_VERTICAL);
      debtLabel = text("负债 · " + fx.code, 12, MUTED);
      labelLine.addView(debtLabel, new LinearLayout.LayoutParams(0, -2, 1));
      if (selectedSource != null) {
        Button remove = button("移除负债", () -> {
          debtOpen = false;
          if (!parts.isEmpty()) fx.resetCny();
          debt.setText("0.00");
          renderDebt();
          configureInputs();
        }, false);
        remove.setTextSize(11);
        labelLine.addView(remove);
      }
      space(debtArea, 8);
      debtArea.addView(labelLine);
      space(debtArea, 7);
      if (!parts.isEmpty()) amountRow(debtArea, debt, fx);
      else {
        detach(debt);
        debtArea.addView(debt, new LinearLayout.LayoutParams(-1, -2));
      }
    }

    void renderAssets() {
      rebuilding = true;
      assetArea.removeAllViews();
      total = null;
      subtotal = null;
      if (parts.isEmpty()) {
        assetArea.addView(text("资产余额", 12, MUTED));
        space(assetArea, 7);
        total = amountInput(original.optString("name") + "资产（元）", totalValue, this::changed);
        amountRow(assetArea, total, fx);
      } else {
        for (Part part : parts) {
          LinearLayout nameLine = new LinearLayout(activity);
          nameLine.setGravity(Gravity.CENTER_VERTICAL);
          part.nameInput = input("资产项名称", false);
          part.nameInput.setSingleLine(true);
          part.nameInput.setTextSize(14);
          part.nameInput.setFilters(new InputFilter[] {new InputFilter.LengthFilter(40)});
          part.nameInput.setText(part.name);
          part.nameInput.setContentDescription("细分名称");
          part.nameInput.addTextChangedListener(watcher(this::changed));
          if (managing || part.newName)
            nameLine.addView(part.nameInput, new LinearLayout.LayoutParams(0, -2, 1));
          else nameLine.addView(text(part.name, 13, INK), new LinearLayout.LayoutParams(0, -2, 1));
          if (managing) {
            Button remove =
                button(
                    "移除",
                    () -> {
                      capture();
                      parts.remove(part);
                      if (parts.isEmpty()) totalValue = "0.00";
                      renderAssets();
                      changed();
                    },
                    false);
            remove.setContentDescription("删除细分项" + part.name);
            remove.setTextSize(11);
            nameLine.addView(remove);
          }
          assetArea.addView(nameLine);
          space(assetArea, 7);
          part.amountInput = amountInput("细分金额（元）", part.value, this::changed);
          amountRow(assetArea, part.amountInput, part.fx);
          space(assetArea, 12);
        }
        if (managing) {
          Button merge =
              button(
                  "合并为人民币总额",
                  () -> {
                    try {
                      capture();
                      long convertedDebt = fx.convert(Money.parse(debt.getText().toString(), true));
                      totalValue = Money.decimal(sum());
                      fx.resetCny();
                      debt.setText(Money.decimal(convertedDebt));
                      parts.clear();
                      renderAssets();
                      changed();
                    } catch (Exception failure) {
                      error.setText(failure.getMessage());
                    }
                  },
                  false);
          assetArea.addView(merge);
        }
        if (selectedSource == null) {
          subtotal = text("", 12, MUTED);
          assetArea.addView(subtotal);
        }
      }
      Button add = button("＋ 添加资产项", this::add, false);
      add.setTextColor(BLUE);
      add.setTextSize(11);
      if (managing) assetArea.addView(add);
      renderDebt();
      rebuilding = false;
      descriptions();
      updateSubtotal();
      configureInputs();
    }

    void add() {
      if (parts.size() >= 20) {
        status("每个来源最多 20 个细分项");
        return;
      }
      capture();
      boolean wasTotal = parts.isEmpty();
      parts.add(new Part(UUID.randomUUID().toString(), "", parts.isEmpty() ? totalValue : "0.00"));
      parts.get(parts.size() - 1).fx =
          new FxFields(new JSONObject(), fx.code, fx.rateInput.getText().toString(), this::changed);
      if (!fx.code.equals("CNY"))
        parts.get(parts.size() - 1).fx.automatic = parts.get(parts.size() - 1).fx.pending = true;
      parts.get(parts.size() - 1).newName = true;
      if (wasTotal && Money.parse(debt.getText().toString(), true) == 0) fx.resetCny();
      activated = true;
      renderAssets();
      requestRates();
      changed();
      Part added = parts.get(parts.size() - 1);
      added.nameInput.requestFocus();
    }

    long sum() {
      long result = 0;
      for (Part part : parts) {
        part.capture();
        result = Math.addExact(result, part.fx.convert(Money.parse(part.value, true)));
      }
      if (result > 1_000_000_000_000L) throw new IllegalArgumentException("金额超出范围");
      return result;
    }

    void updateSubtotal() {
      conversion.setVisibility(View.GONE);
      try {
        long value =
            parts.isEmpty()
                ? fx.convert(
                    Money.parse(total == null ? totalValue : total.getText().toString(), true))
                : sum();
        accountTotal.setText(
            "净值 " + Money.format(value - fx.convert(Money.parse(debt.getText().toString(), true))));
        if (subtotal != null) subtotal.setText("折合 " + Money.format(value));
        if (parts.isEmpty() && total != null && debt != null)
          conversion.setText(
              "折合资产 "
                  + Money.format(fx.convert(Money.parse(total.getText().toString(), true)))
                  + " · 负债 "
                  + Money.format(fx.convert(Money.parse(debt.getText().toString(), true))));
      } catch (Exception ignored) {
        accountTotal.setText("—");
        if (subtotal != null) subtotal.setText("资产合计  —");
        conversion.setText("折合人民币  —");
      }
    }

    JSONObject read(String day, boolean validateNames) throws Exception {
      if (!editable || initialZero && !activated) {
        JSONObject carried = FinanceModel.copy(original);
        String checkedOn = carried.optString("checkedOn", "");
        if (carried.isNull("checkedOn") || checkedOn.compareTo(day) > 0)
          carried.put("checkedOn", JSONObject.NULL);
        return carried;
      }
      capture();
      JSONObject result = FinanceModel.copy(original);
      long nativeDebt = Money.parse(debt.getText().toString(), true);
      result
          .put("currency", fx.code)
          .put("rate", fx.rate())
          .put("native_liabilities", nativeDebt)
          .put("liabilities", fx.convert(nativeDebt));
      fx.metadata(result);
      String oldDay = original.optString("checkedOn", "");
      result.put(
          "checkedOn",
          checked.isChecked()
              ? day
              : oldDay.isEmpty() || oldDay.compareTo(day) > 0 ? JSONObject.NULL : oldDay);
      if (parts.isEmpty()) {
        long nativeAssets = Money.parse(totalValue, true);
        result
            .put("native_assets", nativeAssets)
            .put("assets", fx.convert(nativeAssets))
            .remove("items");
      } else {
        JSONArray items = new JSONArray();
        Set<String> names = new HashSet<>();
        for (Part part : parts) {
          part.capture();
          String name = part.name.trim();
          if (validateNames && name.isEmpty()) throw new IllegalArgumentException("请填写细分名称");
          if (validateNames && !names.add(name)) throw new IllegalArgumentException("同一来源的细分项不能重名");
          JSONObject item =
              new JSONObject()
                  .put("id", part.id)
                  .put("name", name)
                  .put("native_assets", Money.parse(part.value, true))
                  .put("assets", part.fx.convert(Money.parse(part.value, true)))
                  .put("currency", part.fx.code)
                  .put("rate", part.fx.rate())
                  .put("cny_assets", part.fx.convert(Money.parse(part.value, true)));
          part.fx.metadata(item);
          items.put(item);
        }
        result.put("items", items).put("assets", sum()).put("native_assets", JSONObject.NULL);
      }
      return result;
    }
  }
}
