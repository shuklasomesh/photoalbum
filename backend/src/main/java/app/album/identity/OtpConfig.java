package app.album.identity;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.HttpStatus;
import app.album.common.ApiException;

@Configuration
class OtpConfig {
    private static final Logger log = LoggerFactory.getLogger(OtpConfig.class);

    @Bean
    OtpSender otpSender(@Value("${app.otp.sender}") String kind, Environment env) {
        if ("console".equals(kind)) {
            if (env.acceptsProfiles(Profiles.of("prod"))) {
                throw new IllegalStateException("console OTP sender is dev-only and refused in prod");
            }
            return (phone, code) ->
                log.warn("DEV OTP sender: code for ***{} is {}", phone.substring(phone.length() - 4), code);
        }
        // "none": no vendor configured yet. Fail loudly instead of pretending to send.
        return (phone, code) -> {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "otp_unavailable", "OTP delivery not configured");
        };
    }
}
