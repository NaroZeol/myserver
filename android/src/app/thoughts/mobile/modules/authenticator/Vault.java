package app.thoughts.mobile.modules.authenticator;

import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.JSONArray;
import org.json.JSONObject;

/** Mutable only on the Activity thread while unlocked. */
public final class Vault {
  private static final int MAX_LOCAL = VaultCrypto.MAX_PLAIN + 8192;
  public final List<OtpAccount> accounts = new ArrayList<>();
  public byte[] key, salt;
  public String revision = UUID.randomUUID().toString(), server = "";

  public byte[] accountsJson() throws Exception {
    JSONArray array = new JSONArray();
    for (OtpAccount entry : accounts) array.put(entry.json());
    byte[] data =
        new JSONObject()
            .put("version", 1)
            .put("accounts", array)
            .toString()
            .getBytes(StandardCharsets.UTF_8);
    if (accounts.size() > OtpImport.MAX_ACCOUNTS || data.length > VaultCrypto.MAX_PLAIN) {
      Arrays.fill(data, (byte) 0);
      throw new IllegalArgumentException("最多保存 200 个账户，或 64 KB 账户数据");
    }
    return data;
  }

  public byte[] localJson() throws Exception {
    byte[] plain = accountsJson();
    try {
      JSONObject local = new JSONObject(new String(plain, StandardCharsets.UTF_8));
      local
          .put("key", VaultCrypto.encode(key))
          .put("salt", VaultCrypto.encode(salt))
          .put("revision", revision)
          .put("server", server);
      byte[] encoded = local.toString().getBytes(StandardCharsets.UTF_8);
      if (encoded.length > MAX_LOCAL) {
        Arrays.fill(encoded, (byte) 0);
        throw new IllegalArgumentException("本地验证器容量已满");
      }
      return encoded;
    } finally {
      Arrays.fill(plain, (byte) 0);
    }
  }

  /** Keep a restored HOTP credential at or above the counter already used on this device. */
  void preserveHotpCounters(List<OtpAccount> restored) {
    for (OtpAccount incoming : restored) {
      if (!incoming.type.equals("hotp")) continue;
      for (OtpAccount existing : accounts)
        if (incoming.sameCredential(existing))
          incoming.counter = Math.max(incoming.counter, existing.counter);
    }
  }

  public static Vault accountsFromJson(byte[] plain) throws Exception {
    Vault result = new Vault();
    try {
      if (plain.length > MAX_LOCAL) throw new Exception();
      JSONObject data = new JSONObject(new String(plain, StandardCharsets.UTF_8));
      if (data.getInt("version") != 1) throw new Exception();
      JSONArray list = data.getJSONArray("accounts");
      if (list.length() > OtpImport.MAX_ACCOUNTS) throw new Exception();
      Set<String> ids = new HashSet<>();
      for (int i = 0; i < list.length(); i++) {
        OtpAccount a = OtpAccount.fromJson(list.getJSONObject(i));
        if (!ids.add(a.id)) {
          a.destroy();
          throw new Exception();
        }
        result.accounts.add(a);
      }
      return result;
    } catch (Exception error) {
      result.destroy();
      throw new IllegalArgumentException("备份账户数据无效");
    }
  }

  public static Vault localFromJson(byte[] plain) throws Exception {
    Vault result = accountsFromJson(plain);
    try {
      JSONObject data = new JSONObject(new String(plain, StandardCharsets.UTF_8));
      result.key = VaultCrypto.decode(data.getString("key"), 32, 32);
      result.salt = VaultCrypto.decode(data.getString("salt"), 16, 16);
      result.revision = data.getString("revision");
      result.server = data.optString("server", "");
      return result;
    } catch (Exception error) {
      result.destroy();
      throw error;
    }
  }

  public void destroy() {
    for (OtpAccount a : accounts) a.destroy();
    accounts.clear();
    if (key != null) Arrays.fill(key, (byte) 0);
    if (salt != null) Arrays.fill(salt, (byte) 0);
    key = null;
    salt = null;
  }
}
