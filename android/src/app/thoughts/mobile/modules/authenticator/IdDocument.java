package app.thoughts.mobile.modules.authenticator;

import android.util.Base64;
import java.util.*;
import org.json.JSONArray;
import org.json.JSONObject;

/** Dedicated identity document model inside the Card Wallet, stored inside the encrypted Vault. */
public final class IdDocument {
  public static final int MAX_DOCS = 100, MAX_EXTRAS = 12, MAX_SCANS = 12;

  public static final String KIND_ID_CARD = "id_card";
  public static final String KIND_PASSPORT = "passport";
  public static final String KIND_TRAVEL_PERMIT = "travel_permit";
  public static final String KIND_DRIVER_LICENSE = "driver_license";
  public static final String KIND_OTHER = "other";

  public static final class ScanAttachment {
    public final String id, label, cipherSha256;
    public final int plainBytes, cipherBytes, width, height;
    private final byte[] mediaKey, nonce;

    public ScanAttachment(
        String id,
        String label,
        String cipherSha256,
        int plainBytes,
        int cipherBytes,
        int width,
        int height,
        byte[] mediaKey,
        byte[] nonce) {
      if (id == null || !id.matches("[a-f0-9-]{36}"))
        throw new IllegalArgumentException("扫描件标识无效");
      if (cipherSha256 == null || !cipherSha256.matches("[a-f0-9]{64}"))
        throw new IllegalArgumentException("扫描件摘要无效");
      if (mediaKey == null || mediaKey.length != 32 || nonce == null || nonce.length != 12)
        throw new IllegalArgumentException("扫描件密钥无效");
      if (plainBytes <= 0 || cipherBytes <= 28 || width <= 0 || height <= 0)
        throw new IllegalArgumentException("扫描件参数无效");
      String cleanLabel = label == null ? "" : label.trim();
      if (cleanLabel.length() > 40 || hasBadControl(cleanLabel, false))
        throw new IllegalArgumentException("扫描件名称过长或包含非法字符");
      this.id = id;
      this.label = cleanLabel.isEmpty() ? "扫描件" : cleanLabel;
      this.cipherSha256 = cipherSha256;
      this.plainBytes = plainBytes;
      this.cipherBytes = cipherBytes;
      this.width = width;
      this.height = height;
      this.mediaKey = mediaKey.clone();
      this.nonce = nonce.clone();
    }

    public byte[] mediaKey() {
      return mediaKey.clone();
    }

    public byte[] nonce() {
      return nonce.clone();
    }

    public ScanAttachment withLabel(String nextLabel) {
      return new ScanAttachment(
          id, nextLabel, cipherSha256, plainBytes, cipherBytes, width, height, mediaKey, nonce);
    }

    public ScanAttachment copy() {
      return new ScanAttachment(
          id, label, cipherSha256, plainBytes, cipherBytes, width, height, mediaKey, nonce);
    }

    public boolean sameContent(ScanAttachment other) {
      return other != null
          && id.equals(other.id)
          && cipherSha256.equals(other.cipherSha256)
          && label.equals(other.label);
    }

    public void destroy() {
      Arrays.fill(mediaKey, (byte) 0);
      Arrays.fill(nonce, (byte) 0);
    }

    public JSONObject json() throws Exception {
      return new JSONObject()
          .put("id", id)
          .put("label", label)
          .put("cipher_sha256", cipherSha256)
          .put("plain_bytes", plainBytes)
          .put("cipher_bytes", cipherBytes)
          .put("width", width)
          .put("height", height)
          .put("media_key", Base64.encodeToString(mediaKey, Base64.NO_WRAP))
          .put("nonce", Base64.encodeToString(nonce, Base64.NO_WRAP));
    }

