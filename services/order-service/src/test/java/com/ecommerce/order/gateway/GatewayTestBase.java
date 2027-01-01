package com.ecommerce.order.gateway;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpMethod;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * The real clients against stubs of Keycloak and the four services.
 *
 * <p>The stub bodies copy each service's full response, including the fields this service
 * ignores.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
abstract class GatewayTestBase {

    static final String CUSTOMER_TOKEN = "customer-token-7f3a";
    static final String SERVICE_TOKEN = "service-token-91bc";

    static final UUID ORDER_ID = UUID.fromString("0b6f3c1e-5d0a-4a55-9a3f-0d5b8f6f0001");
    static final UUID ADDRESS_ID = UUID.fromString("0b6f3c1e-5d0a-4a55-9a3f-0d5b8f6f0002");
    static final UUID RESERVATION_ID = UUID.fromString("0b6f3c1e-5d0a-4a55-9a3f-0d5b8f6f0003");
    static final UUID PAYMENT_ID = UUID.fromString("0b6f3c1e-5d0a-4a55-9a3f-0d5b8f6f0004");

    static final StubServer KEYCLOAK = new StubServer();
    static final StubServer CART = new StubServer();
    static final StubServer CUSTOMER = new StubServer();
    static final StubServer INVENTORY = new StubServer();
    static final StubServer PAYMENT = new StubServer();

    static final String CART_BODY = """
            {"id":"5a1e0c52-0000-4000-8000-000000000001","currency":"USD","items":[
              {"productId":"p-1","sku":"SKU-1","productName":"Headphones","unitPrice":179.0000,
               "quantity":2,"lineTotal":358.0000,"imageUrl":null}],
             "itemCount":2,"subtotal":358.0000,"expiresAt":"2026-10-19T12:00:00Z"}""";

    static final String VALID_CART = """
            {"valid":true,"issues":[],"cart":%s}""".formatted(CART_BODY);

    static final String ADDRESS = """
            {"id":"%s","label":"Home","recipientName":"Ada Lovelace","line1":"1 Analytical Way",
             "line2":null,"city":"London","region":null,"postalCode":"N1 1AA","countryCode":"GB",
             "phone":null,"defaultShipping":true,"defaultBilling":false}""".formatted(ADDRESS_ID);

    static final String TOKEN = """
            {"access_token":"%s","expires_in":900,"refresh_expires_in":0,"token_type":"Bearer",
             "not-before-policy":0,"scope":"profile email"}""".formatted(SERVICE_TOKEN);

    static String reservation(String status) {
        return """
                {"id":"%s","orderId":"%s","sku":"SKU-1","quantity":2,"status":"%s",
                 "expiresAt":"2026-09-19T12:15:00Z"}""".formatted(RESERVATION_ID, ORDER_ID, status);
    }

    static String payment(String status) {
        return """
                {"id":"%s","orderId":"%s","status":"%s","amount":358.0000,"currency":"USD",
                 "amountCaptured":0.0000,"methodType":"CARD","methodBrand":"VISA",
                 "methodLast4":"4242","gatewayReference":"sim_1","declineReason":null,
                 "createdAt":"2026-09-19T12:00:00Z","updatedAt":"2026-09-19T12:00:00Z"}"""
                .formatted(PAYMENT_ID, ORDER_ID, status);
    }

    /** Every call the gateway package can make, so a rule about all of them tests all. */
    enum Call {
        VALIDATE_CART(CART, "cart-service", HttpMethod.POST, "/api/cart/validate", VALID_CART,
                clients -> clients.cart.validate(CUSTOMER_TOKEN)),
        CLEAR_CART(CART, "cart-service", HttpMethod.DELETE, "/api/cart", CART_BODY,
                done(clients -> clients.cart.clear(CUSTOMER_TOKEN))),
        FIND_ADDRESS(CUSTOMER, "customer-service", HttpMethod.GET,
                "/api/customers/me/addresses/" + ADDRESS_ID, ADDRESS,
                clients -> clients.customer.findAddress(CUSTOMER_TOKEN, ADDRESS_ID)),
        RESERVE(INVENTORY, "inventory-service", HttpMethod.POST, "/api/reservations",
                reservation("HELD"),
                clients -> clients.inventory.reserve(ORDER_ID, "SKU-1", 2)),
        COMMIT(INVENTORY, "inventory-service", HttpMethod.POST,
                "/api/reservations/" + RESERVATION_ID + "/commit", reservation("COMMITTED"),
                done(clients -> clients.inventory.commit(RESERVATION_ID))),
        RELEASE(INVENTORY, "inventory-service", HttpMethod.DELETE,
                "/api/reservations/" + RESERVATION_ID, reservation("RELEASED"),
                done(clients -> clients.inventory.release(RESERVATION_ID))),
        AUTHORIZE(PAYMENT, "payment-service", HttpMethod.POST, "/api/payments/authorize",
                payment("AUTHORIZED"),
                clients -> clients.payment.authorize(
                        ORDER_ID, "customer-1", new BigDecimal("358.0000"), "USD")),
        CAPTURE(PAYMENT, "payment-service", HttpMethod.POST,
                "/api/payments/" + PAYMENT_ID + "/capture", payment("CAPTURED"),
                done(clients -> clients.payment.capture(PAYMENT_ID))),
        VOID(PAYMENT, "payment-service", HttpMethod.POST,
                "/api/payments/" + PAYMENT_ID + "/void", payment("VOIDED"),
                done(clients -> clients.payment.voidAuthorization(PAYMENT_ID)));

