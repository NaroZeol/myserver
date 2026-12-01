package app.thoughts.mobile.modules.authenticator;

import android.content.Context;
import android.os.Build;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.AtomicFile;
import java.io.*;
import java.security.KeyStore;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Atomic encrypted storage. Protection mode is authenticated in the file, never a preference. */
public final class LocalVault {
  private static final String PROTECTED = "myserver-authenticator-v1";
  private static final String OPEN = "myserver-authenticator-open-v1";
  private final AtomicFile file;

  public LocalVault(Context context) {
    file = new AtomicFile(new File(context.getNoBackupFilesDir(), "authenticator/vault.enc"));
  }

  public boolean exists() {
    return file.getBaseFile().exists() || new File(file.getBaseFile() + ".bak").exists();
  }

  public boolean protectedMode() throws IOException {
    if (!exists()) return false;
    // openRead restores the last committed file if a previous write was interrupted.
    try (InputStream in = file.openRead()) {
      int version = in.read();
      if (version == 1) return true; // Existing installations retain authentication.
      int mode = in.read();
      if (version != 2 || (mode != 0 && mode != 1)) throw new IOException("验证器文件无效");
      return mode == 1;
    }
  }

  public void prepare() throws Exception {
    prepare(true);
  }

  public void prepare(boolean protectedMode) throws Exception {
    KeyStore store = KeyStore.getInstance("AndroidKeyStore");
    store.load(null);
    String alias = protectedMode ? PROTECTED : OPEN;
    boolean active = exists() && protectedMode() == protectedMode;
    if (active) {
      if (!store.containsAlias(alias)) throw new IllegalStateException("设备密钥已失效，请从服务器恢复");
      return;
    }
    // Only replace an unused target key. The active file and key survive failed migrations.
    if (store.containsAlias(alias)) store.deleteEntry(alias);
    KeyGenParameterSpec.Builder spec =
        new KeyGenParameterSpec.Builder(
                alias, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setUserAuthenticationRequired(protectedMode);
    if (protectedMode) {
      spec.setInvalidatedByBiometricEnrollment(false);
      if (Build.VERSION.SDK_INT >= 30)
        spec.setUserAuthenticationParameters(
            300, KeyProperties.AUTH_BIOMETRIC_STRONG | KeyProperties.AUTH_DEVICE_CREDENTIAL);
      else spec.setUserAuthenticationValidityDurationSeconds(300);
    }
    KeyGenerator generator =
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
    generator.init(spec.build());
    generator.generateKey();
  }

  private SecretKey key(boolean protectedMode) throws Exception {
    KeyStore store = KeyStore.getInstance("AndroidKeyStore");
    store.load(null);
    SecretKey key = (SecretKey) store.getKey(protectedMode ? PROTECTED : OPEN, null);
    if (key == null) throw new IllegalStateException("设备密钥已失效，请恢复服务器备份");
    return key;
  }

  private byte[] aad(int version, boolean protectedMode) throws Exception {
    return (version == 1
            ? "myserver-authenticator-local-v1"
            : "myserver-authenticator-local-v2:" + (protectedMode ? "1" : "0"))
        .getBytes("UTF-8");
  }

  public Vault load() throws Exception {
    byte[] raw;
    try (InputStream in = file.openRead();
        ByteArrayOutputStream out = new ByteArrayOutputStream()) {
      byte[] buffer = new byte[4096];
      int n;
      while ((n = in.read(buffer)) != -1) {
        if (out.size() + n > 100000) throw new IOException("验证器文件无效");
        out.write(buffer, 0, n);
      }
      raw = out.toByteArray();
    }
    try {
      int version = raw.length == 0 ? -1 : raw[0];
      if (raw.length < (version == 1 ? 29 : 30)
          || (version != 1 && version != 2)
          || (version == 2 && raw[1] != 0 && raw[1] != 1)) throw new IOException("验证器文件无效");
      boolean protectedMode = version == 1 || raw[1] == 1;
      int offset = version == 1 ? 1 : 2;
      Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
      cipher.init(
          Cipher.DECRYPT_MODE,
          key(protectedMode),
          new GCMParameterSpec(128, Arrays.copyOfRange(raw, offset, offset + 12)));
      cipher.updateAAD(aad(version, protectedMode));
      byte[] plain = cipher.doFinal(raw, offset + 12, raw.length - offset - 12);
      try {
        return Vault.localFromJson(plain);
      } finally {
        Arrays.fill(plain, (byte) 0);
      }
    } finally {
      Arrays.fill(raw, (byte) 0);
    }
  }

  public void save(Vault vault) throws Exception {
    save(vault, protectedMode());
  }

  public void save(Vault vault, boolean protectedMode) throws Exception {
    byte[] plain = vault.localJson();
    FileOutputStream stream = null;
    try {
      // Target keys must be prepared before authenticating, never regenerated here.
      Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
      cipher.init(Cipher.ENCRYPT_MODE, key(protectedMode));
      cipher.updateAAD(aad(2, protectedMode));
      byte[] encrypted = cipher.doFinal(plain);
      stream = file.startWrite();
      stream.write(2);
      stream.write(protectedMode ? 1 : 0);
      stream.write(cipher.getIV());
      stream.write(encrypted);
      file.finishWrite(stream);
    } catch (Exception error) {
      if (stream != null) file.failWrite(stream);
      throw error;
    } finally {
      Arrays.fill(plain, (byte) 0);
    }
  }
}
