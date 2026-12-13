package app.thoughts.mobile.modules.authenticator;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.AtomicFile;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Stores document scan images encrypted locally under noBackupFilesDir/authenticator/media/.
 * Each attachment uses an independent 256-bit AES-GCM key carried inside the encrypted Vault.
 */
final class VaultMediaStore {

  static File mediaDir(Context context) {
    File dir = new File(context.getNoBackupFilesDir(), "authenticator/media");
    if (!dir.exists()) dir.mkdirs();
    return dir;
  }

  static File fileFor(Context context, String scanId) {
    if (scanId == null || !scanId.matches("[a-f0-9-]{36}"))
      throw new IllegalArgumentException("扫描件标识无效");
    return new File(mediaDir(context), scanId + ".enc");
  }

  static File tempDir(Context context) {
    return new File(context.getCacheDir(), "authenticator_tmp");
  }

  static File prepareCaptureFile(Context context) {
    File dir = new File(tempDir(context), "capture");
    if (!dir.exists()) dir.mkdirs();
    return new File(dir, UUID.randomUUID().toString() + ".jpg");
  }

  static File prepareExportFile(Context context, byte[] jpeg) throws IOException {
    File dir = new File(tempDir(context), "export");
    if (!dir.exists()) dir.mkdirs();
    File out = new File(dir, UUID.randomUUID().toString() + ".jpg");
    try (FileOutputStream fos = new FileOutputStream(out)) {
      fos.write(jpeg);
      fos.flush();
    }
    return out;
  }

  static void purgeTemp(Context context) {
    deleteTree(tempDir(context));
  }

  private static void deleteTree(File target) {
    if (target == null || !target.exists()) return;
    File[] children = target.listFiles();
    if (children != null) {
      for (File child : children) deleteTree(child);
    }
    target.delete();
  }

  static boolean exists(Context context, IdDocument.ScanAttachment att) {
    if (att == null) return false;
    File f = fileFor(context, att.id);
    return f.isFile() && f.length() == att.cipherBytes;
  }

  static IdDocument.ScanAttachment saveEncrypted(
      Context context, byte[] plainJpeg, String label, int width, int height) throws Exception {
    if (plainJpeg == null || plainJpeg.length == 0)
      throw new IllegalArgumentException("扫描图像为空");
    String scanId = UUID.randomUUID().toString();
    byte[] mediaKey = VaultCrypto.random(32);
    byte[] nonce = VaultCrypto.random(12);
    try {
      Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
      cipher.init(
          Cipher.ENCRYPT_MODE,
          new SecretKeySpec(mediaKey, "AES"),
          new GCMParameterSpec(128, nonce));
      cipher.updateAAD(aad(scanId));
      byte[] ciphertext = cipher.doFinal(plainJpeg);
      byte[] blob = new byte[12 + ciphertext.length];
      System.arraycopy(nonce, 0, blob, 0, 12);
      System.arraycopy(ciphertext, 0, blob, 12, ciphertext.length);
      String cipherSha256 = sha256Hex(blob);

      AtomicFile atomic = new AtomicFile(fileFor(context, scanId));
      FileOutputStream out = null;
      try {
        out = atomic.startWrite();
        out.write(blob);
        atomic.finishWrite(out);
      } catch (Exception e) {
        if (out != null) atomic.failWrite(out);
        throw e;
      }
      return new IdDocument.ScanAttachment(
          scanId, label, cipherSha256, plainJpeg.length, blob.length, width, height, mediaKey, nonce);
    } finally {
      Arrays.fill(mediaKey, (byte) 0);
      Arrays.fill(nonce, (byte) 0);
    }
  }

  static void saveDownloadedCiphertext(
      Context context, IdDocument.ScanAttachment att, byte[] blob) throws Exception {
    if (blob == null || blob.length != att.cipherBytes || blob.length <= 28)
      throw new IOException("下载的扫描件大小不匹配");
    if (!att.cipherSha256.equals(sha256Hex(blob)))
      throw new IOException("扫描件密文校验失败");
    AtomicFile atomic = new AtomicFile(fileFor(context, att.id));
    FileOutputStream out = null;
    try {
      out = atomic.startWrite();
      out.write(blob);
      atomic.finishWrite(out);
    } catch (Exception e) {
      if (out != null) atomic.failWrite(out);
      throw e;
    }
  }

  static byte[] readEncryptedBytes(Context context, IdDocument.ScanAttachment att)
      throws IOException {
    File f = fileFor(context, att.id);
    if (!f.isFile()) throw new FileNotFoundException("扫描件不存在");
    byte[] blob = new AtomicFile(f).readFully();
    if (blob.length != att.cipherBytes) throw new IOException("本地扫描件已损坏");
    return blob;
  }

  static byte[] decryptBytes(Context context, IdDocument.ScanAttachment att) throws Exception {
    byte[] blob = readEncryptedBytes(context, att);
    if (!att.cipherSha256.equals(sha256Hex(blob)))
      throw new IOException("扫描件摘要校验失败");
    byte[] nonce = Arrays.copyOfRange(blob, 0, 12);
    byte[] key = att.mediaKey();
    try {
      Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
      cipher.init(
          Cipher.DECRYPT_MODE,
          new SecretKeySpec(key, "AES"),
          new GCMParameterSpec(128, nonce));
      cipher.updateAAD(aad(att.id));
      return cipher.doFinal(blob, 12, blob.length - 12);
    } finally {
      Arrays.fill(key, (byte) 0);
      Arrays.fill(nonce, (byte) 0);
    }
  }

  static Bitmap decryptToBitmap(
      Context context, IdDocument.ScanAttachment att, int maxSampleEdge) throws Exception {
    byte[] plain = decryptBytes(context, att);
    try {
      BitmapFactory.Options bounds = new BitmapFactory.Options();
      bounds.inJustDecodeBounds = true;
      BitmapFactory.decodeByteArray(plain, 0, plain.length, bounds);
      int sample = 1;
      int maxDim = Math.max(bounds.outWidth, bounds.outHeight);
      while (maxSampleEdge > 0 && maxDim / sample > maxSampleEdge * 2) sample *= 2;
      BitmapFactory.Options opts = new BitmapFactory.Options();
      opts.inSampleSize = sample;
      opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
      Bitmap bmp = BitmapFactory.decodeByteArray(plain, 0, plain.length, opts);
      if (bmp == null) throw new IOException("扫描图像无法解码");
      return bmp;
    } finally {
      Arrays.fill(plain, (byte) 0);
    }
  }

  static void pruneUnreferenced(Context context, Vault vault) {
    Set<String> keep = new HashSet<>();
    if (vault != null) {
      for (IdDocument doc : vault.documents) {
        for (IdDocument.ScanAttachment scan : doc.scans) keep.add(scan.id + ".enc");
      }
    }
    File dir = mediaDir(context);
    File[] files = dir.listFiles();
    if (files == null) return;
    for (File f : files) {
      if (f.isFile() && f.getName().endsWith(".enc") && !keep.contains(f.getName())) {
        f.delete();
      }
    }
  }

  private static byte[] aad(String scanId) {
    return ("myserver-authenticator-media-v1|" + scanId).getBytes(StandardCharsets.UTF_8);
  }

  static String sha256Hex(byte[] data) throws Exception {
    byte[] digest = MessageDigest.getInstance("SHA-256").digest(data);
    StringBuilder sb = new StringBuilder(digest.length * 2);
    for (byte b : digest) sb.append(String.format(Locale.ROOT, "%02x", b & 0xff));
    return sb.toString();
  }
}
