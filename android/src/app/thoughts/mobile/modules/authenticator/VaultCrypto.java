package app.thoughts.mobile.modules.authenticator;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;
import org.json.JSONObject;

/** Portable recovery encryption; neither password nor derived key goes to the server. */
public final class VaultCrypto {
  public static final int ITERATIONS = 600000, MAX_PLAIN = 64 * 1024;

  public static byte[] random(int size) {
    byte[] value = new byte[size];
    new SecureRandom().nextBytes(value);
    return value;
  }

  public static String encode(byte[] value) {
    return Base64.getEncoder().encodeToString(value);
  }

  public static byte[] decode(String value, int min, int max) {
    if (value == null || value.length() > ((max + 2) / 3) * 4)
      throw new IllegalArgumentException("加密备份格式无效");
    byte[] raw = Base64.getDecoder().decode(value);
    if (raw.length < min || raw.length > max || !encode(raw).equals(value)) {
      Arrays.fill(raw, (byte) 0);
      throw new IllegalArgumentException("加密备份格式无效");
    }
    return raw;
  }

  public static byte[] derive(char[] password, byte[] salt) throws Exception {
    if (salt.length != 16 || password.length < 12 || password.length > 256)
      throw new IllegalArgumentException("备份口令需要 12–256 个字符");
    PBEKeySpec spec = new PBEKeySpec(password, salt, ITERATIONS, 256);
    try {
      return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
    } finally {
      spec.clearPassword();
    }
  }

  private static byte[] aad(byte[] salt) {
    return ("myserver-authenticator-backup-v1|PBKDF2-HMAC-SHA256|600000|" + encode(salt))
        .getBytes(StandardCharsets.UTF_8);
  }

  public static JSONObject seal(byte[] plain, byte[] key, byte[] salt) throws Exception {
    if (plain.length > MAX_PLAIN || key.length != 32 || salt.length != 16)
      throw new IllegalArgumentException("验证器容量已满");
    byte[] nonce = random(12);
    Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
    cipher.init(
        Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
    cipher.updateAAD(aad(salt));
    return new JSONObject()
        .put("version", 1)
        .put("kdf", "PBKDF2-HMAC-SHA256")
        .put("iterations", ITERATIONS)
        .put("salt", encode(salt))
        .put("nonce", encode(nonce))
        .put("ciphertext", encode(cipher.doFinal(plain)));
  }

  public static byte[] salt(JSONObject envelope) throws Exception {
    if (envelope.length() != 6
        || !(envelope.get("version") instanceof Integer)
        || envelope.getInt("version") != 1
        || !"PBKDF2-HMAC-SHA256".equals(envelope.getString("kdf"))
        || !(envelope.get("iterations") instanceof Integer)
        || envelope.getInt("iterations") != ITERATIONS)
      throw new IllegalArgumentException("加密备份版本不受支持");
    return decode(envelope.getString("salt"), 16, 16);
  }

  public static byte[] open(JSONObject envelope, byte[] key) throws Exception {
    byte[] salt = salt(envelope), nonce = decode(envelope.getString("nonce"), 12, 12);
    byte[] encrypted = decode(envelope.getString("ciphertext"), 16, MAX_PLAIN + 16);
    try {
      Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
      cipher.init(
          Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
      cipher.updateAAD(aad(salt));
      return cipher.doFinal(encrypted);
    } finally {
      Arrays.fill(encrypted, (byte) 0);
      Arrays.fill(salt, (byte) 0);
    }
  }
}
