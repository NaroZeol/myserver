package app.thoughts.mobile.shell.updates;

import android.app.*;
import android.content.*;
import android.os.Bundle;
import app.thoughts.mobile.core.connection.*;
import java.util.*;

/** Only an isolated SSH fixture: check and download through the same path as a user. */
public final class ServerUpdateRpcChecks {
  public static void run(android.app.Instrumentation test, Bundle arguments) throws Exception {
    Context context = test.getTargetContext();
    SharedPreferences prefs = UpdateManager.preferences(context),
        config = context.getSharedPreferences("server_config", 0);
    Map<String, ?> saved = config.getAll();
    UpdateActivity screen = null;
    try {
      ServerProfile profile =
          new ServerProfile(
              "update-rpc",
              "SSH 更新测试",
              "10.0.2.2",
              2224,
              arguments.getString("ssh_user"),
              arguments.getString("ssh_host_key"));
      profile.save(context);
      prefs
          .edit()
          .clear()
          .putBoolean("automatic", false)
          .putString("source", "server")
          .putString("server_branch", "main")
          .commit();
      screen =
          (UpdateActivity)
              test.startActivitySync(
                  new Intent(context, UpdateActivity.class)
                      .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
      UpdateManager.check(context, null);
      long end = System.nanoTime() + 45_000_000_000L;
      while (UpdateManager.checking() && System.nanoTime() < end) Thread.sleep(50);
      UpdateCatalog.Release release = UpdateManager.selected(context);
      if (release == null)
        throw new AssertionError("SSH update catalog failed: " + UpdateManager.checkError(context));
      if (release.code <= UpdateManager.installedCode(context, context.getPackageName()))
        throw new AssertionError("Fixture must publish a newer APK");
      UpdateManager.start(context, release);
      end = System.nanoTime() + 60_000_000_000L;
      while (prefs.getString("download_state", "").equals("downloading") && System.nanoTime() < end)
        Thread.sleep(50);
      if (!prefs.getString("download_state", "").equals("ready"))
        throw new AssertionError(
            "SSH update download failed: " + prefs.getString("download_error", "timeout"));
      UpdateManager.verify(context, UpdateManager.file(context, release), release);
    } finally {
      UpdateManager.cancel(context);
      if (screen != null) {
        UpdateActivity active = screen;
        test.runOnMainSync(active::finish);
      }
      SharedPreferences.Editor restore = config.edit().clear();
      for (Map.Entry<String, ?> entry : saved.entrySet()) {
        if (entry.getValue() instanceof String)
          restore.putString(entry.getKey(), (String) entry.getValue());
        else if (entry.getValue() instanceof Integer)
          restore.putInt(entry.getKey(), (Integer) entry.getValue());
      }
      restore.commit();
      prefs.edit().clear().putBoolean("automatic", false).commit();
    }
  }
}
