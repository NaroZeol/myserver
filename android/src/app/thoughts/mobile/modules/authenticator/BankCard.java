package app.thoughts.mobile.modules.authenticator;

import java.util.*;
import org.json.JSONArray;
import org.json.JSONObject;

/** Dedicated bank card model for the Wallet tab, stored inside the encrypted Vault. */
public final class BankCard {
  public static final int MAX_CARDS = 100, MAX_EXTRAS = 12;

  public final String id, title, bankId, network, note;
  public final long updatedAt;
  private final char[] pan, expiry, cvv, pin, phone;
  public final List<SecretEntry.KvRow> extras;

  public BankCard(
      String id,
      String title,
      String bankId,
      String network,
      String note,
      long updatedAt,
      char[] pan,
      char[] expiry,
      char[] cvv,
      char[] pin,
      char[] phone,
      List<SecretEntry.KvRow> extras) {
    if (id == null || !id.matches("[a-f0-9-]{36}"))
      throw new IllegalArgumentException("卡片标识无效");
    if (title == null
        || title.trim().isEmpty()
        || title.length() > 120
        || hasBadControl(title, false))
      throw new IllegalArgumentException("请填写有效的卡片名称");
    String cleanBank = bankId == null ? "" : bankId.trim();
    if (cleanBank.length() > 64 || hasBadControl(cleanBank, false))
      throw new IllegalArgumentException("银行标识无效");
    String cleanNet = network == null ? "" : network.trim();
    if (cleanNet.length() > 32 || hasBadControl(cleanNet, false))
      throw new IllegalArgumentException("卡组织标识无效");
    String cleanNote = note == null ? "" : note.trim();
    if (cleanNote.length() > 300 || hasBadControl(cleanNote, true))
      throw new IllegalArgumentException("备注过长或包含非法字符");

    char[] cleanPanChars = trimChars(pan, 32, true);
    if (cleanPanChars.length == 0) {
      Arrays.fill(cleanPanChars, '\0');
      throw new IllegalArgumentException("请填写银行卡号");
    }
    this.id = id;
    this.title = title.trim();
    this.bankId = cleanBank;
    this.network = cleanNet;
    this.note = cleanNote;
    this.updatedAt = updatedAt;
    this.pan = cleanPanChars;
    this.expiry = trimChars(expiry, 16, false);
    this.cvv = trimChars(cvv, 16, false);
    this.pin = trimChars(pin, 32, false);
    this.phone = trimChars(phone, 32, false);

    if (extras != null && extras.size() > MAX_EXTRAS) {
      destroy();
      throw new IllegalArgumentException("补充字段最多 12 项");
    }
    this.extras = new ArrayList<>(extras == null ? 0 : extras.size());
    if (extras != null) {
      for (SecretEntry.KvRow row : extras) this.extras.add(row.copy());
    }
  }

  public static BankCard create(
      String title,
      String bankId,
      String network,
      String note,
      char[] pan,
      char[] expiry,
      char[] cvv,
      char[] pin,
      char[] phone,
      List<SecretEntry.KvRow> extras) {
    return new BankCard(
        UUID.randomUUID().toString(),
        title,
        bankId,
        network,
        note,
        System.currentTimeMillis(),
        pan,
        expiry,
        cvv,
        pin,
        phone,
        extras);
  }

  public BankCard updated(
      String title,
      String bankId,
      String network,
      String note,
      char[] pan,
      char[] expiry,
      char[] cvv,
      char[] pin,
      char[] phone,
      List<SecretEntry.KvRow> extras) {
    return new BankCard(
        id,
        title,
        bankId,
        network,
        note,
        System.currentTimeMillis(),
        pan,
        expiry,
        cvv,
        pin,
        phone,
        extras);
  }

  public BankCard copy() {
    return new BankCard(
        id, title, bankId, network, note, updatedAt, pan, expiry, cvv, pin, phone, extras);
  }

  public String pan() {
    return stringOf(pan);
  }

  public String cleanPan() {
    return stringOf(pan).replaceAll("\\s+", "");
  }

  public String last4() {
    String clean = cleanPan();
    return clean.length() >= 4 ? clean.substring(clean.length() - 4) : clean;
  }

  public String expiry() {
    return stringOf(expiry);
  }

