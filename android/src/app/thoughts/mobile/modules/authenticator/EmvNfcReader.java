package app.thoughts.mobile.modules.authenticator;

import android.nfc.tech.IsoDep;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.*;

/** Zero-dependency EMV / PBOC contactless reader for UnionPay, Visa, Mastercard, Amex, JCB, etc. */
final class EmvNfcReader {

  static final class CardData {
    final String pan, expiry, label, network, issuerHint;

    CardData(String pan, String expiry, String label, String network) {
      this(pan, expiry, label, network, "");
    }

    CardData(String pan, String expiry, String label, String network, String issuerHint) {
      this.pan = pan;
      this.expiry = expiry;
      this.label = label;
      this.network = network;
      this.issuerHint = issuerHint == null ? "" : issuerHint;
    }
  }

  interface Transceiver {
    byte[] transceive(byte[] command) throws Exception;
  }

  private static final class AppCandidate {
    final byte[] aid;
    final String label;
    final int priority;

    AppCandidate(byte[] aid, String label, int priority) {
      this.aid = aid;
      this.label = label;
      this.priority = priority;
    }
  }

  private static final class Response {
    final byte[] data;
    final int sw;

    Response(byte[] data, int sw) {
      this.data = data;
      this.sw = sw;
    }

    boolean ok() {
      int sw1 = (sw >> 8) & 0xff;
      return sw == 0x9000 || ((sw1 == 0x62 || sw1 == 0x63) && data.length > 0);
    }

    void destroy() {
      Arrays.fill(data, (byte) 0);
    }
  }

  private static final byte[] PPSE = "2PAY.SYS.DDF01".getBytes(StandardCharsets.US_ASCII);
  private static final byte[] PSE = "1PAY.SYS.DDF01".getBytes(StandardCharsets.US_ASCII);

  private static final String[] FALLBACK_AIDS = {
    // UnionPay PBOC / qPBOC (Debit, Credit, Quasi-Credit, EC, Dual, Generic)
    "A000000333010101",
    "A000000333010102",
    "A000000333010103",
    "A000000333010106",
    "A000000333010108",
    "A0000003330101",
    // Visa (Credit/Debit, Electron, V PAY, Visa Plus)
    "A0000000031010",
    "A0000000032010",
    "A0000000032020",
    "A0000000038010",
    // Mastercard / Maestro / Cirrus
    "A0000000041010",
    "A0000000043060",
    "A0000000042203",
    "A0000000043010",
    // American Express
    "A000000025010801",
    "A000000025010402",
    "A00000002501",
    // JCB
    "A0000000651010",
    // Discover / Diners / Pulse
    "A0000001523010",
    "A0000001524010",
    "A0000003241010",
    // MIR, RuPay, Interac, CB, Bancomat, EFTPOS
    "A0000006581010",
    "A0000006582010",
    "A0000005241010",
    "A0000002771010",
    "A0000000421010",
    "A0000001544442",
    "A00000038410"
  };

  private static final byte[][] TTQ_CANDIDATES = {
    new byte[] {(byte) 0x36, 0x00, 0x40, 0x00},
    new byte[] {(byte) 0x26, 0x00, 0x00, 0x00},
    new byte[] {(byte) 0xB6, 0x20, (byte) 0xC0, 0x00}
  };

  private static final SecureRandom RNG = new SecureRandom();

  private EmvNfcReader() {}

  static CardData read(IsoDep iso) throws Exception {
    return read(iso::transceive);
  }

  static CardData read(Transceiver io) throws Exception {
    List<AppCandidate> candidates = discoverApps(io);
    CardData bestPartial = null;

    for (AppCandidate app : candidates) {
      CardData found = readApplication(io, app);
      if (found == null) continue;
      if (!found.pan.isEmpty() && !found.expiry.isEmpty() && luhn(found.pan)) return found;
      if (!found.pan.isEmpty() && bestPartial == null) bestPartial = found;
    }

    if (bestPartial != null) return bestPartial;
    throw new IllegalStateException("未读取到银行卡号");
  }

