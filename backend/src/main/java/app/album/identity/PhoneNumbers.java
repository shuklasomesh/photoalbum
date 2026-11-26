package app.album.identity;

import java.util.regex.Pattern;

/** Phase 1 is India only: accepts +91XXXXXXXXXX, 91XXXXXXXXXX or 10 digits starting 6-9. */
final class PhoneNumbers {
    private static final Pattern MOBILE = Pattern.compile("^[6-9]\\d{9}$");

    private PhoneNumbers() {}

    /** Returns E.164 (+91...) or null if invalid. */
    static String normalize(String raw) {
        if (raw == null) return null;
        String s = raw.replaceAll("[\\s\\-()]", "");
        if (s.startsWith("+91")) s = s.substring(3);
        else if (s.startsWith("91") && s.length() == 12) s = s.substring(2);
        return MOBILE.matcher(s).matches() ? "+91" + s : null;
    }
}
