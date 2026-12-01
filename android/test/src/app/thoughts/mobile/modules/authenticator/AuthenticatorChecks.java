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

  public static void main(String[] args) throws Exception {
    run();
    System.out.println("PASS: RFC OTP vectors, URI/migration batches and encrypted recovery");
  }
}
