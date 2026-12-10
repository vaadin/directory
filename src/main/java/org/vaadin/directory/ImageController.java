package org.vaadin.directory;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.vaadin.directory.endpoint.addon.Addon;
import org.vaadin.directory.endpoint.addon.AddonEndpoint;
import org.vaadin.directory.endpoint.addon.AddonVersion;
import org.vaadin.directory.endpoint.search.SearchEndpoint;

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.font.FontRenderContext;
import java.awt.font.LineBreakMeasurer;
import java.awt.font.TextAttribute;
import java.awt.font.TextLayout;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URL;
import java.text.AttributedString;
import java.util.*;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@RestController
public class ImageController {

    // Social share image (og:image / twitter:image): 1.91:1 at the size platforms recommend.
    // Bump DESIGN_VERSION when the layout changes: it is part of the image URL, so platforms that
    // cache images by URL (LinkedIn, X, ...) fetch the new design.
    static final int DESIGN_VERSION = 2;
    static final int WIDTH = 1200, HEIGHT = 630, PAD_X = 80, PAD_Y = 64;
    // Shorter than the meta description, sized for the card layout
    static final String DIRECTORY_CARD_SUMMARY =
            "Find open-source widgets, add-ons, themes, and integrations for your Vaadin application.";

    // Vaadin brand v3 (brand.vaadin.com)
    private static final Color BLACK = new Color(0x0f0f0f);
    private static final Color TEXT = new Color(0xf0f4f7);
    private static final Color TEXT_75 = new Color(240, 244, 247, 184);
    private static final Color MUTED = new Color(0x7a7e85);
    private static final Color BRAND_MUTED = new Color(0xabadb3);
    private static final Color GRADIENT_FROM = new Color(0x056ff0);
    private static final Color GRADIENT_TO = new Color(0x03f7ff);

    private static final Pattern NAME_SUFFIX =
            Pattern.compile("(?i)\\s+(?:add[-\u2011]?on\\s+)?for\\s+vaadin.*$|\\s+add[-\u2011]?on$");

    // All fonts ship in the jar (src/main/resources/fonts) so output does not depend on the host.
    // Inter is the brand stand-in for NB International, as static cuts: Java2D cannot select
    // weights of a variable font and would fake the bold. Noto Sans CJK covers Chinese,
    // Japanese, Korean and symbols such as the rating star.
    private static final Font sans = bundledFont("Inter-Regular.ttf");
    private static final Font sansBold = bundledFont("Inter-Bold.ttf");
    private static final Font mono = bundledFont("NotoSansMono-Regular.ttf");
    private static final List<Font> FALLBACKS = List.of(sans, bundledFont("NotoSansCJKsc-Regular.otf"));

    private BufferedImage logo;
    private final String logoUrl;
    private final String defaultIconUrl;
    private final String baseUrl;

    private final WeakHashMap<String, byte[]> imageCache = new WeakHashMap<>();
    private volatile byte[] directoryImage;
    private final AddonEndpoint service;
    private final SearchEndpoint search;

    ImageController(@Autowired UrlConfig urlConfig,
                    @Autowired AddonEndpoint service,
                    @Autowired SearchEndpoint search){
        this.service = service;
        this.search = search;
        this.baseUrl = urlConfig.getAppUrl();
        this.logoUrl = urlConfig.getAppIconUrl();
        this.defaultIconUrl = urlConfig.getDefaultIconUrl();
    }

    @RequestMapping(
            value = "/embed/{addon}",
            method = RequestMethod.GET,
            produces = MediaType.TEXT_PLAIN_VALUE
    )
    public String getEmbedScript(@PathVariable("addon") String urlIdentifier) {
        return "(() => {\n" +
                "  var frame = document.createElement('iframe');\n" +
                "  frame.src='"+this.baseUrl+"addon-card/"+urlIdentifier+"';\n" +
                "  frame.width='405';\n" +
                "  frame.height='250';\n" +
                "  frame.style.border='none';\n" +
                "  document.querySelector('#addon-card').appendChild(frame);\n" +
                "})();";
    }

