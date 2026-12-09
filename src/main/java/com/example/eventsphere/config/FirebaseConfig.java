package com.example.eventsphere.config;

import com.google.auth.oauth2.GoogleCredentials;
import com.google.firebase.FirebaseApp;
import com.google.firebase.FirebaseOptions;
import com.google.firebase.messaging.FirebaseMessaging;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.Base64;

/**
 * Initializes Firebase ONCE at startup. If FCM is disabled or the credentials are missing/invalid,
 * the app still starts and the holder is simply "unavailable" (NotificationService becomes a no-op).
 */
@Slf4j
@Configuration
public class FirebaseConfig {

    @Bean
    public FirebaseMessagingHolder firebaseMessagingHolder(
            @Value("${fcm.enabled:false}") boolean enabled,
            @Value("${fcm.service-account-base64:}") String serviceAccountBase64) {

        if (!enabled) {
            log.warn("FCM push notifications are DISABLED (fcm.enabled=false). NotificationService will do nothing.");
            return FirebaseMessagingHolder.unavailable();
        }
        if (serviceAccountBase64 == null || serviceAccountBase64.isBlank()) {
            log.warn("FCM is enabled but FIREBASE_SERVICE_ACCOUNT_BASE64 is empty. NotificationService will do nothing.");
            return FirebaseMessagingHolder.unavailable();
        }

        try {
            // MIME decoder tolerates line breaks; strip quotes some hosts add around env values.
            String cleaned = serviceAccountBase64.trim().replaceAll("^\"|\"$", "");
            byte[] json = Base64.getMimeDecoder().decode(cleaned);

            try (InputStream in = new ByteArrayInputStream(json)) {
                FirebaseOptions options = FirebaseOptions.builder()
                        .setCredentials(GoogleCredentials.fromStream(in))
                        .build();
                FirebaseApp app = FirebaseApp.getApps().isEmpty()
                        ? FirebaseApp.initializeApp(options)
                        : FirebaseApp.getInstance();
                log.info("Firebase initialized. FCM push notifications are ENABLED.");
                return new FirebaseMessagingHolder(FirebaseMessaging.getInstance(app));
            }
        } catch (Exception e) {
            // Log only the exception type: never log credential content.
            log.warn("FCM could not be initialized ({}). Check FIREBASE_SERVICE_ACCOUNT_BASE64. NotificationService will do nothing.",
                    e.getClass().getSimpleName());
            return FirebaseMessagingHolder.unavailable();
        }
    }

    /** Wraps a possibly-missing FirebaseMessaging so injection never fails. */
    public static class FirebaseMessagingHolder {
        private final FirebaseMessaging messaging;

        FirebaseMessagingHolder(FirebaseMessaging messaging) {
            this.messaging = messaging;
        }

        static FirebaseMessagingHolder unavailable() {
            return new FirebaseMessagingHolder(null);
        }

        public boolean isAvailable() {
            return messaging != null;
        }

        public FirebaseMessaging get() {
            return messaging;
        }
    }
}