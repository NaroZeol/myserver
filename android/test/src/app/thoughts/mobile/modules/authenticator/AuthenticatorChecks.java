package app.thoughts.mobile.modules.authenticator;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.JSONObject;

/** Public RFC vectors and synthetic keys only; no personal authenticator data. */
public final class AuthenticatorChecks {
  private static void check(boolean value, String message) {
    if (!value) throw new AssertionError(message);
  }

  private interface Checked {
    void run() throws Exception;
  }

  private static void rejects(Checked code) throws Exception {
    boolean failed = false;
    try {
      code.run();
    } catch (Exception expected) {
      failed = true;
    }
    check(failed, "invalid input accepted");
  }

  private static byte[] bytes(String text) {
    return text.getBytes(StandardCharsets.US_ASCII);
  }

  private static byte[] join(byte[]... chunks) {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    for (byte[] c : chunks) out.write(c, 0, c.length);
    return out.toByteArray();
  }

  private static byte[] num(int tag, long value) {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    out.write(tag << 3);
    do {
      int b = (int) (value & 127);
      value >>>= 7;
      out.write(value == 0 ? b : b | 128);
    } while (value != 0);
    return out.toByteArray();
  }

  private static byte[] field(int tag, byte[] value) {
    byte[] length = num(tag, value.length);
    length[0] = (byte) ((tag << 3) | 2);
    return join(length, value);
  }

  private static byte[] account(String name, int type, long counter) {
    return join(
        field(1, bytes("12345678901234567890")),
        field(2, name.getBytes(StandardCharsets.UTF_8)),
        field(3, bytes("Example")),
        num(4, 1),
        num(5, 1),
        num(6, type),
        num(7, counter));
  }

  private static String migration(int size, int index, int batch, String name) {
    byte[] raw =
        join(field(1, account(name, 2, 0)), num(2, 1), num(3, size), num(4, index), num(5, batch));
    return "otpauth-migration://offline?data=" + Base64.getEncoder().encodeToString(raw);
  }

