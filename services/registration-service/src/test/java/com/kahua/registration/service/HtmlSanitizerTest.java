package com.kahua.registration.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class HtmlSanitizerTest {

    @Test
    void returnsNullForNullOrBlankInput() {
        assertNull(HtmlSanitizer.sanitize(null));
        assertNull(HtmlSanitizer.sanitize(""));
        assertNull(HtmlSanitizer.sanitize("   \n\t  "));
        assertNull(HtmlSanitizer.sanitize("<script>alert(1)</script>"));
    }

    @Test
    void preservesSafeRichTextTags() {
        String input = """
                <h2>Event Details</h2>
                <p>Welcome <strong>volunteers</strong> and <em>guests</em>! <u>Important</u>:</p>
                <ul><li>Bring water</li><li>Check in early</li></ul>
                <blockquote>Safety first</blockquote>
                """;
        String sanitized = HtmlSanitizer.sanitize(input);
        assertNotNull(sanitized);
        assertTrue(sanitized.contains("<h2>Event Details</h2>"));
        assertTrue(sanitized.contains("<strong>volunteers</strong>"));
        assertTrue(sanitized.contains("<em>guests</em>"));
        assertTrue(sanitized.contains("<u>Important</u>"));
        assertTrue(sanitized.contains("<ul><li>Bring water</li><li>Check in early</li></ul>"));
        assertTrue(sanitized.contains("<blockquote>Safety first</blockquote>"));
    }

    @Test
    void preservesSafeLinksAndImages() {
        String input = """
                <p><a href="https://example.org/info" target="_blank">More Info</a></p>
                <p><img src="https://example.org/banner.jpg" alt="Banner" width="600"></p>
                <p><img src="/assets/logo.png" alt="Logo"></p>
                <p><img src="data:image/png;base64,iVBORw0KGgo=" alt="Inline"></p>
                """;
        String sanitized = HtmlSanitizer.sanitize(input);
        assertNotNull(sanitized);
        assertTrue(sanitized.contains("<a href=\"https://example.org/info\" target=\"_blank\" rel=\"noopener noreferrer\">More Info</a>"));
        assertTrue(sanitized.contains("<img src=\"https://example.org/banner.jpg\" alt=\"Banner\" width=\"600\">"));
        assertTrue(sanitized.contains("<img src=\"/assets/logo.png\" alt=\"Logo\">"));
        assertTrue(sanitized.contains("<img src=\"data:image/png;base64,iVBORw0KGgo=\" alt=\"Inline\">"));
    }

    @Test
    void stripsDangerousTagsAndScriptStyleContents() {
        String input = """
                <p>Hello</p>
                <script>alert('xss')</script>
                <style>body { display: none; }</style>
                <iframe src="https://evil.example"></iframe>
                <object data="x"></object>
                <embed src="x">
                <form action="/steal"><input type="text"><button>Go</button><textarea></textarea><select></select></form>
                <svg><circle cx="10" cy="10" r="5"></circle></svg>
                <math></math>
                <meta http-equiv="refresh" content="0">
                <link rel="stylesheet" href="evil.css">
                <base href="https://evil.example">
                <p>World</p>
                """;
        String sanitized = HtmlSanitizer.sanitize(input);
        assertNotNull(sanitized);
        assertFalse(sanitized.contains("script"));
        assertFalse(sanitized.contains("alert"));
        assertFalse(sanitized.contains("style"));
        assertFalse(sanitized.contains("display: none"));
        assertFalse(sanitized.contains("iframe"));
        assertFalse(sanitized.contains("object"));
        assertFalse(sanitized.contains("embed"));
        assertFalse(sanitized.contains("<form"));
        assertFalse(sanitized.contains("<input"));
        assertFalse(sanitized.contains("<button"));
        assertFalse(sanitized.contains("<textarea"));
        assertFalse(sanitized.contains("<select"));
        assertFalse(sanitized.contains("<svg"));
        assertFalse(sanitized.contains("<math"));
        assertFalse(sanitized.contains("<meta"));
        assertFalse(sanitized.contains("<link"));
        assertFalse(sanitized.contains("<base"));
        assertTrue(sanitized.contains("<p>Hello</p>"));
        assertTrue(sanitized.contains("<p>World</p>"));
    }

    @Test
    void stripsEventHandlersAndUnsafeUrls() {
        String input = """
                <p onclick="alert(1)" onmouseover=alert(2)>Text</p>
                <a href="javascript:alert(1)" onclick="steal()">Bad Link</a>
                <a href="java\tscript:alert(1)">Tab Link</a>
                <a href="&#106;avascript:alert(1)">Entity Link</a>
                <a href="vbscript:msgbox(1)">VBS Link</a>
                <a href="data:text/html,<script>alert(1)</script>">Data Link</a>
                <img src="https://example.org/ok.png" onerror="alert(1)" alt="Ok">
                <img src="data:image/svg+xml,<svg onload=alert(1)>" alt="BadImg">
                <img src="javascript:alert(1)" alt="BadJsImg">
                """;
        String sanitized = HtmlSanitizer.sanitize(input);
        assertNotNull(sanitized);
        assertFalse(sanitized.contains("onclick"));
        assertFalse(sanitized.contains("onmouseover"));
        assertFalse(sanitized.contains("onerror"));
        assertFalse(sanitized.contains("javascript:"));
        assertFalse(sanitized.contains("vbscript:"));
        assertFalse(sanitized.contains("data:text/html"));
        assertFalse(sanitized.contains("data:image/svg+xml"));
        assertFalse(sanitized.contains("BadImg"));
        assertFalse(sanitized.contains("BadJsImg"));
        assertTrue(sanitized.contains("<p>Text</p>"));
        assertTrue(sanitized.contains("<a>Bad Link</a>"));
        assertTrue(sanitized.contains("<img src=\"https://example.org/ok.png\" alt=\"Ok\">"));
    }
}