  public String cvv() {
    return stringOf(cvv);
  }

  public String pin() {
    return stringOf(pin);
  }

  public String phone() {
    return stringOf(phone);
  }

  private static String stringOf(char[] chars) {
    return chars == null || chars.length == 0 || chars[0] == '\0' ? "" : new String(chars);
  }

  /** Matches only non-secret card metadata (title, bank/network, note, last 4 digits, extra keys). */
  public boolean matches(String query) {
    if (query == null || query.isEmpty()) return true;
    StringBuilder hay =
        new StringBuilder(title)
            .append(' ')
            .append(bankId)
            .append(' ')
            .append(network)
            .append(' ')
            .append(note)
            .append(' ')
            .append(last4());
    for (SecretEntry.KvRow r : extras) hay.append(' ').append(r.key);
    return hay.toString().toLowerCase(Locale.ROOT).contains(query);
  }

  public boolean sameContent(BankCard other) {
    if (other == null
        || !title.equals(other.title)
        || !bankId.equals(other.bankId)
        || !network.equals(other.network)
        || !note.equals(other.note)
        || !Arrays.equals(pan, other.pan)
        || !Arrays.equals(expiry, other.expiry)
        || !Arrays.equals(cvv, other.cvv)
        || !Arrays.equals(pin, other.pin)
        || !Arrays.equals(phone, other.phone)
        || extras.size() != other.extras.size()) return false;
    for (int i = 0; i < extras.size(); i++) {
      if (!extras.get(i).sameValue(other.extras.get(i))) return false;
    }
    return true;
  }

  public JSONObject json() throws Exception {
    JSONObject obj =
        new JSONObject()
            .put("id", id)
            .put("title", title)
            .put("bank_id", bankId)
            .put("network", network)
            .put("note", note)
            .put("updated_at", updatedAt)
            .put("pan", pan())
            .put("expiry", expiry())
            .put("cvv", cvv())
            .put("pin", pin())
            .put("phone", phone());
    if (!extras.isEmpty()) {
      JSONArray arr = new JSONArray();
      for (SecretEntry.KvRow r : extras) arr.put(r.json());
      obj.put("extras", arr);
    }
    return obj;
  }

  public static BankCard fromJson(JSONObject obj) throws Exception {
    char[] pan = obj.getString("pan").toCharArray();
    char[] expiry = obj.optString("expiry", "").toCharArray();
    char[] cvv = obj.optString("cvv", "").toCharArray();
    char[] pin = obj.optString("pin", "").toCharArray();
    char[] phone = obj.optString("phone", "").toCharArray();
    List<SecretEntry.KvRow> extras = new ArrayList<>();
    try {
      JSONArray arr = obj.optJSONArray("extras");
      if (arr != null) {
        if (arr.length() > MAX_EXTRAS) throw new IllegalArgumentException("补充字段过多");
        for (int i = 0; i < arr.length(); i++) {
          SecretEntry.KvRow row = SecretEntry.KvRow.fromJson(arr.getJSONObject(i));
          String val = row.text().trim();
          if (new String(expiry).trim().isEmpty() && isExpiryKey(row.key) && !val.isEmpty()) {
            Arrays.fill(expiry, '\0');
            expiry = val.toCharArray();
            row.destroy();
          } else if (new String(cvv).trim().isEmpty() && isCvvKey(row.key) && !val.isEmpty()) {
            Arrays.fill(cvv, '\0');
            cvv = val.toCharArray();
            row.destroy();
          } else {
            extras.add(row);
          }
        }
      }
      return new BankCard(
          obj.getString("id"),
          obj.getString("title"),
          obj.optString("bank_id", ""),
          obj.optString("network", ""),
          obj.optString("note", ""),
          obj.optLong("updated_at", 0L),
          pan,
          expiry,
          cvv,
          pin,
          phone,
          extras);
    } finally {
      Arrays.fill(pan, '\0');
      Arrays.fill(expiry, '\0');
      Arrays.fill(cvv, '\0');
      Arrays.fill(pin, '\0');
      Arrays.fill(phone, '\0');
      for (SecretEntry.KvRow r : extras) r.destroy();
    }
  }