    public static ScanAttachment fromJson(JSONObject value) throws Exception {
      byte[] key = Base64.decode(value.getString("media_key"), Base64.DEFAULT);
      byte[] iv = Base64.decode(value.getString("nonce"), Base64.DEFAULT);
      try {
        return new ScanAttachment(
            value.getString("id"),
            value.optString("label", "扫描件"),
            value.getString("cipher_sha256"),
            value.getInt("plain_bytes"),
            value.getInt("cipher_bytes"),
            value.getInt("width"),
            value.getInt("height"),
            key,
            iv);
      } finally {
        Arrays.fill(key, (byte) 0);
        Arrays.fill(iv, (byte) 0);
      }
    }
  }

  public static final class Style {
    public final String kind, kindLabel, iconId;
    public final int startColor, endColor, accentColor;

    Style(
        String kind,
        String kindLabel,
        String iconId,
        int startColor,
        int endColor,
        int accentColor) {
      this.kind = kind;
      this.kindLabel = kindLabel;
      this.iconId = iconId;
      this.startColor = startColor;
      this.endColor = endColor;
      this.accentColor = accentColor;
    }
  }

  public final String id,
      kind,
      title,
      holder,
      holderEn,
      issued,
      expiry,
      authority,
      birthDate,
      note;
  public final long updatedAt;
  private final char[] number;
  public final List<SecretEntry.KvRow> extras;
  public final List<ScanAttachment> scans;

  public IdDocument(
      String id,
      String kind,
      String title,
      String holder,
      String holderEn,
      String issued,
      String expiry,
      String authority,
      String birthDate,
      String note,
      long updatedAt,
      char[] number,
      List<SecretEntry.KvRow> extras,
      List<ScanAttachment> scans) {
    if (id == null || !id.matches("[a-f0-9-]{36}"))
      throw new IllegalArgumentException("证件标识无效");
    String cleanKind = normalizeKind(kind);
    if (title == null
        || title.trim().isEmpty()
        || title.length() > 120
        || hasBadControl(title, false))
      throw new IllegalArgumentException("请填写有效的证件名称");

    String cleanHolder = trimText(holder, 120, false, "姓名过长或包含非法字符");
    String cleanHolderEn = trimText(holderEn, 120, false, "英文姓名过长或包含非法字符");
    String cleanIssued = trimText(issued, 32, false, "签发日期格式无效");
    String cleanExpiry = trimText(expiry, 32, false, "有效期格式无效");
    String cleanAuthority = trimText(authority, 120, false, "签发地过长或包含非法字符");
    String cleanBirth = trimText(birthDate, 32, false, "出生日期格式无效");
    String cleanNote = trimText(note, 300, true, "备注过长或包含非法字符");

    char[] cleanNum = trimChars(number, 64);
    if (cleanNum.length == 0) {
      Arrays.fill(cleanNum, '\0');
      throw new IllegalArgumentException("请填写证件号码");
    }

    if (extras != null && extras.size() > MAX_EXTRAS) {
      Arrays.fill(cleanNum, '\0');
      throw new IllegalArgumentException("补充字段最多 12 项");
    }
    if (scans != null && scans.size() > MAX_SCANS) {
      Arrays.fill(cleanNum, '\0');
      throw new IllegalArgumentException("每份证件最多 12 张扫描件");
    }

    this.id = id;
    this.kind = cleanKind;
    this.title = title.trim();
    this.holder = cleanHolder;
    this.holderEn = cleanHolderEn;
    this.issued = cleanIssued;
    this.expiry = cleanExpiry;
    this.authority = cleanAuthority;
    this.birthDate = cleanBirth;
    this.note = cleanNote;
    this.updatedAt = updatedAt;
    this.number = cleanNum;

    this.extras = new ArrayList<>(extras == null ? 0 : extras.size());
    if (extras != null) for (SecretEntry.KvRow row : extras) this.extras.add(row.copy());
    this.scans = new ArrayList<>(scans == null ? 0 : scans.size());
    if (scans != null) for (ScanAttachment s : scans) this.scans.add(s.copy());
  }