  public static void run() throws Exception {
    MigrationCompatibilityChecks.run();
    snapshotRestoreKeepsCountersAndOrder();
    secretVaultRoundtripAndWipe();
    bankCardVaultRoundtripMigrationAndWipe();
    emvNfcReaderAndCardBrand();
    byte[] key = bytes("12345678901234567890");
    String[] hotp = {
      "755224", "287082", "359152", "969429", "338314", "254676", "287922", "162583", "399871",
      "520489"
    };
    for (int i = 0; i < hotp.length; i++)
      check(hotp[i].equals(Otp.code(key, "SHA1", 6, i)), "RFC 4226 counter " + i);
    long[] times = {59, 1111111109, 1111111111, 1234567890, 2000000000, 20000000000L};
    String[][] expected = {
      {"94287082", "07081804", "14050471", "89005924", "69279037", "65353130"},
      {"46119246", "68084774", "67062674", "91819424", "90698825", "77737706"},
      {"90693936", "25091201", "99943326", "93441116", "38618901", "47863826"}
    };
    String[] algorithms = {"SHA1", "SHA256", "SHA512"};
    for (int n = 0; n < 3; n++) {
      int length = n == 0 ? 20 : n == 1 ? 32 : 64;
      byte[] secret = new byte[length];
      for (int i = 0; i < length; i++) secret[i] = key[i % key.length];
      for (int i = 0; i < times.length; i++)
        check(
            expected[n][i].equals(Otp.code(secret, algorithms[n], 8, times[i] / 30)),
            "RFC 6238 " + algorithms[n]);
    }
    check(Arrays.equals(key, Otp.base32(Otp.base32(key))), "base32 roundtrip");
    check(Arrays.equals(bytes("f"), Otp.base32("MY======")), "base32 padding");
    for (String invalid : new String[] {"MZ", "M", "M!======", "MY=====", "MY======A", ""})
      rejects(() -> Otp.base32(invalid));
    OtpImport.Part ordinary =
        OtpImport.parse(
            "otpauth://totp/Example:a%2Bb%40example.com?secret="
                + Otp.base32(key)
                + "&issuer=Example&algorithm=SHA256&digits=8&period=60");
    OtpAccount parsed = ordinary.accounts.get(0);
    check(
        parsed.name.equals("a+b@example.com")
            && parsed.issuer.equals("Example")
            && parsed.digits == 8
            && parsed.period == 60
            && parsed.algorithm.equals("SHA256"),
        "Key URI fields");
    ordinary.destroy();
    OtpImport.Part counter =
        OtpImport.parse("otpauth://hotp/Example:alice?secret=" + Otp.base32(key) + "&counter=42");
    check(counter.accounts.get(0).counter == 42, "HOTP URI");
    counter.destroy();
    for (String invalid :
        new String[] {
          "https://example.com",
          "otpauth://totp/a?secret=MY&secret=MY",
          "otpauth://hotp/a?secret=MY",
          "otpauth://totp/a?secret=MY&digits=7",
          "otpauth://totp/a?secret=MY&algorithm=MD5",
          "otpauth-migration://offline?data=////"
        }) rejects(() -> OtpImport.parse(invalid));
    OtpImport.Batch batch = new OtpImport.Batch();
    String first = migration(2, 0, 123, "alice"), second = migration(2, 1, 123, "bob");
    batch.add(OtpImport.parse(second));
    check(!batch.complete(), "partial batch");
    rejects(() -> batch.take());
    batch.add(OtpImport.parse(second));
    check(batch.received() == 1, "repeated scan");
    rejects(() -> batch.add(OtpImport.parse(migration(2, 0, 124, "other"))));
    check(batch.received() == 1, "mixed batch preserved");
    batch.add(OtpImport.parse(first));
    check(batch.complete(), "out-of-order batch");
    List<OtpAccount> imported = batch.take();
    check(imported.size() == 2 && imported.get(0).name.equals("alice"), "batch ordering");
    for (OtpAccount a : imported) a.destroy();
    // Omitted proto3 enums use the documented compatibility defaults.
    String defaults =
        "otpauth-migration://offline?data="
            + Base64.getEncoder()
                .encodeToString(field(1, join(field(1, key), field(2, bytes("a")))));
    OtpImport.Part defaultPart = OtpImport.parse(defaults);
    check(
        defaultPart.accounts.get(0).type.equals("totp") && defaultPart.accounts.get(0).digits == 6,
        "migration defaults");
    defaultPart.destroy();
    byte[] unsupported = join(field(1, join(field(1, key), field(2, bytes("a")), num(4, 4))));
    rejects(
        () ->
            OtpImport.parse(
                "otpauth-migration://offline?data="
                    + Base64.getEncoder().encodeToString(unsupported)));
    OtpAccount existing = OtpAccount.create("Example", "alice", key, "hotp", "SHA1", 6, 30, 50);
    OtpAccount older = OtpAccount.create("Example", "alice", key, "hotp", "SHA1", 6, 30, 20);
    OtpAccount newer = OtpAccount.create("Example", "alice", key, "hotp", "SHA1", 6, 30, 80);
    check(
        new ImportPlan(Collections.singletonList(existing), Collections.singletonList(older))
            .choices.isEmpty(),
        "HOTP never rewinds");
    ImportPlan advance =
        new ImportPlan(Collections.singletonList(existing), Collections.singletonList(newer));
    check(
        advance.choices.size() == 1
            && advance.choices.get(0).counter == 80
            && existing.counter == 50,
        "HOTP confirmation before advance");
    check(
        new ImportPlan(Collections.emptyList(), Arrays.asList(older, newer)).choices.size() == 1
            && older.counter == 80,
        "HOTP dedup preserves largest counter");
    existing.destroy();
    older.destroy();
    newer.destroy();
    byte[] salt = VaultCrypto.random(16);
    char[] password = "synthetic recovery password".toCharArray();
    byte[] derived = VaultCrypto.derive(password, salt);
    Vault vault = new Vault();
    vault.key = derived.clone();
    vault.salt = salt.clone();
    vault.accounts.add(OtpAccount.create("Example", "alice", key, "totp", "SHA1", 6, 30, 0));
    byte[] plain = vault.accountsJson();
    JSONObject encrypted = VaultCrypto.seal(plain, derived, salt);
    JSONObject again = VaultCrypto.seal(plain, derived, salt);
    check(!encrypted.getString("nonce").equals(again.getString("nonce")), "unique GCM nonce");
    check(
        !encrypted.toString().contains("alice") && !encrypted.toString().contains(Otp.base32(key)),
        "opaque backup");
    check(Arrays.equals(plain, VaultCrypto.open(encrypted, derived)), "backup decrypt");
    byte[] restoredKey = VaultCrypto.derive(password, VaultCrypto.salt(encrypted));
    Vault recovered = Vault.accountsFromJson(VaultCrypto.open(encrypted, restoredKey));
    check(recovered.accounts.get(0).code(59).equals("287082"), "new-phone recovery");
    byte[] wrong = VaultCrypto.derive("这是仅用于测试的备份口令12".toCharArray(), new byte[16]);
    StringBuilder vector = new StringBuilder();
    for (byte b : wrong) vector.append(String.format(java.util.Locale.ROOT, "%02x", b & 255));
    check(
        vector
            .toString()
            .equals("4d0c0d0ab86513b6a6cce9cb7b4cbdb7983ed383b724994e48b0585b4d3393d9"),
        "UTF-8 passphrase portability");
    rejects(() -> VaultCrypto.open(encrypted, wrong));
    JSONObject tampered = new JSONObject(encrypted.toString());
    byte[] data = VaultCrypto.decode(tampered.getString("ciphertext"), 16, 70000);
    data[0] ^= 1;
    tampered.put("ciphertext", VaultCrypto.encode(data));
    rejects(() -> VaultCrypto.open(tampered, derived));
    JSONObject kdf = new JSONObject(encrypted.toString()).put("iterations", 1);
    rejects(() -> VaultCrypto.open(kdf, derived));
    byte[] local = vault.localJson();
    Vault reopened = Vault.localFromJson(local);
    check(
        reopened.accounts.size() == 1 && Arrays.equals(reopened.key, derived),
        "local document roundtrip");
    Vault dense = new Vault();
    dense.key = new byte[32];
    dense.salt = new byte[16];
    String longName = new String(new char[200]).replace('\0', 'x');
    while (dense.accountsJson().length < VaultCrypto.MAX_PLAIN - 1024)
      dense.accounts.add(OtpAccount.create(longName, longName, key, "totp", "SHA1", 6, 30, 0));
    dense.server = new String(new char[5000]).replace('\0', 's');
    byte[] denseLocal = dense.localJson();
    check(denseLocal.length > VaultCrypto.MAX_PLAIN + 1024, "local metadata boundary fixture");
    Vault denseRead = Vault.localFromJson(denseLocal);
    check(
        denseRead.accounts.size() == dense.accounts.size(),
        "near-capacity local vault remains readable with server metadata");
    dense.server = new String(new char[20000]).replace('\0', 's');
    rejects(() -> dense.localJson());
    denseRead.destroy();
    dense.destroy();
    Arrays.fill(denseLocal, (byte) 0);
    vault.destroy();
    recovered.destroy();
    reopened.destroy();
    Arrays.fill(password, '\0');
    Arrays.fill(plain, (byte) 0);
    Arrays.fill(local, (byte) 0);
    Arrays.fill(derived, (byte) 0);
    Arrays.fill(restoredKey, (byte) 0);
    Arrays.fill(wrong, (byte) 0);
  }

