package app.thoughts.mobile.shell.updates;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.os.*;
import app.thoughts.mobile.modules.inbox.InboxTransfer;
import java.io.*;
import java.util.concurrent.*;

/** User-started, resumable SSH update download; it never starts an installer itself. */
public final class ServerUpdateDownload extends Service {
  interface Connection extends AutoCloseable {
    long download(org.json.JSONObject release, File target, long offset, int length)
        throws Exception;

    void close();
  }

  interface Connector {
    Connection open(app.thoughts.mobile.core.connection.ServerProfile profile) throws Exception;
  }

  static final Connector DEFAULT_CONNECTOR =
      profile -> {
        InboxTransfer transfer = new InboxTransfer(profile);
        return new Connection() {
          public long download(org.json.JSONObject release, File target, long offset, int length)
              throws Exception {
            return transfer.downloadUpdate(release, target, offset, length, null);
          }

          public void close() {
            transfer.close();
          }
        };
      };
  static volatile Connector connector = DEFAULT_CONNECTOR;
  private static final int NOTICE = 7812;
  private static volatile ServerUpdateDownload active;
  private final ExecutorService worker = Executors.newSingleThreadExecutor();
  private volatile Connection connection;
  private volatile String running = "";
  private PowerManager.WakeLock wake;

  public static boolean running(String token) {
    ServerUpdateDownload service = active;
    return service != null && service.running.equals(token);
  }

  public static void start(Context context) {
    context.startForegroundService(new Intent(context, ServerUpdateDownload.class));
  }

  public void onCreate() {
    super.onCreate();
    active = this;
    getSystemService(NotificationManager.class)
        .createNotificationChannel(
            new NotificationChannel(
                "server_app_updates", "服务器应用更新", NotificationManager.IMPORTANCE_LOW));
  }

  public int onStartCommand(Intent intent, int flags, int startId) {
    Notification notice =
        new Notification.Builder(this, "server_app_updates")
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("myserver 应用更新")
            .setContentText("正在从服务器下载")
            .setContentIntent(
                PendingIntent.getActivity(
                    this,
                    NOTICE,
                    new Intent(this, UpdateActivity.class),
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE))
            .setOngoing(true)
            .build();
    if (Build.VERSION.SDK_INT >= 29)
      startForeground(NOTICE, notice, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
    else startForeground(NOTICE, notice);
    String token = UpdateManager.preferences(this).getString("download_token", "");
    if (token.isEmpty()) {
      stopSelf(startId);
      return START_NOT_STICKY;
    }
    if (running.equals(token)) return START_NOT_STICKY;
    closeConnection();
    running = token;
    worker.execute(
        () -> {
          UpdateCatalog.Release release = UpdateManager.pending(this);
          try {
            if (release == null || !release.kind.equals("server") || token.isEmpty()) return;
            if (!UpdateManager.serverActive(this, token, release)) return;
            wake =
                getSystemService(PowerManager.class)
                    .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, getPackageName() + ":update");
            wake.acquire(15 * 60 * 1000L);
            File part = UpdateManager.serverPart(this, release);
            if (part.length() > release.size) part.delete();
            try (Connection transfer = connector.open(release.profile)) {
              connection = transfer;
              long offset = part.length();
              while (offset < release.size) {
                if (!UpdateManager.serverActive(this, token, release)) return;
                int length = (int) Math.min(InboxTransfer.CHUNK, release.size - offset);
                offset = transfer.download(release.metadata, part, offset, length);
              }
            }
            UpdateManager.serverComplete(this, token, release);
          } catch (Exception error) {
            UpdateManager.serverFailed(this, token, UpdateManager.error(error));
          } finally {
            closeConnection();
            UpdateManager.serverCleanup(this, release);
            if (wake != null && wake.isHeld()) wake.release();
            if (running.equals(token)) running = "";
            stopSelf(startId);
          }
        });
    return START_NOT_STICKY;
  }

  private void closeConnection() {
    Connection previous = connection;
    connection = null;
    if (previous != null) previous.close();
  }

  public void onDestroy() {
    if (active == this) active = null;
    closeConnection();
    worker.shutdownNow();
    if (wake != null && wake.isHeld()) wake.release();
    super.onDestroy();
  }

  public IBinder onBind(Intent intent) {
    return null;
  }
}
