package org.vaadin.directory;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.web.util.HtmlUtils;
import org.vaadin.directory.endpoint.addon.Addon;
import org.vaadin.directory.endpoint.addon.AddonEndpoint;

import jakarta.servlet.*;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.stream.Collectors;

/** Handle the static HTML requests by injecting metadata based on routes.
 *
 */
@Service
public class HtmlHeaderController implements Filter {

    public static final String ROUTE_COMPONENT = "/component/";
    public static final String ROUTE_ADDON = "/addon/";
    public static final String ROUTE_SUFFIX_STATS = "/stats";

    private static final String URL = "https://vaadin.com/directory/";
    /** Front page title as written in index.html (HTML-escaped); must match it byte for byte. */
    public static final String HOME_TITLE = "Vaadin Directory – Add-ons, Plugins, Themes &amp; Integrations";
    public static final String TITLE = "Vaadin Add-on Directory";
    public static final String SUMMARY = "Browse community-built Vaadin add-ons and plugins: extra UI components, themes and integrations for Java web apps. Filter by Vaadin version and rating.";
    public static final String DESCRIPTION = "The channel for finding, promoting, and distributing Vaadin add-ons.";
    public static final String IMAGE = "https://vaadin.com/directory/images/social";
    public static final String AUTHOR_META = "<meta name=\"author\" content=\"Vaadin\">";
    public static final String LINKS_SECTION="<section id=\"links\"></section>";
    private final UrlConfig urlConfig;
    private final AddonEndpoint service;

    HtmlHeaderController(@Autowired UrlConfig urlConfig,
                         @Autowired AddonEndpoint service) {
        this.urlConfig = urlConfig;
        this.service = service;
    }

    /**
     * Share image URL, versioned by design and last update: platforms cache images by URL, so a
     * new URL makes them fetch the current card instead of an old copy.
     */
    private String socialImageUrl(Addon addon) {
        String updated = addon.getLastUpdated() != null
                ? addon.getLastUpdated().format(DateTimeFormatter.BASIC_ISO_DATE) : "0";
        return urlConfig.getAppUrl() + "images/social/" + addon.getUrlIdentifier()
                + "?v=" + ImageController.DESIGN_VERSION + "-" + updated;
    }

    /**
     * Replaces {@code value} only where it is a complete quoted attribute value. A plain
     * replace would also rewrite longer URLs that start with it, such as the share image
     * and the feed link.
     */
    static String replaceAttribute(String html, String value, String replacement) {
        return html.replace("\"" + value + "\"", "\"" + replacement + "\"");
    }