  private static void snapshotRestoreKeepsCountersAndOrder() throws Exception {
    Vault current = new Vault();
    Vault older = new Vault();
    Vault recovered = null;
    byte[] wire = null;
    byte[] key = bytes("12345678901234567890");
    try {
      current.accounts.add(OtpAccount.create("Example", "current", key, "hotp", "SHA1", 6, 30, 8));
      older.accounts.add(OtpAccount.create("Other", "first", bytes("0123456789"), "totp", "SHA1", 6, 30, 0));
      older.accounts.add(OtpAccount.create("Example", "old label", key, "hotp", "SHA1", 6, 30, 2));
      wire = older.accountsJson();
      recovered = Vault.accountsFromJson(wire);
      current.preserveHotpCounters(recovered.accounts);
      check(recovered.accounts.get(0).name.equals("first")
          && recovered.accounts.get(1).name.equals("old label"), "snapshot account order and labels");
      check(recovered.accounts.get(1).counter == 8, "snapshot replacement cannot rewind HOTP");
      check(older.accounts.get(1).counter == 2, "saved snapshot remains immutable");
    } finally {
      if (wire != null) Arrays.fill(wire, (byte) 0);
      Arrays.fill(key, (byte) 0);
      current.destroy();
      older.destroy();
      if (recovered != null) recovered.destroy();
    }
  }

