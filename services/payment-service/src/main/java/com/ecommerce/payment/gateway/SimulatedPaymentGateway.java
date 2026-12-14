package com.ecommerce.payment.gateway;

import com.ecommerce.payment.config.PaymentProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.UUID;

/**
 * A payment provider that never moves money.
 *
 * <p>No real processing means no PCI DSS, which has nothing to teach about
 * microservices. What a simulation gives instead is the one thing this project
 * genuinely needs: <strong>failure on demand</strong>. Saga compensation cannot be
 * exercised against a gateway that always says yes.
 *
 * <p>Outcomes are selected by the <em>minor units</em> of the amount:
 *
 * <table border="1">
 *   <caption>Triggers</caption>
 *   <tr><th>Amount ends</th><th>Outcome</th></tr>
 *   <tr><td>{@code .01}</td><td>Declined — insufficient funds</td></tr>
 *   <tr><td>{@code .02}</td><td>Declined — card expired</td></tr>
 *   <tr><td>{@code .03}</td><td>Timeout — outcome unknown</td></tr>
 *   <tr><td>{@code .04}</td><td>Gateway error</td></tr>
 *   <tr><td>anything else</td><td>Authorized</td></tr>
 * </table>
 *
 * <p>Encoding the scenario in the amount is crude — the alternative is a config-driven
 * rule set — but it needs no restart and no fixture to change a scenario, which is
 * what you want when driving the checkout saga from {@code curl} and from
 * order-service's tests.
 *
 * <p><strong>Only authorization inspects the amount.</strong> Capture and void answer
 * about an authorization that already exists, so making them fail on the same amount
 * would make a declined authorization impossible to capture <em>and</em> impossible to
 * reach, which is a scenario no real provider produces.
 */
@Component
public class SimulatedPaymentGateway implements PaymentGateway {

    private static final Logger log = LoggerFactory.getLogger(SimulatedPaymentGateway.class);

    static final int DECLINE_INSUFFICIENT_FUNDS = 1;
    static final int DECLINE_CARD_EXPIRED = 2;
    static final int TIMEOUT = 3;
    static final int ERROR = 4;

    private final PaymentProperties properties;

    public SimulatedPaymentGateway(PaymentProperties properties) {
        this.properties = properties;
    }

    @Override
    public GatewayResult authorize(String idempotencyKey, BigDecimal amount, String currency) {
        simulateLatency();

        int trigger = minorUnits(amount);
        GatewayResult result = switch (trigger) {
            case DECLINE_INSUFFICIENT_FUNDS -> GatewayResult.declined("Insufficient funds");
            case DECLINE_CARD_EXPIRED -> GatewayResult.declined("Card expired");
            case TIMEOUT -> GatewayResult.timeout();
            case ERROR -> GatewayResult.error();
            default -> GatewayResult.success(reference("auth"), "VISA", "4242");
        };

        // Logs the amount and the decision, never a request body: a body is where card
        // data would be if this were real, and a log is the easiest place to leak it.
        log.info("Simulated authorize: amount={} {} -> {}", amount, currency, result.outcome());
        return result;
    }

    @Override
    public GatewayResult capture(String idempotencyKey, String gatewayReference, BigDecimal amount) {
        simulateLatency();
        log.info("Simulated capture: reference={} amount={}", gatewayReference, amount);
        return GatewayResult.success(reference("cap"), null, null);
    }

    @Override
    public GatewayResult voidAuthorization(String idempotencyKey, String gatewayReference) {
        simulateLatency();
        log.info("Simulated void: reference={}", gatewayReference);
        return GatewayResult.success(reference("void"), null, null);
    }

    /**
     * The hundredths digits of the amount, as an integer: {@code 10.03} yields 3.
     *
     * <p>Scaled with {@code RoundingMode.UNNECESSARY} deliberately omitted in favour
     * of {@code HALF_UP} — an amount arriving with more than two decimal places is a
     * caller's problem to validate, not a reason for the gateway to throw.
     */
    private int minorUnits(BigDecimal amount) {
        return amount.setScale(2, RoundingMode.HALF_UP)
                .remainder(BigDecimal.ONE)
                .movePointRight(2)
                .abs()
                .intValue();
    }

    /**
     * Sleeps for the configured delay, to exercise timeouts and — in Phase 3 — circuit
     * breakers. Zero by default, so the test suite stays in milliseconds.
     */
    private void simulateLatency() {
        long millis = properties.gatewayDelay().toMillis();
        if (millis <= 0) {
            return;
        }
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            // Restore the flag rather than swallowing it: something is shutting this
            // thread down, and the caller above needs to be able to see that.
            Thread.currentThread().interrupt();
        }
    }

    private String reference(String prefix) {
        return prefix + "_" + UUID.randomUUID().toString().replace("-", "").substring(0, 20);
    }
}
