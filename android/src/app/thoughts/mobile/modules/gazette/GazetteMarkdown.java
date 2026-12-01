package app.thoughts.mobile.modules.gazette;

import android.graphics.Typeface;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.method.LinkMovementMethod;
import android.text.style.StyleSpan;
import android.text.style.TypefaceSpan;
import android.text.style.URLSpan;
import android.widget.LinearLayout;
import android.widget.TextView;
import app.thoughts.mobile.core.Ui;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Native formatting for the headings, paragraphs, lists and fenced code used in Gazette issues. */
final class GazetteMarkdown {
  private static final Pattern HEADING = Pattern.compile("^#{1,6}\\s+(.+)$");
  private static final Pattern BULLET = Pattern.compile("^[-*+]\\s+(.+)$");
  private static final Pattern INLINE = Pattern.compile(
      "\\*\\*([^*]+)\\*\\*|`([^`]+)`|\\[([^\\]\\n]+)\\]\\((https?://[^\\s)]+)\\)");
  private static final String FENCE = "```";
  private final Ui ui;

  GazetteMarkdown(Ui ui) {
    this.ui = ui;
  }

  void render(LinearLayout surface, String markdown) {
    StringBuilder block = new StringBuilder();
    boolean code = false;
    for (String line : markdown.split("\\r\\n|\\n|\\r", -1)) {
      String trimmed = line.trim();
      Matcher heading = HEADING.matcher(trimmed);
      Matcher bullet = BULLET.matcher(trimmed);
      if (trimmed.startsWith(FENCE)) {
        flush(surface, block, code);
        code = !code;
      } else if (code) {
        block.append(line).append('\n');
      } else if (heading.matches()) {
        flush(surface, block, false);
        TextView title = styled(heading.group(1), 19);
        if (android.os.Build.VERSION.SDK_INT >= 28) title.setAccessibilityHeading(true);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        surface.addView(title);
        ui.space(surface, 7);
      } else if (trimmed.isEmpty() || trimmed.equals("---")) {
        flush(surface, block, false);
        if (trimmed.equals("---")) ui.divider(surface);
      } else {
        if (block.length() > 0) block.append('\n');
        block.append(bullet.matches() ? "•  " + bullet.group(1) : line);
      }
    }
    flush(surface, block, code);
  }

  private void flush(LinearLayout surface, StringBuilder block, boolean code) {
    if (block.length() == 0) return;
    TextView paragraph = code ? ui.text(block.substring(0, block.length() - 1), 14, Ui.INK)
        : styled(block.toString(), 16);
    if (code) {
      paragraph.setTypeface(Typeface.MONOSPACE);
      paragraph.setBackground(ui.background(Ui.PAPER, 10));
      paragraph.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10));
    }
    paragraph.setLineSpacing(ui.dp(5), 1.1f);
    if (paragraph.getMovementMethod() == null) paragraph.setTextIsSelectable(true);
    surface.addView(paragraph);
    ui.space(surface, 13);
    block.setLength(0);
  }

  private TextView styled(String value, int size) {
    TextView view = ui.text("", size, Ui.INK);
    view.setLinkTextColor(Ui.BLUE);
    SpannableStringBuilder formatted = new SpannableStringBuilder();
    Matcher matcher = INLINE.matcher(value);
    int previous = 0;
    boolean links = false;
    while (matcher.find()) {
      formatted.append(value, previous, matcher.start());
      if (matcher.group(1) != null) {
        append(formatted, matcher.group(1), new StyleSpan(Typeface.BOLD));
      } else if (matcher.group(2) != null) {
        append(formatted, matcher.group(2), new TypefaceSpan("monospace"));
      } else {
        append(formatted, matcher.group(3), new URLSpan(matcher.group(4)));
        links = true;
      }
      previous = matcher.end();
    }
    formatted.append(value, previous, value.length());
    view.setText(formatted);
    if (links) view.setMovementMethod(LinkMovementMethod.getInstance());
    return view;
  }

  private static void append(SpannableStringBuilder text, String value, Object span) {
    int start = text.length();
    text.append(value);
    text.setSpan(span, start, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
  }
}
