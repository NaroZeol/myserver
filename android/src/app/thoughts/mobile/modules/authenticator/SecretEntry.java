package app.thoughts.mobile.modules.authenticator;

import java.util.*;
import org.json.JSONArray;
import org.json.JSONObject;

/** General-purpose static recovery credential (recovery codes, seed phrases, cards, keys). */
public final class SecretEntry {
  public static final int MAX_ENTRIES = 200,
      MAX_FIELDS = 32,
      MAX_ITEMS = 64,
      MAX_TEXT = 16384;
  private static final Set<String> VALID_ICONS =
      new HashSet<>(Arrays.asList("codes", "words", "card", "login", "key", "secret"));

  public static final class CheckItem {
    private final char[] value;
    public boolean used;

    public CheckItem(char[] value, boolean used) {
      if (value == null || value.length == 0 || value.length > 512)
        throw new IllegalArgumentException("清单项不能为空且不超过 512 个字符");
      this.value = value.clone();
      this.used = used;
    }

    public String text() {
      return new String(value);
    }

    public CheckItem copy() {
      return new CheckItem(value, used);
    }

    public boolean sameValue(CheckItem other) {
      return other != null && used == other.used && Arrays.equals(value, other.value);
    }

    public JSONObject json() throws Exception {
      return new JSONObject().put("value", text()).put("used", used);
    }

    public static CheckItem fromJson(JSONObject obj) throws Exception {
      String raw = obj.getString("value").trim();
      char[] chars = raw.toCharArray();
      try {
        return new CheckItem(chars, obj.optBoolean("used", false));
      } finally {
        Arrays.fill(chars, '\0');
      }
    }

    public void destroy() {
      Arrays.fill(value, '\0');
    }
  }

  public static final class KvRow {
    public final String key;
    private final char[] value;
    public boolean mask;

    public KvRow(String key, char[] value, boolean mask) {
      if (key == null || key.trim().isEmpty() || key.length() > 100 || hasBadControl(key, false))
        throw new IllegalArgumentException("字段名称无效");
      if (value == null || value.length == 0 || value.length > 1024)
        throw new IllegalArgumentException("字段值不能为空且不超过 1024 个字符");
      this.key = key.trim();
      this.value = value.clone();
      this.mask = mask;
    }

    public String text() {
      return new String(value);
    }

    public KvRow copy() {
      return new KvRow(key, value, mask);
    }

    public boolean sameValue(KvRow other) {
      return other != null
          && mask == other.mask
          && key.equals(other.key)
          && Arrays.equals(value, other.value);
    }

    public JSONObject json() throws Exception {
      return new JSONObject().put("k", key).put("v", text()).put("mask", mask);
    }

    public static KvRow fromJson(JSONObject obj) throws Exception {
      char[] chars = obj.getString("v").trim().toCharArray();
      try {
        return new KvRow(obj.getString("k"), chars, obj.optBoolean("mask", true));
      } finally {
        Arrays.fill(chars, '\0');
      }
    }

    public void destroy() {
      Arrays.fill(value, '\0');
    }
  }

  public static final class Field {
    public final String id, label, kind;
    private final char[] text;
    public final List<CheckItem> items;
    private final List<char[]> words;
    public final List<KvRow> rows;