  public static IdDocument create(
      String kind,
      String title,
      String holder,
      String holderEn,
      String issued,
      String expiry,
      String authority,
      String birthDate,
      String note,
      char[] number,
      List<SecretEntry.KvRow> extras,
      List<ScanAttachment> scans) {
    return new IdDocument(
        UUID.randomUUID().toString(),
        kind,
        title,
        holder,
        holderEn,
        issued,
        expiry,
        authority,
        birthDate,
        note,
        System.currentTimeMillis(),
        number,
        extras,
        scans);
  }

  public IdDocument updated(
      String kind,
      String title,
      String holder,
      String holderEn,
      String issued,
      String expiry,
      String authority,
      String birthDate,
      String note,
      char[] number,
      List<SecretEntry.KvRow> extras,
      List<ScanAttachment> scans) {
    return new IdDocument(
        id,
        kind,
        title,
        holder,
        holderEn,
        issued,
        expiry,
        authority,
        birthDate,
        note,
        System.currentTimeMillis(),
        number,
        extras,
        scans);
  }

  public IdDocument copy() {
    return new IdDocument(
        id,
        kind,
        title,
        holder,
        holderEn,
        issued,
        expiry,
        authority,
        birthDate,
        note,
        updatedAt,
        number,
        extras,
        scans);
  }

  public String number() {
    return number == null || number.length == 0 || number[0] == '\0' ? "" : new String(number);
  }

  public String cleanNumber() {
    return number().replaceAll("\\s+", "");
  }

  public String formattedNumber(boolean masked) {
    return formatNumber(number(), masked);
  }

  public static String formatNumber(String raw, boolean masked) {
    String clean = raw == null ? "" : raw.replaceAll("\\s+", "");
    if (clean.isEmpty()) return masked ? "••••  ••••" : "证件号码";
    if (masked) {
      if (clean.length() <= 4) return "••••";
      String last4 = clean.substring(clean.length() - 4);
      if (clean.length() <= 10) return "•••• " + last4;
      if (clean.length() <= 14) return "•••• •••• " + last4;
      return "•••• •••• •••• " + last4;
    }
    if (clean.length() == 18 && clean.substring(0, 17).matches("\\d+")) {
      return clean.substring(0, 6)
          + " "
          + clean.substring(6, 14)
          + " "
          + clean.substring(14);
    }
    if (clean.length() <= 10) return clean;
    StringBuilder sb = new StringBuilder();
    for (int i = 0; i < clean.length(); i++) {
      if (i > 0 && i % 4 == 0) sb.append(' ');
      sb.append(clean.charAt(i));
    }
    return sb.toString();
  }

  public static String maskHolder(String value, boolean masked) {
    String s = value == null ? "" : value.trim();
    if (s.isEmpty() || !masked) return s;
    if (s.length() == 1) return "*";
    if (s.contains(" ")) {
      StringBuilder out = new StringBuilder();
      for (String part : s.split("\\s+")) {
        if (part.isEmpty()) continue;
        if (out.length() > 0) out.append(' ');
        out.append(part.charAt(0)).append("••");
      }
      return out.toString();
    }
    return s.charAt(0) + (s.length() > 2 ? "••" : "•");
  }

  public String expiryBadge(long nowMs) {
    String raw = expiry == null ? "" : expiry.trim();
    if (raw.isEmpty() || raw.contains("长期") || raw.contains("永久")) return "";
    String normalized = raw.replace('/', '-').replace('.', '-');
    if (!normalized.matches("\\d{4}-\\d{2}-\\d{2}")) return "";
    try {
      String[] parts = normalized.split("-");
      int y = Integer.parseInt(parts[0]);
      int m = Integer.parseInt(parts[1]);
      int d = Integer.parseInt(parts[2]);
      Calendar cal = Calendar.getInstance(Locale.ROOT);
      cal.setLenient(false);
      cal.set(y, m - 1, d, 23, 59, 59);
      long expMs = cal.getTimeInMillis();
      if (expMs < nowMs) return "已过期";
      if (expMs - nowMs <= 180L * 86400L * 1000L) return "即将到期";
      return "";
    } catch (Exception ignored) {
      return "";
    }
  }