  private static List<AppCandidate> discoverApps(Transceiver io) throws Exception {
    List<AppCandidate> out = new ArrayList<>();
    Set<String> seen = new HashSet<>();

    discoverDirectory(io, PPSE, out, seen);
    if (out.isEmpty()) discoverDirectory(io, PSE, out, seen);

    out.sort((a, b) -> Integer.compare(a.priority, b.priority));

    for (String hex : FALLBACK_AIDS) {
      if (seen.add(hex)) out.add(new AppCandidate(fromHex(hex), "", 999));
    }
    return out;
  }

  private static void discoverDirectory(
      Transceiver io, byte[] dfName, List<AppCandidate> out, Set<String> seen) throws Exception {
    Response resp = sendApdu(io, selectCmd(dfName));
    try {
      if (!resp.ok()) return;
      List<byte[]> templates = new ArrayList<>();
      collectTagValues(resp.data, "61", templates);
      for (byte[] tpl : templates) {
        Map<String, byte[]> tags = flattenTlvs(tpl);
        byte[] aid = tags.get("4F");
        if (aid == null || aid.length < 5) continue;
        String key = toHex(aid);
        if (!seen.add(key)) continue;
        String label = tags.containsKey("50") ? safeAscii(tags.get("50")) : "";
        byte[] prio = tags.get("87");
        int p = prio != null && prio.length > 0 ? (prio[0] & 0x0f) : 99;
        out.add(new AppCandidate(aid, label, p));
      }
      if (templates.isEmpty()) {
        Map<String, byte[]> tags = flattenTlvs(resp.data);
        byte[] aid = tags.get("4F");
        if (aid != null && aid.length >= 5) {
          String key = toHex(aid);
          if (seen.add(key)) {
            String label = tags.containsKey("50") ? safeAscii(tags.get("50")) : "";
            out.add(new AppCandidate(aid, label, 99));
          }
        }
      }
    } finally {
      resp.destroy();
    }
  }

