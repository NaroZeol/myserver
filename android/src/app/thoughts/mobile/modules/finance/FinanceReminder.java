package app.thoughts.mobile.modules.finance;

import android.Manifest;
import android.app.*;
import android.app.job.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.os.Build;
import app.thoughts.mobile.core.connection.ServerProfile;
import java.time.LocalDate;
import java.time.ZoneId;
import org.json.JSONObject;

/** Only the server's reminder schedule is cached; no balances or ledger data. */
public final class FinanceReminder extends JobService {
  private static final String PREFS = "finance_reminder", CHANNEL = "finance_updates";
  private static final int JOB = 7401, NOTICE = 7402;
  public static final int PERMISSION = 7403;

  static boolean same(ServerProfile a, ServerProfile b) {
    return a != null && b != null && a.sameEndpoint(b) && a.knownHost.equals(b.knownHost);
  }

  private static String identity(ServerProfile profile) {
    return profile == null
        ? ""
        : profile.host.toLowerCase(java.util.Locale.ROOT)
            + ":"
            + profile.port
            + ":"
            + profile.user
            + ":"
            + profile.knownHost;
  }

  public static void sync(Context context, ServerProfile profile, JSONObject settings) {
    SharedPreferences prefs = context.getSharedPreferences(PREFS, 0);
    String server = identity(profile);
    SharedPreferences.Editor edit = prefs.edit();
    if (!server.equals(prefs.getString("server", ""))) edit.clear();
    edit.putBoolean("notifications", settings.optBoolean("notifications", false));
    edit.putInt("anchor", settings.optInt("day_of_month", 1));
    edit.putString("server", server)
        .putString("interval", settings.optString("interval", "off"))
        .putString("due", settings.optString("next_due_on", ""))
        .commit();
    if (profile == null
        || !settings.optBoolean("notifications")
        || "off".equals(settings.optString("interval"))) {
      cancel(context);
      return;
    }
    JobScheduler jobs = (JobScheduler) context.getSystemService(Context.JOB_SCHEDULER_SERVICE);
    if (jobs.getPendingJob(JOB) == null)
      jobs.schedule(
          new JobInfo.Builder(JOB, new ComponentName(context, FinanceReminder.class))
              .setPersisted(true)
              .setPeriodic(12 * 60 * 60 * 1000L)
              .build());
    check(context);
  }

  public static void changedServer(Context context) {
    SharedPreferences prefs = context.getSharedPreferences(PREFS, 0);
    if (!identity(ServerProfile.load(context)).equals(prefs.getString("server", ""))) {
      prefs.edit().clear().commit();
      cancel(context);
    }
  }

  private static void cancel(Context context) {
    ((JobScheduler) context.getSystemService(Context.JOB_SCHEDULER_SERVICE)).cancel(JOB);
    ((NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE)).cancel(NOTICE);
  }

  static boolean isDue(String interval, String due, LocalDate day) {
    if ("off".equals(interval)) return false;
    try {
      return !LocalDate.parse(due).isAfter(day);
    } catch (RuntimeException error) {
      return false;
    }
  }

  public static boolean notificationsEnabled(Context context) {
    NotificationManager manager =
        (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
    NotificationChannel channel = manager.getNotificationChannel(CHANNEL);
    return manager.areNotificationsEnabled()
        && (channel == null || channel.getImportance() != NotificationManager.IMPORTANCE_NONE)
        && (Build.VERSION.SDK_INT < 33
            || context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                == PackageManager.PERMISSION_GRANTED);
  }

  public static void enableNotifications(Activity activity) {
    SharedPreferences permission = activity.getSharedPreferences("finance_notifications", 0);
    if (Build.VERSION.SDK_INT >= 33
        && activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        && (!permission.getBoolean("asked", false)
            || activity.shouldShowRequestPermissionRationale(
                Manifest.permission.POST_NOTIFICATIONS))) {
      permission.edit().putBoolean("asked", true).commit();
      activity.requestPermissions(
          new String[] {Manifest.permission.POST_NOTIFICATIONS}, PERMISSION);
    } else {
      activity.startActivity(
          new Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
              .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, activity.getPackageName()));
    }
  }

  public static void offerNotifications(Activity activity) {
    if (Build.VERSION.SDK_INT < 33
        || activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
            == PackageManager.PERMISSION_GRANTED) return;
    SharedPreferences permission = activity.getSharedPreferences("finance_notifications", 0);
    if (permission.getBoolean("asked", false)) return;
    if (permission.edit().putBoolean("asked", true).commit())
      activity.requestPermissions(
          new String[] {Manifest.permission.POST_NOTIFICATIONS}, PERMISSION);
  }

  public static void check(Context context) {
    SharedPreferences prefs = context.getSharedPreferences(PREFS, 0);
    if (!identity(ServerProfile.load(context)).equals(prefs.getString("server", ""))) {
      changedServer(context);
      return;
    }
    NotificationManager manager =
        (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
    String due = prefs.getString("due", "");
    if (!prefs.getBoolean("notifications", false)
        || !isDue(
            prefs.getString("interval", "off"), due, LocalDate.now(ZoneId.of("Asia/Shanghai")))) {
      manager.cancel(NOTICE);
      return;
    }
    manager.createNotificationChannel(
        new NotificationChannel(CHANNEL, "财务更新提醒", NotificationManager.IMPORTANCE_DEFAULT));
    String occurrence =
        FinanceSchedule.occurrence(
            prefs.getString("interval", "off"),
            due,
            prefs.getInt("anchor", 1),
            LocalDate.now(ZoneId.of("Asia/Shanghai")));
    if (!notificationsEnabled(context)
        || occurrence.isEmpty()
        || occurrence.equals(prefs.getString("notified", ""))) return;
    Intent intent =
        new Intent()
            .setClassName(context, "app.thoughts.mobile.MainActivity")
            .putExtra("open_feature", "finance")
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
    PendingIntent open =
        PendingIntent.getActivity(
            context,
            NOTICE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    manager.notify(
        NOTICE,
        new Notification.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_edit)
            .setContentTitle("该更新财务记录了")
            .setContentText("花一点时间，更新各账户的资产和负债总额。")
            .setContentIntent(open)
            .setAutoCancel(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .build());
    prefs.edit().putString("notified", occurrence).commit();
  }

  public boolean onStartJob(JobParameters params) {
    check(this);
    return false;
  }

  public boolean onStopJob(JobParameters params) {
    return false;
  }
}
