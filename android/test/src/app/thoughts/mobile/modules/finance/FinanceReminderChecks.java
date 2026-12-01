package app.thoughts.mobile.modules.finance;

import android.app.Instrumentation;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.Context;
import android.content.SharedPreferences;
import android.service.notification.StatusBarNotification;
import app.thoughts.mobile.MainActivity;
import app.thoughts.mobile.core.connection.DeviceAccess;
import app.thoughts.mobile.core.connection.ServerProfile;
import java.time.LocalDate;
import java.util.Map;
import org.json.JSONObject;

/** Exercise the registered Android service with a disposable identity, then restore its state. */
final class FinanceReminderChecks {
  private static void check(boolean value, String message) {
    if (!value) throw new AssertionError(message);
  }

  static void run(Instrumentation test, MainActivity main) throws Exception {
    Context context = main;
    SharedPreferences configuration = context.getSharedPreferences("server_config", 0);
    SharedPreferences schedule = context.getSharedPreferences("finance_reminder", 0);
    Map<String, ?> savedConfiguration = configuration.getAll(), savedSchedule = schedule.getAll();
    String[] fields = DeviceAccess.key().publicKey().split("\\s+");
    String publicKey = fields[0] + " " + fields[1];
    ServerProfile profile =
        new ServerProfile(
            "reminder", "Reminder fixture", "reminder.invalid", 22, "fixture", publicKey);
    JobScheduler scheduler = (JobScheduler) main.getSystemService(Context.JOB_SCHEDULER_SERVICE);
    NotificationManager notifications =
        (NotificationManager) main.getSystemService(Context.NOTIFICATION_SERVICE);
    JobInfo savedJob = scheduler.getPendingJob(7401);
    StatusBarNotification savedNotice = notice(notifications);
    try {
      profile.save(context);
      LocalDate tomorrow = LocalDate.parse(FinanceModel.today()).plusDays(1);
      JSONObject plan =
          new JSONObject()
              .put("interval", "monthly")
              .put("next_due_on", tomorrow.toString())
              .put("day_of_month", tomorrow.getDayOfMonth())
              .put("notifications", true);
      test.runOnMainSync(() -> FinanceReminder.sync(context, profile, plan));
      JobInfo job = scheduler.getPendingJob(7401);
      check(
          job != null
              && job.isPersisted()
              && job.getService().getClassName().equals(FinanceReminder.class.getName()),
          "Monthly reminder must schedule the registered persisted Android service");
      plan.put("next_due_on", FinanceModel.today());
      test.runOnMainSync(() -> FinanceReminder.sync(context, profile, plan));
      if (FinanceReminder.notificationsEnabled(context)) {
        long until = System.nanoTime() + 3_000_000_000L;
        while (notice(notifications) == null && System.nanoTime() < until) Thread.sleep(40);
        StatusBarNotification posted = notice(notifications);
        check(
            posted != null
                && posted.getNotification().contentIntent != null
                && posted.getNotification().visibility == Notification.VISIBILITY_PRIVATE,
            "A due reminder must post a private notification with an app entry point");
      }
      ServerProfile other =
          new ServerProfile(
              "other", "Other fixture", "other-reminder.invalid", 22, "fixture", publicKey);
      other.save(context);
      test.runOnMainSync(() -> FinanceReminder.changedServer(context));
      check(
          scheduler.getPendingJob(7401) == null,
          "Changing servers must cancel the old financial reminder job");
      long until = System.nanoTime() + 3_000_000_000L;
      while (notice(notifications) != null && System.nanoTime() < until) Thread.sleep(40);
      check(
          notice(notifications) == null,
          "Changing servers must cancel the old financial notification");
      profile.save(context);
      plan.put("notifications", false);
      test.runOnMainSync(() -> FinanceReminder.sync(context, profile, plan));
      check(
          scheduler.getPendingJob(7401) == null,
          "Disabled notification reminders must not leave a scheduled job");
    } finally {
      scheduler.cancel(7401);
      notifications.cancel(7402);
      restore(configuration, savedConfiguration);
      restore(schedule, savedSchedule);
      if (savedJob != null) scheduler.schedule(savedJob);
      if (savedNotice != null) notifications.notify(7402, savedNotice.getNotification());
    }
  }

  private static StatusBarNotification notice(NotificationManager manager) {
    for (StatusBarNotification notification : manager.getActiveNotifications())
      if (notification.getId() == 7402) return notification;
    return null;
  }

  private static void restore(SharedPreferences preferences, Map<String, ?> values) {
    SharedPreferences.Editor editor = preferences.edit().clear();
    for (Map.Entry<String, ?> entry : values.entrySet()) {
      Object value = entry.getValue();
      String key = entry.getKey();
      if (value instanceof String) editor.putString(key, (String) value);
      else if (value instanceof Integer) editor.putInt(key, (Integer) value);
      else if (value instanceof Long) editor.putLong(key, (Long) value);
      else if (value instanceof Boolean) editor.putBoolean(key, (Boolean) value);
    }
    check(editor.commit(), "Could not restore reminder test preferences");
  }
}
