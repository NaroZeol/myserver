package app.thoughts.mobile.modules.gazette;

import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import app.thoughts.mobile.core.Feature;
import app.thoughts.mobile.core.Ui;
import app.thoughts.mobile.core.connection.ConnectionFailure;
import app.thoughts.mobile.core.connection.ServerApi;
import app.thoughts.mobile.core.connection.ServerProfile;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.EnumMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/** The latest issue, archive, and article reader all share the app's existing SSH connection. */
public final class GazetteFeature extends Ui implements Feature {
  private static final String BASE = "/api/gazette/";
  private static final int WASH = Color.rgb(248, 241, 235);
  private static final ExecutorService READS = Executors.newFixedThreadPool(2);
  private static final Pattern PLACEHOLDER = Pattern.compile("\\{(category|title|tldr)\\}");
  private enum Page { LATEST, ARCHIVE, ISSUE, ARTICLE }

  interface Reader {
    JSONObject read(ServerApi server, String path) throws Exception;
  }

  private final Reader reader;
  private final EnumMap<Page, Integer> scrollPositions = new EnumMap<>(Page.class);
  private ServerProfile profile;
  private Page page = Page.LATEST;
  private JSONObject latest, archive, issue, article;
  private boolean latestStale, archiveStale, issueStale, loading;
  private int generation;
  private String date = "", error = "";

  public GazetteFeature(Feature.Host host) {
    this(host, (server, path) -> server.requestWithHeaders(path, "GET", null));
  }

  GazetteFeature(Feature.Host host, Reader reader) {
    super(host);
    this.reader = reader;
  }

  public String id() { return "gazette"; }
  public String label() { return "报刊"; }

  public String title() {
    checkProfile();
    return page == Page.ARCHIVE ? "往期目录" : "技术广度报刊";
  }

  public String headerAction() {
    return available() && page != Page.ARTICLE ? "刷新报刊" : "";
  }

  public String headerIcon() { return "sync"; }
  public void performHeaderAction() { refresh(); }
  public boolean hasBack() { return page != Page.LATEST; }
  public void enter() { refresh(); }

  public void back() {
    switch (page) {
      case ARTICLE:
        article = null;
        switchPage(date.isEmpty() ? Page.LATEST : Page.ISSUE, false);
        break;
      case ISSUE:
        date = "";
        issue = null;
        switchPage(Page.ARCHIVE, archive == null);
        break;
      case ARCHIVE:
        switchPage(Page.LATEST, latest == null);
        break;
      default:
        break;
    }
  }

  private void switchPage(Page next, boolean load) {
    generation++;
    loading = false;
    error = "";
    page = next;
    if (load) refresh();
    else host.redraw();
  }

  private void open(LinearLayout surface, Page next, boolean load) {
    ScrollView scroll = scrollParent(surface);
    if (scroll != null) scrollPositions.put(page, scroll.getScrollY());
    scrollPositions.remove(next);
    switchPage(next, load);
  }

  private static ScrollView scrollParent(LinearLayout surface) {
    android.view.ViewParent parent = surface.getParent();
    while (parent != null && !(parent instanceof ScrollView)) parent = parent.getParent();
    return (ScrollView) parent;
  }

  private void checkProfile() {
    ServerProfile current = host.serverProfile();
    if (profile == current || (profile != null && current != null &&
        profile.sameEndpoint(current) && profile.knownHost.equals(current.knownHost))) return;
    profile = current;
    generation++;
    page = Page.LATEST;
    scrollPositions.clear();
    latest = archive = issue = article = null;
    latestStale = archiveStale = issueStale = loading = false;
    date = error = "";
  }

  private boolean available() {
    return host.serverProfile() != null && host.account().can("system.read");
  }

