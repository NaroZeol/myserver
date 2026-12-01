package app.thoughts.mobile.modules.finance;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.widget.ImageView;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

/** Bundled brand marks; no request to a CDN or financial institution. */
final class FinanceSources {
  private final Activity activity;
  final JSONArray catalog;
  private final Map<String, Bitmap> bitmaps = new HashMap<>();

  FinanceSources(Activity activity) {
    this.activity = activity;
    try (InputStream input = activity.getAssets().open("finance/sources.json")) {
      java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
      byte[] buffer = new byte[4096];
      int count;
      while ((count = input.read(buffer)) != -1) bytes.write(buffer, 0, count);
      catalog = new JSONArray(bytes.toString("UTF-8"));
    } catch (Exception error) {
      throw new IllegalStateException("来源图标加载失败", error);
    }
  }

  private String normalized(String value) {
    return value.toLowerCase(Locale.ROOT).replaceAll("[\\s·._（）()/\\-]+", "");
  }

  JSONObject match(String name) {
    String value = normalized(name);
    JSONObject prefix = null;
    int length = 0;
    for (int i = 0; i < catalog.length(); i++) {
      JSONObject brand = catalog.optJSONObject(i);
      JSONArray aliases = brand.optJSONArray("aliases");
      for (int j = -1; j < aliases.length(); j++) {
        String alias = normalized(j < 0 ? brand.optString("name") : aliases.optString(j));
        if (value.equals(alias)) return brand;
        if (alias.matches(".*[\\u3400-\\u9fff].*")
            && value.startsWith(alias)
            && alias.length() > length) {
          prefix = brand;
          length = alias.length();
        }
      }
    }
    return prefix;
  }

  JSONObject resolve(JSONObject source) {
    String id = source.optString("brand", "");
    JSONObject result = FinanceModel.find(catalog, "id", id);
    if (result == null) result = match(source.optString("name"));
    return result;
  }

  boolean matches(JSONObject source, String query) {
    String needle = normalized(query);
    if (needle.isEmpty() || normalized(source.optString("name")).contains(needle)) return true;
    JSONObject brand = resolve(source);
    if (brand == null) return false;
    if (normalized(brand.optString("name")).contains(needle)) return true;
    JSONArray aliases = brand.optJSONArray("aliases");
    for (int i = 0; aliases != null && i < aliases.length(); i++)
      if (normalized(aliases.optString(i)).contains(needle)) return true;
    return false;
  }

  int color(JSONObject source) {
    JSONObject brand = resolve(source);
    return brand == null ? 0xff968577 : Color.parseColor(brand.optString("color"));
  }

  ImageView icon(JSONObject source) {
    JSONObject brand = resolve(source);
    String id =
        brand == null ? "generic-" + source.optString("kind", "custom") : brand.optString("id");
    Bitmap bitmap = bitmaps.get(id);
    if (bitmap == null)
      try (InputStream input = activity.getAssets().open("finance/source-icons/" + id + ".png")) {
        bitmap = BitmapFactory.decodeStream(input);
        bitmaps.put(id, bitmap);
      } catch (Exception ignored) {
      }
    ImageView view = new ImageView(activity);
    view.setImageBitmap(bitmap);
    view.setScaleType(ImageView.ScaleType.FIT_CENTER);
    view.setImportantForAccessibility(ImageView.IMPORTANT_FOR_ACCESSIBILITY_NO);
    return view;
  }
}