  private static void secretVaultRoundtripAndWipe() throws Exception {
    Vault vault = new Vault();
    Vault recovered = null;
    Vault localReopened = null;
    byte[] salt = VaultCrypto.random(16);
    char[] password = "synthetic recovery password".toCharArray();
    byte[] derived = VaultCrypto.derive(password, salt);
    byte[] wire = null;
    byte[] localWire = null;
    try {
      vault.key = derived.clone();
      vault.salt = salt.clone();
      List<SecretEntry.CheckItem> codes = SecretEntry.parseChecklist("aaaa-1111\nbbbb-2222\n");
      codes.get(0).used = true;
      List<char[]> words = SecretEntry.parseWords("alpha bravo charlie delta");
      List<SecretEntry.KvRow> cardRows =
          Arrays.asList(
              new SecretEntry.KvRow("卡号", "62220001".toCharArray(), true),
              new SecretEntry.KvRow("安全码", "342".toCharArray(), true));
      List<SecretEntry.Field> fields =
          Arrays.asList(
              SecretEntry.Field.secret("主密钥", "master-key-xyz".toCharArray()),
              SecretEntry.Field.checklist("恢复码", codes),
              SecretEntry.Field.words("助记词", words),
              SecretEntry.Field.kv("卡证", cardRows),
              SecretEntry.Field.block(
                  "私钥", "-----BEGIN KEY-----\nabc\n-----END KEY-----".toCharArray()));
      SecretEntry entry = SecretEntry.create("card", "GitHub Recovery", "user@example.com", fields);
      for (SecretEntry.CheckItem c : codes) c.destroy();
      for (char[] w : words) Arrays.fill(w, '\0');
      for (SecretEntry.KvRow r : cardRows) r.destroy();
      for (SecretEntry.Field f : fields) f.destroy();

      vault.secrets.add(entry);
      check(entry.matches("github") && !entry.matches("master-key-xyz"), "search matches metadata only");
      check(entry.fields.get(1).copyValue().equals("bbbb-2222"), "checklist copy prefers unused codes");

      wire = vault.accountsJson();
      JSONObject envelope = VaultCrypto.seal(wire, derived, salt);
      check(
          !envelope.toString().contains("master-key-xyz")
              && !envelope.toString().contains("charlie")
              && !envelope.toString().contains("62220001"),
          "opaque recovery secret backup");
      recovered = Vault.accountsFromJson(VaultCrypto.open(envelope, derived));
      check(recovered.secrets.size() == 1, "secret entry recovered");
      SecretEntry got = recovered.secrets.get(0);
      check("card".equals(got.icon), "secret icon preserved");
      check(got.sameContent(entry), "secret fields preserved across backup");
      check(got.fields.get(1).items.get(0).used && !got.fields.get(1).items.get(1).used, "checklist used flag preserved");
      check(got.fields.get(2).word(2).equals("charlie"), "word list order preserved");
      check("安全码".equals(got.fields.get(3).rows.get(1).key) && "342".equals(got.fields.get(3).rows.get(1).text()), "kv card cvv preserved");
      check(got.fields.get(4).lineCount() == 3, "block line count preserved");

      localWire = vault.localJson();
      localReopened = Vault.localFromJson(localWire);
      check(localReopened.secrets.get(0).sameContent(entry), "local json secret roundtrip");

      vault.destroy();
      check(vault.secrets.isEmpty() && entry.fields.isEmpty(), "vault destroy wipes secrets");
    } finally {
      if (wire != null) Arrays.fill(wire, (byte) 0);
      if (localWire != null) Arrays.fill(localWire, (byte) 0);
      Arrays.fill(password, '\0');
      Arrays.fill(derived, (byte) 0);
      vault.destroy();
      if (recovered != null) recovered.destroy();
      if (localReopened != null) localReopened.destroy();
    }
  }

