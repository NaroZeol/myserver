package app.thoughts.mobile.modules.authenticator;

import android.content.Context;
import android.graphics.*;
import android.graphics.drawable.Drawable;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import app.thoughts.mobile.core.Ui;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.*;
import org.json.JSONArray;
import org.json.JSONObject;

/** Offline public BIN/bank catalog aligned with finance/sources.json and Wallet-style vector renderer. */
final class CardBrand {

  static final class Style {
    final String iconId, bankName, network;
    final int startColor, endColor;

    Style(String iconId, String bankName, String network, int startColor, int endColor) {
      this.iconId = iconId;
      this.bankName = bankName;
      this.network = network;
      this.startColor = startColor;
      this.endColor = endColor;
    }
  }

  static final class BankOption {
    final String id, name;
    final int color;
    final String[] aliases;

    BankOption(String id, String name, int color, String[] aliases) {
      this.id = id;
      this.name = name;
      this.color = color;
      this.aliases = aliases;
    }

    boolean matches(String query) {
      if (query == null || query.isEmpty()) return true;
      String q = query.toLowerCase(Locale.ROOT).trim();
      if (name.toLowerCase(Locale.ROOT).contains(q) || id.contains(q)) return true;
      for (String a : aliases) {
        if (a != null && a.toLowerCase(Locale.ROOT).contains(q)) return true;
      }
      return false;
    }
  }

  private static final class BankEntry {
    final String id, name;
    final int color;
    final String[] aliases;

    BankEntry(String id, String name, int color, String... aliases) {
      this.id = id;
      this.name = name;
      this.color = color;
      this.aliases = aliases;
    }
  }

  private static final BankEntry[] BUILTIN_BANKS = {
    new BankEntry("icbc", "工商银行", 0xffE60013, "中国工商银行", "工行", "工商", "ICBC", "ICBK"),
    new BankEntry("abc", "农业银行", 0xff008568, "中国农业银行", "农行", "农业", "ABC", "ABOC"),
    new BankEntry("boc", "中国银行", 0xffB81C22, "中行", "BOC", "Bank of China", "BKCHCN"),
    new BankEntry("ccb", "建设银行", 0xff0066B3, "中国建设银行", "建行", "建设", "CCB", "PCBC"),
    new BankEntry("bocom", "交通银行", 0xff003A78, "交行", "交通", "BOCOM", "BCM", "Bank of Communications", "COMMCN"),
    new BankEntry("psbc", "邮储银行", 0xff008B54, "中国邮政储蓄银行", "邮政储蓄银行", "邮政储蓄", "邮储", "邮政", "PSBC"),
    new BankEntry("cmb", "招商银行", 0xffD9222A, "招行", "招商", "CMB", "China Merchants Bank", "CMBCNBS"),
    new BankEntry("citic", "中信银行", 0xffD7000F, "中国中信银行", "中信", "CITIC", "CNCB"),
    new BankEntry("spdb", "浦发银行", 0xff004A80, "上海浦东发展银行", "浦发", "SPDB"),
    new BankEntry("cib", "兴业银行", 0xff004B8D, "兴业", "CIB"),
    new BankEntry("cmbc", "民生银行", 0xff007867, "中国民生银行", "民生", "CMBC"),
    new BankEntry("ceb", "光大银行", 0xff7C287C, "中国光大银行", "光大", "CEB"),
    new BankEntry("pab", "平安银行", 0xffF58220, "平安", "PAB", "Ping An Bank"),
    new BankEntry("cgb", "广发银行", 0xffD92029, "广东发展银行", "广发", "CGB"),
    new BankEntry("hxb", "华夏银行", 0xffD71920, "华夏", "HXB"),
    new BankEntry("bob", "北京银行", 0xffD71820, "北京", "BOB", "Bank of Beijing"),
    new BankEntry("zabank", "众安银行", 0xff00C7A0, "ZA Bank", "ZA", "众安", "眾安銀行", "众安銀行", "ZA銀行", "ZABKHK"),
    new BankEntry("hsbc", "汇丰银行", 0xffDB0011, "HSBC", "汇丰", "汇丰银行", "滙豐銀行", "匯豐銀行", "滙豐", "匯豐", "汇丰香港", "香港汇丰", "汇丰中国", "HSBC HK", "HSBC China", "HSBCHK", "HSBCCN", "HSBC Red", "EveryMile"),
    new BankEntry("hangseng", "恒生银行", 0xff00833E, "恒生", "恒生銀行", "Hang Seng", "HASEHK"),
    new BankEntry("standardchartered", "渣打银行", 0xff0473EA, "渣打", "渣打銀行", "Standard Chartered", "SCBL"),
    new BankEntry("bochk", "中银香港", 0xffB81C22, "中銀香港", "中国银行香港", "BOCHK", "BOC HK", "BKCHHK"),
    new BankEntry("dbs", "星展银行", 0xffD71920, "星展", "星展銀行", "DBS", "DHBK"),
    new BankEntry("bea", "东亚银行", 0xffC8102E, "东亚", "東亞銀行", "BEA"),
    new BankEntry("chase", "大通银行", 0xff117ACA, "摩根大通", "大通", "Chase"),
    new BankEntry("bofa", "美国银行", 0xffE31837, "美银", "Bank of America", "BofA"),
    new BankEntry("citi", "花旗银行", 0xff056DAE, "花旗", "花旗銀行", "Citi", "Citibank"),
    new BankEntry("wise", "Wise", 0xff2E6240, "TransferWise", "Wise账户"),
    new BankEntry("nbcb", "宁波银行", 0xffF37021, "宁波", "寧波銀行", "NBCB"),
    new BankEntry("bosc", "上海银行", 0xff005BAC, "上海銀行", "BOSC"),
    new BankEntry("jsb", "江苏银行", 0xff004B91, "江苏", "江蘇銀行", "JSB"),
    new BankEntry("njcb", "南京银行", 0xffD91E2A, "南京", "NJCB"),
    new BankEntry("hzcb", "杭州银行", 0xff007EC6, "杭州", "HZCB"),
    new BankEntry("cdcb", "成都银行", 0xffD93829, "成都", "CDCB"),
    new BankEntry("cscb", "长沙银行", 0xffE60012, "长沙", "CSCB"),
    new BankEntry("srcb", "上海农商银行", 0xff00529B, "上海农商", "SRCB"),
    new BankEntry("szrcb", "深圳农商银行", 0xff0068B7, "深圳农商", "SZRCB"),
    new BankEntry("czb", "浙商银行", 0xffC8102E, "浙商", "CZB"),
    new BankEntry("egbank", "恒丰银行", 0xffB51924, "恒丰", "Hengfeng"),
    new BankEntry("cbhb", "渤海银行", 0xff004B92, "渤海", "CBHB"),
    new BankEntry("cqcb", "重庆银行", 0xffC8102E, "重庆", "CQCB"),
    new BankEntry("cncbi", "中信银行国际", 0xffB81C22, "信银国际", "CNCBI"),
    new BankEntry("ncb", "南洋商业银行", 0xff007A53, "南商", "NCB"),
    new BankEntry("welab", "汇立银行", 0xffE59600, "汇立", "WeLab", "WeLab Bank"),
    new BankEntry("antbank", "蚂蚁银行", 0xff1677FF, "蚂蚁香港", "Ant Bank"),
    new BankEntry("webank", "微众银行", 0xff1860C8, "微众", "WeBank")
  };

