package com.yash.crawler.util;

import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * Utility class for URL normalization and hashing.
 * Normalization ensures that equivalent URLs (differing only in fragments,
 * trailing slashes, or case of the scheme/host) produce the same hash,
 * preventing duplicate crawls of the same page.
 */
public final class UrlNormalizer {

    private UrlNormalizer() {
        // Utility class — no instantiation
    }

    /**
     * Normalizes a URL by:
     * 1. Lowercasing the scheme and host
     * 2. Removing the fragment (#section)
     * 3. Using "/" for an empty path, and removing trailing slashes from other paths
     * 4. Removing default ports (80 for http, 443 for https)
     * 5. Percent-encoding characters that are not allowed in a URL, such as spaces
     *
     * Existing percent-encoding is kept. Decoding it would change the address: "/a%3Fb" is
     * a path containing a question mark, while "/a?b" is the path "/a" with a query.
     *
     * @param rawUrl the URL to normalize
     * @return normalized URL string, or the original if parsing fails
     */
    public static String normalize(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            return rawUrl;
        }

        try {
            URI uri = new URI(encodeIllegalCharacters(rawUrl.trim()));

            String scheme = uri.getScheme() != null ? uri.getScheme().toLowerCase() : "http";
            String host = uri.getHost() != null ? uri.getHost().toLowerCase() : "";
            int port = uri.getPort();
            String path = uri.getRawPath();
            String query = uri.getRawQuery();

            // Remove default ports
            if ((scheme.equals("http") && port == 80) || (scheme.equals("https") && port == 443)) {
                port = -1;
            }

            if (path == null || path.isEmpty()) {
                path = "/";
            }
            // Remove trailing slash (but keep root "/")
            if (path.length() > 1 && path.endsWith("/")) {
                path = path.substring(0, path.length() - 1);
            }

            // Rebuild without fragment
            StringBuilder sb = new StringBuilder();
            sb.append(scheme).append("://").append(host);
            if (port > 0) {
                sb.append(":").append(port);
            }
            sb.append(path);
            if (query != null && !query.isEmpty()) {
                sb.append("?").append(query);
            }

            return sb.toString();
        } catch (URISyntaxException e) {
            // If we can't parse it, return as-is
            return rawUrl.trim();
        }
    }

    /**
     * Encodes characters that browsers accept in links but java.net.URI rejects,
     * and stray percent signs that are not part of an escape such as %20.
     */
    private static String encodeIllegalCharacters(String url) {
        StringBuilder sb = new StringBuilder(url.length());
        for (int i = 0; i < url.length(); i++) {
            char c = url.charAt(i);
            boolean strayPercent = c == '%' && !isEscape(url, i);
            if (strayPercent || c <= ' ' || "\"<>\\^`{|}".indexOf(c) >= 0) {
                sb.append(String.format("%%%02X", (int) c));
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static boolean isEscape(String url, int percentIndex) {
        return percentIndex + 2 < url.length()
                && Character.digit(url.charAt(percentIndex + 1), 16) >= 0
                && Character.digit(url.charAt(percentIndex + 2), 16) >= 0;
    }

    /**
     * Produces a SHA-256 hex digest of the normalized URL.
     * Used as the Redis dedup key to avoid extremely long keys for long URLs.
     */
    public static String hash(String url) {
        try {
            String normalized = normalize(url);
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hashBytes = digest.digest(normalized.getBytes(StandardCharsets.UTF_8));
            return bytesToHex(hashBytes);
        } catch (NoSuchAlgorithmException e) {
            // SHA-256 is guaranteed to be available in every JVM
            throw new RuntimeException("SHA-256 not available", e);
        }
    }

    /**
     * Extracts the domain (host) from a URL.
     */
    public static String extractDomain(String url) {
        try {
            URI uri = new URI(url.trim());
            return uri.getHost() != null ? uri.getHost().toLowerCase() : "";
        } catch (URISyntaxException e) {
            return "";
        }
    }

    private static String bytesToHex(byte[] bytes) {
        StringBuilder hex = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            hex.append(String.format("%02x", b));
        }
        return hex.toString();
    }
}