    /** Share image for the directory itself (front page and other non-add-on pages). */
    @RequestMapping(
            value = "/images/social",
            method = RequestMethod.GET,
            produces = MediaType.IMAGE_PNG_VALUE
    )
    public ResponseEntity<byte[]> getDirectorySocialMediaImage() throws IOException {
        if (directoryImage == null) {
            List<String[]> facts = new ArrayList<>();
            try {
                long count = search.searchCount("", null);
                if (count > 0) facts.add(new String[]{"add-ons", String.format(Locale.US, "%,d", count)});
            } catch (RuntimeException e) {
                // Leave the count out rather than fail the image
            }
            facts.add(new String[]{"", "themes", "widgets", "integrations"});
            facts.add(new String[]{"", "vaadin.com/directory"});
            String title = "Vaadin Add-on Directory";
            directoryImage = render(title, title.indexOf("Add-on"), title.length(),
                    DIRECTORY_CARD_SUMMARY, facts, null);
        }
        return png(directoryImage);
    }

    @RequestMapping(
            value = "/images/social/{addon}",
            method = RequestMethod.GET,
            produces = MediaType.IMAGE_PNG_VALUE
    )
    public ResponseEntity<byte[]> getSocialMediaImage(@PathVariable("addon") String urlIdentifier)
            throws IOException {

        synchronized (imageCache) {
            byte[] cached = imageCache.get(urlIdentifier);
            if (cached != null) {
                return png(cached);
            }
        }

        Addon addon = service.getAddon(urlIdentifier);
        if (addon == null) {
            // An empty 200 would be cached by platforms as a broken image
            return ResponseEntity.notFound().build();
        }

        // Gradient goes on the add-on's own name, not on a generic "... for Vaadin" suffix
        String name = clean(addon.getName());
        Matcher m = NAME_SUFFIX.matcher(name);
        int highlightEnd = m.find() && m.start() > 0 ? m.start() : name.length();

        // Only show an icon the author uploaded; the generic puzzle piece adds nothing
        boolean ownIcon = addon.getIcon() != null && !addon.getIcon().equals(defaultIconUrl);
        BufferedImage icon = ownIcon ? readImage(addon.getIcon()) : null;

        byte[] bytes = render(name, 0, highlightEnd, addon.getSummary(), facts(addon), icon);
        synchronized (imageCache) {
            imageCache.put(addon.getUrlIdentifier(), bytes);
        }
        return png(bytes);
    }

    /**
     * Lets platforms' image proxies and any CDN keep the image for a day, instead of re-requesting
     * (and possibly timing out on) a fresh render for every preview. Add-on image URLs change when
     * the add-on is updated, so a day of caching never hides an update for long.
     */
    private static ResponseEntity<byte[]> png(byte[] bytes) {
        return ResponseEntity.ok()
                .contentType(MediaType.IMAGE_PNG)
                .cacheControl(CacheControl.maxAge(java.time.Duration.ofDays(1)).cachePublic())
                .body(bytes);
    }

    /**
     * Draws one share card: Vaadin symbol + DIRECTORY, optional icon top right, title (chars
     * {@code highlightStart..highlightEnd} in the brand gradient), summary, and a mono facts line where each
     * entry is {key, value...}.
     */
    private byte[] render(String title, int highlightStart, int highlightEnd, String summary, List<String[]> facts,
                          BufferedImage icon) throws IOException {
        BufferedImage image = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);

        g.setColor(BLACK);
        g.fillRect(0, 0, WIDTH, HEIGHT);
        int contentWidth = WIDTH - 2 * PAD_X;

        // Top row: Vaadin symbol + DIRECTORY label (left), icon (right)
        if (logo == null) {
            logo = tint(ImageIO.read(new URL(logoUrl)), Color.WHITE);
        }
        g.drawImage(logo, PAD_X, PAD_Y + 18, 44, 44, null);
        g.setColor(BRAND_MUTED);
        layout("DIRECTORY", mono.deriveFont(Font.PLAIN, 22f), g, 400, 1)
                .get(0).draw(g, PAD_X + 58, PAD_Y + 48);