    @Override
    public void doFilter(
            ServletRequest request,
            ServletResponse response,
            FilterChain chain) throws IOException, ServletException {

        HttpServletRequest req = (HttpServletRequest) request;
        HttpServletResponse res = (HttpServletResponse) response;

        String uri = req.getRequestURI();
        String query =  req.getQueryString();
        if ((uri.contains(ROUTE_COMPONENT) || uri.contains(ROUTE_ADDON)) && !uri.endsWith(ROUTE_SUFFIX_STATS) ) {

            // Redirect trailing slash. We cannot do this universally for root.
            if (uri.endsWith("/") && uri.length() > 1) {
                String newUri = uri.substring(0, uri.length() - 1);
                res.setStatus(HttpServletResponse.SC_MOVED_PERMANENTLY);
                res.setHeader("Location", newUri);
                return;  // Cancel everything else
            }

            // Addon metadata
            String urlIdentifier;
            if (uri.contains(ROUTE_COMPONENT)) {
                urlIdentifier = uri.substring(uri.indexOf(ROUTE_COMPONENT) + ROUTE_COMPONENT.length());
            } else {
                urlIdentifier = uri.substring(uri.indexOf(ROUTE_ADDON) + ROUTE_ADDON.length());
            }

            // Remove version number and anything trailing if present (e.g. "addonname/1.0.0")
            if (urlIdentifier != null && !urlIdentifier.isEmpty()) {
                int slashIndex = urlIdentifier.indexOf('/');
                urlIdentifier = (slashIndex == -1) ? urlIdentifier : urlIdentifier.substring(0, slashIndex);
            }

            // Do not handle vaadin internal requests here
            if (uri.startsWith("/VAADIN/")) {
                chain.doFilter(request, response);
                return;
            }

            Addon oc = service.getAddon(urlIdentifier);
            if (oc != null) {
                CapturingResponseWrapper capturingResponseWrapper = new CapturingResponseWrapper((HttpServletResponse) response);
                chain.doFilter(request, capturingResponseWrapper);
                String content = capturingResponseWrapper.getCaptureAsString();
                String addonTitle = oc.getName() + " - " + TITLE;
                // TITLE first: the HOME_TITLE replacement contains TITLE and must not be rewritten again
                String replacedContent = content.replace(TITLE, addonTitle);
                replacedContent = replacedContent.replace(HOME_TITLE, addonTitle);
                replacedContent = replaceAttribute(replacedContent, URL, urlConfig.getComponentUrl() + urlIdentifier);
                replacedContent = replacedContent.replace(SUMMARY, "" + oc.getSummary());
                replacedContent = replacedContent.replace(DESCRIPTION, "" + oc.getDescription());
                replacedContent = replaceAttribute(replacedContent, IMAGE, socialImageUrl(oc));
                // LinkedIn reads the author from this tag, not from the JSON-LD
                replacedContent = replacedContent.replace(AUTHOR_META,
                        "<meta name=\"author\" content=\"" + HtmlUtils.htmlEscape(oc.getAuthor()) + "\">");
                replacedContent = replacedContent.replace("</head>", getJsonLd(oc.getName(), oc.getSummary(), oc.getIcon(), oc.getAuthor(), urlConfig.getComponentUrl() + urlIdentifier, oc.getLastUpdated(), null, oc.getRating(), oc.getRatingCount()) + "\n</head>");
                replacedContent = replacedContent.replace(LINKS_SECTION, createLinks(urlConfig.getComponentUrl(),oc));
                response.getOutputStream().write(replacedContent.getBytes(response.getCharacterEncoding()));
            } else {
                chain.doFilter(request, response);
            }
        } else if (query != null  && query.indexOf("page=") >= 0) {
            // Maintain canonical URL for paging
            CapturingResponseWrapper capturingResponseWrapper = new CapturingResponseWrapper((HttpServletResponse) response);
            chain.doFilter(request, capturingResponseWrapper);
            String content = capturingResponseWrapper.getCaptureAsString();
            String replacedContent = replaceAttribute(content, URL, urlConfig.getAppUrl() +"?"+query);
            response.getOutputStream().write(replacedContent.getBytes(response.getCharacterEncoding()));
        } else if (uri.endsWith("directory/")) {
            // Inject searchbox metadata
            CapturingResponseWrapper capturingResponseWrapper = new CapturingResponseWrapper((HttpServletResponse) response);
            chain.doFilter(request, capturingResponseWrapper);
            String content = capturingResponseWrapper.getCaptureAsString();
            String replacedContent = content.replace("</head>", getJsonLd(urlConfig.getAppUrl()) + "</head>");
            response.getOutputStream().write(replacedContent.getBytes(response.getCharacterEncoding()));
        } else {
            // No metadata injected for other pages
            chain.doFilter(request, response);

        }
    }

    private String createLinks(String componentUrl, Addon oc) {
        String links =  oc.getLinks().stream()
                .map(link -> "<a href=\"" + link.getHref() + "\">" + link.getName() + "</a><br />")
                .collect(Collectors.joining("\n"));
        String versions = oc.getVersions().stream()
                .map(v -> "<p><a href=\"" +componentUrl + oc.getUrlIdentifier()+"/"+ v.getName() + "\">" + oc.getName() + " version "+ v.getName()+"</a><br />"+v.getReleaseNotes()+" </p>\n")
                .collect(Collectors.joining("\n"));
        return links + "\n<br />\n" +versions;
    }

    static class CapturingResponseWrapper extends HttpServletResponseWrapper {

        private final ByteArrayOutputStream capture;
        private ServletOutputStream output;
        private PrintWriter writer;

        public CapturingResponseWrapper(HttpServletResponse response) {
            super(response);
            capture = new ByteArrayOutputStream(response.getBufferSize());
        }