  private static final Map<String, String> BIN_TO_ID = new HashMap<>();

  static {
    // Hong Kong & International banks
    putBins(
        "hsbc",
        "621442", "621443", "622406", "622407", "626301", "622360", "622361", "625034", "625096",
        "625098", "622946", "625102", "621250", "420184", "436605", "492111", "496604", "475514",
        "402893", "434676", "436796", "466544", "424197", "513093", "518542", "543122", "550412",
        "514957", "540905", "546950", "555446");
    putBins("zabank", "442751", "448060", "454788", "479592");
    putBins(
        "bochk",
        "535075", "559094", "621212", "621741", "446600", "447297", "493863", "530160", "625042",
        "625141", "625143", "625055");
    putBins(
        "hangseng",
        "400612", "454889", "455707", "493195", "522154", "524042", "621742", "621743");
    putBins(
        "standardchartered",
        "414004", "432565", "442394", "450885", "496657", "548844", "552534", "621268", "621740",
        "622948");
    putBins("dbs", "451835", "476073", "540804", "621744", "621745", "621746", "621747");
    putBins("bea", "406252", "406254", "517636", "622933", "622938");
    putBins("wise", "553022", "544331", "531185", "416598", "425907");
    putBins("chase", "414720", "426684", "485246", "438857", "440066");
    putBins("bofa", "402400", "434256", "542432", "549099");
    putBins("citi", "412800", "541000", "542418");

    // Mainland China major banks (Debit + Credit across UnionPay/Visa/MC/JCB/Amex)
    putBins(
        "cmb",
        "622588", "622580", "622581", "622582", "622598", "621483", "621485", "621486", "622575",
        "622576", "622577", "622578", "622579", "625802", "625803", "628262", "628290", "622609",
        "621286", "623126", "623136", "623262", "690755", "402658", "410062", "439225", "439226",
        "439227", "439228", "468203", "512425", "518710", "518718", "524011", "545619", "545620",
        "545621", "545623", "545947", "356885", "356886", "356887", "356888", "356889", "356890",
        "370285", "370286");
    putBins(
        "boc",
        "621661", "621660", "621662", "621663", "621665", "621666", "621667", "621668", "621669",
        "621756", "621757", "621758", "621759", "621785", "621788", "621620", "622760", "622752",
        "622753", "622755", "622756", "622757", "622758", "622759", "625905", "625906", "625907",
        "625908", "625910", "409665", "409666", "409668", "409669", "409670", "518378", "518379",
        "524864", "524865", "525745", "525746", "356833", "356835");
    putBins(
        "icbc",
        "622200", "622202", "622208", "621202", "621226", "621225", "621558", "621559", "621606",
        "622230", "622235", "622210", "622215", "622237", "622238", "625330", "625331", "625332",
        "625709", "625918", "427010", "427020", "427030", "530970", "530990", "548259", "370246",
        "370247");
    putBins(
        "ccb",
        "622700", "621700", "621284", "621499", "622280", "622166", "625964", "625965", "625966",
        "625362", "625363", "436742", "436745", "489592", "532450", "532458", "553242", "356896");
    putBins(
        "abc",
        "622848", "622845", "622846", "622821", "622822", "622823", "622824", "622825", "622826",
        "622827", "622828", "623052", "625996", "625998", "403361", "404117", "519412", "520082",
        "552599");
    putBins("bocom", "622260", "622262", "622258", "622259", "621335", "622252", "622253", "434910", "521899");
    putBins("psbc", "622188", "621799", "621798", "621599", "622150", "622151", "625919", "621098");
    putBins(
        "citic",
        "621768", "621769", "621770", "621771", "621773", "622678", "622679", "622680", "622688",
        "622689", "622690", "622691", "622692", "622696", "622698", "622916", "622918", "622919",
        "622998", "628206", "628208", "628209", "628370", "628371", "628372", "433670", "510068",
        "520099", "522599", "525666", "548278", "548423");
    putBins(
        "spdb",
        "622521", "622522", "622523", "621792", "622516", "622517", "622518", "625958", "356852",
        "404738", "512663", "515202", "520231", "523085", "531825", "534206", "543218", "549900",
        "551953", "557097");
    putBins(
        "cib",
        "622908", "622909", "622901", "622902", "622922", "621600", "625082", "625083", "625084",
        "625085", "625086", "625087", "625955", "625960", "625961", "625962", "625963", "628212",
        "438588", "438589", "451289", "461982", "486493", "486494", "486861", "523036", "524070");
    putBins(
        "cmbc",
        "622622", "622620", "622621", "622623", "621691", "621692", "623683", "622600", "622601",
        "622602", "622603", "622615", "622616", "622617", "622618", "622619", "625188", "625911",
        "625912", "625913", "356856", "356857", "356858", "356859", "415599", "421393", "545217",
        "545392", "545393", "545431");
    putBins(
        "ceb",
        "621490", "621491", "621492", "622650", "622655", "622657", "622658", "622659", "622660",
        "622661", "622662", "622663", "622665", "622666", "622668", "622673", "622685", "622687",
        "622801", "623155", "623156", "623157", "623158", "623159", "625339", "625975", "625976",
        "625977", "625978", "625979", "625980", "625981", "356837", "356838", "356839", "356840",
        "425862");
    putBins(
        "pab",
        "622155", "622156", "622157", "622525", "622526", "622535", "622536", "622538", "622539",
        "621626", "622298", "622983", "622986", "622989", "623058", "627066", "627067", "627068",
        "627069", "356868", "356869", "415752", "435744", "435745", "483536", "526855", "528020");
    putBins(
        "cgb",
        "622568", "622556", "622557", "622558", "622559", "625072", "621462", "406365", "520790",
        "536998", "537138", "543809", "554088", "558071");
    putBins("hxb", "622630", "622631", "622632", "622636", "622637", "622638", "539867");
    putBins("bob", "621468", "622851", "623111", "622163");
    putBins("bosc", "622892", "622148", "621050", "622268");
    putBins("nbcb", "621279", "622778", "622296");
    putBins("jsb", "622284", "621076");
    putBins("njcb", "622305", "621777");
    putBins("hzcb", "622878", "621417");
    putBins("cdcb", "622993", "621439");
    putBins("cscb", "622866", "621419");
    putBins("srcb", "622324", "621754");
    putBins("szrcb", "622311", "621210");
    putBins("czb", "622309", "621019");
    putBins("egbank", "622384", "621249");
    putBins("cbhb", "622884", "621453");
    putBins("cqcb", "622327", "621271");
  }

