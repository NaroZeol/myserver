package app.thoughts.mobile.modules.authenticator;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Bounded implementation of Key URI and Google's migration protobuf wire format. */
public final class OtpImport {
  public static final int MAX_ACCOUNTS = 200;
  // v2 carries the same supported OTP fields. Keep later versions explicit rather than guessing.
  private static final int MAX_MIGRATION_VERSION = 2;

  public static final class Part {
    public final List<OtpAccount> accounts = new ArrayList<>();
    public int size = 1, index = 0, batch = 0, version = 0;
    public boolean migration;
    private byte[] fingerprint;

    public void destroy() {
      for (OtpAccount a : accounts) a.destroy();
      accounts.clear();
    }
  }

  /** Diagnostics contain format metadata only: never the URI, account labels or secret. */
  private static final class Failure extends IllegalArgumentException {
    Failure(String code, String message) {
      super(message + "（" + code + "）");
    }
  }

  private static Failure failure(String code, String message) {
    return new Failure(code, message);
  }

  public static Part parse(String input) {
    Part result = new Part();
    boolean migration =
        input != null && input.trim().regionMatches(true, 0, "otpauth-migration:", 0, 18);
    String stage = "GA-URI";
    try {
      if (input == null || input.length() > 131072) throw failure("GA-LIMIT", "二维码内容超出导入限制");
      String normalized = input.trim();
      if (migration)
        normalized =
            normalized
                .replace("\r", "%0D")
                .replace("\n", "%0A")
                .replace("\t", "%09")
                .replace(" ", "%20");
      URI uri = new URI(normalized);
      if (uri.getRawFragment() != null || uri.getPort() != -1 || uri.getRawUserInfo() != null)
        throw new Exception();
      Map<String, String> query = query(uri.getRawQuery());
      if ("otpauth".equalsIgnoreCase(uri.getScheme())) {
        String type = uri.getHost();
        if (!("totp".equals(type) || "hotp".equals(type))) throw new Exception();
        String label =
            decode(uri.getRawPath() == null ? "" : uri.getRawPath().replaceFirst("^/", ""));
        String issuer = query.getOrDefault("issuer", "");
        String[] names = names(label, issuer);
        byte[] secret = Otp.base32(query.get("secret"));
        try {
          result.accounts.add(
              OtpAccount.create(
                  names[0],
                  names[1],
                  secret,
                  type,
                  query.getOrDefault("algorithm", "SHA1").toUpperCase(Locale.ROOT),
                  integer(query.getOrDefault("digits", "6")),
                  integer(query.getOrDefault("period", "30")),
                  "hotp".equals(type) ? number(query.get("counter")) : 0));
        } finally {
          Arrays.fill(secret, (byte) 0);
        }
      } else if ("otpauth-migration".equalsIgnoreCase(uri.getScheme())
          && "offline".equals(uri.getHost())) {
        if (!(uri.getRawPath() == null
            || uri.getRawPath().isEmpty()
            || uri.getRawPath().equals("/"))) throw new Exception();
        String data = query.get("data");
        if (data == null) throw failure("GA-DATA", "二维码缺少迁移数据");
        byte[] raw = migrationBytes(data);
        stage = "GA-PROTO";
        try {
          result.fingerprint = java.security.MessageDigest.getInstance("SHA-256").digest(raw);
          readMigration(new Wire(raw), result);
        } finally {
          Arrays.fill(raw, (byte) 0);
        }
      } else throw new Exception();
      return result;
    } catch (Exception e) {
      result.destroy();
      if (e instanceof Failure) throw (Failure) e;
      if (migration)
        throw failure(stage, stage.equals("GA-URI") ? "Google 迁移二维码地址格式无效" : "迁移数据不完整或损坏，请重新生成导出码");
      boolean ordinary = input != null && input.trim().regionMatches(true, 0, "otpauth:", 0, 8);
      throw failure(
          ordinary ? "OTP-PARAMS" : "QR-FORMAT",
          ordinary ? "账户二维码参数无效或暂不支持" : "这不是验证器账户或 Google 迁移二维码");
    }
  }