  private static CardData readApplication(Transceiver io, AppCandidate app) throws Exception {
    Response sel = sendApdu(io, selectCmd(app.aid));
    byte[] pdol = null;
    String appLabel = app.label;
    StringBuilder hintBuf = new StringBuilder();
    appendHint(hintBuf, app.label);
    try {
      if (!sel.ok()) return null;
      Map<String, byte[]> fci = flattenTlvs(sel.data);
      pdol = fci.get("9F38");
      if (appLabel.isEmpty()) {
        if (fci.containsKey("9F12")) appLabel = safeAscii(fci.get("9F12"));
        else if (fci.containsKey("50")) appLabel = safeAscii(fci.get("50"));
      }
      collectIssuerHints(fci, hintBuf);
    } finally {
      sel.destroy();
    }

    String aidHex = toHex(app.aid);
    String pan = "";
    String expiry = "";
    byte[] afl = null;

    int ttqAttempts = containsTag9F66(pdol) ? TTQ_CANDIDATES.length : 1;
    for (int t = 0; t < ttqAttempts; t++) {
      Response gpo = sendApdu(io, buildGpo(pdol, aidHex, TTQ_CANDIDATES[t]));
      try {
        if (!gpo.ok()) {
          if (gpo.sw == 0x6985 || gpo.sw == 0x6984 || gpo.sw == 0x6A88) continue;
          break;
        }
        if (gpo.data.length >= 2 && (gpo.data[0] & 0xff) == 0x80) {
          Map<String, byte[]> outer = flattenTlvs(gpo.data);
          byte[] prim = outer.get("80");
          if (prim != null && prim.length > 2) afl = Arrays.copyOfRange(prim, 2, prim.length);
        } else {
          Map<String, byte[]> gpoTags = flattenTlvs(gpo.data);
          String[] direct = extractPanAndExpiry(gpoTags);
          if (!direct[0].isEmpty()) pan = direct[0];
          if (!direct[1].isEmpty()) expiry = direct[1];
          if (appLabel.isEmpty() && gpoTags.containsKey("50")) appLabel = safeAscii(gpoTags.get("50"));
          collectIssuerHints(gpoTags, hintBuf);
          afl = gpoTags.get("94");
        }
        break;
      } finally {
        gpo.destroy();
      }
    }

    if (afl != null && afl.length >= 4 && (pan.isEmpty() || expiry.isEmpty())) {
      for (int i = 0; i + 3 < afl.length; i += 4) {
        int sfi = (afl[i] & 0xff) >> 3;
        int firstRec = afl[i + 1] & 0xff;
        int lastRec = afl[i + 2] & 0xff;
        if (sfi <= 0 || sfi > 30 || firstRec <= 0 || lastRec < firstRec || lastRec - firstRec > 16)
          continue;
        for (int rec = firstRec; rec <= lastRec; rec++) {
          String[] parsed = readRecord(io, sfi, rec, appLabel);
          if (pan.isEmpty() && !parsed[0].isEmpty()) pan = parsed[0];
          if (expiry.isEmpty() && !parsed[1].isEmpty()) expiry = parsed[1];
          if (appLabel.isEmpty() && !parsed[2].isEmpty()) appLabel = parsed[2];
          appendHint(hintBuf, parsed[3]);
          if (!pan.isEmpty() && !expiry.isEmpty() && luhn(pan)) {
            return makeCardData(pan, expiry, aidHex, appLabel, hintBuf.toString());
          }
        }
      }
    }

    // Fallback: some cards reject GPO for offline terminal TTQ or omit AFL; scan common SFIs directly.
    if (pan.isEmpty() || expiry.isEmpty()) {
      for (int sfi = 1; sfi <= 4; sfi++) {
        for (int rec = 1; rec <= 4; rec++) {
          String[] parsed = readRecord(io, sfi, rec, appLabel);
          if (parsed == null) break;
          if (pan.isEmpty() && !parsed[0].isEmpty()) pan = parsed[0];
          if (expiry.isEmpty() && !parsed[1].isEmpty()) expiry = parsed[1];
          if (appLabel.isEmpty() && !parsed[2].isEmpty()) appLabel = parsed[2];
          appendHint(hintBuf, parsed[3]);
          if (!pan.isEmpty() && !expiry.isEmpty() && luhn(pan)) {
            return makeCardData(pan, expiry, aidHex, appLabel, hintBuf.toString());
          }
        }
      }
    }

    return pan.isEmpty() ? null : makeCardData(pan, expiry, aidHex, appLabel, hintBuf.toString());
  }

  private static String[] readRecord(Transceiver io, int sfi, int rec, String knownLabel)
      throws Exception {
    byte p2 = (byte) ((sfi << 3) | 4);
    Response resp = sendApdu(io, new byte[] {0x00, (byte) 0xB2, (byte) rec, p2, 0x00});
    try {
      if (!resp.ok()) {
        if (resp.sw == 0x6A83 || resp.sw == 0x6A82) return null;
        return new String[] {"", "", "", ""};
      }
      Map<String, byte[]> tags = flattenTlvs(resp.data);
      String[] pe = extractPanAndExpiry(tags);
      String lbl = knownLabel;
      if (lbl.isEmpty()) {
        if (tags.containsKey("9F12")) lbl = safeAscii(tags.get("9F12"));
        else if (tags.containsKey("50")) lbl = safeAscii(tags.get("50"));
      }
      StringBuilder extra = new StringBuilder();
      collectIssuerHints(tags, extra);
      return new String[] {pe[0], pe[1], lbl, extra.toString()};
    } finally {
      resp.destroy();
    }
  }

  private static void collectIssuerHints(Map<String, byte[]> tags, StringBuilder out) {
    if (tags.containsKey("9F12")) appendHint(out, safeAscii(tags.get("9F12")));
    if (tags.containsKey("50")) appendHint(out, safeAscii(tags.get("50")));
    if (tags.containsKey("5F54")) appendHint(out, safeAscii(tags.get("5F54")));
    if (tags.containsKey("5F50")) appendHint(out, safeAscii(tags.get("5F50")));
  }

