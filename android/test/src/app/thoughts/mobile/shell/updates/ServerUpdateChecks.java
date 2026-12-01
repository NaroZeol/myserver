package app.thoughts.mobile.shell.updates;

import android.app.Instrumentation;
import android.content.*;
import app.thoughts.mobile.InteractionChecks;
import app.thoughts.mobile.core.connection.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

/** Source isolation and real foreground/private verification with disposable APK bytes. */
final class ServerUpdateChecks {
  private static void check(boolean value, String message) {
    if (!value) throw new AssertionError(message);
  }

  private static void await(java.util.function.BooleanSupplier ready) throws Exception {
    long end = System.nanoTime() + 30_000_000_000L;
    while (!ready.getAsBoolean() && System.nanoTime() < end) Thread.sleep(50);
    check(ready.getAsBoolean(), "Server update operation did not finish");
  }

  static void run(Instrumentation test, UpdateActivity activity, JSONObject github, File apk)
      throws Exception {
    Context context = test.getTargetContext();
    SharedPreferences prefs = UpdateManager.preferences(context),
        config = context.getSharedPreferences("server_config", 0);
    Map<String, ?> saved = config.getAll();
    ServerUpdateDownload.Connector previous = ServerUpdateDownload.connector;
    try {
      String[] key = DeviceAccess.key().publicKey().split("\\s+");
      ServerProfile profile =
          new ServerProfile(
              "updates", "更新测试服务器", "updates.invalid", 22, "fixture", key[0] + " " + key[1]);
      profile.save(context);
      JSONObject metadata =
          new JSONObject(github.toString())
              .put("schema", 2)
              .put("source", "server")
              .put("id", github.getString("sha256"))
              .put("branch", "main")
              .put("server_profile", UpdateCatalog.profileJson(profile));
      for (String field :
          new String[] {"repository", "channel", "commit", "apk_url", "release_url"})
        metadata.remove(field);
      UpdateCatalog.Release release = new UpdateCatalog.Release(metadata);
      UpdateCatalog.Source server = new UpdateCatalog.Source("server", "", "main", profile);
      UpdateCatalog.Release gh = new UpdateCatalog.Release(github);
      check(
          UpdateCatalog.select(Arrays.asList(gh, release), server) == release,
          "Server source selected a GitHub release");
      check(
          UpdateCatalog.select(
                  Arrays.asList(gh, release),
                  new UpdateCatalog.Source(gh.repository, "stable", gh.branch))
              == gh,
          "GitHub source selected a server release");
      ServerProfile other =
          new ServerProfile("other", "另一个服务器", "other.invalid", 22, "fixture", profile.knownHost);
      check(
          UpdateCatalog.select(
                  Collections.singletonList(release),
                  new UpdateCatalog.Source("server", "", "main", other))
              == null,
          "Another server's cached update was accepted");

      prefs
          .edit()
          .putString("source", "server")
          .putString("server_branch", "main")
          .putString("catalog." + server.cacheKey(), new JSONArray().put(metadata).toString())
          .commit();
      check(
          UpdateManager.selected(context).kind.equals("server"),
          "Server catalog did not persist independently");
      prefs.edit().putString("source", "github").commit();
      check(
          UpdateManager.selected(context).kind.equals("github"),
          "Switching sources discarded GitHub settings/catalog");
      prefs.edit().putString("source", "server").putString("server_branch", "other").commit();
      check(
          UpdateManager.selected(context) == null,
          "Missing server branch silently used another source or branch");
      prefs.edit().putString("server_branch", "main").commit();
      test.runOnMainSync(activity::redraw);
      test.runOnMainSync(
          () -> {
            check(
                InteractionChecks.find(activity.getWindow().getDecorView(), "更新来源") != null,
                "Source selector is missing");
            check(
                InteractionChecks.find(activity.getWindow().getDecorView(), "当前服务器") != null,
                "Server identity is missing");
            check(
                InteractionChecks.find(activity.getWindow().getDecorView(), "发布仓库") == null,
                "Server page exposed GitHub-only settings");
          });
      test.runOnMainSync(
          () -> {
            android.view.View choice =
                InteractionChecks.find(activity.getWindow().getDecorView(), "更新来源");
            while (choice != null
                && !choice.isClickable()
                && choice.getParent() instanceof android.view.View)
              choice = (android.view.View) choice.getParent();
            check(choice != null && choice.performClick(), "Cannot open source selector");
          });
      test.waitForIdleSync();
      await(
          () -> {
            android.view.accessibility.AccessibilityNodeInfo choices =
                test.getUiAutomation().getRootInActiveWindow();
            return contains(choices, "当前服务器") && contains(choices, "GitHub Releases");
          });
      test.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);
      test.waitForIdleSync();
      android.graphics.Bitmap screenshot = test.getUiAutomation().takeScreenshot();
      if (screenshot != null) {
        File folder = new File(context.getExternalFilesDir(null), "screenshots");
        folder.mkdirs();
        try (OutputStream output =
            new FileOutputStream(new File(folder, "app-updates-server.png"))) {
          screenshot.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, output);
        } finally {
          screenshot.recycle();
        }
      }

