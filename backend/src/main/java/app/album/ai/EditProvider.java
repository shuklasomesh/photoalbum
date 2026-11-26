package app.album.ai;

/**
 * Adapter for anything that performs an AI edit: the self-hosted worker today, hosted APIs
 * (fal.ai, Gemini) later. Pricing never lives in code: cost comes from configuration.
 */
public interface EditProvider {
    String name();

    boolean supports(String task);

    /** Starts a job. Synchronous providers return a finished result immediately. */
    Result submit(Request request) throws ProviderException;

    /** For asynchronous providers; synchronous ones never return PENDING so this is not called. */
    Result poll(String providerRef) throws ProviderException;

    /** Cost of one job in micro-units of the billing currency, from config and measured duration. */
    long costMicros(String task, long durationMs);

    record Request(String task, byte[] image, byte[] mask) {}

    enum Status { DONE, PENDING }

    record Result(Status status, String providerRef, byte[] output, String mime, String model, long durationMs, int faces) {
        static Result done(byte[] output, String mime, String model, long ms, int faces) {
            return new Result(Status.DONE, null, output, mime, model, ms, faces);
        }
    }

    /** permanent = retrying cannot help (bad input, face guard). */
    class ProviderException extends Exception {
        public final String code;
        public final boolean permanent;

        public ProviderException(String code, String message, boolean permanent) {
            super(message);
            this.code = code;
            this.permanent = permanent;
        }
    }
}
