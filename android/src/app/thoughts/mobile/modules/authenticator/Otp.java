package app.thoughts.mobile.modules.authenticator;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Locale;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

public final class Otp {
  private static final String ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";

  public static String code(byte[] key, String algorithm, int digits, long counter)
      throws Exception {
    if (counter < 0
        || !(digits == 6 || digits == 8)
        || !(algorithm.equals("SHA1") || algorithm.equals("SHA256") || algorithm.equals("SHA512")))
      throw new IllegalArgumentException("验证码参数不受支持");
    Mac mac = Mac.getInstance("Hmac" + algorithm);
    mac.init(new SecretKeySpec(key, "Hmac" + algorithm));
    byte[] hash = mac.doFinal(ByteBuffer.allocate(8).putLong(counter).array());
    int offset = hash[hash.length - 1] & 15;
    int value =
        ((hash[offset] & 127) << 24)
            | ((hash[offset + 1] & 255) << 16)
            | ((hash[offset + 2] & 255) << 8)
            | (hash[offset + 3] & 255);
    Arrays.fill(hash, (byte) 0);
    return String.format(
        Locale.ROOT, "%0" + digits + "d", value % (digits == 6 ? 1000000 : 100000000));
  }

  public static byte[] base32(String raw) {
    if (raw == null || raw.length() > 4096) throw new IllegalArgumentException("密钥格式无效");
    String text = raw.toUpperCase(Locale.ROOT).replace(" ", "").replace("-", "");
    int pad = text.indexOf('=');
    if (pad >= 0) {
      if (!text.substring(pad).matches("=+") || text.length() % 8 != 0)
        throw new IllegalArgumentException("密钥格式无效");
      int extra = text.length() - pad;
      if (!(extra == 1 || extra == 3 || extra == 4 || extra == 6))
        throw new IllegalArgumentException("密钥格式无效");
      text = text.substring(0, pad);
    }
    if (text.isEmpty()
        || text.length() % 8 == 1
        || text.length() % 8 == 3
        || text.length() % 8 == 6) throw new IllegalArgumentException("密钥格式无效");
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    int value = 0, bits = 0;
    for (int i = 0; i < text.length(); i++) {
      int index = ALPHABET.indexOf(text.charAt(i));
      if (index < 0) throw new IllegalArgumentException("密钥格式无效");
      value = (value << 5) | index;
      bits += 5;
      if (bits >= 8) {
        bits -= 8;
        out.write((value >> bits) & 255);
      }
    }
    if ((value & ((1 << bits) - 1)) != 0 || out.size() > 1024)
      throw new IllegalArgumentException("密钥格式无效");
    return out.toByteArray();
  }

  public static String base32(byte[] raw) {
    StringBuilder out = new StringBuilder();
    int value = 0, bits = 0;
    for (byte item : raw) {
      value = (value << 8) | (item & 255);
      bits += 8;
      while (bits >= 5) {
        bits -= 5;
        out.append(ALPHABET.charAt((value >> bits) & 31));
      }
    }
    if (bits > 0) out.append(ALPHABET.charAt((value << (5 - bits)) & 31));
    return out.toString();
  }
}