  private static Map<String, BankEntry> catalogById;
  private static final Map<String, Bitmap> ICON_CACHE = new HashMap<>();
  private static final Map<String, Bitmap> WATERMARK_CACHE = new HashMap<>();

  private static void putBins(String id, String... bins) {
    for (String b : bins) BIN_TO_ID.put(b, id);
  }

  private CardBrand() {}

  static Style detect(String pan, String title, String networkHint) {
    return detect(null, "", pan, title, networkHint);
  }

  static Style detect(Context ctx, String pan, String title, String networkHint) {
    return detect(ctx, "", pan, title, networkHint);
  }

  static Style detect(
      Context ctx, String bankId, String pan, String title, String networkHint) {
    Map<String, BankEntry> catalog = catalog(ctx);
    String clean = pan == null ? "" : pan.replaceAll("\\s+", "");
    String network =
        networkHint != null && !networkHint.isEmpty() ? networkHint : detectNetworkByPan(clean);
    if (network.isEmpty() && title != null) network = detectNetworkByTitle(title);

    BankEntry bank = null;
    if (bankId != null && !bankId.trim().isEmpty()) {
      bank = catalog.get(bankId.trim());
    }
    if (bank == null && clean.length() >= 8) {
      String id8 = BIN_TO_ID.get(clean.substring(0, 8));
      if (id8 != null) bank = catalog.get(id8);
    }
    if (bank == null && clean.length() >= 6) {
      String id = BIN_TO_ID.get(clean.substring(0, 6));
      if (id != null) bank = catalog.get(id);
    }

    if (bank == null && title != null && !title.trim().isEmpty()) {
      bank = matchByTitle(catalog.values(), title);
    }

    if (bank != null) {
      int[] grad = brandGradient(bank.id, bank.color, network);
      return new Style(bank.id, bank.name, network, grad[0], grad[1]);
    }

    if ("visa".equals(network)) return new Style("", "", network, 0xff1a3478, 0xff0c1a42);
    if ("mastercard".equals(network)) return new Style("", "", network, 0xff2d2926, 0xff161412);
    if ("unionpay".equals(network)) return new Style("", "", network, 0xff184266, 0xff0c243a);
    if ("amex".equals(network)) return new Style("", "", network, 0xff165e7a, 0xff0b3547);
    if ("jcb".equals(network)) return new Style("", "", network, 0xff1b386b, 0xff0e1e3d);
    if ("discover".equals(network)) return new Style("", "", network, 0xff2f3845, 0xff181d24);
    if ("mir".equals(network)) return new Style("", "", network, 0xff135c3e, 0xff093322);
    if ("rupay".equals(network)) return new Style("", "", network, 0xff1b4b7a, 0xff0d2945);
    return new Style("", "", network, 0xff322f2b, 0xff1b1917);
  }