      final long[] firstOffset = {-1};
      ServerUpdateDownload.connector =
          target -> {
            check(
                UpdateCatalog.serverIdentity(target).equals(UpdateCatalog.serverIdentity(profile)),
                "Download retargeted the saved server");
            return new ServerUpdateDownload.Connection() {
              public long download(JSONObject value, File targetFile, long offset, int length)
                  throws Exception {
                firstOffset[0] = offset;
                try (RandomAccessFile source = new RandomAccessFile(apk, "r");
                    RandomAccessFile target = new RandomAccessFile(targetFile, "rw")) {
                  source.seek(offset);
                  target.seek(offset);
                  byte[] buffer = new byte[length];
                  source.readFully(buffer);
                  target.write(buffer);
                }
                return offset + length;
              }

              public void close() {}
            };
          };
      UpdateManager.cancel(context);
      try (InputStream source = new FileInputStream(apk);
          OutputStream prefix = new FileOutputStream(UpdateManager.serverPart(context, release))) {
        byte[] bytes = new byte[17];
        check(source.read(bytes) == 17, "Cannot create partial APK");
        prefix.write(bytes);
      }
      String token = UUID.randomUUID().toString();
      prefs
          .edit()
          .putString("download", metadata.toString())
          .putString("download_token", token)
          .putLong("download_started", System.currentTimeMillis())
          .putString("download_state", "downloading")
          .commit();
      test.runOnMainSync(() -> ServerUpdateDownload.start(context));
      await(() -> !prefs.getString("download_state", "").equals("downloading"));
      check(
          prefs.getString("download_state", "").equals("ready"),
          "Server APK failed verification: " + prefs.getString("download_error", ""));
      check(firstOffset[0] == 17, "Interrupted server download restarted instead of resuming");
      UpdateManager.verify(context, UpdateManager.file(context, release), release);
      check(
          !UpdateManager.serverPart(context, release).exists(),
          "Ready update retained a partial transport file");

      other.save(context);
      UpdateManager.pruneInstalled(context);
      check(
          UpdateManager.pending(context) == null && !UpdateManager.file(context, release).exists(),
          "Changing servers retained an old server's pending installation");
      profile.save(context);
      prefs
          .edit()
          .putString("download", metadata.toString())
          .putString("download_token", "old")
          .putString("download_state", "downloading")
          .putLong("download_started", 1)
          .commit();
      UpdateManager.verifyCompleted(context);
      check(
          prefs.getString("download_state", "").equals("paused"),
          "A dead download service left an endless downloading state");
      prefs.edit().putString("download_token", "new").commit();
      UpdateManager.serverFailed(context, "old", "late error");
      check(
          prefs.getString("download_state", "").equals("paused"),
          "A canceled task changed a newer task's state");
      UpdateManager.cancel(context);
    } finally {
      ServerUpdateDownload.connector = previous;
      UpdateManager.cancel(context);
      SharedPreferences.Editor restore = config.edit().clear();
      for (Map.Entry<String, ?> entry : saved.entrySet()) {
        if (entry.getValue() instanceof String)
          restore.putString(entry.getKey(), (String) entry.getValue());
        else if (entry.getValue() instanceof Integer)
          restore.putInt(entry.getKey(), (Integer) entry.getValue());
      }
      restore.commit();
      prefs.edit().putString("source", "github").commit();
    }
  }

  private static boolean contains(
      android.view.accessibility.AccessibilityNodeInfo node, String value) {
    if (node == null) return false;
    if (value.contentEquals(node.getText() == null ? "" : node.getText())) return true;
    for (int i = 0; i < node.getChildCount(); i++)
      if (contains(node.getChild(i), value)) return true;
    return false;
  }
}
