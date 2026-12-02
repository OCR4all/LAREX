package de.uniwue.zpd.dachs.larex.backend.service.importer;

import de.uniwue.zpd.dachs.larex.backend.config.IiifProperties;
import jakarta.annotation.PreDestroy;
import org.apache.hc.client5.http.SystemDefaultDnsResolver;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.http.ClassicHttpResponse;
import org.apache.hc.core5.http.Header;
import org.apache.hc.core5.http.HttpEntity;
import org.apache.hc.core5.util.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpHeaders;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Predicate;

@Component
public class IiifRemoteUrlGuard {

    static final int MAX_REDIRECTS = 5;
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(30);
    private static final Predicate<String> ANY_HOST = host -> true;

    private final boolean allowPrivateNetworkHosts;
    private final CloseableHttpClient client;

    @Autowired
    public IiifRemoteUrlGuard(IiifProperties properties) {
        this(properties.isAllowPrivateNetworkHosts());
    }

    public IiifRemoteUrlGuard(boolean allowPrivateNetworkHosts) {
        this.allowPrivateNetworkHosts = allowPrivateNetworkHosts;
        this.client = HttpClients.custom()
                .setConnectionManager(PoolingHttpClientConnectionManagerBuilder.create()
                        .setDnsResolver(new PublicAddressResolver(allowPrivateNetworkHosts))
                        .setDefaultConnectionConfig(ConnectionConfig.custom()
                                .setConnectTimeout(Timeout.of(CONNECT_TIMEOUT))
                                .build())
                        .setMaxConnTotal(64)
                        .setMaxConnPerRoute(8)
                        .build())
                .disableRedirectHandling()
                .disableAutomaticRetries()
                .disableCookieManagement()
                .disableAuthCaching()
                .build();
    }

    @PreDestroy
    public void close() throws IOException {
        client.close();
    }

    public void assertAllowed(URI uri) throws IOException {
        assertAllowed(uri, ANY_HOST);
    }

    public void assertAllowed(URI uri, Predicate<String> hostAllowed) throws IOException {
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("http") && !scheme.equals("https")) {
            throw new IllegalArgumentException("Only HTTP and HTTPS IIIF URLs are supported.");
        }
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException("IIIF URL must include a host name.");
        }
        if (!hostAllowed.test(host.toLowerCase(Locale.ROOT))) {
            throw new IllegalArgumentException("The host " + host + " is not on this instance's list of allowed IIIF hosts.");
        }
        if (allowPrivateNetworkHosts) {
            return;
        }
        for (InetAddress address : InetAddress.getAllByName(host)) {
            if (isNonPublic(address)) {
                throw new IllegalArgumentException(
                        "IIIF URLs pointing to local or private network addresses are not allowed.");
            }
        }
    }

    public RemoteResponse get(URI uri, Map<String, String> headers, Duration timeout) throws IOException {
        return get(uri, headers, timeout, ANY_HOST);
    }

    public RemoteResponse get(URI uri,
                              Map<String, String> headers,
                              Duration timeout,
                              Predicate<String> hostAllowed) throws IOException {
        URI current = uri;
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            assertAllowed(current, hostAllowed);
            RemoteResponse response = execute(current, headers, timeout);
            int status = response.statusCode();
            if (status < 300 || status >= 400 || status == 304) {
                return response;
            }
            String location = response.headers().firstValue("location").orElse(null);
            response.close();
            if (location == null || location.isBlank()) {
                throw new IOException("IIIF server returned a redirect without a location (HTTP " + status + ").");
            }
            current = current.resolve(location.trim());
        }
        throw new IOException("IIIF server redirected too many times.");
    }

    private RemoteResponse execute(URI uri, Map<String, String> headers, Duration timeout) throws IOException {
        HttpGet request = new HttpGet(uri);
        request.setConfig(RequestConfig.custom()
                .setResponseTimeout(Timeout.of(timeout))
                .setConnectionRequestTimeout(Timeout.of(timeout))
                .setRedirectsEnabled(false)
                .build());
        headers.forEach(request::setHeader);
        ClassicHttpResponse response;
        try {
            response = client.executeOpen(null, request, null);
        } catch (BlockedAddressException e) {
            throw new IllegalArgumentException(e.getMessage(), e);
        }
        HttpEntity entity = response.getEntity();
        InputStream body = entity == null ? InputStream.nullInputStream() : entity.getContent();
        return new RemoteResponse(response.getCode(), toHeaders(response.getHeaders()), body, response);
    }

    private static HttpHeaders toHeaders(Header[] headers) {
        Map<String, List<String>> values = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (Header header : headers) {
            values.computeIfAbsent(header.getName(), ignored -> new ArrayList<>()).add(header.getValue());
        }
        return HttpHeaders.of(new LinkedHashMap<>(values), (name, value) -> true);
    }

    static boolean isNonPublic(InetAddress address) {
        if (address.isAnyLocalAddress()
                || address.isLoopbackAddress()
                || address.isLinkLocalAddress()
                || address.isSiteLocalAddress()
                || address.isMulticastAddress()) {
            return true;
        }
        byte[] bytes = address.getAddress();
        if (address instanceof Inet4Address) {
            int first = bytes[0] & 0xff;
            int second = bytes[1] & 0xff;
            return first == 0
                    || (first == 100 && second >= 64 && second <= 127)
                    || (first == 192 && second == 0 && (bytes[2] & 0xff) == 0)
                    || (first == 198 && (second == 18 || second == 19))
                    || first >= 240;
        }
        if (address instanceof Inet6Address) {
            int first = bytes[0] & 0xff;
            if ((first & 0xfe) == 0xfc) {
                return true;
            }
            if (isIpv4Mapped(bytes)) {
                try {
                    byte[] v4 = new byte[]{bytes[12], bytes[13], bytes[14], bytes[15]};
                    return isNonPublic(InetAddress.getByAddress(v4));
                } catch (UnknownHostException e) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isIpv4Mapped(byte[] bytes) {
        for (int i = 0; i < 10; i++) {
            if (bytes[i] != 0) {
                return false;
            }
        }
        return (bytes[10] & 0xff) == 0xff && (bytes[11] & 0xff) == 0xff;
    }

    static final class PublicAddressResolver extends SystemDefaultDnsResolver {

        private final boolean allowPrivateNetworkHosts;

        PublicAddressResolver(boolean allowPrivateNetworkHosts) {
            this.allowPrivateNetworkHosts = allowPrivateNetworkHosts;
        }

        @Override
        public InetAddress[] resolve(String host) throws UnknownHostException {
            return checked(host, super.resolve(host));
        }

        InetAddress[] checked(String host, InetAddress[] addresses) throws UnknownHostException {
            if (allowPrivateNetworkHosts) {
                return addresses;
            }
            for (InetAddress address : addresses) {
                if (isNonPublic(address)) {
                    throw new BlockedAddressException(host);
                }
            }
            return addresses;
        }
    }

    static final class BlockedAddressException extends UnknownHostException {
        BlockedAddressException(String host) {
            super("IIIF URLs pointing to local or private network addresses are not allowed (" + host + ").");
        }
    }

    public record RemoteResponse(int statusCode, HttpHeaders headers, InputStream body, Closeable connection)
            implements Closeable {

        public long contentLength() {
            return headers.firstValueAsLong("content-length").orElse(-1L);
        }

        @Override
        public void close() throws IOException {
            try {
                body.close();
            } finally {
                connection.close();
            }
        }
    }
}
