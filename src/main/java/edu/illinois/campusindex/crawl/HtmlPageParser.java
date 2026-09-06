package edu.illinois.campusindex.crawl;

import javax.swing.text.MutableAttributeSet;
import javax.swing.text.html.HTML;
import javax.swing.text.html.HTMLEditorKit;
import javax.swing.text.html.parser.ParserDelegator;
import java.io.IOException;
import java.io.StringReader;
import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Extracts visible text, title, crawl directives, and links using the JDK HTML parser. */
public final class HtmlPageParser {
    private HtmlPageParser() {}

    public static ParsedPage parse(String html, URI pageUri) throws IOException {
        return parse(html, pageUri, "");
    }

    public static ParsedPage parse(String html, URI pageUri, String crawlerUserAgent) throws IOException {
        Collector collector = new Collector(pageUri, productToken(crawlerUserAgent));
        new ParserDelegator().parse(new StringReader(html), collector, true);
        String title = compact(collector.title.toString());
        String text = compact(collector.text.toString());
        return new ParsedPage(title, text, List.copyOf(collector.links), collector.noIndex, collector.noFollow);
    }

    private static String compact(String value) {
        return value.replace('\u00A0', ' ').replaceAll("\\s+", " ").strip();
    }

    private static String productToken(String userAgent) {
        return userAgent == null ? "" : userAgent.split("[\\s/(]", 2)[0].toLowerCase(Locale.ROOT);
    }

    public record ParsedPage(
            String title,
            String text,
            List<URI> links,
            boolean noIndex,
            boolean noFollow) {}

    private static final class Collector extends HTMLEditorKit.ParserCallback {
        private URI baseUri;
        private final String crawlerProduct;
        private final StringBuilder title = new StringBuilder();
        private final StringBuilder text = new StringBuilder();
        private final Set<URI> links = new LinkedHashSet<>();
        private int ignoredDepth;
        private boolean inTitle;
        private boolean noIndex;
        private boolean noFollow;
        private boolean baseSeen;

        private Collector(URI pageUri, String crawlerProduct) {
            this.baseUri = pageUri;
            this.crawlerProduct = crawlerProduct;
        }

        @Override
        public void handleStartTag(HTML.Tag tag, MutableAttributeSet attributes, int position) {
            if (isIgnored(tag)) {
                ignoredDepth++;
            }
            if (tag == HTML.Tag.TITLE) {
                inTitle = true;
            }
            captureLink(tag, attributes);
        }

        @Override
        public void handleSimpleTag(HTML.Tag tag, MutableAttributeSet attributes, int position) {
            if (tag == HTML.Tag.BASE) {
                captureBase(attributes);
            }
            captureLink(tag, attributes);
            if (tag == HTML.Tag.META) {
                String name = attribute(attributes, HTML.Attribute.NAME).toLowerCase(Locale.ROOT);
                if (name.equals("robots") || (!crawlerProduct.isEmpty() && name.equals(crawlerProduct))) {
                    applyDirectives(attribute(attributes, HTML.Attribute.CONTENT));
                }
            }
            if (isBlockBoundary(tag) && ignoredDepth == 0) {
                text.append(' ');
            }
        }

        @Override
        public void handleEndTag(HTML.Tag tag, int position) {
            if (tag == HTML.Tag.TITLE) {
                inTitle = false;
            }
            if (isIgnored(tag) && ignoredDepth > 0) {
                ignoredDepth--;
            }
            if (isBlockBoundary(tag) && ignoredDepth == 0) {
                text.append(' ');
            }
        }

        @Override
        public void handleText(char[] data, int position) {
            if (inTitle) {
                title.append(data).append(' ');
            }
            if (ignoredDepth == 0 && !inTitle) {
                text.append(data).append(' ');
            }
        }

        private void captureLink(HTML.Tag tag, MutableAttributeSet attributes) {
            if (tag != HTML.Tag.A) {
                return;
            }
            String href = attribute(attributes, HTML.Attribute.HREF).strip();
            if (href.isEmpty()) {
                return;
            }
            try {
                links.add(baseUri.resolve(href));
            } catch (IllegalArgumentException ignored) {
                // Malformed links are not crawl targets.
            }
        }

        private void captureBase(MutableAttributeSet attributes) {
            if (baseSeen) {
                return;
            }
            baseSeen = true;
            String href = attribute(attributes, HTML.Attribute.HREF).strip();
            if (href.isEmpty()) {
                return;
            }
            try {
                URI candidate = baseUri.resolve(href);
                String scheme = candidate.getScheme();
                if (scheme != null && (scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))) {
                    baseUri = candidate;
                }
            } catch (IllegalArgumentException ignored) {
                // A malformed base element does not change link resolution.
            }
        }

        private void applyDirectives(String content) {
            for (String directive : content.toLowerCase(Locale.ROOT).split("[,\\s]+")) {
                switch (directive) {
                    case "none" -> {
                        noIndex = true;
                        noFollow = true;
                    }
                    case "noindex" -> noIndex = true;
                    case "nofollow" -> noFollow = true;
                    default -> {
                        // Other indexing directives are intentionally ignored.
                    }
                }
            }
        }

        private static String attribute(MutableAttributeSet attributes, HTML.Attribute key) {
            Object value = attributes.getAttribute(key);
            return value == null ? "" : value.toString();
        }

        private static boolean isIgnored(HTML.Tag tag) {
            return tag == HTML.Tag.SCRIPT || tag == HTML.Tag.STYLE;
        }

        private static boolean isBlockBoundary(HTML.Tag tag) {
            return tag == HTML.Tag.P || tag == HTML.Tag.DIV || tag == HTML.Tag.BR
                    || tag == HTML.Tag.LI || tag == HTML.Tag.H1 || tag == HTML.Tag.H2
                    || tag == HTML.Tag.H3 || tag == HTML.Tag.H4 || tag == HTML.Tag.H5
                    || tag == HTML.Tag.H6 || tag == HTML.Tag.TR;
        }
    }
}