  private static void appendHint(StringBuilder out, String value) {
    if (value == null) return;
    String t = value.trim();
    if (t.isEmpty()) return;
    if (out.length() > 0) out.append(' ');
    out.append(t);
  }

  private static String[] extractPanAndExpiry(Map<String, byte[]> tags) {
    String pan = "";
    String expiry = "";

    if (tags.containsKey("5A")) pan = parseBcdPan(tags.get("5A"));
    if (tags.containsKey("5F24")) expiry = parseExpiry(tags.get("5F24"));

    byte[] track2 = tags.containsKey("57") ? tags.get("57") : tags.get("9F6B");
    if (track2 != null) {
      String[] t2 = parseTrack2(track2);
      if (pan.isEmpty() && !t2[0].isEmpty()) pan = t2[0];
      if (expiry.isEmpty() && !t2[1].isEmpty()) expiry = t2[1];
    }

    if (pan.length() < 13 || pan.length() > 19) pan = "";
    return new String[] {pan, expiry};
  }

  private static CardData makeCardData(
      String pan, String expiry, String aidHex, String rawLabel, String issuerHint) {
    String network = detectNetwork(aidHex, pan);
    String friendly = friendlyLabel(aidHex, rawLabel, network);
    return new CardData(pan, expiry, friendly, network, issuerHint);
  }

  private static String detectNetwork(String aidHex, String pan) {
    if (aidHex.startsWith("A000000333")) return "unionpay";
    if (aidHex.startsWith("A000000003")) return "visa";
    if (aidHex.startsWith("A000000004")) return "mastercard";
    if (aidHex.startsWith("A000000025")) return "amex";
    if (aidHex.startsWith("A000000065")) return "jcb";
    if (aidHex.startsWith("A000000152") || aidHex.startsWith("A000000324")) return "discover";
    if (aidHex.startsWith("A000000658")) return "mir";
    if (aidHex.startsWith("A000000524")) return "rupay";
    return CardBrand.detectNetworkByPan(pan);
  }

  private static String friendlyLabel(String aidHex, String rawLabel, String network) {
    if ("A000000333010101".equals(aidHex)) return "银联借记卡";
    if ("A000000333010102".equals(aidHex)) return "银联信用卡";
    if ("A000000333010103".equals(aidHex)) return "银联准贷记卡";
    if (aidHex.startsWith("A000000333010106")) return "银联电子现金";
    if ("A0000000043060".equals(aidHex)) return "Maestro";
    if (!rawLabel.isEmpty()) {
      String upper = rawLabel.toUpperCase(Locale.ROOT);
      if (upper.contains("PBOC DEBIT") || upper.contains("UNIONPAY DEBIT")) return "银联借记卡";
      if (upper.contains("PBOC CREDIT") || upper.contains("UNIONPAY CREDIT")) return "银联信用卡";
      if (upper.contains("PBOC")) return "银联卡";
      return rawLabel;
    }
    if ("unionpay".equals(network)) return "银联卡";
    if ("visa".equals(network)) return "Visa";
    if ("mastercard".equals(network)) return "Mastercard";
    if ("amex".equals(network)) return "American Express";
    if ("jcb".equals(network)) return "JCB";
    if ("discover".equals(network)) return "Discover";
    if ("mir".equals(network)) return "MIR";
    if ("rupay".equals(network)) return "RuPay";
    return "银行卡";
  }