        @Override
        public ServletOutputStream getOutputStream() {
            if (writer != null) {
                throw new IllegalStateException("getWriter() has already been called on this response.");
            }

            if (output == null) {
                output = new FilteredServletOutputStream(capture);
            }

            return output;
        }

        @Override
        public PrintWriter getWriter() throws IOException {
            if (output != null) {
                throw new IllegalStateException("getOutputStream() has already been called on this response.");
            }

            if (writer == null) {
                writer = new PrintWriter(new OutputStreamWriter(capture, getCharacterEncoding()));
            }

            return writer;
        }

        @Override
        public void flushBuffer() throws IOException {
            super.flushBuffer();

            if (writer != null) {
                writer.flush();
            } else if (output != null) {
                output.flush();
            }
        }

        public byte[] getCaptureAsBytes() throws IOException {
            if (writer != null) {
                writer.close();
            } else if (output != null) {
                output.close();
            }

            return capture.toByteArray();
        }

        public String getCaptureAsString() throws IOException {
            return new String(getCaptureAsBytes(), getCharacterEncoding());
        }
    }

    static class FilteredServletOutputStream extends ServletOutputStream {

        private final ByteArrayOutputStream output;
        private boolean ready;

        public FilteredServletOutputStream(ByteArrayOutputStream output) {
            this.output = output;
            this.ready = output != null;
        }

        @Override
        public boolean isReady() {
            return this.ready;
        }

        @Override
        public void setWriteListener(WriteListener writeListener) {
            // NA
        }

        @Override
        public void write(int b) throws IOException {
            output.write(b);
        }

        @Override
        public void flush() throws IOException {
            output.flush();
        }

        @Override
        public void close() throws IOException {
            ready = false;
            super.close();
        }
    }
    private static String getJsonLd(String directoryUrl) {
        return "\n<script id=\"search-meta\" type=\"application/ld+json\">{\n" +
                "\"@context\": \"https://schema.org\",\n" +
                "\"@type\": \"WebSite\",\n" +
                "\"url\": \""+directoryUrl+"\",\n" +
                "\"potentialAction\": {\n" +
                "  \"@type\": \"SearchAction\",\n" +
                "  \"target\": {\n" +
                "    \"@type\": \"EntryPoint\",\n" +
                "    \"urlTemplate\": \""+directoryUrl+"?q={search_term_string}\"\n" +
                "    },\n" +
                "  \"query-input\": \"required name=search_term_string\"\n" +
                "  }\n" +
                "}</script>";
    }

    private static String getJsonLd(String name,
                                    String description,
                                    String iconUrl,
                                    String author,
                                    String url,
                                    LocalDate lastUpdated,
                                    String screenshotUrl,
                                    Double rating,
                                    Long ratingCount) {
        return "\n<script id=\"search-meta\" type=\"application/ld+json\">{\n" +
                "\"@context\": \"https://schema.org\",\n" +
                "\"@type\": \"SoftwareApplication\",\n" +
                "\"name\": \""+name+"\",\n" +
                "\"description\": \""+description+"\",\n" +
                "\"downloadUrl\": \""+url+"\",\n" +
                "\"image\": \""+iconUrl+"\",\n" +
                "\"author\": {\n" +
                "  \"@type\": \"Person\",\n" +
                "  \"name\": \""+author+"\"\n" +
                "  },\n" +
                "\"datePublished\": \""+ DateTimeFormatter.ISO_DATE.format(lastUpdated) +"\",\n" +
                "\"offers\": {\n" +
                "    \"@type\": \"Offer\",\n" +
                "    \"availability\": \"https://schema.org/InStock\",\n" +
                "    \"price\": \"0\",\n" +
                "    \"priceCurrency\": \"USD\"\n" +
                "  },\n" +
                "\"applicationCategory\": \"BrowserApplication\"" +
                (screenshotUrl != null ? ",\n\"screenshot\": \""+screenshotUrl+"\"":"") +
                (ratingCount != null && ratingCount > 0 && rating != null && rating > 0 ?
                        (",\n\"aggregateRating\": {\n" +
                        "  \"@type\": \"AggregateRating\",\n" +
                        "  \"ratingValue\": \""+rating+"\",\n" +
                        "  \"ratingCount\": \""+ ratingCount +"\"\n" +
                        "  }\n")
                        : "")
                + "}</script>";
    }
}
