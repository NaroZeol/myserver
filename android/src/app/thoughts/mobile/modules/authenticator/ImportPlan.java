package app.thoughts.mobile.modules.authenticator;

import java.util.*;

/**
 * Imports never duplicate a credential or rewind an HOTP counter. No mutation until confirmation.
 */
public final class ImportPlan {
  public static final class Choice {
    public final OtpAccount incoming, existing;
    public final long counter;

    Choice(OtpAccount incoming, OtpAccount existing, long counter) {
      this.incoming = incoming;
      this.existing = existing;
      this.counter = counter;
    }
  }

  public final List<Choice> choices = new ArrayList<>();
  public int duplicates;

  public ImportPlan(List<OtpAccount> existing, List<OtpAccount> incoming) {
    List<OtpAccount> unique = new ArrayList<>();
    for (OtpAccount a : incoming) {
      OtpAccount match = null;
      for (OtpAccount b : unique)
        if (a.sameCredential(b)) {
          match = b;
          break;
        }
      if (match == null) unique.add(a);
      else {
        duplicates++;
        if (a.type.equals("hotp")) match.counter = Math.max(match.counter, a.counter);
      }
    }
    for (OtpAccount a : unique) {
      OtpAccount match = null;
      for (OtpAccount b : existing)
        if (a.sameCredential(b)) {
          match = b;
          break;
        }
      if (match == null) choices.add(new Choice(a, null, a.counter));
      else {
        duplicates++;
        if (a.type.equals("hotp") && a.counter > match.counter)
          choices.add(new Choice(a, match, a.counter));
      }
    }
  }
}