  private static byte[] buildGpo(byte[] pdol, String aidHex, byte[] ttq) {
    if (pdol == null || pdol.length == 0) {
      return new byte[] {(byte) 0x80, (byte) 0xA8, 0x00, 0x00, 0x02, (byte) 0x83, 0x00, 0x00};
    }
    ByteArrayOutputStream dolData = new ByteArrayOutputStream();
    boolean unionPay = aidHex.startsWith("A000000333");
    int i = 0;
    while (i < pdol.length) {
      int tagStart = i;
      i = skipTag(pdol, i);
      String tag = toHex(Arrays.copyOfRange(pdol, tagStart, i));
      if (i >= pdol.length) break;
      int len = pdol[i++] & 0xff;
      if (len == 0) continue;
      byte[] value = pdolValue(tag, len, unionPay, ttq);
      dolData.write(value, 0, len);
    }
    byte[] payload = dolData.toByteArray();
    ByteArrayOutputStream cmd = new ByteArrayOutputStream();
    cmd.write(0x80);
    cmd.write(0xA8);
    cmd.write(0x00);
    cmd.write(0x00);
    int totalLen = 2 + (payload.length >= 128 ? 1 : 0) + payload.length;
    cmd.write(totalLen);
    cmd.write(0x83);
    if (payload.length >= 128) cmd.write(0x81);
    cmd.write(payload.length);
    cmd.write(payload, 0, payload.length);
    cmd.write(0x00);
    return cmd.toByteArray();
  }

  private static boolean containsTag9F66(byte[] pdol) {
    if (pdol == null) return false;
    int i = 0;
    while (i < pdol.length) {
      int start = i;
      i = skipTag(pdol, i);
      if (toHex(Arrays.copyOfRange(pdol, start, i)).equals("9F66")) return true;
      if (i < pdol.length) i++;
    }
    return false;
  }

  private static byte[] pdolValue(String tag, int len, boolean unionPay, byte[] ttq) {
    byte[] out = new byte[len];
    byte[] src = null;
    if ("9F66".equals(tag)) src = ttq;
    else if ("9F02".equals(tag)) src = new byte[] {0x00, 0x00, 0x00, 0x00, 0x01, 0x00};
    else if ("9F03".equals(tag)) src = new byte[6];
    else if ("9F1A".equals(tag) || "5F2A".equals(tag)) {
      src = unionPay ? new byte[] {0x01, 0x56} : new byte[] {0x08, 0x40};
    } else if ("9A".equals(tag)) {
      Calendar cal = Calendar.getInstance();
      int yy = cal.get(Calendar.YEAR) % 100;
      int mm = cal.get(Calendar.MONTH) + 1;
      int dd = cal.get(Calendar.DAY_OF_MONTH);
      src = new byte[] {toBcd(yy), toBcd(mm), toBcd(dd)};
    } else if ("9F37".equals(tag)) {
      src = new byte[len];
      RNG.nextBytes(src);
    } else if ("9F35".equals(tag)) {
      src = new byte[] {0x22};
    } else if ("9F33".equals(tag)) {
      src = new byte[] {(byte) 0xE0, (byte) 0xF8, (byte) 0xC8};
    } else if ("9F40".equals(tag)) {
      src = new byte[] {0x60, 0x00, (byte) 0xF0, (byte) 0xA0, 0x01};
    } else if ("9F7A".equals(tag)) {
      src = new byte[] {0x01};
    }
    if (src != null) System.arraycopy(src, 0, out, 0, Math.min(len, src.length));
    return out;
  }

  private static byte toBcd(int val) {
    return (byte) (((val / 10) << 4) | (val % 10));
  }

  private static byte[] selectCmd(byte[] aid) {
    byte[] cmd = new byte[6 + aid.length];
    cmd[0] = 0x00;
    cmd[1] = (byte) 0xA4;
    cmd[2] = 0x04;
    cmd[3] = 0x00;
    cmd[4] = (byte) aid.length;
    System.arraycopy(aid, 0, cmd, 5, aid.length);
    cmd[cmd.length - 1] = 0x00;
    return cmd;
  }

