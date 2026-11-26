package app.album.common;

/** Coarse device/browser bucket for the receive-flow matrix. The raw User-Agent is never stored. */
public final class UaClass {
    private UaClass() {}

    public static String of(String ua) {
        if (ua == null) return "unknown";
        String u = ua.toLowerCase();
        boolean ios = u.contains("iphone") || u.contains("ipad");
        boolean android = u.contains("android");
        if (ios) {
            if (u.contains("instagram") || u.contains("fban") || u.contains("fbav")) return "ios-inapp";
            return u.contains("crios") || u.contains("fxios") ? "ios-chrome-firefox" : "ios-safari";
        }
        if (android) {
            if (u.contains("instagram") || u.contains("fban") || u.contains("fbav") || u.contains("; wv)")) return "android-inapp";
            if (u.contains("samsungbrowser")) return "android-samsung";
            if (u.contains("firefox")) return "android-firefox";
            return u.contains("chrome") ? "android-chrome" : "android-other";
        }
        return "desktop-or-other";
    }
}