  static List<BankOption> allBanks(Context ctx) {
    Map<String, BankEntry> catalog = catalog(ctx);
    List<BankOption> out = new ArrayList<>(catalog.size());
    for (BankEntry b : catalog.values()) {
      out.add(new BankOption(b.id, b.name, b.color, b.aliases));
    }
    return out;
  }

  static String formatPan(String raw, boolean masked) {
    String clean = raw == null ? "" : raw.replaceAll("\\s+", "");
    if (clean.isEmpty()) return "•••• •••• •••• ••••";
    StringBuilder sb = new StringBuilder();
    for (int i = 0; i < clean.length(); i++) {
      if (i > 0 && i % 4 == 0) sb.append(' ');
      sb.append(masked && i < clean.length() - 4 ? '•' : clean.charAt(i));
    }
    return sb.toString();
  }

  static String formatExpiryInput(String raw) {
    if (raw == null) return "";
    StringBuilder digits = new StringBuilder(4);
    for (int i = 0; i < raw.length() && digits.length() < 4; i++) {
      char c = raw.charAt(i);
      if (c >= '0' && c <= '9') digits.append(c);
    }
    if (digits.length() <= 2) return digits.toString();
    return digits.substring(0, 2) + "/" + digits.substring(2);
  }

  static Bitmap loadIcon(Context ctx, String iconId) {
    if (ctx == null || iconId == null || iconId.isEmpty()) return null;
    synchronized (ICON_CACHE) {
      if (ICON_CACHE.containsKey(iconId)) return ICON_CACHE.get(iconId);
      Bitmap bmp = null;
      try (InputStream in = ctx.getAssets().open("finance/source-icons/" + iconId + ".png")) {
        bmp = trimTransparentPadding(BitmapFactory.decodeStream(in));
      } catch (Exception ignored) {
      }
      ICON_CACHE.put(iconId, bmp);
      return bmp;
    }
  }

  /**
   * Builds a pure-white translucent watermark crest from the bank icon asset so every card carries
   * its own large background mark (removing solid white boxes on icons like HSBC and preserving
   * negative-space inner cutouts on circular badges).
   */
  static Bitmap loadWatermark(Context ctx, String iconId) {
    if (ctx == null || iconId == null || iconId.isEmpty()) return null;
    synchronized (WATERMARK_CACHE) {
      if (WATERMARK_CACHE.containsKey(iconId)) return WATERMARK_CACHE.get(iconId);
      Bitmap src = loadIcon(ctx, iconId);
      Bitmap wm = src == null ? null : toWatermarkBitmap(src);
      WATERMARK_CACHE.put(iconId, wm);
      return wm;
    }
  }

