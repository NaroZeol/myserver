package app.thoughts.mobile.modules.authenticator;

import java.security.MessageDigest;
import java.util.Arrays;
import java.util.UUID;
import org.json.JSONObject;

/** Secret material has one owner per unlocked vault and is destroyed when locked. */
public final class OtpAccount {
  public final String id, issuer, name, algorithm, type;
  public final int digits, period;
  public long counter;
  private final byte[] secret;

  public OtpAccount(
      String id,
      String issuer,
      String name,
      byte[] secret,
      String type,
      String algorithm,
      int digits,
      int period,
      long counter) {
    if (id == null
        || !id.matches("[a-f0-9-]{36}")
        || issuer == null
        || name == null
        || issuer.length() > 200
        || name.trim().isEmpty()
        || name.length() > 200
        || (issuer + name).matches("(?s).*[\\p{Cntrl}].*")
        || secret == null
        || secret.length == 0
        || secret.length > 1024
        || !(type.equals("totp") || type.equals("hotp"))
        || !(algorithm.equals("SHA1") || algorithm.equals("SHA256") || algorithm.equals("SHA512"))
        || !(digits == 6 || digits == 8)
        || period < 1
        || period > 86400
        || counter < 0
        || counter == Long.MAX_VALUE) throw new IllegalArgumentException("账户参数不受支持");
    this.id = id;
    this.issuer = issuer.trim();
    this.name = name.trim();
    this.secret = secret.clone();
    this.type = type;
    this.algorithm = algorithm;
    this.digits = digits;
    this.period = period;
    this.counter = counter;
  }

  public static OtpAccount create(
      String issuer,
      String name,
      byte[] secret,
      String type,
      String algorithm,
      int digits,
      int period,
      long counter) {
    return new OtpAccount(
        UUID.randomUUID().toString(),
        issuer,
        name,
        secret,
        type,
        algorithm,
        digits,
        period,
        counter);
  }

  public OtpAccount renamed(String issuer, String name) {
    return new OtpAccount(id, issuer, name, secret, type, algorithm, digits, period, counter);
  }

  public boolean sameCredential(OtpAccount other) {
    return type.equals(other.type)
        && algorithm.equals(other.algorithm)
        && digits == other.digits
        && (type.equals("hotp") || period == other.period)
        && MessageDigest.isEqual(secret, other.secret);
  }

  public String code(long seconds) throws Exception {
    return Otp.code(secret, algorithm, digits, type.equals("hotp") ? counter : seconds / period);
  }

  public JSONObject json() throws Exception {
    return new JSONObject()
        .put("id", id)
        .put("issuer", issuer)
        .put("name", name)
        .put("secret", Otp.base32(secret))
        .put("type", type)
        .put("algorithm", algorithm)
        .put("digits", digits)
        .put("period", period)
        .put("counter", counter);
  }

  public static OtpAccount fromJson(JSONObject value) throws Exception {
    byte[] secret = Otp.base32(value.getString("secret"));
    try {
      return new OtpAccount(
          value.getString("id"),
          value.getString("issuer"),
          value.getString("name"),
          secret,
          value.getString("type"),
          value.getString("algorithm"),
          value.getInt("digits"),
          value.getInt("period"),
          value.getLong("counter"));
    } finally {
      Arrays.fill(secret, (byte) 0);
    }
  }

  public void destroy() {
    Arrays.fill(secret, (byte) 0);
  }
}