  public static void bankCardVaultRoundtripMigrationAndWipe() throws Exception {
    Vault vault = new Vault();
    Vault recovered = null;
    Vault localReopened = null;
    Vault migratedVault = null;
    byte[] salt = VaultCrypto.random(16);
    char[] password = "synthetic recovery password".toCharArray();
    byte[] derived = VaultCrypto.derive(password, salt);
    byte[] wire = null;
    byte[] localWire = null;
    byte[] legacyWire = null;
    try {
      vault.key = derived.clone();
      vault.salt = salt.clone();
      List<SecretEntry.KvRow> extras =
          Collections.singletonList(
              new SecretEntry.KvRow("账单日", "15".toCharArray(), false));
      BankCard card =
          BankCard.create(
              "HSBC Pulse",
              "hsbc",
              "unionpay",
              "HKD",
              "6214430000001234".toCharArray(),
              "08/29".toCharArray(),
              "456".toCharArray(),
              "123456".toCharArray(),
              "13800138000".toCharArray(),
              extras);
      for (SecretEntry.KvRow r : extras) r.destroy();

      check(card.matches("hsbc") && card.matches("1234") && card.matches("账单日"), "card metadata match");
      check(
          !card.matches("6214430000001234") && !card.matches("456") && !card.matches("123456"),
          "card secrets excluded from search");

      vault.cards.add(card);
      wire = vault.accountsJson();
      JSONObject envelope = VaultCrypto.seal(wire, derived, salt);
      check(
          !envelope.toString().contains("6214430000001234")
              && !envelope.toString().contains("456")
              && !envelope.toString().contains("123456"),
          "opaque card backup");
      recovered = Vault.accountsFromJson(VaultCrypto.open(envelope, derived));
      check(recovered.cards.size() == 1, "bank card recovered");
      check(recovered.cards.get(0).sameContent(card), "bank card fields preserved across backup");

      localWire = vault.localJson();
      localReopened = Vault.localFromJson(localWire);
      check(localReopened.cards.get(0).sameContent(card), "local json card roundtrip");

      // Legacy pure-card SecretEntry migrates transparently into Vault.cards on load.
      Vault legacy = new Vault();
      List<SecretEntry.KvRow> legacyRows =
          Arrays.asList(
              new SecretEntry.KvRow("卡号", "6225880123456783".toCharArray(), true),
              new SecretEntry.KvRow("有效期", "11/28".toCharArray(), false),
              new SecretEntry.KvRow("安全码", "789".toCharArray(), true),
              new SecretEntry.KvRow("PIN", "654321".toCharArray(), true),
              new SecretEntry.KvRow("手机", "13900139000".toCharArray(), false),
              new SecretEntry.KvRow("币种", "CNY".toCharArray(), false));
      SecretEntry legacyEntry =
          SecretEntry.create(
              "card",
              "CMB",
              "salary",
              Collections.singletonList(SecretEntry.Field.kv("卡证", legacyRows)));
      for (SecretEntry.KvRow r : legacyRows) r.destroy();
      legacy.secrets.add(legacyEntry);
      legacyWire = legacy.accountsJson();
      legacy.destroy();
      migratedVault = Vault.accountsFromJson(legacyWire);
      check(migratedVault.secrets.isEmpty() && migratedVault.cards.size() == 1, "legacy pure card migrated");
      BankCard mc = migratedVault.cards.get(0);
      check(
          "CMB".equals(mc.title)
              && "6225880123456783".equals(mc.pan())
              && "11/28".equals(mc.expiry())
              && "789".equals(mc.cvv())
              && "654321".equals(mc.pin())
              && "13900139000".equals(mc.phone())
              && mc.extras.size() == 1
              && "CNY".equals(mc.extras.get(0).text()),
          "migrated card fields preserved");

      vault.destroy();
      check(vault.cards.isEmpty() && card.cleanPan().isEmpty(), "vault destroy wipes cards");
    } finally {
      if (wire != null) Arrays.fill(wire, (byte) 0);
      if (localWire != null) Arrays.fill(localWire, (byte) 0);
      if (legacyWire != null) Arrays.fill(legacyWire, (byte) 0);
      Arrays.fill(password, '\0');
      Arrays.fill(derived, (byte) 0);
      vault.destroy();
      if (recovered != null) recovered.destroy();
      if (localReopened != null) localReopened.destroy();
      if (migratedVault != null) migratedVault.destroy();
    }
  }