    private Field(
        String id,
        String label,
        String kind,
        char[] text,
        List<CheckItem> items,
        List<char[]> words,
        List<KvRow> rows) {
      if (id == null || !id.matches("[a-f0-9-]{36}"))
        throw new IllegalArgumentException("字段标识无效");
      if (label == null
          || label.trim().isEmpty()
          || label.length() > 100
          || hasBadControl(label, false))
        throw new IllegalArgumentException("请填写有效的字段名称");
      this.id = id;
      this.label = label.trim();
      this.kind = kind;
      if ("secret".equals(kind) || "block".equals(kind)) {
        if (text == null || text.length == 0 || text.length > MAX_TEXT)
          throw new IllegalArgumentException("密文字段不能为空且不超过 16 KB");
        this.text = text.clone();
        this.items = Collections.emptyList();
        this.words = Collections.emptyList();
        this.rows = Collections.emptyList();
      } else if ("checklist".equals(kind)) {
        if (items == null || items.isEmpty() || items.size() > MAX_ITEMS)
          throw new IllegalArgumentException("清单至少包含 1 项，最多 64 项");
        this.text = null;
        this.items = new ArrayList<>(items.size());
        for (CheckItem item : items) this.items.add(item.copy());
        this.words = Collections.emptyList();
        this.rows = Collections.emptyList();
      } else if ("words".equals(kind)) {
        if (words == null || words.isEmpty() || words.size() > MAX_ITEMS)
          throw new IllegalArgumentException("词组至少包含 1 个词，最多 64 个词");
        this.text = null;
        this.items = Collections.emptyList();
        this.words = new ArrayList<>(words.size());
        for (char[] w : words) {
          if (w == null || w.length == 0 || w.length > 128)
            throw new IllegalArgumentException("词组项长度无效");
          this.words.add(w.clone());
        }
        this.rows = Collections.emptyList();
      } else if ("kv".equals(kind)) {
        if (rows == null || rows.isEmpty() || rows.size() > MAX_FIELDS)
          throw new IllegalArgumentException("至少包含 1 项字段");
        this.text = null;
        this.items = Collections.emptyList();
        this.words = Collections.emptyList();
        this.rows = new ArrayList<>(rows.size());
        for (KvRow r : rows) this.rows.add(r.copy());
      } else {
        throw new IllegalArgumentException("不支持的字段类型");
      }
    }

    public static Field secret(String label, char[] value) {
      return new Field(UUID.randomUUID().toString(), label, "secret", value, null, null, null);
    }

    public static Field block(String label, char[] value) {
      return new Field(UUID.randomUUID().toString(), label, "block", value, null, null, null);
    }

    public static Field checklist(String label, List<CheckItem> items) {
      return new Field(UUID.randomUUID().toString(), label, "checklist", null, items, null, null);
    }

    public static Field words(String label, List<char[]> words) {
      return new Field(UUID.randomUUID().toString(), label, "words", null, null, words, null);
    }

    public static Field kv(String label, List<KvRow> rows) {
      return new Field(UUID.randomUUID().toString(), label, "kv", null, null, null, rows);
    }

    public String secretText() {
      return text == null ? "" : new String(text);
    }

    public int lineCount() {
      if (text == null || text.length == 0) return 0;
      int lines = 1;
      for (char c : text) if (c == '\n') lines++;
      return lines;
    }

    public int wordCount() {
      return words.size();
    }

    public String word(int index) {
      return new String(words.get(index));
    }

    public String wordsText() {
      StringBuilder sb = new StringBuilder();
      for (int i = 0; i < words.size(); i++) {
        if (i > 0) sb.append(' ');
        sb.append(words.get(i));
      }
      return sb.toString();
    }