  public boolean matches(String query) {
    if (query == null || query.trim().isEmpty()) return true;
    String q = query.trim().toLowerCase(Locale.ROOT);
    if (title.toLowerCase(Locale.ROOT).contains(q)
        || styleFor(kind).kindLabel.toLowerCase(Locale.ROOT).contains(q)
        || holder.toLowerCase(Locale.ROOT).contains(q)
        || holderEn.toLowerCase(Locale.ROOT).contains(q)
        || authority.toLowerCase(Locale.ROOT).contains(q)
        || note.toLowerCase(Locale.ROOT).contains(q)) return true;
    for (ScanAttachment s : scans) {
      if (s.label.toLowerCase(Locale.ROOT).contains(q)) return true;
    }
    return false;
  }

  public boolean sameContent(IdDocument other) {
    if (other == null) return false;
    if (!kind.equals(other.kind)
        || !title.equals(other.title)
        || !holder.equals(other.holder)
        || !holderEn.equals(other.holderEn)
        || !issued.equals(other.issued)
        || !expiry.equals(other.expiry)
        || !authority.equals(other.authority)
        || !birthDate.equals(other.birthDate)
        || !note.equals(other.note)
        || !Arrays.equals(number, other.number)
        || extras.size() != other.extras.size()
        || scans.size() != other.scans.size()) return false;
    for (int i = 0; i < extras.size(); i++)
      if (!extras.get(i).sameValue(other.extras.get(i))) return false;
    for (int i = 0; i < scans.size(); i++)
      if (!scans.get(i).sameContent(other.scans.get(i))) return false;
    return true;
  }

  public void destroy() {
    Arrays.fill(number, '\0');
    for (SecretEntry.KvRow row : extras) row.destroy();
    extras.clear();
    for (ScanAttachment scan : scans) scan.destroy();
    scans.clear();
  }

  public JSONObject json() throws Exception {
    JSONObject o =
        new JSONObject()
            .put("id", id)
            .put("kind", kind)
            .put("title", title)
            .put("holder", holder)
            .put("holder_en", holderEn)
            .put("issued", issued)
            .put("expiry", expiry)
            .put("authority", authority)
            .put("birth_date", birthDate)
            .put("note", note)
            .put("updated_at", updatedAt)
            .put("number", new String(number));
    if (!extras.isEmpty()) {
      JSONArray ea = new JSONArray();
      for (SecretEntry.KvRow r : extras) ea.put(r.json());
      o.put("extras", ea);
    }
    if (!scans.isEmpty()) {
      JSONArray sa = new JSONArray();
      for (ScanAttachment s : scans) sa.put(s.json());
      o.put("scans", sa);
    }
    return o;
  }

  public static IdDocument fromJson(JSONObject value) throws Exception {
    String numStr = value.getString("number");
    char[] num = numStr.toCharArray();
    List<SecretEntry.KvRow> ex = new ArrayList<>();
    List<ScanAttachment> sc = new ArrayList<>();
    try {
      JSONArray ea = value.optJSONArray("extras");
      if (ea != null) {
        if (ea.length() > MAX_EXTRAS) throw new Exception();
        for (int i = 0; i < ea.length(); i++) ex.add(SecretEntry.KvRow.fromJson(ea.getJSONObject(i)));
      }
      JSONArray sa = value.optJSONArray("scans");
      if (sa != null) {
        if (sa.length() > MAX_SCANS) throw new Exception();
        for (int i = 0; i < sa.length(); i++) sc.add(ScanAttachment.fromJson(sa.getJSONObject(i)));
      }
      return new IdDocument(
          value.getString("id"),
          value.optString("kind", KIND_OTHER),
          value.getString("title"),
          value.optString("holder", ""),
          value.optString("holder_en", ""),
          value.optString("issued", ""),
          value.optString("expiry", ""),
          value.optString("authority", ""),
          value.optString("birth_date", ""),
          value.optString("note", ""),
          value.optLong("updated_at", System.currentTimeMillis()),
          num,
          ex,
          sc);
    } finally {
      Arrays.fill(num, '\0');
      for (SecretEntry.KvRow r : ex) r.destroy();
      for (ScanAttachment s : sc) s.destroy();
    }
  }