        final StubServer stub;
        final String service;
        final HttpMethod method;
        final String path;
        final String success;
        private final Function<Clients, Object> action;

        Call(StubServer stub, String service, HttpMethod method, String path, String success,
             Function<Clients, Object> action) {
            this.stub = stub;
            this.service = service;
            this.method = method;
            this.path = path;
            this.success = success;
            this.action = action;
        }

        Object on(Clients clients) {
            return action.apply(clients);
        }

        boolean usesTheServiceToken() {
            return stub == INVENTORY || stub == PAYMENT;
        }

        private static Function<Clients, Object> done(java.util.function.Consumer<Clients> action) {
            return clients -> {
                action.accept(clients);
                return "done";
            };
        }

        /** Every POST and DELETE: the calls that change something. */
        static Stream<Call> writes() {
            return Stream.of(values()).filter(call -> call.method != HttpMethod.GET);
        }

        /** The calls whose answer is data, not just "done". */
        static Stream<Call> returningData() {
            return Stream.of(VALIDATE_CART, FIND_ADDRESS, RESERVE, AUTHORIZE);
        }

        static Stream<Call> returningDone() {
            return Stream.of(CLEAR_CART, COMMIT, RELEASE, CAPTURE, VOID);
        }

        static Stream<Call> withTheServiceToken() {
            return Stream.of(values()).filter(Call::usesTheServiceToken);
        }

        static Stream<Call> withTheCustomersToken() {
            return Stream.of(values()).filter(call -> !call.usesTheServiceToken());
        }
    }

    record Clients(CartClient cart, CustomerClient customer, InventoryClient inventory,
                   PaymentClient payment) {
    }

    @Autowired
    private CartClient cart;
    @Autowired
    private CustomerClient customer;
    @Autowired
    private InventoryClient inventory;
    @Autowired
    private PaymentClient payment;
    @Autowired
    private OAuth2AuthorizedClientService serviceLogins;

    Clients clients;

    @DynamicPropertySource
    static void pointAtTheStubs(DynamicPropertyRegistry registry) {
        registry.add("spring.security.oauth2.client.provider.keycloak.token-uri",
                () -> KEYCLOAK.url() + "/token");
        registry.add("order.cart-base-url", CART::url);
        registry.add("order.customer-base-url", CUSTOMER::url);
        registry.add("order.inventory-base-url", INVENTORY::url);
        registry.add("order.payment-base-url", PAYMENT::url);
    }

    @BeforeEach
    void startClean() {
        clients = new Clients(cart, customer, inventory, payment);
        KEYCLOAK.reset(StubServer.json(200, TOKEN));
        for (StubServer stub : List.of(CART, CUSTOMER, INVENTORY, PAYMENT)) {
            stub.reset(StubServer.error(500, "The test did not say how to answer"));
        }
        // Without this, a token cached by an earlier test means the token endpoint is
        // never called, and the tests about it prove nothing.
        serviceLogins.removeAuthorizedClient(ServiceTokens.SERVICE_LOGIN, ServiceTokens.SERVICE_LOGIN);
        signIn("customer-1");
    }

    @AfterEach
    void signOut() {
        SecurityContextHolder.clearContext();
    }

    /** As during a real request: the customer's token is there to be picked up by mistake. */
    static void signIn(String subject) {
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(
                Jwt.withTokenValue(CUSTOMER_TOKEN).header("alg", "none").subject(subject).build(),
                List.of(), subject));
    }
}