    public String copyValue() {
      if ("secret".equals(kind) || "block".equals(kind)) return secretText();
      if ("words".equals(kind)) return wordsText();
      if ("kv".equals(kind)) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < rows.size(); i++) {
          if (i > 0) sb.append('\n');
          sb.append(rows.get(i).key).append(": ").append(rows.get(i).text());
        }
        return sb.toString();
      }
      StringBuilder sb = new StringBuilder();
      for (CheckItem item : items) {
        if (item.used) continue;
        if (sb.length() > 0) sb.append('\n');
        sb.append(item.text());
      }
      if (sb.length() == 0) {
        for (int i = 0; i < items.size(); i++) {
          if (i > 0) sb.append('\n');
          sb.append(items.get(i).text());
        }
      }
      return sb.toString();
    }

    public Field copy() {
      return new Field(id, label, kind, text, items, words, rows);
    }

    public boolean sameContent(Field other) {
      if (other == null || !label.equals(other.label) || !kind.equals(other.kind)) return false;
      if ("secret".equals(kind) || "block".equals(kind)) return Arrays.equals(text, other.text);
      if ("checklist".equals(kind)) {
        if (items.size() != other.items.size()) return false;
        for (int i = 0; i < items.size(); i++)
          if (!items.get(i).sameValue(other.items.get(i))) return false;
        return true;
      }
      if ("kv".equals(kind)) {
        if (rows.size() != other.rows.size()) return false;
        for (int i = 0; i < rows.size(); i++)
          if (!rows.get(i).sameValue(other.rows.get(i))) return false;
        return true;
      }
      if (words.size() != other.words.size()) return false;
      for (int i = 0; i < words.size(); i++)
        if (!Arrays.equals(words.get(i), other.words.get(i))) return false;
      return true;
    }

    public JSONObject json() throws Exception {
      JSONObject obj = new JSONObject().put("id", id).put("label", label).put("kind", kind);
      if ("secret".equals(kind) || "block".equals(kind)) obj.put("value", secretText());
      else if ("checklist".equals(kind)) {
        JSONArray array = new JSONArray();
        for (CheckItem item : items) array.put(item.json());
        obj.put("items", array);
      } else if ("kv".equals(kind)) {
        JSONArray array = new JSONArray();
        for (KvRow r : rows) array.put(r.json());
        obj.put("rows", array);
      } else {
        JSONArray array = new JSONArray();
        for (char[] w : words) array.put(new String(w));
        obj.put("words", array);
      }
      return obj;
    }

    public static Field fromJson(JSONObject obj) throws Exception {
      String id = obj.getString("id");
      String label = obj.getString("label");
      String kind = obj.getString("kind");
      if ("secret".equals(kind) || "block".equals(kind)) {
        char[] raw = obj.getString("value").toCharArray();
        try {
          return new Field(id, label, kind, raw, null, null, null);
        } finally {
          Arrays.fill(raw, '\0');
        }
      }
      if ("checklist".equals(kind)) {
        JSONArray arr = obj.getJSONArray("items");
        List<CheckItem> parsed = new ArrayList<>(arr.length());
        try {
          for (int i = 0; i < arr.length(); i++)
            parsed.add(CheckItem.fromJson(arr.getJSONObject(i)));
          return new Field(id, label, kind, null, parsed, null, null);
        } finally {
          for (CheckItem item : parsed) item.destroy();
        }
      }
      if ("kv".equals(kind)) {
        JSONArray arr = obj.getJSONArray("rows");
        List<KvRow> parsed = new ArrayList<>(arr.length());
        try {
          for (int i = 0; i < arr.length(); i++) parsed.add(KvRow.fromJson(arr.getJSONObject(i)));
          return new Field(id, label, kind, null, null, null, parsed);
        } finally {
          for (KvRow r : parsed) r.destroy();
        }
      }
      if ("words".equals(kind)) {
        JSONArray arr = obj.getJSONArray("words");
        List<char[]> parsed = new ArrayList<>(arr.length());
        try {
          for (int i = 0; i < arr.length(); i++) parsed.add(arr.getString(i).trim().toCharArray());
          return new Field(id, label, kind, null, null, parsed, null);
        } finally {
          for (char[] w : parsed) Arrays.fill(w, '\0');
        }
      }
      throw new IllegalArgumentException("不支持的字段类型");
    }

    public void destroy() {
      if (text != null) Arrays.fill(text, '\0');
      for (CheckItem item : items) item.destroy();
      for (char[] w : words) Arrays.fill(w, '\0');
      for (KvRow r : rows) r.destroy();
      if (items instanceof ArrayList) items.clear();
      if (words instanceof ArrayList) words.clear();
      if (rows instanceof ArrayList) rows.clear();
    }
  }

  public final String id, icon, title, note;
  public final long updatedAt;
  public final List<Field> fields;

  public SecretEntry(
      String id, String icon, String title, String note, long updatedAt, List<Field> fields) {
    if (id == null || !id.matches("[a-f0-9-]{36}"))
      throw new IllegalArgumentException("凭据标识无效");
    if (title == null
        || title.trim().isEmpty()
        || title.length() > 200
        || hasBadControl(title, false))
      throw new IllegalArgumentException("请填写有效的凭据名称");
    if (note == null || note.length() > 500 || hasBadControl(note, true))
      throw new IllegalArgumentException("备注过长或包含非法字符");
    if (fields == null || fields.isEmpty() || fields.size() > MAX_FIELDS)
      throw new IllegalArgumentException("至少需要 1 个字段，最多 32 个字段");
    this.id = id;
    this.icon = VALID_ICONS.contains(icon) ? icon : inferIcon(fields.get(0).kind);
    this.title = title.trim();
    this.note = note.trim();
    this.updatedAt = updatedAt;
    this.fields = new ArrayList<>(fields.size());
    Set<String> seen = new HashSet<>();
    for (Field f : fields) {
      if (!seen.add(f.id)) {
        destroy();
        throw new IllegalArgumentException("字段标识重复");
      }
      this.fields.add(f.copy());
    }
  }

  public SecretEntry(String id, String title, String note, long updatedAt, List<Field> fields) {
    this(id, "", title, note, updatedAt, fields);
  }

  private static String inferIcon(String kind) {
    if ("checklist".equals(kind)) return "codes";
    if ("words".equals(kind)) return "words";
    if ("kv".equals(kind)) return "card";
    if ("block".equals(kind)) return "key";
    return "secret";
  }

  public static SecretEntry create(String icon, String title, String note, List<Field> fields) {
    return new SecretEntry(
        UUID.randomUUID().toString(), icon, title, note, System.currentTimeMillis(), fields);
  }

  public static SecretEntry create(String title, String note, List<Field> fields) {
    return create("", title, note, fields);
  }

  public SecretEntry updated(String title, String note, List<Field> fields) {
    return new SecretEntry(id, icon, title, note, System.currentTimeMillis(), fields);
  }

  public SecretEntry copy() {
    return new SecretEntry(id, icon, title, note, updatedAt, fields);
  }

  public boolean matches(String query) {
    if (query == null || query.isEmpty()) return true;
    StringBuilder hay = new StringBuilder(title).append(' ').append(note);
    for (Field f : fields) {
      hay.append(' ').append(f.label);
      for (KvRow r : f.rows) hay.append(' ').append(r.key);
    }
    return hay.toString().toLowerCase(Locale.ROOT).contains(query);
  }

  public String stat() {
    if (fields.isEmpty()) return "";
    Field f = fields.get(0);
    if ("checklist".equals(f.kind)) {
      int remaining = 0;
      for (CheckItem item : f.items) if (!item.used) remaining++;
      return remaining + "/" + f.items.size();
    }
    if ("words".equals(f.kind)) return f.words.size() + " 词";
    if ("kv".equals(f.kind)) {
      KvRow first = f.rows.get(0);
      String v = first.text();
      if (first.mask && v.length() >= 4) return "••" + v.substring(v.length() - 4);
      return f.rows.size() + " 项";
    }
    if ("block".equals(f.kind)) return f.lineCount() + " 行";
    return fields.size() > 1 ? fields.size() + " 项" : "";
  }

  public boolean sameContent(SecretEntry other) {
    if (other == null
        || !title.equals(other.title)
        || !note.equals(other.note)
        || fields.size() != other.fields.size()) return false;
    for (int i = 0; i < fields.size(); i++)
      if (!fields.get(i).sameContent(other.fields.get(i))) return false;
    return true;
  }

  public JSONObject json() throws Exception {
    JSONArray arr = new JSONArray();
    for (Field f : fields) arr.put(f.json());
    return new JSONObject()
        .put("id", id)
        .put("icon", icon)
        .put("title", title)
        .put("note", note)
        .put("updated_at", updatedAt)
        .put("fields", arr);
  }

  public static SecretEntry fromJson(JSONObject obj) throws Exception {
    JSONArray arr = obj.getJSONArray("fields");
    List<Field> parsed = new ArrayList<>(arr.length());
    try {
      for (int i = 0; i < arr.length(); i++) parsed.add(Field.fromJson(arr.getJSONObject(i)));
      return new SecretEntry(
          obj.getString("id"),
          obj.optString("icon", ""),
          obj.getString("title"),
          obj.optString("note", ""),
          obj.optLong("updated_at", 0L),
          parsed);
    } finally {
      for (Field f : parsed) f.destroy();
    }
  }

  public void destroy() {
    for (Field f : fields) f.destroy();
    if (fields instanceof ArrayList) fields.clear();
  }

  private static boolean hasBadControl(String value, boolean allowNewline) {
    for (int i = 0; i < value.length(); i++) {
      char c = value.charAt(i);
      if (allowNewline && (c == '\n' || c == '\r' || c == '\t')) continue;
      if (Character.isISOControl(c)) return true;
    }
    return false;
  }

  public static List<CheckItem> parseChecklist(String raw) {
    List<CheckItem> list = new ArrayList<>();
    for (String line : raw.split("[\\r\\n]+")) {
      String trimmed = line.trim();
      if (trimmed.isEmpty()) continue;
      char[] chars = trimmed.toCharArray();
      try {
        list.add(new CheckItem(chars, false));
      } finally {
        Arrays.fill(chars, '\0');
      }
    }
    return list;
  }

  public static List<char[]> parseWords(String raw) {
    List<char[]> list = new ArrayList<>();
    for (String token : raw.trim().split("\\s+")) {
      if (token.isEmpty()) continue;
      list.add(token.toCharArray());
    }
    return list;
  }
}
