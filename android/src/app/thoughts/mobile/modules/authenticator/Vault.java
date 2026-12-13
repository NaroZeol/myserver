package app.thoughts.mobile.modules.authenticator;

import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.JSONArray;
import org.json.JSONObject;

/** Mutable only on the Activity thread while unlocked. */
public final class Vault {
  private static final int MAX_LOCAL = VaultCrypto.MAX_PLAIN + 8192;
  public final List<OtpAccount> accounts = new ArrayList<>();
  public final List<SecretEntry> secrets = new ArrayList<>();
  public final List<BankCard> cards = new ArrayList<>();
  public final List<IdDocument> documents = new ArrayList<>();
  public byte[] key, salt;
  public String revision = UUID.randomUUID().toString(), server = "";

  public byte[] accountsJson() throws Exception {
    JSONArray array = new JSONArray();
    for (OtpAccount entry : accounts) array.put(entry.json());
    JSONObject root = new JSONObject().put("version", 1).put("accounts", array);
    if (!secrets.isEmpty()) {
      JSONArray secretArray = new JSONArray();
      for (SecretEntry entry : secrets) secretArray.put(entry.json());
      root.put("secrets", secretArray);
    }
    if (!cards.isEmpty()) {
      JSONArray cardArray = new JSONArray();
      for (BankCard card : cards) cardArray.put(card.json());
      root.put("cards", cardArray);
    }
    if (!documents.isEmpty()) {
      JSONArray docArray = new JSONArray();
      for (IdDocument doc : documents) docArray.put(doc.json());
      root.put("documents", docArray);
    }
    byte[] data = root.toString().getBytes(StandardCharsets.UTF_8);
    if (accounts.size() > OtpImport.MAX_ACCOUNTS
        || secrets.size() > SecretEntry.MAX_ENTRIES
        || cards.size() > BankCard.MAX_CARDS
        || documents.size() > IdDocument.MAX_DOCS
        || data.length > VaultCrypto.MAX_PLAIN) {
      Arrays.fill(data, (byte) 0);
      throw new IllegalArgumentException("最多保存 200 个账户、200 条凭据、100 张卡与 100 份证件，或 64 KB 数据");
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
      Set<String> cardIds = new HashSet<>();
      JSONArray cardList = data.optJSONArray("cards");
      if (cardList != null) {
        if (cardList.length() > BankCard.MAX_CARDS) throw new Exception();
        for (int i = 0; i < cardList.length(); i++) {
          BankCard c = BankCard.fromJson(cardList.getJSONObject(i));
          if (!cardIds.add(c.id)) {
            c.destroy();
            throw new Exception();
          }
          result.cards.add(c);
        }
      }
      JSONArray docList = data.optJSONArray("documents");
      if (docList != null) {
        if (docList.length() > IdDocument.MAX_DOCS) throw new Exception();
        Set<String> docIds = new HashSet<>();
        for (int i = 0; i < docList.length(); i++) {
          IdDocument d = IdDocument.fromJson(docList.getJSONObject(i));
          if (!docIds.add(d.id)) {
            d.destroy();
            throw new Exception();
          }
          result.documents.add(d);
        }
      }
      JSONArray secretList = data.optJSONArray("secrets");
      if (secretList != null) {
        if (secretList.length() > SecretEntry.MAX_ENTRIES) throw new Exception();
        Set<String> secretIds = new HashSet<>();
        for (int i = 0; i < secretList.length(); i++) {
          SecretEntry s = SecretEntry.fromJson(secretList.getJSONObject(i));
          if (!secretIds.add(s.id)) {
            s.destroy();
            throw new Exception();
          }
          List<BankCard> migrated = BankCard.fromLegacySecretEntry(s);
          if (migrated != null && result.cards.size() + migrated.size() <= BankCard.MAX_CARDS) {
            for (BankCard mc : migrated) {
              if (!cardIds.add(mc.id)) {
                mc.destroy();
                throw new Exception();
              }
              result.cards.add(mc);
            }
            s.destroy();
          } else {
            if (migrated != null) for (BankCard mc : migrated) mc.destroy();
            result.secrets.add(s);
          }
        }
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
    for (SecretEntry s : secrets) s.destroy();
    secrets.clear();
    for (BankCard c : cards) c.destroy();
    cards.clear();
    for (IdDocument d : documents) d.destroy();
    documents.clear();
    if (key != null) Arrays.fill(key, (byte) 0);
    if (salt != null) Arrays.fill(salt, (byte) 0);
    key = null;
    salt = null;
  }
}
