package app.thoughts.mobile.modules.authenticator;

import android.app.*;
import android.content.Intent;
import android.os.Bundle;
import app.thoughts.mobile.MainActivity;
import java.io.*;
import java.lang.reflect.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.KeyStore;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.crypto.*;

/**
 * Disposable emulator only: real UI authentication, mode migration and legacy file compatibility.
 */
public final class LocalVaultChecks extends Instrumentation {
  private boolean checkDeletion;

  public void onCreate(Bundle args) {
    super.onCreate(args);
    checkDeletion = Boolean.parseBoolean(args.getString("deletion", "false"));
    start();
  }

  private void check(boolean value, String message) {
    if (!value) throw new AssertionError(message);
  }

  private void roundtrip(LocalVault local) throws Exception {
    Vault loaded = local.load();
    try {
      check(loaded.accounts.size() == 1, "account preserved");
      check(loaded.accounts.get(0).code(59).equals("287082"), "OTP preserved");
      check(loaded.key[0] == 42 && loaded.salt[0] == 17, "backup credentials preserved");
      check(loaded.server.equals("synthetic-server"), "backup binding preserved");
    } finally {
      loaded.destroy();
    }
  }

  private void waitMode(LocalVault local, boolean target) throws Exception {
    long deadline = System.currentTimeMillis() + 90000;
    while (local.protectedMode() != target && System.currentTimeMillis() < deadline)
      Thread.sleep(200);
    check(local.protectedMode() == target, "system authentication/migration timed out");
    waitForIdleSync();
    roundtrip(local);
  }

  private void requestDeletion(AuthenticatorFeature feature, Field vault) throws Exception {
    Method delete = AuthenticatorFeature.class.getDeclaredMethod("delete", OtpAccount.class);
    delete.setAccessible(true);
    Field dialogs = AuthenticatorFeature.class.getDeclaredField("dialogs");
    dialogs.setAccessible(true);
    runOnMainSync(
        () -> {
          try {
            Vault unlocked = (Vault) vault.get(feature);
            delete.invoke(feature, unlocked.accounts.get(0));
            java.util.List<?> windows = (java.util.List<?>) dialogs.get(feature);
            AlertDialog confirmation = (AlertDialog) windows.get(windows.size() - 1);
            check(
                "验证后删除"
                    .contentEquals(confirmation.getButton(AlertDialog.BUTTON_POSITIVE).getText()),
                "deletion requires a separate verification step");
            confirmation.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
          } catch (ReflectiveOperationException error) {
            throw new RuntimeException(error);
          }
        });
  }

  private void waitForDeletionPrompt(AuthenticatorFeature feature, boolean expected)
      throws Exception {
    Field action = AuthenticatorFeature.class.getDeclaredField("afterAuth");
    action.setAccessible(true);
    long deadline = System.currentTimeMillis() + 45000;
    while (System.currentTimeMillis() < deadline) {
      AtomicBoolean ready = new AtomicBoolean();
      runOnMainSync(
          () -> {
            try {
              ready.set((action.get(feature) != null) == expected);
            } catch (IllegalAccessException error) {
              throw new RuntimeException(error);
            }
          });
      if (ready.get()) return;
      Thread.sleep(200);
    }
    throw new AssertionError("system deletion verification timed out");
  }

  private void deletionPhase(String phase) {
    Bundle status = new Bundle();
    status.putString("deletion_phase", phase);
    sendStatus(1, status);
  }

  private void verifyDeletion(LocalVault local, AuthenticatorFeature feature, Field vault)
      throws Exception {
    requestDeletion(feature, vault);
    waitForDeletionPrompt(feature, true);
    roundtrip(local); // Confirmation alone must leave the persisted account intact.
    deletionPhase("cancel"); // External driver cancels the real system credential screen.
    waitForDeletionPrompt(feature, false);
    waitForIdleSync();
    roundtrip(local);

    requestDeletion(feature, vault);
    waitForDeletionPrompt(feature, true);
    deletionPhase("verify"); // External driver enters the disposable emulator PIN.
    waitForDeletionPrompt(feature, false);
    waitForIdleSync();
    Vault loaded = local.load();
    try {
      check(loaded.accounts.isEmpty(), "verified deletion reached the reloaded vault");
      check(!local.protectedMode(), "deletion did not change display protection");
    } finally {
      loaded.destroy();
    }
  }