  private static byte[] migrationBytes(String data) {
    if (data.length() > 100000) throw failure("GA-LIMIT", "二维码内容超出导入限制");
    StringBuilder clean = new StringBuilder(data.length());
    for (int i = 0; i < data.length(); i++) {
      char c = data.charAt(i);
      if (c == ' ' || c == '\r' || c == '\n' || c == '\t') continue;
      if (c == '-') c = '+';
      else if (c == '_') c = '/';
      if (!((c >= 'A' && c <= 'Z')
          || (c >= 'a' && c <= 'z')
          || (c >= '0' && c <= '9')
          || c == '+'
          || c == '/'
          || c == '=')) throw failure("GA-BASE64", "迁移数据编码无效");
      clean.append(c);
    }
    byte[] raw = null;
    try {
      String value = clean.toString();
      raw = Base64.getDecoder().decode(value);
      int end = value.length();
      while (end > 0 && value.charAt(end - 1) == '=') end--;
      if (!Base64.getEncoder().withoutPadding().encodeToString(raw).equals(value.substring(0, end)))
        throw failure("GA-BASE64", "迁移数据编码无效");
      if (raw.length > 65536) throw failure("GA-LIMIT", "二维码内容超出导入限制");
      return raw;
    } catch (IllegalArgumentException error) {
      if (raw != null) Arrays.fill(raw, (byte) 0);
      if (error instanceof Failure) throw (Failure) error;
      throw failure("GA-BASE64", "迁移数据编码无效");
    }
  }

  private static String migrationLabel(String value) {
    String clean = value.replaceAll("[\\p{Cntrl}]", " ").trim();
    if (clean.length() > 200) throw failure("GA-LABEL", "账户名称过长，请在原验证器中缩短后重试");
    return clean;
  }

  private static String[] names(String label, String issuer) {
    int colon = label.indexOf(':');
    if (colon >= 0 && (issuer.isEmpty() || issuer.equals(label.substring(0, colon)))) {
      if (issuer.isEmpty()) issuer = label.substring(0, colon);
      label = label.substring(colon + 1);
    }
    return new String[] {issuer, label};
  }

  private static Map<String, String> query(String raw) throws Exception {
    Map<String, String> result = new HashMap<>();
    if (raw == null) throw new Exception();
    String[] fields = raw.split("&", -1);
    if (fields.length > 16) throw new Exception();
    for (String field : fields) {
      int equal = field.indexOf('=');
      if (equal < 1
          || result.put(decode(field.substring(0, equal)), decode(field.substring(equal + 1)))
              != null) throw new Exception();
    }
    return result;
  }

  private static String decode(String text) throws Exception {
    return URLDecoder.decode(text.replace("+", "%2B"), "UTF-8");
  }

  private static long number(String value) {
    if (value == null || !value.matches("[0-9]{1,19}")) throw new IllegalArgumentException();
    return Long.parseLong(value);
  }

  private static int integer(String value) {
    return Math.toIntExact(number(value));
  }

  private static void readMigration(Wire wire, Part result) throws Exception {
    Set<Integer> seen = new HashSet<>();
    result.migration = true;
    while (wire.hasNext()) {
      int tag = wire.tag(), field = tag >>> 3;
      if (field == 1) {
        if (result.accounts.size() >= MAX_ACCOUNTS) throw failure("GA-LIMIT", "一次最多导入 200 个账户");
        byte[] raw = wire.bytes(tag);
        try {
          result.accounts.add(readAccount(new Wire(raw)));
        } finally {
          Arrays.fill(raw, (byte) 0);
        }
      } else if (field >= 2 && field <= 5) {
        if (!seen.add(field)) throw new Exception();
        long value = wire.integer(tag);
        if (field != 5 && (value < 0 || value > Integer.MAX_VALUE)) throw new Exception();
        if (field == 2) result.version = (int) value;
        if (field == 3) result.size = (int) value;
        if (field == 4) result.index = (int) value;
        if (field == 5) result.batch = (int) value;
      } else wire.skip(tag);
    }
    if (result.size == 0) result.size = 1;
    if (result.version < 0 || result.version > MAX_MIGRATION_VERSION)
      throw failure("GA-VERSION-" + result.version, "暂不支持这个 Google 迁移格式版本");
    if (result.accounts.isEmpty()) throw failure("GA-EMPTY", "二维码中没有可导入的账户");
    if (result.size < 1
        || result.size > MAX_ACCOUNTS
        || result.index < 0
        || result.index >= result.size) throw failure("GA-BATCH", "迁移二维码的批次信息无效，请重新生成整批导出码");
  }