        // Icon as an oversized grayscale backdrop off the top-right corner, fading into the
        // background; the title is drawn over it
        if (icon != null) {
            g.drawImage(fadedBackdrop(icon), 0, 0, null);
        }

        // Middle: title + summary, vertically centred between the top row and the facts line.
        // Non-breaking hyphens keep "Add-on" together when the title wraps.
        List<TextLayout> nameLines = layout(title.replace('-', '\u2011'), sansBold.deriveFont(84f), g, contentWidth, 2);
        List<TextLayout> summaryLines = layout(summary, sans.deriveFont(27f), g, contentWidth, 2);

        float nameLead = 84 * 1.05f, summaryLead = 27 * 1.4f, gap = 22;
        float blockHeight = nameLines.size() * nameLead + gap + summaryLines.size() * summaryLead;
        float top = PAD_Y + 80, bottom = HEIGHT - PAD_Y - 40;
        float y = top + (bottom - top - blockHeight) / 2;

        int offset = 0;
        for (TextLayout line : nameLines) {
            y += nameLead;
            float baseline = y - 84 * 0.22f;
            g.setColor(TEXT);
            line.draw(g, PAD_X, baseline);
            int len = line.getCharacterCount();
            int from = Math.max(0, highlightStart - offset), to = Math.min(len, highlightEnd - offset);
            if (to > from) {
                // Repaint the highlighted part with the brand gradient
                Shape hl = AffineTransform.getTranslateInstance(PAD_X, baseline).createTransformedShape(
                        line.getLogicalHighlightShape(from, to));
                Rectangle bounds = hl.getBounds();
                g.setClip(hl);
                g.setPaint(new GradientPaint(bounds.x, 0, GRADIENT_FROM, bounds.x + bounds.width, 0, GRADIENT_TO));
                line.draw(g, PAD_X, baseline);
                g.setClip(null);
            }
            offset += len;
        }
        y += gap;
        g.setColor(TEXT_75);
        for (TextLayout line : summaryLines) {
            y += summaryLead;
            line.draw(g, PAD_X, y - 27 * 0.3f);
        }