  public void refresh() {
    checkProfile();
    if (!available() || page == Page.ARTICLE || loading) {
      if (!loading) host.redraw();
      return;
    }
    Page destination = page;
    String path = BASE + (destination == Page.LATEST ? "latest"
        : destination == Page.ARCHIVE ? "index" : "issues/" + date);
    ServerApi target = host.api();
    int token = ++generation;
    loading = true;
    error = "";
    host.redraw();
    READS.execute(() -> {
      try {
        JSONObject response = reader.read(target, path);
        JSONObject value = response.getJSONObject("body");
        JSONObject headers = response.optJSONObject("headers");
        boolean stale = headers != null && "STALE".equals(headers.optString("X-Gazette-Cache"));
        runOnUiThread(() -> {
          checkProfile();
          if (token != generation) return;
          loading = false;
          switch (destination) {
            case LATEST: latest = value; latestStale = stale; break;
            case ARCHIVE: archive = value; archiveStale = stale; break;
            case ISSUE: issue = value; issueStale = stale; break;
            default: break;
          }
          if (id().equals(host.activeFeature())) host.redraw();
        });
      } catch (Exception failure) {
        runOnUiThread(() -> {
          checkProfile();
          if (token != generation) return;
          loading = false;
          error = failure instanceof ConnectionFailure && ((ConnectionFailure) failure).code == 403
              ? "报刊暂不可用，请检查服务端版本和设备权限。"
              : errorMessage(failure);
          if (id().equals(host.activeFeature())) host.redraw();
        });
      }
    });
  }

  public void render(LinearLayout surface) {
    if (!available()) {
      surface.addView(text(host.serverProfile() == null ? "连接服务器后即可阅读报刊。" :
          "请先在服务器页验证设备连接。", 15, MUTED));
      space(surface, 16);
      surface.addView(button("前往服务器", () -> host.navigate("server"), true));
      return;
    }
    if (page == Page.ARTICLE) {
      renderArticle(surface);
      return;
    }

    JSONObject data = page == Page.ARCHIVE ? archive : page == Page.ISSUE ? issue : latest;
    boolean stale = page == Page.ARCHIVE ? archiveStale : page == Page.ISSUE ? issueStale : latestStale;
    if (loading || !error.isEmpty() || stale) {
      statusLine(surface, loading ? "正在读取报刊…" : !error.isEmpty() ? error :
          "报刊来源暂时不可用，正在显示缓存。");
    }
    if (data == null && !error.isEmpty()) {
      surface.addView(button("重试", this::refresh, true));
      space(surface, 12);
    }
    if (page == Page.ARCHIVE && data != null) renderArchive(surface, data.optJSONArray("issues"));
    if (page == Page.LATEST || page == Page.ISSUE) renderIssue(surface, data);
    Integer previous = scrollPositions.get(page);
    ScrollView scroll = scrollParent(surface);
    if (previous != null && scroll != null) scroll.post(() -> scroll.scrollTo(0, previous));
  }

  private void statusLine(LinearLayout surface, String value) {
    TextView state = text(value, 13, MUTED);
    state.setAccessibilityLiveRegion(android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE);
    surface.addView(state);
    space(surface, 14);
  }

  private LinearLayout panel(LinearLayout parent, int fill, Runnable action) {
    LinearLayout row = column();
    row.setPadding(dp(16), dp(15), dp(16), dp(15));
    if (action == null) row.setBackground(background(fill, 14));
    else {
      row.setBackground(new RippleDrawable(ColorStateList.valueOf(0x189b5a43),
          background(fill, 14), null));
      row.setOnClickListener(view -> action.run());
      row.setFocusable(true);
    }
    parent.addView(row, new LinearLayout.LayoutParams(-1, -2));
    return row;
  }

  private TextView heading(String value, int size) {
    TextView view = text(value, size, INK);
    view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    if (android.os.Build.VERSION.SDK_INT >= 28) view.setAccessibilityHeading(true);
    return view;
  }