  /** Migrates pure legacy card SecretEntry items into BankCard; leaves mixed entries untouched. */
  static List<BankCard> fromLegacySecretEntry(SecretEntry entry) {
    if (entry == null || !"card".equals(entry.icon) || entry.fields.isEmpty()) return null;
    for (SecretEntry.Field f : entry.fields) {
      if (!"kv".equals(f.kind)) return null;
      boolean hasPan = false;
      for (SecretEntry.KvRow r : f.rows) {
        if ("卡号".equals(r.key) && !r.text().replaceAll("\\s+", "").isEmpty()) {
          hasPan = true;
          break;
        }
      }
      if (!hasPan) return null;
    }

    List<BankCard> converted = new ArrayList<>(entry.fields.size());
    for (int i = 0; i < entry.fields.size(); i++) {
      SecretEntry.Field f = entry.fields.get(i);
      char[] pan = new char[0];
      char[] expiry = new char[0];
      char[] cvv = new char[0];
      char[] pin = new char[0];
      char[] phone = new char[0];
      List<SecretEntry.KvRow> extras = new ArrayList<>();
      try {
        for (SecretEntry.KvRow r : f.rows) {
          if ("卡号".equals(r.key) && pan.length == 0) pan = r.text().toCharArray();
          else if (isExpiryKey(r.key) && expiry.length == 0) expiry = r.text().toCharArray();
          else if (isCvvKey(r.key) && cvv.length == 0) cvv = r.text().toCharArray();
          else if ("PIN".equalsIgnoreCase(r.key) && pin.length == 0) pin = r.text().toCharArray();
          else if ("手机".equals(r.key) && phone.length == 0) phone = r.text().toCharArray();
          else if (extras.size() < MAX_EXTRAS) extras.add(r.copy());
        }
        String id = i == 0 ? entry.id : UUID.randomUUID().toString();
        converted.add(
            new BankCard(
                id,
                entry.title,
                "",
                "",
                entry.note,
                entry.updatedAt,
                pan,
                expiry,
                cvv,
                pin,
                phone,
                extras));
      } finally {
        Arrays.fill(pan, '\0');
        Arrays.fill(expiry, '\0');
        Arrays.fill(cvv, '\0');
        Arrays.fill(pin, '\0');
        Arrays.fill(phone, '\0');
        for (SecretEntry.KvRow r : extras) r.destroy();
      }
    }
    return converted;
  }

  private static boolean isExpiryKey(String key) {
    if (key == null) return false;
    String clean = key.trim().toLowerCase(Locale.ROOT);
    return "有效期".equals(clean)
        || "日期".equals(clean)
        || "到期日".equals(clean)
        || "有效日期".equals(clean)
        || "expiry".equals(clean)
        || "exp".equals(clean)
        || "valid thru".equals(clean);
  }

  private static boolean isCvvKey(String key) {
    if (key == null) return false;
    String clean = key.trim().toLowerCase(Locale.ROOT);
    return "安全码".equals(clean)
        || "cvv".equals(clean)
        || "cvc".equals(clean)
        || "cvv2".equals(clean)
        || "cvc2".equals(clean)
        || "安全码(cvv)".equals(clean);
  }

  public void destroy() {
    Arrays.fill(pan, '\0');
    Arrays.fill(expiry, '\0');
    Arrays.fill(cvv, '\0');
    Arrays.fill(pin, '\0');
    Arrays.fill(phone, '\0');
    for (SecretEntry.KvRow r : extras) r.destroy();
    if (extras instanceof ArrayList) extras.clear();
  }

  private static char[] trimChars(char[] raw, int maxLen, boolean stripSpaces) {
    if (raw == null || raw.length == 0) return new char[0];
    String s = new String(raw);
    String clean = stripSpaces ? s.replaceAll("\\s+", "") : s.trim();
    if (clean.length() > maxLen || hasBadControl(clean, false)) {
      throw new IllegalArgumentException("卡片字段长度超限或包含非法字符");
    }
    return clean.toCharArray();
  }

  private static boolean hasBadControl(String value, boolean allowNewline) {
    for (int i = 0; i < value.length(); i++) {
      char c = value.charAt(i);
      if (allowNewline && (c == '\n' || c == '\r' || c == '\t')) continue;
      if (Character.isISOControl(c)) return true;
    }
    return false;
  }
}
