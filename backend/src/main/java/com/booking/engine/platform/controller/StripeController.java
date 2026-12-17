package com.booking.engine.platform.controller;

import com.booking.engine.platform.config.StripeProperties;
import com.booking.engine.platform.service.StripePaymentSyncService;
import com.booking.engine.platform.service.StripeWebhookRateLimiter;
import com.booking.engine.platform.stripe.StripePaymentIntentEventTypes;
import com.stripe.exception.SignatureVerificationException;
import com.stripe.model.Event;
import com.stripe.exception.EventDataObjectDeserializationException;
import com.stripe.model.EventDataObjectDeserializer;
import com.stripe.model.PaymentIntent;
import com.stripe.model.StripeObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import com.stripe.net.Webhook;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Public Stripe endpoints: frontend checkout config and the webhook Stripe calls back on.
 * Both are unauthenticated by necessity (see SecurityConfiguration) — the webhook's only guard is
 * its Stripe signature. */
@RestController
@RequestMapping("/api/v1/stripe")
public class StripeController {
    private static final Logger log = LoggerFactory.getLogger(StripeController.class);

    private final StripeProperties stripeProperties;
    private final StripePaymentSyncService paymentSync;
    private final StripeWebhookRateLimiter rateLimiter;

    public StripeController(StripeProperties stripeProperties, StripePaymentSyncService paymentSync,
            StripeWebhookRateLimiter rateLimiter) {
        this.stripeProperties = stripeProperties;
        this.paymentSync = paymentSync;
        this.rateLimiter = rateLimiter;
    }

    @GetMapping("/checkout-config")
    public CheckoutConfigView checkoutConfig() {
        return new CheckoutConfigView(stripeProperties.getCurrency(), stripeProperties.getPublishableKey());
    }

    @PostMapping("/webhook")
    public ResponseEntity<String> webhook(
            @RequestBody(required = false) String payload,
            @RequestHeader(value = "Stripe-Signature", required = false) String signature,
            @RequestHeader(value = HttpHeaders.CONTENT_LENGTH, required = false) Long contentLength,
            HttpServletRequest request) {
        String clientIp = request.getRemoteAddr();

        if (signature == null || signature.isBlank()) {
            rateLimiter.check(clientIp);
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).body("missing signature");
        }
        if (payloadTooLarge(payload, contentLength)) {
            rateLimiter.check(clientIp);
            return ResponseEntity.status(HttpStatus.CONTENT_TOO_LARGE).body("payload too large");
        }

        Event event;
        try {
            event = Webhook.constructEvent(payload == null ? "" : payload, signature, stripeProperties.getWebhookSecret());
        } catch (SignatureVerificationException exception) {
            rateLimiter.check(clientIp);
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).body("invalid signature");
        }

        if (!processEvent(event)) {
            // Answering 2xx would make Stripe drop the event for good; a 5xx makes it retry.
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body("could not read event payload");
        }
        return ResponseEntity.ok("ok");
    }

    /** Applies a payment-intent event. Returns {@code false} when a relevant event's payload
     * couldn't be read, so the caller can ask Stripe to redeliver it. */
    private boolean processEvent(Event event) {
        String type = event.getType();
        if (!isPaymentIntentEvent(type)) {
            return true;
        }
        EventDataObjectDeserializer deserializer = event.getDataObjectDeserializer();
        StripeObject object = deserializer.getObject().orElse(null);
        if (object == null) {
            // getObject() is empty when the event's API version differs from the SDK's; the
            // payment-intent fields used here are stable, so fall back to unsafe deserialization.
            try {
                object = deserializer.deserializeUnsafe();
            } catch (EventDataObjectDeserializationException exception) {
                log.error("event=stripe_webhook_undeserializable eventType={} apiVersion={}", type, event.getApiVersion());
                return false;
            }
        }
        if (!(object instanceof PaymentIntent intent)) {
            log.error("event=stripe_webhook_unexpected_object eventType={}", type);
            return false;
        }
        paymentSync.handlePaymentIntentEvent(intent.getId(), type, intent.getAmount(), intent.getCurrency());
        return true;
    }

    private boolean isPaymentIntentEvent(String type) {
        return StripePaymentIntentEventTypes.SUCCEEDED.equals(type)
                || StripePaymentIntentEventTypes.CANCELED.equals(type)
                || StripePaymentIntentEventTypes.PAYMENT_FAILED.equals(type);
    }

    private boolean payloadTooLarge(String payload, Long contentLength) {
        int max = stripeProperties.getMaxWebhookPayloadBytes();
        if (contentLength != null && contentLength > max) {
            return true;
        }
        int actualSize = payload == null ? 0 : payload.getBytes(StandardCharsets.UTF_8).length;
        return actualSize > max;
    }

    public record CheckoutConfigView(String currency, String stripePublishableKey) { }
}