  private void renderIssue(LinearLayout surface, JSONObject data) {
    if (data != null) {
      LinearLayout masthead = panel(surface, WASH, null);
      masthead.addView(text(page == Page.LATEST ? "最新一期" : "往期报刊", 13, BLUE));
      space(masthead, 7);
      masthead.addView(heading(data.optString("date"), 27));
      space(masthead, 7);
      JSONArray articles = data.optJSONArray("articles");
      int count = articles == null ? 0 : articles.length();
      masthead.addView(text(count + " 篇文章  ·  约 " + data.optInt("estimated_minutes") + " 分钟",
          13, MUTED));
      if ("fallback_raw".equals(data.optString("parse_mode"))) {
        space(masthead, 4);
        masthead.addView(text("本期以邮件原文呈现", 12, MUTED));
      }
      space(surface, 14);
    }
    if (page == Page.LATEST) {
      surface.addView(button("往期目录", () -> open(surface, Page.ARCHIVE, true), false));
      space(surface, 10);
    }

    JSONArray articles = data == null ? null : data.optJSONArray("articles");
    for (int i = 0; articles != null && i < articles.length(); i++) {
      JSONObject entry = articles.optJSONObject(i);
      if (entry == null) continue;
      LinearLayout card = panel(surface, PAPER, () -> {
        article = entry;
        open(surface, Page.ARTICLE, false);
      });
      card.addView(text(entry.optString("category") + "  ›", 12, BLUE));
      space(card, 6);
      card.addView(heading(entry.optString("title"), 18));
      String summary = entry.optString("tldr");
      if (!summary.isEmpty()) {
        space(card, 6);
        card.addView(text(summary, 14, MUTED));
      }
      space(surface, 10);
    }
  }

  private void renderArchive(LinearLayout surface, JSONArray issues) {
    if (issues == null || issues.length() == 0) {
      surface.addView(text("暂无往期报刊。", 15, MUTED));
      return;
    }
    for (int i = 0; i < issues.length(); i++) {
      JSONObject entry = issues.optJSONObject(i);
      if (entry == null) continue;
      String selected = entry.optString("date");
      LinearLayout card = panel(surface, PAPER, () -> {
        date = selected;
        issue = null;
        issueStale = false;
        open(surface, Page.ISSUE, true);
      });
      card.addView(heading(selected + "  ›", 17));
      space(card, 5);
      card.addView(text("约 " + entry.optInt("estimated_minutes") + " 分钟", 12, BLUE));
      JSONArray titles = entry.optJSONArray("titles");
      for (int j = 0; titles != null && j < titles.length(); j++) {
        space(card, 6);
        card.addView(text(titles.optString(j), 14, MUTED));
      }
      space(surface, 10);
    }
  }

  private void renderArticle(LinearLayout surface) {
    surface.addView(text(article.optString("category"), 13, BLUE));
    space(surface, 8);
    surface.addView(heading(article.optString("title"), 27));
    String summary = article.optString("tldr");
    if (!summary.isEmpty()) {
      space(surface, 15);
      panel(surface, WASH, null).addView(text(summary, 15, INK));
    }
    space(surface, 18);
    new GazetteMarkdown(this).render(surface, article.optString("markdown"));
    space(surface, 14);
    divider(surface);
    space(surface, 12);
    surface.addView(button("去 Gemini 深入钻研", this::openGemini, true));
  }

  private void openGemini() {
    StringBuilder template = new StringBuilder();
    try (BufferedReader input = new BufferedReader(new InputStreamReader(
        activity.getAssets().open("gazette/gemini_deep_dive.txt"), StandardCharsets.UTF_8))) {
      String line;
      while ((line = input.readLine()) != null) template.append(line).append('\n');
    } catch (java.io.IOException e) {
      host.status("提示词暂不可用，请重试。");
      return;
    }
    ClipboardManager clipboard = (ClipboardManager) activity.getSystemService(android.content.Context.CLIPBOARD_SERVICE);
    clipboard.setPrimaryClip(ClipData.newPlainText("Gemini 深入钻研",
        prompt(template.toString(), article)));
    Toast.makeText(activity, "提示词已复制，可在 Gemini 中粘贴", Toast.LENGTH_SHORT).show();
    try {
      activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://gemini.google.com/app")));
    } catch (ActivityNotFoundException ignored) {
      host.status("提示词已复制，请在 Gemini 中粘贴。");
    }
  }

  static String prompt(String template, JSONObject article) {
    Matcher matcher = PLACEHOLDER.matcher(template);
    StringBuffer result = new StringBuffer();
    while (matcher.find()) matcher.appendReplacement(result,
        Matcher.quoteReplacement(article.optString(matcher.group(1))));
    return matcher.appendTail(result).toString();
  }
}
