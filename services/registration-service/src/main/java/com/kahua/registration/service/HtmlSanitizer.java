package com.kahua.registration.service;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java allowlist HTML sanitizer for rich-text registration form details.
 */
public final class HtmlSanitizer {

    private static final Pattern SCRIPT_STYLE_PATTERN = Pattern.compile(
            "<\\s*(script|style)\\b[^>]*>[\\s\\S]*?(?:<\\s*/\\s*\\1\\s*>|$)",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern COMMENT_PATTERN = Pattern.compile("<!--[\\s\\S]*?-->");

    private static final Pattern TAG_PATTERN = Pattern.compile(
            "<\\s*(/?)\\s*([a-zA-Z][a-zA-Z0-9:-]*)((?:\"[^\"]*\"|'[^']*'|[^\"'>])*)>",
            Pattern.DOTALL
    );

    private static final Pattern ATTR_PATTERN = Pattern.compile(
            "([a-zA-Z_:][a-zA-Z0-9_.:-]*)(?:\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s\"'=<>`]+)))?"
    );

    private static final Pattern NUMERIC_ENTITY_PATTERN = Pattern.compile("&#(x?[0-9a-fA-F]+);?");

    private static final Pattern SAFE_DATA_IMAGE_PATTERN = Pattern.compile(
            "^data:image/(png|jpeg|jpg|gif|webp)(?:;|,).*$",
            Pattern.CASE_INSENSITIVE
    );

    private static final Set<String> ALLOWED_TAGS = Set.of(
            "h1", "h2", "h3", "h4", "h5", "h6",
            "p", "br", "hr",
            "strong", "b", "em", "i", "u", "s", "del", "mark", "small", "sub", "sup", "code", "pre",
            "blockquote", "ul", "ol", "li",
            "div", "span",
            "a", "img",
            "table", "thead", "tbody", "tr", "th", "td",
            "figure", "figcaption"
    );

    private static final Set<String> VOID_TAGS = Set.of("br", "hr", "img");

    private static final Set<String> GLOBAL_SAFE_ATTRS = Set.of("class", "title");

    private static final Map<String, Set<String>> TAG_SAFE_ATTRS = Map.of(
            "a", Set.of("href", "target", "rel"),
            "img", Set.of("src", "alt", "width", "height"),
            "th", Set.of("colspan", "rowspan"),
            "td", Set.of("colspan", "rowspan")
    );

    private HtmlSanitizer() {
    }

    /**
     * Sanitizes rich-text HTML, stripping dangerous tags, event handlers, and unsafe URLs.
     *
     * @param html raw HTML input
     * @return sanitized HTML, or {@code null} if input is null or blank after sanitization
     */
    public static String sanitize(String html) {
        if (html == null || html.isBlank()) {
            return null;
        }

        String cleaned = SCRIPT_STYLE_PATTERN.matcher(html).replaceAll("");
        cleaned = COMMENT_PATTERN.matcher(cleaned).replaceAll("");

        Matcher tagMatcher = TAG_PATTERN.matcher(cleaned);
        StringBuilder out = new StringBuilder(cleaned.length());

        while (tagMatcher.find()) {
            boolean isClosing = "/".equals(tagMatcher.group(1));
            String tagName = tagMatcher.group(2).toLowerCase(Locale.ROOT);
            String rawAttrs = tagMatcher.group(3);

            if (!ALLOWED_TAGS.contains(tagName)) {
                tagMatcher.appendReplacement(out, "");
                continue;
            }

            if (isClosing) {
                String replacement = VOID_TAGS.contains(tagName) ? "" : "</" + tagName + ">";
                tagMatcher.appendReplacement(out, Matcher.quoteReplacement(replacement));
                continue;
            }

            Map<String, String> safeAttrs = sanitizeAttributes(tagName, rawAttrs);
            if ("img".equals(tagName) && !safeAttrs.containsKey("src")) {
                tagMatcher.appendReplacement(out, "");
                continue;
            }

            StringBuilder tagBuilder = new StringBuilder("<").append(tagName);
            for (Map.Entry<String, String> entry : safeAttrs.entrySet()) {
                tagBuilder.append(' ').append(entry.getKey());
                if (entry.getValue() != null) {
                    tagBuilder.append("=\"").append(escapeAttrValue(entry.getValue())).append('"');
                }
            }
            tagBuilder.append('>');
            tagMatcher.appendReplacement(out, Matcher.quoteReplacement(tagBuilder.toString()));
        }
        tagMatcher.appendTail(out);

        String result = out.toString().trim();
        return result.isEmpty() ? null : result;
    }

    private static Map<String, String> sanitizeAttributes(String tagName, String rawAttrs) {
        Map<String, String> result = new LinkedHashMap<>();
        if (rawAttrs == null || rawAttrs.isBlank()) {
            return result;
        }

        Set<String> tagAllowed = TAG_SAFE_ATTRS.getOrDefault(tagName, Set.of());
        Matcher attrMatcher = ATTR_PATTERN.matcher(rawAttrs);

        while (attrMatcher.find()) {
            String attrName = attrMatcher.group(1).toLowerCase(Locale.ROOT);
            if (attrName.startsWith("on")) {
                continue;
            }
            if (!GLOBAL_SAFE_ATTRS.contains(attrName) && !tagAllowed.contains(attrName)) {
                continue;
            }

            String attrVal = firstNonNull(attrMatcher.group(2), attrMatcher.group(3), attrMatcher.group(4));
            if (attrVal == null) {
                continue;
            }

            if ("a".equals(tagName) && "href".equals(attrName)) {
                if (isSafeHref(attrVal)) {
                    result.put("href", attrVal.trim());
                }
            } else if ("img".equals(tagName) && "src".equals(attrName)) {
                if (isSafeImageSrc(attrVal)) {
                    result.put("src", attrVal.trim());
                }
            } else if ("a".equals(tagName) && "target".equals(attrName)) {
                String trimmedTarget = attrVal.trim();
                if ("_blank".equalsIgnoreCase(trimmedTarget) || "_self".equalsIgnoreCase(trimmedTarget)) {
                    result.put("target", trimmedTarget.toLowerCase(Locale.ROOT));
                }
            } else {
                result.put(attrName, attrVal);
            }
        }

        if ("a".equals(tagName) && "_blank".equals(result.get("target"))) {
            result.put("rel", "noopener noreferrer");
        }

        return result;
    }

    private static boolean isSafeHref(String url) {
        String normalized = normalizeUrlForSchemeCheck(url);
        if (normalized.isEmpty()) {
            return false;
        }
        if (normalized.startsWith("javascript:")
                || normalized.startsWith("vbscript:")
                || normalized.startsWith("data:")) {
            return false;
        }
        if (normalized.startsWith("http://")
                || normalized.startsWith("https://")
                || normalized.startsWith("mailto:")
                || normalized.startsWith("tel:")
                || normalized.startsWith("/")
                || normalized.startsWith("#")) {
            return true;
        }
        // Relative URL without an explicit scheme before the first '/'
        int colonIdx = normalized.indexOf(':');
        int slashIdx = normalized.indexOf('/');
        return colonIdx == -1 || (slashIdx != -1 && slashIdx < colonIdx);
    }

    private static boolean isSafeImageSrc(String url) {
        String normalized = normalizeUrlForSchemeCheck(url);
        if (normalized.isEmpty()) {
            return false;
        }
        if (normalized.startsWith("http://")
                || normalized.startsWith("https://")
                || normalized.startsWith("/")) {
            return true;
        }
        return SAFE_DATA_IMAGE_PATTERN.matcher(normalized).matches();
    }

    private static String normalizeUrlForSchemeCheck(String url) {
        if (url == null) {
            return "";
        }
        String decoded = decodeNumericEntities(url);
        // Strip ASCII control characters and whitespace that browsers ignore in schemes
        StringBuilder sb = new StringBuilder(decoded.length());
        for (int i = 0; i < decoded.length(); i++) {
            char c = decoded.charAt(i);
            if (c > 0x20 && c != 0x7F) {
                sb.append(c);
            }
        }
        return sb.toString().toLowerCase(Locale.ROOT);
    }

    private static String decodeNumericEntities(String input) {
        Matcher m = NUMERIC_ENTITY_PATTERN.matcher(input);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String num = m.group(1);
            try {
                int codePoint = num.startsWith("x") || num.startsWith("X")
                        ? Integer.parseInt(num.substring(1), 16)
                        : Integer.parseInt(num, 10);
                if (Character.isValidCodePoint(codePoint)) {
                    m.appendReplacement(sb, Matcher.quoteReplacement(new String(Character.toChars(codePoint))));
                    continue;
                }
            } catch (NumberFormatException ignored) {
                // Fall through and keep original text
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(m.group(0)));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static String escapeAttrValue(String val) {
        return val.replace("\"", "&quot;");
    }

    private static String firstNonNull(String a, String b, String c) {
        if (a != null) return a;
        if (b != null) return b;
        return c;
    }
}
