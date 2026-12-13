package app.thoughts.mobile.modules.authenticator;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.widget.LinearLayout;
import app.thoughts.mobile.core.Feature;
import app.thoughts.mobile.core.Ui;
import app.thoughts.mobile.core.connection.*;
import java.util.concurrent.*;

/** Compatibility host for existing internal intents. The main app hosts the same feature inline. */
public final class AuthenticatorActivity extends Activity implements Feature.Host {
  private AuthenticatorFeature feature;
  private final ExecutorService io = Executors.newSingleThreadExecutor();

  public void onCreate(Bundle state) {
    super.onCreate(state);
    feature = new AuthenticatorFeature(this);
    Ui ui = new Ui(this);
    LinearLayout root = ui.column();
    root.setFitsSystemWindows(true);
    root.setBackgroundColor(Ui.PAPER);
    root.setPadding(ui.dp(24), ui.dp(12), ui.dp(24), ui.dp(12));
    LinearLayout header = new LinearLayout(this);
    header.setGravity(android.view.Gravity.CENTER_VERTICAL);
    header.addView(ui.iconButton("back", "返回", this::finish));
    header.addView(ui.text("验证器", 22, Ui.INK), new LinearLayout.LayoutParams(0, -2, 1));
    header.addView(ui.iconButton("more", "验证器菜单", feature::performHeaderAction));
    root.addView(header);
    android.widget.ScrollView scroll = new android.widget.ScrollView(this);
    LinearLayout surface = ui.column();
    surface.setPadding(0, ui.dp(16), 0, ui.dp(24));
    scroll.addView(surface);
    root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
    feature.render(surface);
    setContentView(root);
  }

  protected void onResume() {
    super.onResume();
    feature.resume();
  }

  protected void onPause() {
    feature.pause();
    super.onPause();
  }

  protected void onDestroy() {
    feature.destroy();
    io.shutdown();
    super.onDestroy();
  }

  protected void onSaveInstanceState(Bundle state) {}

  protected void onActivityResult(int request, int result, Intent data) {
    super.onActivityResult(request, result, data);
    feature.onActivityResult(request, result, data);
  }

  public void onRequestPermissionsResult(int request, String[] permissions, int[] grants) {
    super.onRequestPermissionsResult(request, permissions, grants);
    feature.onRequestPermissionsResult(request, permissions, grants);
  }

  public Activity activity() {
    return this;
  }

  public ServerProfile serverProfile() {
    return ServerProfile.load(this);
  }

  public ServerApi api() {
    return new ServerApi(serverProfile());
  }

  public DeviceAccount account() {
    return new DeviceAccount(this);
  }

  public void authorizationChanged() {}

  public void renderFeatureSettings(LinearLayout surface) {}

  public void configure(ServerProfile profile) {
    profile.save(this);
  }

  public ExecutorService executor() {
    return io;
  }

  public String activeFeature() {
    return "authenticator";
  }

  public void navigate(String id) {}

  public void redraw() {
    if (feature != null) feature.redraw();
  }

  public void status(String value) {
    android.widget.Toast.makeText(this, value, 1).show();
  }
}