  public static String normalizeKind(String kind) {
    if (KIND_ID_CARD.equals(kind)
        || KIND_PASSPORT.equals(kind)
        || KIND_TRAVEL_PERMIT.equals(kind)
        || KIND_DRIVER_LICENSE.equals(kind)) return kind;
    return KIND_OTHER;
  }

  public static Style styleFor(String kind) {
    String k = normalizeKind(kind);
    if (KIND_ID_CARD.equals(k)) {
      return new Style(k, "居民身份证", "id_card", 0xff285D7C, 0xff163A50, 0xffC7E6FA);
    }
    if (KIND_PASSPORT.equals(k)) {
      return new Style(k, "中国护照", "passport", 0xff7B2232, 0xff49111B, 0xffF4D5A9);
    }
    if (KIND_TRAVEL_PERMIT.equals(k)) {
      return new Style(k, "港澳台通行证", "travel_permit", 0xff1E4E7F, 0xff102E4F, 0xffC8E1FF);
    }
    if (KIND_DRIVER_LICENSE.equals(k)) {
      return new Style(k, "驾驶证", "driver_license", 0xff3A4958, 0xff202A34, 0xffD6E0EB);
    }
    return new Style(KIND_OTHER, "社保卡/其他", "doc_badge", 0xff6D5841, 0xff433526, 0xffEFE0C8);
  }

  public static String[] defaultScanLabels(String kind) {
    String k = normalizeKind(kind);
    if (KIND_ID_CARD.equals(k)) return new String[] {"人像面（正面）", "国徽面（反面）", "补充页"};
    if (KIND_PASSPORT.equals(k)) return new String[] {"资料页", "签证页", "封底/备注"};
    if (KIND_TRAVEL_PERMIT.equals(k)) return new String[] {"正面", "背面（签注）", "补充页"};
    if (KIND_DRIVER_LICENSE.equals(k)) return new String[] {"正页", "副页", "补充页"};
    return new String[] {"正面", "反面", "补充页"};
  }

  private static String trimText(String raw, int maxLen, boolean allowNl, String err) {
    String s = raw == null ? "" : raw.trim();
    if (s.length() > maxLen || hasBadControl(s, allowNl)) throw new IllegalArgumentException(err);
    return s;
  }

  private static boolean hasBadControl(String value, boolean allowNl) {
    for (int i = 0; i < value.length(); i++) {
      char c = value.charAt(i);
      if (c < 0x20 || c == 0x7f) {
        if (allowNl && (c == '\n' || c == '\r' || c == '\t')) continue;
        return true;
      }
    }
    return false;
  }

  private static char[] trimChars(char[] input, int maxLen) {
    if (input == null) return new char[0];
    int start = 0, end = input.length;
    while (start < end && Character.isWhitespace(input[start])) start++;
    while (end > start && Character.isWhitespace(input[end - 1])) end--;
    int len = end - start;
    if (len > maxLen) throw new IllegalArgumentException("证件号码过长");
    char[] out = new char[len];
    for (int i = 0; i < len; i++) {
      char c = input[start + i];
      if (c < 0x20 || c == 0x7f) throw new IllegalArgumentException("证件号码包含非法字符");
      out[i] = c;
    }
    return out;
  }
}