  private static Response sendApdu(Transceiver io, byte[] command) throws Exception {
    byte[] current = command.clone();
    byte[] raw = null;
    for (int retry = 0; retry < 3; retry++) {
      raw = io.transceive(current);
      if (raw == null || raw.length < 2) return new Response(new byte[0], 0);
      int sw1 = raw[raw.length - 2] & 0xff;
      int sw2 = raw[raw.length - 1] & 0xff;
      if (sw1 == 0x6C && current.length >= 5) {
        current[current.length - 1] = (byte) sw2;
        Arrays.fill(raw, (byte) 0);
        continue;
      }
      if (sw1 == 0x61) {
        ByteArrayOutputStream chain = new ByteArrayOutputStream();
        chain.write(raw, 0, raw.length - 2);
        Arrays.fill(raw, (byte) 0);
        int left = sw2;
        for (int chunk = 0; chunk < 8; chunk++) {
          byte[] more = io.transceive(new byte[] {0x00, (byte) 0xC0, 0x00, 0x00, (byte) left});
          if (more == null || more.length < 2) return new Response(chain.toByteArray(), 0);
          chain.write(more, 0, more.length - 2);
          int mSw1 = more[more.length - 2] & 0xff;
          int mSw2 = more[more.length - 1] & 0xff;
          Arrays.fill(more, (byte) 0);
          if (mSw1 != 0x61) return new Response(chain.toByteArray(), (mSw1 << 8) | mSw2);
          left = mSw2;
        }
        return new Response(chain.toByteArray(), 0x9000);
      }
      byte[] data = Arrays.copyOf(raw, raw.length - 2);
      Arrays.fill(raw, (byte) 0);
      return new Response(data, (sw1 << 8) | sw2);
    }
    return new Response(new byte[0], 0);
  }

  private static void collectTagValues(byte[] buf, String targetTag, List<byte[]> out) {
    int i = 0;
    while (i < buf.length) {
      int tagFirst = buf[i] & 0xff;
      if (tagFirst == 0x00 || tagFirst == 0xFF) {
        i++;
        continue;
      }
      int tagStart = i;
      i = skipTag(buf, i);
      String tag = toHex(Arrays.copyOfRange(buf, tagStart, i));
      if (i >= buf.length) break;
      int[] lenRes = readLength(buf, i);
      int valStart = lenRes[0];
      int valLen = lenRes[1];
      if (valLen < 0 || valStart + valLen > buf.length) break;
      byte[] val = Arrays.copyOfRange(buf, valStart, valStart + valLen);
      if (tag.equals(targetTag)) out.add(val);
      else if ((tagFirst & 0x20) != 0) collectTagValues(val, targetTag, out);
      i = valStart + valLen;
    }
  }

  private static Map<String, byte[]> flattenTlvs(byte[] buf) {
    Map<String, byte[]> map = new LinkedHashMap<>();
    parseTlvInto(buf, map);
    return map;
  }

  private static void parseTlvInto(byte[] buf, Map<String, byte[]> map) {
    int i = 0;
    while (i < buf.length) {
      int tagFirst = buf[i] & 0xff;
      if (tagFirst == 0x00 || tagFirst == 0xFF) {
        i++;
        continue;
      }
      int tagStart = i;
      i = skipTag(buf, i);
      String tag = toHex(Arrays.copyOfRange(buf, tagStart, i));
      if (i >= buf.length) break;
      int[] lenRes = readLength(buf, i);
      int valStart = lenRes[0];
      int valLen = lenRes[1];
      if (valLen < 0 || valStart + valLen > buf.length) break;
      byte[] val = Arrays.copyOfRange(buf, valStart, valStart + valLen);
      if (!map.containsKey(tag)) map.put(tag, val);
      if ((tagFirst & 0x20) != 0) parseTlvInto(val, map);
      i = valStart + valLen;
    }
  }

  private static int skipTag(byte[] buf, int pos) {
    if (pos >= buf.length) return pos;
    int first = buf[pos++] & 0xff;
    if ((first & 0x1F) == 0x1F) {
      while (pos < buf.length && (buf[pos++] & 0x80) != 0) {}
    }
    return pos;
  }

  private static int[] readLength(byte[] buf, int pos) {
    if (pos >= buf.length) return new int[] {pos, -1};
    int b = buf[pos++] & 0xff;
    if ((b & 0x80) == 0) return new int[] {pos, b};
    int numBytes = b & 0x7f;
    if (numBytes == 0 || numBytes > 3 || pos + numBytes > buf.length) return new int[] {pos, -1};
    int len = 0;
    for (int k = 0; k < numBytes; k++) len = (len << 8) | (buf[pos++] & 0xff);
    return new int[] {pos, len};
  }