  private static OtpAccount readAccount(Wire wire) throws Exception {
    Set<Integer> seen = new HashSet<>();
    byte[] secret = null;
    String name = "", issuer = "";
    long algorithm = 0, digits = 0, type = 0, counter = 0;
    try {
      while (wire.hasNext()) {
        int tag = wire.tag(), field = tag >>> 3;
        if (field >= 1 && field <= 7 && !seen.add(field)) throw new Exception();
        if (field == 1) secret = wire.bytes(tag);
        else if (field == 2) name = wire.string(tag);
        else if (field == 3) issuer = wire.string(tag);
        else if (field == 4) algorithm = wire.integer(tag);
        else if (field == 5) digits = wire.integer(tag);
        else if (field == 6) type = wire.integer(tag);
        else if (field == 7) counter = wire.integer(tag);
        else wire.skip(tag);
      }
      if (algorithm < 0 || algorithm > 3)
        throw failure("GA-ALGORITHM-" + algorithm, "导出码包含暂不支持的验证码算法");
      if (digits < 0 || digits > 2) throw failure("GA-DIGITS-" + digits, "导出码包含暂不支持的验证码位数");
      if (type < 0 || type > 2) throw failure("GA-TYPE-" + type, "导出码包含暂不支持的账户类型");
      if (secret == null || secret.length == 0) throw failure("GA-SECRET", "有账户未包含可迁移的密钥");
      if (secret.length > 1024) throw failure("GA-SECRET", "有账户的密钥长度不受支持");
      if (type == 1 && (counter < 0 || counter == Long.MAX_VALUE))
        throw failure("GA-COUNTER", "计次验证码的计数无效");
      String[] names = names(migrationLabel(name), migrationLabel(issuer));
      names[1] = names[1].trim();
      if (names[1].isEmpty()) names[1] = names[0].isEmpty() ? "未命名账户" : names[0];
      return OtpAccount.create(
          names[0],
          names[1],
          secret,
          type == 1 ? "hotp" : "totp",
          algorithm <= 1 ? "SHA1" : algorithm == 2 ? "SHA256" : "SHA512",
          digits == 2 ? 8 : 6,
          30,
          type == 1 ? counter : 0);
    } finally {
      if (secret != null) Arrays.fill(secret, (byte) 0);
    }
  }

  private static final class Wire {
    final byte[] raw;
    int pos;

    Wire(byte[] raw) {
      this.raw = raw;
    }

    boolean hasNext() {
      return pos < raw.length;
    }

    long varint() throws Exception {
      long value = 0;
      for (int n = 0; n < 10; n++) {
        if (!hasNext()) throw new Exception();
        int b = raw[pos++] & 255;
        if (n == 9 && b > 1) throw new Exception();
        value |= (long) (b & 127) << (7 * n);
        if ((b & 128) == 0) return value;
      }
      throw new Exception();
    }

    int tag() throws Exception {
      long value = varint();
      if (value < 8 || value > 0xffffffffL) throw new Exception();
      return (int) value;
    }

    long integer(int tag) throws Exception {
      if ((tag & 7) != 0) throw new Exception();
      return varint();
    }

    byte[] bytes(int tag) throws Exception {
      if ((tag & 7) != 2) throw new Exception();
      long size = varint();
      if (size < 0 || size > raw.length - pos) throw new Exception();
      byte[] out = Arrays.copyOfRange(raw, pos, pos + (int) size);
      pos += (int) size;
      return out;
    }

    String string(int tag) throws Exception {
      byte[] value = bytes(tag);
      try {
        return StandardCharsets.UTF_8
            .newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(value))
            .toString();
      } finally {
        Arrays.fill(value, (byte) 0);
      }
    }

    void skip(int tag) throws Exception {
      int kind = tag & 7;
      if (kind == 0) {
        varint();
        return;
      }
      long size = kind == 1 ? 8 : kind == 5 ? 4 : kind == 2 ? varint() : -1;
      if (size < 0 || size > raw.length - pos) throw new Exception();
      pos += (int) size;
    }
  }

  /** Owns all parts; callers may only import a complete batch. */
  public static final class Batch {
    private final Map<Integer, Part> parts = new TreeMap<>();
    private Part first;

    public void add(Part part) {
      if (first != null
          && (!first.migration
              || !part.migration
              || first.batch != part.batch
              || first.version != part.version
              || first.size != part.size)) {
        part.destroy();
        throw new IllegalArgumentException("这张二维码不属于当前批次，请先完成或取消当前导入");
      }
      Part previous = parts.get(part.index);
      if (previous != null) {
        boolean same = Arrays.equals(previous.fingerprint, part.fingerprint);
        part.destroy();
        if (!same) throw new IllegalArgumentException("同一批次的二维码内容不一致");
        return;
      }
      if (count() + part.accounts.size() > MAX_ACCOUNTS) {
        part.destroy();
        throw new IllegalArgumentException("一次最多导入 200 个账户");
      }
      if (first == null) first = part;
      parts.put(part.index, part);
    }

    public int received() {
      return parts.size();
    }

    public int total() {
      return first == null ? 0 : first.size;
    }

    public boolean complete() {
      return first != null && parts.size() == first.size;
    }

    public int count() {
      int n = 0;
      for (Part part : parts.values()) n += part.accounts.size();
      return n;
    }

    public List<OtpAccount> take() {
      if (!complete()) throw new IllegalStateException("请扫描全部迁移二维码");
      List<OtpAccount> result = new ArrayList<>();
      for (Part part : parts.values()) {
        result.addAll(part.accounts);
        part.accounts.clear();
      }
      parts.clear();
      first = null;
      return result;
    }

    public void destroy() {
      for (Part part : parts.values()) part.destroy();
      parts.clear();
      first = null;
    }
  }
}