        // Bottom: facts as one mono line
        layout(factsLine(facts), mono.deriveFont(Font.PLAIN, 24f), g, contentWidth, 1)
                .get(0).draw(g, PAD_X, HEIGHT - PAD_Y - 6);
        g.dispose();

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ImageIO.write(image, "PNG", baos);
        return baos.toByteArray();
    }

    /** Icon as a full-card layer: 880 px, grayscale, centred near the top-right corner, fading out toward bottom-left. */
    private static BufferedImage fadedBackdrop(BufferedImage icon) {
        BufferedImage layer = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_ARGB);
        Graphics2D lg = layer.createGraphics();
        lg.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        drawFitted(lg, grayscale(icon), WIDTH - 560, -330, 880);
        lg.setComposite(AlphaComposite.DstIn);
        lg.setPaint(new GradientPaint(WIDTH, 0, new Color(0, 0, 0, 90), WIDTH - 700, 520, new Color(0, 0, 0, 0)));
        lg.fillRect(0, 0, WIDTH, HEIGHT);
        lg.dispose();
        return layer;
    }

    private static BufferedImage grayscale(BufferedImage src) {
        BufferedImage out = new BufferedImage(src.getWidth(), src.getHeight(), BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < src.getHeight(); y++) {
            for (int x = 0; x < src.getWidth(); x++) {
                int argb = src.getRGB(x, y);
                int r = (argb >> 16) & 0xff, gr = (argb >> 8) & 0xff, b = argb & 0xff;
                int l = (int) Math.round(0.2126 * r + 0.7152 * gr + 0.0722 * b);
                out.setRGB(x, y, (argb & 0xff000000) | (l << 16) | (l << 8) | l);
            }
        }
        return out;
    }

    /** Scales {@code img} to fit a {@code size} square at (x, y), centred, keeping aspect ratio. */
    private static void drawFitted(Graphics2D g, BufferedImage img, int x, int y, int size) {
        double scale = (double) size / Math.max(img.getWidth(), img.getHeight());
        int w = (int) Math.round(img.getWidth() * scale), h = (int) Math.round(img.getHeight() * scale);
        g.drawImage(img, x + (size - w) / 2, y + (size - h) / 2, w, h, null);
    }

    /** version, vaadin, rating (if any), author. */
    private static List<String[]> facts(Addon addon) {
        List<String[]> facts = new ArrayList<>();
        List<AddonVersion> versions = addon.getVersions();
        AddonVersion latest = versions == null || versions.isEmpty() ? null : versions.get(versions.size() - 1);
        if (latest != null) {
            facts.add(new String[]{"version", latest.getName()});
            latestVaadin(latest.getCompatibility()).ifPresent(v -> facts.add(new String[]{"vaadin", v}));
        }
        if (addon.getRating() != null && addon.getRating() > 0) {
            facts.add(new String[]{"rating", String.format(Locale.US, "★ %.1f", addon.getRating())});
        }
        facts.add(new String[]{"by", clean(addon.getAuthor())});
        return facts;
    }

    /** "key value   key value ..." with muted keys, the first value in cyan and the rest white. */
    private static AttributedString factsLine(List<String[]> facts) {
        StringBuilder sb = new StringBuilder();
        List<int[]> valueRanges = new ArrayList<>();
        for (String[] f : facts) {
            if (sb.length() > 0) sb.append("   ");
            if (!f[0].isEmpty()) sb.append(f[0]).append(' ');
            int start = sb.length();
            sb.append(String.join(" · ", Arrays.copyOfRange(f, 1, f.length)));
            valueRanges.add(new int[]{start, sb.length()});
        }
        AttributedString as = new AttributedString(sb.toString());
        as.addAttribute(TextAttribute.FOREGROUND, MUTED);
        for (int i = 0; i < valueRanges.size(); i++) {
            int[] r = valueRanges.get(i);
            if (r[1] > r[0]) as.addAttribute(TextAttribute.FOREGROUND, i == 0 ? GRADIENT_TO : TEXT, r[0], r[1]);
        }
        return as;
    }

    /** Highest "Vaadin N[.M][+]" entry, without the "Vaadin " prefix. */
    private static Optional<String> latestVaadin(List<String> compatibility) {
        if (compatibility == null) return Optional.empty();
        return compatibility.stream()
                .filter(c -> c.matches("Vaadin \\d+.*"))
                .map(c -> c.substring("Vaadin ".length()))
                .max(Comparator.comparingDouble(v -> {
                    Matcher m = Pattern.compile("^(\\d+)(?:\\.(\\d+))?").matcher(v);
                    return m.find() ? Integer.parseInt(m.group(1)) + (m.group(2) == null ? 0 : Integer.parseInt(m.group(2)) / 1000.0) : 0;
                }));
    }

    private static BufferedImage readImage(String url) {
        if (url == null || url.isBlank()) return null;
        try {
            return ImageIO.read(new URL(url));
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** Same alpha mask, single colour: the all-white Vaadin symbol for dark backgrounds. */
    private static BufferedImage tint(BufferedImage src, Color color) {
        BufferedImage out = new BufferedImage(src.getWidth(), src.getHeight(), BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        g.drawImage(src, 0, 0, null);
        g.setComposite(AlphaComposite.SrcIn);
        g.setColor(color);
        g.fillRect(0, 0, src.getWidth(), src.getHeight());
        g.dispose();
        return out;
    }

    private static String clean(String text) {
        String s = text == null ? "" : text.strip().replaceAll("\\s+", " ");
        return s.isEmpty() ? " " : s;
    }

    private static Font bundledFont(String file) {
        try (var in = ImageController.class.getResourceAsStream("/fonts/" + file)) {
            return Font.createFont(Font.TRUETYPE_FONT, in);
        } catch (IOException | FontFormatException | NullPointerException e) {
            throw new IllegalStateException("Missing bundled font " + file, e);
        }
    }

    static List<TextLayout> layout(String text, Font font, Graphics2D g, float maxWidth, int maxLines) {
        String s = clean(text);
        AttributedString as = new AttributedString(s);
        as.addAttribute(TextAttribute.FONT, font);
        return layout(as, s.length(), font, g, maxWidth, maxLines);
    }

    static List<TextLayout> layout(AttributedString text, Font font, Graphics2D g, float maxWidth, int maxLines) {
        int length = text.getIterator().getEndIndex();
        text.addAttribute(TextAttribute.FONT, font);
        return layout(text, length, font, g, maxWidth, maxLines);
    }

    /**
     * Lays out text into at most {@code maxLines} lines of {@code maxWidth}, ellipsizing the last
     * line if the text does not fit. Characters the font cannot display (e.g. CJK) are rendered
     * with an installed font that can, and lines break per Unicode rules, so text without spaces
     * wraps too.
     */
    private static List<TextLayout> layout(AttributedString text, int length, Font font, Graphics2D g,
                                           float maxWidth, int maxLines) {
        applyFallbackFonts(text, length, font);
        FontRenderContext frc = g.getFontRenderContext();
        List<TextLayout> lines = new ArrayList<>();
        LineBreakMeasurer measurer = new LineBreakMeasurer(text.getIterator(), frc);
        int start = 0;
        while (measurer.getPosition() < length && lines.size() < maxLines) {
            start = measurer.getPosition();
            lines.add(measurer.nextLayout(maxWidth));
        }
        if (measurer.getPosition() < length) {
            // Shorten the last line until it fits with an ellipsis.
            for (int end = length; end > start; end--) {
                AttributedString candidate = new AttributedString(text.getIterator(), start, end);
                AttributedString withEllipsis = append(candidate, end - start, "…", font);
                TextLayout tl = new TextLayout(withEllipsis.getIterator(), frc);
                if (tl.getAdvance() <= maxWidth) {
                    lines.set(lines.size() - 1, tl);
                    break;
                }
            }
        }
        return lines;
    }

    private static AttributedString append(AttributedString head, int headLength, String tail, Font font) {
        StringBuilder sb = new StringBuilder();
        var it = head.getIterator();
        for (char c = it.first(); c != java.text.CharacterIterator.DONE; c = it.next()) sb.append(c);
        String body = sb.toString().stripTrailing();
        AttributedString out = new AttributedString(body + tail);
        out.addAttribute(TextAttribute.FONT, font);
        // Copy colours and fonts of the kept part
        it = head.getIterator();
        for (int i = 0; i < body.length(); ) {
            it.setIndex(i);
            int runEnd = Math.min(it.getRunLimit(), body.length());
            for (Map.Entry<java.text.AttributedCharacterIterator.Attribute, Object> e : it.getAttributes().entrySet()) {
                out.addAttribute(e.getKey(), e.getValue(), i, runEnd);
            }
            i = runEnd;
        }
        it.setIndex(Math.max(0, body.length() - 1));
        Object color = body.isEmpty() ? null : it.getAttribute(TextAttribute.FOREGROUND);
        if (color != null) out.addAttribute(TextAttribute.FOREGROUND, color, body.length(), body.length() + tail.length());
        applyFallbackFonts(out, body.length() + tail.length(), font);
        return out;
    }

    private static void applyFallbackFonts(AttributedString as, int length, Font font) {
        var it = as.getIterator();
        StringBuilder sb = new StringBuilder(length);
        for (char c = it.first(); c != java.text.CharacterIterator.DONE; c = it.next()) sb.append(c);
        String text = sb.toString();
        int i = 0;
        while (i < text.length()) {
            int cp = text.codePointAt(i);
            int next = i + Character.charCount(cp);
            if (!font.canDisplay(cp)) {
                Font fallback = fallbackFor(cp, font);
                if (fallback != null) {
                    while (next < text.length() && !font.canDisplay(text.codePointAt(next))
                            && fallback.canDisplay(text.codePointAt(next))) {
                        next += Character.charCount(text.codePointAt(next));
                    }
                    as.addAttribute(TextAttribute.FONT, fallback, i, next);
                }
            }
            i = next;
        }
    }

    private static Font fallbackFor(int codePoint, Font base) {
        for (Font f : FALLBACKS) {
            if (f.canDisplay(codePoint)) {
                return f.deriveFont(base.getStyle(), base.getSize2D());
            }
        }
        return null;
    }
}
