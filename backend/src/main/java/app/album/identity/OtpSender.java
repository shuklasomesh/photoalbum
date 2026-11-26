package app.album.identity;

/** Adapter for delivering OTPs. Real vendor (DLT-registered in India) is added behind this. */
public interface OtpSender {
    void send(String phoneE164, String code);
}