  public void onStart() {
    Bundle result = new Bundle();
    LocalVault local = new LocalVault(getTargetContext());
    MainActivity activity = null;
    boolean owned = false;
    File file = new File(getTargetContext().getNoBackupFilesDir(), "authenticator/vault.enc");
    try {
      check(!local.exists(), "Refusing to touch an existing authenticator vault");
      owned = true;
      Vault sample = new Vault();
      sample.key = new byte[32];
      sample.key[0] = 42;
      sample.salt = new byte[16];
      sample.salt[0] = 17;
      sample.server = "synthetic-server";
      sample.accounts.add(
          OtpAccount.create(
              "Synthetic",
              "test-only",
              "12345678901234567890".getBytes(StandardCharsets.US_ASCII),
              "totp",
              "SHA1",
              6,
              30,
              0));
      try {
        local.prepare(false);
        local.save(sample);
        check(!local.protectedMode(), "new vault defaults to direct access");
        roundtrip(local); // No system credential confirmation has occurred.
        byte[] raw = Files.readAllBytes(file.toPath());
        check(
            !new String(raw, StandardCharsets.ISO_8859_1).contains("test-only"),
            "plaintext on disk");
        raw[1] = 1;
        Files.write(file.toPath(), raw);
        try {
          local.load();
          throw new AssertionError("tampered protection mode accepted");
        } catch (Exception expected) {
        }
        raw[1] = 0;
        Files.write(file.toPath(), raw);
        Arrays.fill(raw, (byte) 0);

        activity =
            (MainActivity)
                startActivitySync(
                    new Intent(getTargetContext(), MainActivity.class)
                        .putExtra("open_feature", "authenticator")
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
        Field field = MainActivity.class.getDeclaredField("authenticator");
        field.setAccessible(true);
        AuthenticatorFeature feature = (AuthenticatorFeature) field.get(activity);
        Field vault = AuthenticatorFeature.class.getDeclaredField("vault");
        vault.setAccessible(true);
        runOnMainSync(
            () -> {
              try {
                check(vault.get(feature) != null, "direct access auto-loads codes");
              } catch (IllegalAccessException error) {
                throw new RuntimeException(error);
              }
            });

        KeyguardManager manager = (KeyguardManager) getTargetContext().getSystemService("keyguard");
        check(manager.isDeviceSecure(), "Disposable emulator requires a synthetic PIN");
        if (checkDeletion) {
          verifyDeletion(local, feature, vault);
        } else {
          local.prepare(true); // Surface target-key setup failures before sanitized UI errors.
          Method change =
              AuthenticatorFeature.class.getDeclaredMethod("changeProtection", boolean.class);
          change.setAccessible(true);
          runOnMainSync(
              () -> {
                try {
                  change.invoke(feature, true);
                } catch (Exception error) {
                  throw new RuntimeException(error);
                }
              });
          waitMode(local, true); // External driver enters only a disposable emulator PIN.

          // Construct the previous release's real v1 format with its original Keystore alias.
          KeyStore store = KeyStore.getInstance("AndroidKeyStore");
          store.load(null);
          SecretKey key = (SecretKey) store.getKey("myserver-authenticator-v1", null);
          Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
          cipher.init(Cipher.ENCRYPT_MODE, key);
          cipher.updateAAD("myserver-authenticator-local-v1".getBytes(StandardCharsets.UTF_8));
          byte[] plain = sample.localJson();
          try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(1);
            out.write(cipher.getIV());
            out.write(cipher.doFinal(plain));
          } finally {
            Arrays.fill(plain, (byte) 0);
          }
          check(local.protectedMode(), "legacy vault remains protected");
          roundtrip(local);
          runOnMainSync(
              () -> {
                try {
                  change.invoke(feature, false);
                } catch (Exception error) {
                  throw new RuntimeException(error);
                }
              });
          waitMode(local, false);
          local.prepare(false);
          roundtrip(local); // Preparing an active key never rotates it.
          // AtomicFile crash recovery must restore the previous mode and ciphertext together.
          Files.copy(file.toPath(), new File(file + ".bak").toPath());
          Files.write(file.toPath(), new byte[] {2, 1, 0});
          check(!local.protectedMode(), "atomic rollback restores mode");
          roundtrip(local);
        }
      } finally {
        sample.destroy();
      }
      result.putString(
          "stream",
          checkDeletion
              ? "PASS: canceled deletion preserves vault; verified deletion saves the reload"
              : "PASS: real authentication, direct access, off/on migration, legacy v1, header"
                  + " tampering and atomic recovery");

    } catch (Throwable error) {
      result.putString("stream", "FAIL: " + android.util.Log.getStackTraceString(error));

    } finally {
      if (activity != null) {
        MainActivity screen = activity;
        runOnMainSync(screen::finish);
      }
      if (owned) {
        file.delete();
        new File(file + ".bak").delete();
      }
    }
    finish(result.getString("stream", "").startsWith("PASS:") ? -1 : 1, result);
  }
}