  private static Bitmap toWatermarkBitmap(Bitmap src) {
    int w = src.getWidth(), h = src.getHeight();
    if (w <= 0 || h <= 0) return null;
    int[] px = new int[w * h];
    src.getPixels(px, 0, w, 0, 0, w, h);
    boolean whiteBg =
        isWhiteCorner(px[0])
            && isWhiteCorner(px[w - 1])
            && isWhiteCorner(px[(h - 1) * w])
            && isWhiteCorner(px[h * w - 1]);
    int[] out = new int[px.length];
    for (int i = 0; i < px.length; i++) {
      int c = px[i];
      int a = (c >>> 24) & 0xff;
      if (a < 16) continue;
      int r = (c >> 16) & 0xff;
      int g = (c >> 8) & 0xff;
      int b = c & 0xff;
      int lum = Math.min(r, Math.min(g, b));
      int sat = Math.max(r, Math.max(g, b)) - lum;
      int alpha;
      if (whiteBg) {
        if (lum > 225 && sat < 28) continue;
        alpha = Math.min(255, Math.round((255 - lum) * 1.35f + sat * 1.4f));
      } else {
        // Keep colored emblem strokes bright while fading interior white cutouts for contrast.
        float innerWhite = lum > 220 && sat < 26 ? 0.24f : 1.0f;
        alpha = Math.round(a * innerWhite);
      }
      if (alpha > 0) out[i] = (alpha << 24) | 0x00ffffff;
    }
    return Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888);
  }

  private static boolean isWhiteCorner(int argb) {
    int a = (argb >>> 24) & 0xff;
    int r = (argb >> 16) & 0xff;
    int g = (argb >> 8) & 0xff;
    int b = argb & 0xff;
    return a > 220 && r > 235 && g > 235 && b > 235;
  }

  /** Crops excessive transparent borders on small source favicons so they scale crisply in card badges. */
  private static Bitmap trimTransparentPadding(Bitmap src) {
    if (src == null) return null;
    int w = src.getWidth(), h = src.getHeight();
    if (w <= 0 || h <= 0) return src;
    int[] px = new int[w * h];
    src.getPixels(px, 0, w, 0, 0, w, h);
    int minX = w, minY = h, maxX = -1, maxY = -1;
    for (int y = 0; y < h; y++) {
      int row = y * w;
      for (int x = 0; x < w; x++) {
        if (((px[row + x] >>> 24) & 0xff) > 16) {
          if (x < minX) minX = x;
          if (x > maxX) maxX = x;
          if (y < minY) minY = y;
          if (y > maxY) maxY = y;
        }
      }
    }
    if (maxX < minX || maxY < minY) return src;
    int cw = maxX - minX + 1, ch = maxY - minY + 1;
    if (cw >= w * 0.78f && ch >= h * 0.78f) return src;
    int side = Math.max(cw, ch);
    int pad = Math.max(2, Math.round(side * 0.08f));
    int outSize = side + pad * 2;
    Bitmap out = Bitmap.createBitmap(outSize, outSize, Bitmap.Config.ARGB_8888);
    Canvas canvas = new Canvas(out);
    int dstX = (outSize - cw) / 2;
    int dstY = (outSize - ch) / 2;
    canvas.drawBitmap(
        src,
        new Rect(minX, minY, maxX + 1, maxY + 1),
        new Rect(dstX, dstY, dstX + cw, dstY + ch),
        null);
    if (out != src) src.recycle();
    return out;
  }

  private static synchronized Map<String, BankEntry> catalog(Context ctx) {
    if (catalogById != null) return catalogById;
    Map<String, BankEntry> map = new LinkedHashMap<>();
    for (BankEntry b : BUILTIN_BANKS) map.put(b.id, b);
    if (ctx != null) {
      try (InputStream in = ctx.getAssets().open("finance/sources.json")) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) >= 0) out.write(buf, 0, n);
        JSONArray arr = new JSONArray(out.toString("UTF-8"));
        for (int i = 0; i < arr.length(); i++) {
          JSONObject obj = arr.optJSONObject(i);
          if (obj == null) continue;
          String kind = obj.optString("kind");
          String id = obj.optString("id");
          if (!"bank".equals(kind) && !"wise".equals(id) && !"paypal".equals(id)) continue;
          String name = obj.optString("name");
          int color = parseColor(obj.optString("color"), 0xff756A5D);
          BankEntry existing = map.get(id);
          if (color == 0xff756A5D && existing != null && existing.color != 0xff756A5D) {
            color = existing.color;
          }
          JSONArray al = obj.optJSONArray("aliases");
          LinkedHashSet<String> merged = new LinkedHashSet<>();
          if (existing != null && existing.aliases != null) {
            for (String a : existing.aliases) if (a != null && !a.trim().isEmpty()) merged.add(a);
          }
          if (al != null) {
            for (int j = 0; j < al.length(); j++) {
              String a = al.optString(j);
              if (a != null && !a.trim().isEmpty()) merged.add(a);
            }
          }
          map.put(id, new BankEntry(id, name, color, merged.toArray(new String[0])));
        }
        catalogById = map;
      } catch (Exception ignored) {
      }
    }
    return map;
  }

  private static BankEntry matchByTitle(Collection<BankEntry> entries, String title) {
    String val = normalize(title);
    if (val.isEmpty()) return null;
    BankEntry best = null;
    int bestLen = 0;
    for (BankEntry b : entries) {
      if (val.equals(normalize(b.name))) return b;
      String normName = normalize(b.name);
      if (!normName.isEmpty() && val.contains(normName) && normName.length() > bestLen) {
        best = b;
        bestLen = normName.length();
      }
      for (String a : b.aliases) {
        String na = normalize(a);
        if (na.isEmpty()) continue;
        if (val.equals(na)) return b;
        if (na.length() >= 2 && val.contains(na) && na.length() > bestLen) {
          best = b;
          bestLen = na.length();
        }
      }
    }
    return best;
  }

  private static String normalize(String s) {
    return s == null ? "" : s.toLowerCase(Locale.ROOT).replaceAll("[\\s·._（）()/\\-]+", "");
  }

  private static int parseColor(String hex, int fallback) {
    try {
      return hex != null && hex.startsWith("#") ? Color.parseColor(hex) : fallback;
    } catch (Exception e) {
      return fallback;
    }
  }

  private static int[] brandGradient(String bankId, int baseColor, String network) {
    switch (bankId) {
      case "cmb":
        return new int[] {0xffb81d29, 0xff5c0b13};
      case "hsbc":
        return new int[] {0xff2d3138, 0xff121418};
      case "boc":
        return new int[] {0xff7a1424, 0xff320810};
      case "bochk":
        return new int[] {0xff63252c, 0xff260e12};
      case "icbc":
        return new int[] {0xff3b3735, 0xff191716};
      case "citic":
        return new int[] {0xffa8341e, 0xff4c150b};
      case "cgb":
        return new int[] {0xff6e1f3f, 0xff2d0c19};
      case "hxb":
        return new int[] {0xff8f2e24, 0xff3d120d};
      case "bob":
        return new int[] {0xff82262a, 0xff360e10};
      case "pab":
        return new int[] {0xffc45a18, 0xff592609};
      case "abc":
        return new int[] {0xff0d6e52, 0xff052e22};
      case "psbc":
        return new int[] {0xff0d6b43, 0xff062e1d};
      case "zabank":
        return new int[] {0xff00a884, 0xff004d3c};
      case "ccb":
        return new int[] {0xff0e5494, 0xff072647};
      case "bocom":
        return new int[] {0xff143c6e, 0xff081a33};
      case "spdb":
        return new int[] {0xff154a78, 0xff092238};
      case "cib":
        return new int[] {0xff17487d, 0xff0a2038};
      case "cmbc":
        return new int[] {0xff0f6258, 0xff062b26};
      case "ceb":
        return new int[] {0xff66256b, 0xff2c0f30};
      default:
        int base = baseColor == 0xff756A5D ? networkNeutralColor(network) : baseColor;
        return new int[] {mix(base, 0xff161412, 0.22f), mix(base, 0xff100e0d, 0.58f)};
    }
  }

  private static int networkNeutralColor(String network) {
    if ("visa".equals(network)) return 0xff1e3d8f;
    if ("unionpay".equals(network)) return 0xff1b4b75;
    if ("mastercard".equals(network)) return 0xff3b3530;
    if ("amex".equals(network)) return 0xff1b6b88;
    return 0xff3b3733;
  }

  private static int mix(int a, int b, float ratioB) {
    float ratioA = 1f - ratioB;
    int r = Math.round(((a >> 16) & 0xff) * ratioA + ((b >> 16) & 0xff) * ratioB);
    int g = Math.round(((a >> 8) & 0xff) * ratioA + ((b >> 8) & 0xff) * ratioB);
    int bl = Math.round((a & 0xff) * ratioA + (b & 0xff) * ratioB);
    return 0xff000000 | (clamp(r) << 16) | (clamp(g) << 8) | clamp(bl);
  }

  private static int clamp(int v) {
    return Math.max(0, Math.min(255, v));
  }

  static String detectNetworkByPan(String pan) {
    if (pan == null || pan.isEmpty()) return "";
    String clean = pan.replaceAll("\\s+", "");
    if (clean.startsWith("62") || clean.startsWith("81")) return "unionpay";
    if (clean.startsWith("4")) return "visa";
    if (clean.length() >= 2) {
      int p2 = prefixInt(clean, 2);
      if (p2 == 34 || p2 == 37) return "amex";
      if (p2 >= 51 && p2 <= 55) return "mastercard";
    }
    if (clean.length() >= 4) {
      int p4 = prefixInt(clean, 4);
      if (p4 >= 2221 && p4 <= 2720) return "mastercard";
      if (p4 >= 3528 && p4 <= 3589) return "jcb";
      if (p4 >= 2200 && p4 <= 2204) return "mir";
      if (p4 == 6011 || p4 == 6521) return "discover";
    }
    if (clean.startsWith("65")) return "discover";
    if (clean.startsWith("60")) return "rupay";
    return "";
  }

  private static String detectNetworkByTitle(String title) {
    String lower = title.toLowerCase(Locale.ROOT);
    if (lower.contains("visa")) return "visa";
    if (lower.contains("master") || lower.contains("万事达")) return "mastercard";
    if (lower.contains("unionpay") || lower.contains("银联")) return "unionpay";
    if (lower.contains("amex") || lower.contains("运通")) return "amex";
    if (lower.contains("jcb")) return "jcb";
    return "";
  }

  private static int prefixInt(String s, int len) {
    try {
      return Integer.parseInt(s.substring(0, len));
    } catch (NumberFormatException e) {
      return -1;
    }
  }

  static Drawable cardBackground(Style style, float radiusPx) {
    return cardBackground(style, null, radiusPx);
  }

  static Drawable cardBackground(Style style, Bitmap watermark, float radiusPx) {
    return new Drawable() {
      final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
      final Paint arcPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
      final Paint wmPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
      final Paint sheen = new Paint(Paint.ANTI_ALIAS_FLAG);
      final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);

      public void draw(Canvas c) {
        Rect b = getBounds();
        RectF r = new RectF(b.left, b.top, b.right, b.bottom);
        int mid = mix(style.startColor, style.endColor, 0.48f);
        fill.setShader(
            new LinearGradient(
                r.left,
                r.top,
                r.right,
                r.bottom,
                new int[] {style.startColor, mid, style.endColor},
                new float[] {0f, 0.52f, 1f},
                Shader.TileMode.CLAMP));
        c.drawRoundRect(r, radiusPx, radiusPx, fill);

        c.save();
        Path clip = new Path();
        clip.addRoundRect(r, radiusPx, radiusPx, Path.Direction.CW);
        c.clipPath(clip);

        float w = r.width();
        float h = r.height();
        if (watermark != null && !watermark.isRecycled()) {
          // Alipay-style oversized translucent bank crest watermark anchored bottom-right.
          float targetH = h * 0.86f;
          float aspect = (float) watermark.getWidth() / Math.max(1f, watermark.getHeight());
          float wmH = targetH;
          float wmW = targetH * aspect;
          float cxWm = r.right - wmW * 0.34f;
          float cyWm = r.bottom - wmH * 0.24f;
          c.save();
          c.rotate(-12f, cxWm, cyWm);
          wmPaint.setAlpha(28);
          RectF dst =
              new RectF(cxWm - wmW / 2f, cyWm - wmH / 2f, cxWm + wmW / 2f, cyWm + wmH / 2f);
          c.drawBitmap(watermark, null, dst, wmPaint);
          c.restore();
        } else {
          // Subtle metallic guilloché sweeping rings for generic network cards without a bank logo.
          arcPaint.setStyle(Paint.Style.STROKE);
          float cxArc = r.right * 0.94f;
          float cyArc = r.top + h * 0.88f;
          for (int i = 0; i < 4; i++) {
            arcPaint.setStrokeWidth(Math.max(1.5f, h * 0.008f));
            arcPaint.setColor(i % 2 == 0 ? 0x10ffffff : 0x09ffffff);
            c.drawCircle(cxArc, cyArc, w * (0.28f + i * 0.14f), arcPaint);
          }
        }

        // Top-right soft radial metallic highlight
        float cx = r.left + w * 0.84f;
        float cy = r.top + h * 0.14f;
        float rad = Math.max(w * 0.68f, 1f);
        sheen.setShader(
            new RadialGradient(cx, cy, rad, 0x22ffffff, 0x00ffffff, Shader.TileMode.CLAMP));
        c.drawCircle(cx, cy, rad, sheen);
        c.restore();

        // Crisp translucent top-left-to-bottom-right glass bevel rim
        rim.setStyle(Paint.Style.STROKE);
        rim.setStrokeWidth(2f);
        rim.setShader(
            new LinearGradient(
                r.left, r.top, r.right, r.bottom, 0x3cffffff, 0x10ffffff, Shader.TileMode.CLAMP));
        RectF inset = new RectF(r.left + 1f, r.top + 1f, r.right - 1f, r.bottom - 1f);
        c.drawRoundRect(inset, Math.max(0, radiusPx - 1f), Math.max(0, radiusPx - 1f), rim);
      }

      public void setAlpha(int alpha) {}

      public void setColorFilter(ColorFilter colorFilter) {}

      public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
      }
    };
  }

  static Drawable chipDrawable() {
    return new Drawable() {
      final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

      public void draw(Canvas c) {
        c.save();
        c.translate(getBounds().left, getBounds().top);
        c.scale(getBounds().width() / 36f, getBounds().height() / 26f);
        p.setColor(0xffffffff);
        p.setStyle(Paint.Style.FILL);
        p.setShader(
            new LinearGradient(
                0,
                0,
                36,
                26,
                new int[] {0xfff4e2ad, 0xffd7b96e, 0xffb18f45},
                new float[] {0f, 0.55f, 1f},
                Shader.TileMode.CLAMP));
        c.drawRoundRect(0.6f, 0.6f, 35.4f, 25.4f, 4.5f, 4.5f, p);
        p.setShader(null);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1.0f);
        p.setColor(0x78594216);
        c.drawLine(11.5f, 1, 11.5f, 25, p);
        c.drawLine(24.5f, 1, 24.5f, 25, p);
        c.drawLine(1, 9, 11.5f, 9, p);
        c.drawLine(24.5f, 9, 35, 9, p);
        c.drawLine(1, 17, 11.5f, 17, p);
        c.drawLine(24.5f, 17, 35, 17, p);
        c.drawRoundRect(12, 7.5f, 24, 18.5f, 2.5f, 2.5f, p);
        p.setColor(0x44ffffff);
        p.setStrokeWidth(0.8f);
        c.drawLine(3, 1.4f, 33, 1.4f, p);
        c.restore();
      }

      public void setAlpha(int alpha) {}

      public void setColorFilter(ColorFilter cf) {}

      public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
      }
    };
  }

  static Drawable contactlessDrawable(int color) {
    return new Drawable() {
      final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

      public void draw(Canvas c) {
        c.save();
        c.translate(getBounds().left, getBounds().top);
        c.scale(getBounds().width() / 20f, getBounds().height() / 20f);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeWidth(1.6f);
        p.setColor(color);
        c.drawArc(2, 6.5f, 9, 13.5f, -45, 90, false, p);
        c.drawArc(2, 4f, 13, 16f, -48, 96, false, p);
        c.drawArc(2, 1.5f, 17, 18.5f, -50, 100, false, p);
        c.restore();
      }

      public void setAlpha(int alpha) {}

      public void setColorFilter(ColorFilter cf) {}

      public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
      }
    };
  }

  static View networkBadge(Context ctx, String network, Ui ui) {
    return networkBadge(ctx, network, ui, false);
  }

  static View networkBadge(Context ctx, String network, Ui ui, boolean compact) {
    if ("mastercard".equals(network)) {
      View emblem = new View(ctx);
      emblem.setBackground(
          new Drawable() {
            final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

            public void draw(Canvas c) {
              float w = getBounds().width();
              float h = getBounds().height();
              float r = h * 0.46f;
              float cy = h * 0.5f;
              p.setColor(0xffeb001b);
              c.drawCircle(w * 0.36f, cy, r, p);
              p.setColor(0xdcf79e1b);
              c.drawCircle(w * 0.64f, cy, r, p);
            }

            public void setAlpha(int alpha) {}

            public void setColorFilter(ColorFilter cf) {}

            public int getOpacity() {
              return PixelFormat.TRANSLUCENT;
            }
          });
      emblem.setLayoutParams(
          new LinearLayout.LayoutParams(ui.dp(compact ? 26 : 36), ui.dp(compact ? 16 : 22)));
      return emblem;
    }

    if ("unionpay".equals(network)) {
      LinearLayout badge = new LinearLayout(ctx);
      badge.setGravity(Gravity.CENTER_VERTICAL);
      View tri = new View(ctx);
      tri.setBackground(
          new Drawable() {
            final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

            public void draw(Canvas c) {
              c.save();
              c.scale(getBounds().width() / 24f, getBounds().height() / 16f);
              drawSlanted(c, 1, 0xffff3b30, p);
              drawSlanted(c, 8, 0xff0066b3, p);
              drawSlanted(c, 15, 0xff00928f, p);
              c.restore();
            }

            private void drawSlanted(Canvas c, float x, int color, Paint paint) {
              paint.setColor(color);
              Path path = new Path();
              path.moveTo(x + 2.5f, 1);
              path.lineTo(x + 8.5f, 1);
              path.lineTo(x + 6f, 15);
              path.lineTo(x, 15);
              path.close();
              c.drawPath(path, paint);
            }

            public void setAlpha(int alpha) {}

            public void setColorFilter(ColorFilter cf) {}

            public int getOpacity() {
              return PixelFormat.TRANSLUCENT;
            }
          });
      badge.addView(
          tri, new LinearLayout.LayoutParams(ui.dp(compact ? 17 : 28), ui.dp(compact ? 11 : 18)));
      TextView up = ui.text("银联", 11, 0xf0ffffff);
      up.setTextSize(compact ? 8.5f : 11f);
      up.setTypeface(null, Typeface.BOLD);
      LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
      lp.setMarginStart(ui.dp(compact ? 2 : 4));
      badge.addView(up, lp);
      return badge;
    }

    if ("jcb".equals(network)) {
      View jcb = new View(ctx);
      jcb.setBackground(
          new Drawable() {
            final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

            public void draw(Canvas c) {
              float w = getBounds().width();
              float h = getBounds().height();
              float seg = w / 3.4f;
              p.setColor(0xff0f62ac);
              c.drawRoundRect(0, 0, seg, h, 3, 3, p);
              p.setColor(0xffd9232e);
              c.drawRoundRect(seg * 1.15f, 0, seg * 2.15f, h, 3, 3, p);
              p.setColor(0xff009944);
              c.drawRoundRect(seg * 2.3f, 0, seg * 3.3f, h, 3, 3, p);
            }

            public void setAlpha(int alpha) {}

            public void setColorFilter(ColorFilter cf) {}

            public int getOpacity() {
              return PixelFormat.TRANSLUCENT;
            }
          });
      jcb.setLayoutParams(
          new LinearLayout.LayoutParams(ui.dp(compact ? 22 : 28), ui.dp(compact ? 13 : 17)));
      return jcb;
    }

    String text =
        "visa".equals(network)
            ? "VISA"
            : "amex".equals(network)
                ? "AMEX"
                : "discover".equals(network)
                    ? "DISCOVER"
                    : "mir".equals(network)
                        ? "MIR"
                        : "rupay".equals(network) ? "RuPay" : "";
    if (text.isEmpty()) return null;
    int size = "visa".equals(network) ? (compact ? 13 : 17) : (compact ? 10 : 12);
    TextView tv = ui.text(text, size, 0xf2ffffff);
    tv.setTypeface(
        Typeface.create("sans-serif", "visa".equals(network) ? Typeface.BOLD_ITALIC : Typeface.BOLD));
    tv.setLetterSpacing(0.06f);
    return tv;
  }
}