  private static byte[] hexBytes(String hex) {
    String clean = hex.replaceAll("\\s+", "");
    byte[] out = new byte[clean.length() / 2];
    for (int i = 0; i < out.length; i++) {
      out[i] = (byte) Integer.parseInt(clean.substring(i * 2, i * 2 + 2), 16);
    }
    return out;
  }

  public static void emvNfcReaderAndCardBrand() throws Exception {
    // 1. UnionPay PBOC: PPSE -> SELECT A000000333010101 -> PDOL -> GPO Format 1 (80) -> READ RECORD
    EmvNfcReader.CardData unionPay =
        EmvNfcReader.read(
            cmd -> {
              if (cmd.length > 5 && cmd[1] == (byte) 0xA4) {
                if (cmd[4] == 0x0E) {
                  // PPSE response with 61 -> 4F A000000333010101
                  return hexBytes("6F21840E325041592E5359532E4444463031A50FBF0C0C610A4F08A0000003330101019000");
                }
                // AID SELECT FCI with PDOL 9F38 (9F66 4B, 9F7A 1B, 9F02 6B)
                return hexBytes("6F188408A000000333010101A50C9F38099F66049F7A019F02069000");
              }
              if (cmd[1] == (byte) 0xA8) {
                // GPO Format 1 (tag 80): AIP 2000 + AFL 08 01 01 00 (SFI 1, rec 1..1)
                return hexBytes("80062000080101009000");
              }
              if (cmd[1] == (byte) 0xB2 && cmd[2] == 0x01 && cmd[3] == 0x0C) {
                // 70 record with 5A (6225880123456783) and 5F24 (311231 -> 12/31)
                return hexBytes("70105A0862258801234567835F24033112319000");
              }
              return hexBytes("6A82");
            });
    check("6225880123456783".equals(unionPay.pan), "UnionPay PAN read");
    check("12/31".equals(unionPay.expiry), "UnionPay expiry read");
    check("unionpay".equals(unionPay.network) && "银联借记卡".equals(unionPay.label), "UnionPay label");

    // 2. Visa qVSDC: PPSE -> SELECT Visa AID -> GPO Format 2 (77) returning Track 2 (57) directly
    EmvNfcReader.CardData visa =
        EmvNfcReader.read(
            cmd -> {
              if (cmd[1] == (byte) 0xA4 && cmd[4] == 0x0E) {
                return hexBytes("6F1E840E325041592E5359532E4444463031BF0C0B61094F07A00000000310109000");
              }
              if (cmd[1] == (byte) 0xA4) {
                return hexBytes("6F0DA50B50095649534120434152449000");
              }
              if (cmd[1] == (byte) 0xA8) {
                // Tag 57 Track 2: 4111111111111111 D 2807 ...
                return hexBytes("770E570C4111111111111111D28071019000");
              }
              return hexBytes("6A82");
            });
    check("4111111111111111".equals(visa.pan), "Visa Track 2 PAN read");
    check("07/28".equals(visa.expiry), "Visa Track 2 expiry read");
    check("visa".equals(visa.network), "Visa network detected");

    // 3. Mastercard: PPSE unsupported (6A82) -> fallback AID A0000000041010 -> GPO 6985 -> direct SFI 1 rec 1 Tag 9F6B
    EmvNfcReader.CardData mc =
        EmvNfcReader.read(
            cmd -> {
              if (cmd[1] == (byte) 0xA4) {
                if (cmd[4] == 0x07 && cmd[5] == (byte) 0xA0 && cmd[9] == 0x04 && cmd[10] == 0x10) {
                  return hexBytes("6F0CA50A9F12074D4320434152449000");
                }
                return hexBytes("6A82");
              }
              if (cmd[1] == (byte) 0xA8) return hexBytes("6985");
              if (cmd[1] == (byte) 0xB2 && cmd[2] == 0x01 && cmd[3] == 0x0C) {
                return hexBytes("700E9F6B0B5500000000000004D300419000");
              }
              return hexBytes("6A82");
            });
    check("5500000000000004".equals(mc.pan), "Mastercard fallback PAN read");
    check("04/30".equals(mc.expiry), "Mastercard fallback expiry read");
    check("mastercard".equals(mc.network), "Mastercard network detected");

    // 4. Public bank BIN & finance catalog alignment detection
    CardBrand.Style cmb = CardBrand.detect("6225880123456783", "", "");
    check("招商银行".equals(cmb.bankName) && "cmb".equals(cmb.iconId) && "unionpay".equals(cmb.network), "CMB BIN detected");
    CardBrand.Style cmbVisa = CardBrand.detect("4392250000000000", "", "");
    check("招商银行".equals(cmbVisa.bankName) && "visa".equals(cmbVisa.network), "CMB Visa BIN detected");
    CardBrand.Style boc = CardBrand.detect("6216610000000000", "", "");
    check("中国银行".equals(boc.bankName) && "boc".equals(boc.iconId), "BOC BIN detected");
    CardBrand.Style bochk = CardBrand.detect("5350750000000000", "", "");
    check("中银香港".equals(bochk.bankName) && "bochk".equals(bochk.iconId), "BOCHK BIN detected");
    CardBrand.Style hsbcHk = CardBrand.detect("6214430000000000", "", "");
    check("汇丰银行".equals(hsbcHk.bankName) && "hsbc".equals(hsbcHk.iconId), "HSBC HK BIN detected");
    CardBrand.Style zaBank = CardBrand.detect("4427510000000000", "", "");
    check("众安银行".equals(zaBank.bankName) && "zabank".equals(zaBank.iconId) && "visa".equals(zaBank.network), "ZA Bank BIN detected");
    CardBrand.Style zaTitle = CardBrand.detect("", "众安 ZA Card", "");
    check("众安银行".equals(zaTitle.bankName) && "zabank".equals(zaTitle.iconId), "ZA Bank title alias detected");
    CardBrand.Style hsbcTitle = CardBrand.detect("", "香港汇丰 Pulse", "");
    check("汇丰银行".equals(hsbcTitle.bankName) && "hsbc".equals(hsbcTitle.iconId), "HK HSBC title alias detected");
    CardBrand.Style explicitZa = CardBrand.detect(null, "zabank", "4000000000000000", "", "");
    check("众安银行".equals(explicitZa.bankName) && "zabank".equals(explicitZa.iconId), "Explicit bankId override respected");
    check("08/29".equals(CardBrand.formatExpiryInput("0829")), "expiry auto-formatted");
    check("08".equals(CardBrand.formatExpiryInput("08/")), "expiry trailing slash stripped");

    // 5. Unified card PAN masking preserves grouping and last 4 digits
    check(
        "•••• •••• •••• 6783".equals(CardBrand.formatPan("6225880123456783", true)),
        "16-digit masked PAN keeps last 4");
    check(
        "6225 8801 2345 6783".equals(CardBrand.formatPan("6225880123456783", false)),
        "16-digit unmasked PAN grouped cleanly");
    check(
        "•••• •••• •••• •••9 012".equals(CardBrand.formatPan("6216610123456789012", true)),
        "19-digit masked PAN matches grouping");
    check(
        "6216 6101 2345 6789 012".equals(CardBrand.formatPan("6216610123456789012", false)),
        "19-digit unmasked PAN grouped cleanly");

    // 6. Identity documents in Vault & ICAO 9303 MRZ parsing
    byte[] scanKey = new byte[32];
    byte[] scanNonce = new byte[12];
    Arrays.fill(scanKey, (byte) 0x5A);
    Arrays.fill(scanNonce, (byte) 0x2B);
    StringBuilder fakeSha = new StringBuilder();
    for (int i = 0; i < 64; i++) fakeSha.append('a');
    IdDocument.ScanAttachment scanAtt =
        new IdDocument.ScanAttachment(
            "00000000-0000-0000-0000-000000000099",
            "资料页",
            fakeSha.toString(),
            2048,
            2076,
            1200,
            800,
            scanKey,
            scanNonce);
    IdDocument doc =
        IdDocument.create(
            IdDocument.KIND_PASSPORT,
            "中国护照",
            "张三",
            "ZHANG SAN",
            "2020-05-01",
            "2030-05-01",
            "CHN",
            "1990-01-02",
            "Backup note",
            "E12345678".toCharArray(),
            Collections.singletonList(
                new SecretEntry.KvRow("签发地", "北京".toCharArray(), false)),
            Collections.singletonList(scanAtt));
    Vault docVault = new Vault();
    docVault.documents.add(doc);
    Vault restoredDocVault = Vault.accountsFromJson(docVault.accountsJson());
    check(restoredDocVault.documents.size() == 1, "document persisted in Vault JSON");
    IdDocument restoredDoc = restoredDocVault.documents.get(0);
    check(
        "E12345678".equals(restoredDoc.number())
            && "ZHANG SAN".equals(restoredDoc.holderEn)
            && restoredDoc.scans.size() == 1
            && "资料页".equals(restoredDoc.scans.get(0).label)
            && Arrays.equals(restoredDoc.scans.get(0).mediaKey(), scanKey),
        "document fields and scan key preserved across JSON roundtrip");
    check(
        "•••• 5678".equals(IdDocument.formatNumber("E12345678", true))
            && "110101 19900101 1234".equals(IdDocument.formatNumber("110101199001011234", false)),
        "document number masking and ID grouping");
    check("已过期".equals(IdDocument.create(
        IdDocument.KIND_ID_CARD,
        "旧身份证",
        "张三",
        "",
        "",
        "2020-01-01",
        "",
        "",
        "",
        "110101199001011234".toCharArray(),
        null,
        null).expiryBadge(System.currentTimeMillis())),
        "expired document detected");
    docVault.destroy();
    restoredDocVault.destroy();
    check(docVault.documents.isEmpty() && doc.cleanNumber().isEmpty(), "vault destroy wipes documents");

    MrzParser.Result td3 =
        MrzParser.parse(
            "P<CHNZHANG<<SAN<<<<<<<<<<<<<<<<<<<<<<<<<<<<<\n"
                + "E123456782CHN9001022M3005017<<<<<<<<<<<<<<<4");
    check(
        IdDocument.KIND_PASSPORT.equals(td3.kind)
            && "E12345678".equals(td3.documentNumber)
            && "ZHANG SAN".equals(td3.fullNameEn)
            && "1990-01-02".equals(td3.birthDate)
            && "2030-05-01".equals(td3.expiryDate),
        "TD3 passport MRZ parsed");
    MrzParser.Result td1 =
        MrzParser.parse(
            "I<CHNC123456788<<<<<<<<<<<<<<<\n"
                + "9001022F3005017CHN<<<<<<<<<<<2\n"
                + "LI<<SI<<<<<<<<<<<<<<<<<<<<<<<<");
    check(
        IdDocument.KIND_TRAVEL_PERMIT.equals(td1.kind)
            && "C12345678".equals(td1.documentNumber)
            && "LI SI".equals(td1.fullNameEn),
        "TD1 travel permit MRZ parsed");
    boolean mrzRejected = false;
    try {
      MrzParser.parse(
          "P<CHNZHANG<<SAN<<<<<<<<<<<<<<<<<<<<<<<<<<<<<\n"
              + "E123456789CHN9001022M3005017<<<<<<<<<<<<<<<4");
    } catch (IllegalArgumentException expected) {
      mrzRejected = true;
    }
    check(mrzRejected, "invalid MRZ check digit rejected");
  }

  public static void main(String[] args) throws Exception {
    run();
    System.out.println("PASS: RFC OTP vectors, URI/migration batches and encrypted recovery");
  }
}
