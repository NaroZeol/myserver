package app.thoughts.mobile.modules.authenticator;

import android.content.res.AssetManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Matches account issuers against bundled assets. Account data stays on the device. */
final class IssuerIcons {
  private static final Pattern WHITESPACE = Pattern.compile("[\\p{Z}\\s]+");

  private final AssetManager assets;
  private final Map<String, String> aliases = new HashMap<>();
  private final Map<String, String> domains = new HashMap<>();
  private final Map<String, Bitmap> images = new HashMap<>();

  IssuerIcons(AssetManager assets) {
    this.assets = assets;
    try (InputStream stream = assets.open("authenticator/issuers.json")) {
      ByteArrayOutputStream json = new ByteArrayOutputStream();
      byte[] buffer = new byte[4096];
      int read;
      while ((read = stream.read(buffer)) != -1) json.write(buffer, 0, read);
      JSONArray entries = new JSONArray(new String(json.toByteArray(), StandardCharsets.UTF_8));
      for (int i = 0; i < entries.length(); i++) {
        JSONObject entry = entries.getJSONObject(i);
        String asset =
            entry.optString(
                "asset", "authenticator/issuer-icons/" + entry.getString("id") + ".png");
        index(aliases, entry.getJSONArray("aliases"), asset);
        index(domains, entry.getJSONArray("domains"), asset);
      }
    } catch (IOException | JSONException ignored) {
      aliases.clear();
      domains.clear();
    }
  }

  private static void index(Map<String, String> map, JSONArray keys, String asset)
      throws JSONException {
    for (int i = 0; i < keys.length(); i++) map.put(normalize(keys.getString(i)), asset);
  }

  private static String normalize(String value) {
    String folded = Normalizer.normalize(value, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
    return WHITESPACE.matcher(folded).replaceAll(" ").trim();
  }

  String resolve(String issuer, String label) {
    String value = normalize(issuer);
    if (!value.isEmpty()) return match(value);

    // Legacy entries can have the issuer only in the label, e.g. "GitHub: work".
    value = normalize(label);
    String asset = match(value);
    if (asset != null) return asset;
    int separator = value.indexOf(':');
    return separator > 0 ? match(value.substring(0, separator).trim()) : null;
  }

  private String match(String value) {
    String alias = aliases.get(value);
    if (alias != null) return alias;
    if (value.indexOf('.') < 0) return null;

    try {
      URI address = new URI(value.contains("://") ? value : "https://" + value);
      if (!"https".equals(address.getScheme()) && !"http".equals(address.getScheme())) return null;
      String host = address.getHost();
      if (host == null || address.getRawUserInfo() != null) return null;
      if (host.endsWith(".")) host = host.substring(0, host.length() - 1);
      // Start with the most specific domain. AWS wins over Amazon for aws.amazon.com.
      while (!host.isEmpty()) {
        String asset = domains.get(host);
        if (asset != null) return asset;
        int dot = host.indexOf('.');
        if (dot < 0) break;
        host = host.substring(dot + 1);
      }
    } catch (URISyntaxException ignored) {
      // A free-form label need not be an address.
    }
    return null;
  }

  Bitmap image(OtpAccount account) {
    String asset = resolve(account.issuer, account.name);
    if (asset == null) return null;
    if (!images.containsKey(asset)) {
      Bitmap bitmap = null;
      try (InputStream stream = assets.open(asset)) {
        bitmap = BitmapFactory.decodeStream(stream);
      } catch (IOException ignored) {
        // Leave the issuer's generic icon in place.
      }
      images.put(asset, bitmap);
    }
    return images.get(asset);
  }
}
