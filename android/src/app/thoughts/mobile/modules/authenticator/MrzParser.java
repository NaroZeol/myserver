package app.thoughts.mobile.modules.authenticator;

import java.util.*;

/** Offline ICAO 9303 MRZ parser supporting TD3 (passport 2x44) and TD1 (travel card 3x30). */
final class MrzParser {

  static final class Result {
    final String kind, documentNumber, issuingCountry, nationality, fullNameEn, birthDate, sex, expiryDate;

    Result(
        String kind,
        String documentNumber,
        String issuingCountry,
        String nationality,
        String fullNameEn,
        String birthDate,
        String sex,
        String expiryDate) {
      this.kind = kind;
      this.documentNumber = documentNumber;
      this.issuingCountry = issuingCountry;
      this.nationality = nationality;
      this.fullNameEn = fullNameEn;
      this.birthDate = birthDate;
      this.sex = sex;
      this.expiryDate = expiryDate;
    }
  }

  static Result parse(String raw) {
    if (raw == null) throw new IllegalArgumentException("请粘贴或输入 MRZ 机读码");
    List<String> lines = new ArrayList<>();
    for (String line : raw.replace("\r", "\n").split("\n")) {
      String clean = line.trim().replaceAll("\\s+", "").toUpperCase(Locale.ROOT);
      if (!clean.isEmpty()) lines.add(clean);
    }
    if (lines.size() == 2 && lines.get(0).length() == 44 && lines.get(1).length() == 44) {
      return parseTd3(lines.get(0), lines.get(1));
    }
    if (lines.size() == 3
        && lines.get(0).length() == 30
        && lines.get(1).length() == 30
        && lines.get(2).length() == 30) {
      return parseTd1(lines.get(0), lines.get(1), lines.get(2));
    }
    throw new IllegalArgumentException("需输入护照 2 行×44 字符或通行证 3 行×30 字符机读码");
  }

  private static Result parseTd3(String l1, String l2) {
    validateChars(l1);
    validateChars(l2);
    String issuing = cleanCode(l1.substring(2, 5));
    String fullName = parseName(l1.substring(5, 44));

    String docNumRaw = l2.substring(0, 9);
    checkDigit(docNumRaw, l2.charAt(9), "护照号码校验失败");
    String nationality = cleanCode(l2.substring(10, 13));
    String birthRaw = l2.substring(13, 19);
    checkDigit(birthRaw, l2.charAt(19), "出生日期校验失败");
    String sex = parseSex(l2.charAt(20));
    String expRaw = l2.substring(21, 27);
    checkDigit(expRaw, l2.charAt(27), "有效期校验失败");
    String personalRaw = l2.substring(28, 42);
    if (l2.charAt(42) != '<') checkDigit(personalRaw, l2.charAt(42), "附加信息校验失败");
    String composite = l2.substring(0, 10) + l2.substring(13, 20) + l2.substring(21, 43);
    checkDigit(composite, l2.charAt(43), "机读码总校验失败");

    return new Result(
        IdDocument.KIND_PASSPORT,
        docNumRaw.replace("<", ""),
        issuing,
        nationality,
        fullName,
        formatBirthDate(birthRaw),
        sex,
        formatExpiryDate(expRaw));
  }

  private static Result parseTd1(String l1, String l2, String l3) {
    validateChars(l1);
    validateChars(l2);
    validateChars(l3);
    String issuing = cleanCode(l1.substring(2, 5));
    String docNumRaw = l1.substring(5, 14);
    if (l1.charAt(14) == '<' && l1.length() > 15 && !l1.substring(15, 30).replace("<", "").isEmpty()) {
      // Extended TD1 document number (optional)
      checkDigit(docNumRaw, l1.charAt(14), "证件号码校验失败");
    } else {
      checkDigit(docNumRaw, l1.charAt(14), "证件号码校验失败");
    }
    String birthRaw = l2.substring(0, 6);
    checkDigit(birthRaw, l2.charAt(6), "出生日期校验失败");
    String sex = parseSex(l2.charAt(7));
    String expRaw = l2.substring(8, 14);
    checkDigit(expRaw, l2.charAt(14), "有效期校验失败");
    String nationality = cleanCode(l2.substring(15, 18));
    String composite = l1.substring(5, 30) + l2.substring(0, 7) + l2.substring(8, 15) + l2.substring(18, 29);
    checkDigit(composite, l2.charAt(29), "机读码总校验失败");
    String fullName = parseName(l3);

    return new Result(
        IdDocument.KIND_TRAVEL_PERMIT,
        docNumRaw.replace("<", ""),
        issuing,
        nationality,
        fullName,
        formatBirthDate(birthRaw),
        sex,
        formatExpiryDate(expRaw));
  }

  private static void validateChars(String line) {
    for (int i = 0; i < line.length(); i++) {
      char c = line.charAt(i);
      boolean ok = (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '<';
      if (!ok) throw new IllegalArgumentException("机读码包含非法字符");
    }
  }

  private static void checkDigit(String data, char expectedChar, String errorMessage) {
    int expected = expectedChar == '<' ? 0 : charValue(expectedChar);
    if (expected < 0 || expected > 9) throw new IllegalArgumentException(errorMessage);
    if (computeCheckDigit(data) != expected) throw new IllegalArgumentException(errorMessage);
  }

  static int computeCheckDigit(String data) {
    int[] weights = {7, 3, 1};
    int sum = 0;
    for (int i = 0; i < data.length(); i++) {
      sum += charValue(data.charAt(i)) * weights[i % 3];
    }
    return sum % 10;
  }

  private static int charValue(char c) {
    if (c == '<') return 0;
    if (c >= '0' && c <= '9') return c - '0';
    if (c >= 'A' && c <= 'Z') return c - 'A' + 10;
    throw new IllegalArgumentException("机读码字符无效");
  }

  private static String cleanCode(String raw) {
    return raw.replace("<", "").trim();
  }

  private static String parseName(String raw) {
    String[] split = raw.split("<<", 2);
    String surname = split[0].replace("<", " ").trim().replaceAll("\\s+", " ");
    String given = split.length > 1 ? split[1].replace("<", " ").trim().replaceAll("\\s+", " ") : "";
    if (surname.isEmpty()) return given;
    if (given.isEmpty()) return surname;
    return surname + " " + given;
  }

  private static String parseSex(char c) {
    if (c == 'M') return "M";
    if (c == 'F') return "F";
    return "";
  }

  private static String formatBirthDate(String yymmdd) {
    if (!yymmdd.matches("\\d{6}")) return "";
    int yy = Integer.parseInt(yymmdd.substring(0, 2));
    int currentTwoDigit = Calendar.getInstance(Locale.ROOT).get(Calendar.YEAR) % 100;
    int year = (yy <= currentTwoDigit ? 2000 : 1900) + yy;
    return String.format(Locale.ROOT, "%04d-%s-%s", year, yymmdd.substring(2, 4), yymmdd.substring(4, 6));
  }

  private static String formatExpiryDate(String yymmdd) {
    if (!yymmdd.matches("\\d{6}")) return "";
    int yy = Integer.parseInt(yymmdd.substring(0, 2));
    int year = (yy < 80 ? 2000 : 1900) + yy;
    return String.format(Locale.ROOT, "%04d-%s-%s", year, yymmdd.substring(2, 4), yymmdd.substring(4, 6));
  }
}