  private static String parseBcdPan(byte[] bytes) {
    StringBuilder sb = new StringBuilder();
    for (byte b : bytes) {
      int hi = (b >> 4) & 0x0f;
      int lo = b & 0x0f;
      if (hi == 0x0f) break;
      if (hi <= 9) sb.append((char) ('0' + hi));
      if (lo == 0x0f) break;
      if (lo <= 9) sb.append((char) ('0' + lo));
    }
    return sb.toString();
  }

  private static String parseExpiry(byte[] bytes) {
    if (bytes == null || bytes.length < 2) return "";
    String hex = toHex(bytes);
    if (hex.length() < 4) return "";
    String yy = hex.substring(0, 2);
    String mm = hex.substring(2, 4);
    try {
      int m = Integer.parseInt(mm);
      if (m < 1 || m > 12) return "";
      Integer.parseInt(yy);
    } catch (NumberFormatException e) {
      return "";
    }
    return mm + "/" + yy;
  }

  private static String[] parseTrack2(byte[] bytes) {
    StringBuilder pan = new StringBuilder();
    StringBuilder exp = new StringBuilder();
    int state = 0; // 0 = PAN, 1 = YYMM
    for (byte b : bytes) {
      int[] nibbles = {(b >> 4) & 0x0f, b & 0x0f};
      for (int n : nibbles) {
        if (state == 0) {
          if (n == 0x0D) state = 1;
          else if (n <= 9) pan.append((char) ('0' + n));
          else return new String[] {"", ""};
        } else if (state == 1) {
          if (n <= 9) {
            exp.append((char) ('0' + n));
            if (exp.length() == 4) {
              state = 2;
              break;
            }
          } else {
            state = 2;
            break;
          }
        }
      }
      if (state == 2) break;
    }
    String mmYy = "";
    if (exp.length() == 4) {
      String yy = exp.substring(0, 2);
      String mm = exp.substring(2, 4);
      try {
        int m = Integer.parseInt(mm);
        if (m >= 1 && m <= 12) mmYy = mm + "/" + yy;
      } catch (NumberFormatException ignored) {}
    }
    return new String[] {pan.toString(), mmYy};
  }

  static boolean luhn(String pan) {
    if (pan == null || pan.length() < 13 || pan.length() > 19) return false;
    int sum = 0;
    boolean dbl = false;
    for (int i = pan.length() - 1; i >= 0; i--) {
      char c = pan.charAt(i);
      if (c < '0' || c > '9') return false;
      int d = c - '0';
      if (dbl) {
        d *= 2;
        if (d > 9) d -= 9;
      }
      sum += d;
      dbl = !dbl;
    }
    return sum % 10 == 0;
  }

  private static String safeAscii(byte[] bytes) {
    StringBuilder sb = new StringBuilder();
    for (byte b : bytes) {
      int c = b & 0xff;
      if (c >= 0x20 && c < 0x7f) sb.append((char) c);
    }
    return sb.toString().trim();
  }

  private static String toHex(byte[] bytes) {
    char[] hex = "0123456789ABCDEF".toCharArray();
    char[] out = new char[bytes.length * 2];
    for (int i = 0; i < bytes.length; i++) {
      int v = bytes[i] & 0xff;
      out[i * 2] = hex[v >>> 4];
      out[i * 2 + 1] = hex[v & 0x0f];
    }
    return new String(out);
  }

  private static byte[] fromHex(String hex) {
    byte[] out = new byte[hex.length() / 2];
    for (int i = 0; i < out.length; i++) {
      int hi = Character.digit(hex.charAt(i * 2), 16);
      int lo = Character.digit(hex.charAt(i * 2 + 1), 16);
      out[i] = (byte) ((hi << 4) | lo);
    }
    return out;
  }
}
