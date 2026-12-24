package com.yash.crawler.util;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.assertEquals;

class UrlNormalizerTest {

    @ParameterizedTest
    @CsvSource({
            "HTTPS://Example.COM/Path,          https://example.com/Path",
            "https://example.com,               https://example.com/",
            "https://example.com/a/,            https://example.com/a/",
            "https://example.com:443/a#section, https://example.com/a",
            "http://example.com:8080/a?b=c,     http://example.com:8080/a?b=c",
    })
    @DisplayName("Different spellings of the same URL become identical")
    void normalizes(String raw, String expected) {
        assertEquals(expected, UrlNormalizer.normalize(raw));
    }

    @ParameterizedTest
    @CsvSource({
            "https://example.com/Who%3F",
            "https://example.com/a%20b",
            "https://example.com/a%2Fb",
            "https://example.com/search?q=a%26b",
    })
    @DisplayName("Percent-encoded characters are kept, because decoding changes the address")
    void keepsPercentEncoding(String url) {
        assertEquals(url, UrlNormalizer.normalize(url));
    }

    @ParameterizedTest
    @CsvSource({
            "https://example.com/a b,     https://example.com/a%20b",
            "https://example.com/a|b,     https://example.com/a%7Cb",
            "https://example.com/100%,    https://example.com/100%25",
    })
    @DisplayName("Characters that are not allowed in a URL are encoded, so the domain can still be read")
    void encodesIllegalCharacters(String raw, String expected) {
        String normalized = UrlNormalizer.normalize(raw);
        assertEquals(expected, normalized);
        assertEquals("example.com", UrlNormalizer.extractDomain(normalized));
    }

    @ParameterizedTest
    @CsvSource({
            "https://example.com,        https://example.com/",
            "https://example.com/a,      https://example.com/a/",
            "https://example.com/a?b=c,  https://example.com/a/?b=c",
    })
    @DisplayName("URLs that differ only by a trailing slash count as the same page")
    void hashIgnoresTrailingSlash(String url, String sameUrl) {
        assertEquals(UrlNormalizer.hash(url), UrlNormalizer.hash(sameUrl));
    }

    @Test
    @DisplayName("Normalizing twice gives the same result as normalizing once")
    void isIdempotent() {
        String once = UrlNormalizer.normalize("https://example.com/a b%3F/100%/?x=|");
        assertEquals(once, UrlNormalizer.normalize(once));
    }
}
