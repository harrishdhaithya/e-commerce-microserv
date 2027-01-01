package com.ecommerce.order.config;

import org.springframework.boot.http.client.ClientHttpRequestFactoryBuilder;
import org.springframework.boot.http.client.ClientHttpRequestFactorySettings;
import org.springframework.boot.http.client.ClientHttpRequestFactorySettings.Redirects;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.converter.FormHttpMessageConverter;
import org.springframework.security.oauth2.client.AuthorizedClientServiceOAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.ClientCredentialsOAuth2AuthorizedClientProvider;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.endpoint.RestClientClientCredentialsTokenResponseClient;
import org.springframework.security.oauth2.client.http.OAuth2ErrorResponseErrorHandler;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.core.http.converter.OAuth2AccessTokenResponseHttpMessageConverter;
import org.springframework.web.client.RestClient;

/** How this service reaches the others, and how it logs in to do so. */
@Configuration
public class DownstreamConfig {

    /**
     * The HTTP client behind every outbound call.
     *
     * <ul>
     *   <li><strong>The JDK client, by name.</strong> Left to choose, Spring Boot takes
     *       whatever is on the classpath, and some clients resend a request by
     *       themselves. This one never resends a {@code POST} or {@code DELETE}. It does
     *       resend a {@code GET} once if the connection drops, which is harmless for a
     *       read and cannot be switched off for one client.</li>
     *   <li><strong>No redirects.</strong> Following a looping {@code 307} sent the same
     *       {@code POST} five times.</li>
     *   <li><strong>Both timeouts.</strong> The read timeout covers the whole response,
     *       so a body that stalls halfway is cut off too.</li>
     * </ul>
     */
    @Bean
    ClientHttpRequestFactory downstreamRequestFactory(OrderProperties properties) {
        return ClientHttpRequestFactoryBuilder.jdk().build(
                ClientHttpRequestFactorySettings.defaults()
                        .withTimeouts(properties.connectTimeout(), properties.readTimeout())
                        .withRedirects(Redirects.DONT_FOLLOW));
    }

    /**
     * Fetches and caches this service's own token.
     *
     * <p>Spring's default manager is bound to the current request and its user. This one
     * is not, so the token can belong to the service instead of to a customer; see
     * {@code ServiceTokens} for the fixed principal it is stored under.
     *
     * <p>The token client is replaced because the default has no timeout at all, and a
     * hanging Keycloak would hang every checkout. Replacing it drops its converters and
     * error handler too, so they are restored here.
     */
    @Bean
    OAuth2AuthorizedClientManager serviceClientManager(ClientRegistrationRepository registrations,
                                                       OAuth2AuthorizedClientService clients,
                                                       ClientHttpRequestFactory requestFactory) {
        var tokenClient = new RestClientClientCredentialsTokenResponseClient();
        tokenClient.setRestClient(RestClient.builder()
                .requestFactory(requestFactory)
                .messageConverters(converters -> {
                    converters.clear();
                    converters.add(new FormHttpMessageConverter());
                    converters.add(new OAuth2AccessTokenResponseHttpMessageConverter());
                })
                .defaultStatusHandler(new OAuth2ErrorResponseErrorHandler())
                .build());

        var provider = new ClientCredentialsOAuth2AuthorizedClientProvider();
        provider.setAccessTokenResponseClient(tokenClient);

        var manager = new AuthorizedClientServiceOAuth2AuthorizedClientManager(registrations, clients);
        manager.setAuthorizedClientProvider(provider);
        return manager;
    }
}
