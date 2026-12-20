package cc.ginpika.rukksh.config;

import cc.ginpika.rukksh.config.store.SiteSettingsStore;
import cc.ginpika.rukksh.config.store.SiteSettingsStore.SiteIconRow;
import cc.ginpika.rukksh.config.store.SiteSettingsStore.SiteMetaRow;
import cc.ginpika.rukksh.shared.error.DomainException;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import org.springframework.stereotype.Service;

/**
 * 实例站点设置与 PWA 清单生成服务。
 *
 * <p>负责实例命名与站点图标的校验、方形居中裁切、多尺寸 PNG 归一化存储，以及动态输出
 * W3C Web App Manifest 所需元数据。
 */
@Service
public class SiteSettingsService {

    public static final int MAX_NAME_LENGTH = 64;
    public static final int MAX_ICON_BYTES = 4 * 1024 * 1024;
    private static final int MAX_IMAGE_DIMENSION = 4096;
    private static final long MAX_IMAGE_PIXELS = 16_777_216L;
    private static final int SHORT_NAME_MAX_LENGTH = 20;

    public static final Set<Integer> SUPPORTED_ICON_SIZES = Set.of(48, 64, 128, 180, 192, 256, 512);
    public static final Set<Integer> SUPPORTED_MASKABLE_SIZES = Set.of(192, 512);

    public record SiteView(
            String name,
            String customName,
            String defaultName,
            boolean customIcon,
            String iconVersion,
            String iconUrl,
            String icon512Url,
            Long updatedAt) {
    }

    public record SiteIcon(byte[] bytes, String version) {
    }

    private final Branding branding;
    private final SiteSettingsStore store;
    private final Map<String, byte[]> scaledCache = new ConcurrentHashMap<>();

    public SiteSettingsService(Branding branding, SiteSettingsStore store) {
        this.branding = branding;
        this.store = store;
    }

    public SiteView view() {
        SiteMetaRow row = store.meta().orElse(null);
        String defaultName = branding.name();
        String customName = row == null ? null : normalizeNameOrNull(row.siteName());
        String effectiveName = customName != null ? customName : defaultName;
        String iconVersion = row == null ? null : blankToNull(row.iconVersion());
        boolean customIcon = iconVersion != null;
        String iconUrl = customIcon ? "/api/site/icon/192?v=" + iconVersion : "/icon-192x192.png";
        String icon512Url = customIcon ? "/api/site/icon/512?v=" + iconVersion : "/icon-512x512.png";
        Long updatedAt = row == null ? null : row.updatedAt();
        return new SiteView(effectiveName, customName, defaultName, customIcon, iconVersion,
                iconUrl, icon512Url, updatedAt);
    }

    public SiteView saveName(String rawName) {
        String clean = sanitizeName(rawName);
        if (clean != null && clean.codePointCount(0, clean.length()) > MAX_NAME_LENGTH) {
            throw new DomainException(DomainException.ErrorKind.BAD_REQUEST,
                    "实例名称不能超过 " + MAX_NAME_LENGTH + " 个字符");
        }
        store.saveName(clean);
        return view();
    }

    public SiteView saveIcon(byte[] rawBytes) {
        if (rawBytes == null || rawBytes.length == 0) {
            throw new DomainException(DomainException.ErrorKind.BAD_REQUEST, "请上传有效的图标文件");
        }
        if (rawBytes.length > MAX_ICON_BYTES) {
            throw new DomainException(DomainException.ErrorKind.PAYLOAD_TOO_LARGE, "图标文件不能超过 4MB");
        }
        BufferedImage source = decodeImageSafely(rawBytes);
        BufferedImage square = cropSquare(source);
        byte[] png512 = encodePng(resize(square, 512));
        byte[] png192 = encodePng(resize(square, 192));
        String version = sha256Prefix(png512);
        store.saveIcon(png192, png512, version);
        scaledCache.clear();
        return view();
    }

    public SiteView resetIcon() {
        store.clearIcon();
        scaledCache.clear();
        return view();
    }

    public Optional<SiteIcon> icon(int size) {
        if (!SUPPORTED_ICON_SIZES.contains(size)) {
            throw new DomainException(DomainException.ErrorKind.BAD_REQUEST, "不支持的图标尺寸: " + size);
        }
        SiteIconRow row = store.icon().orElse(null);
        if (row == null || row.iconVersion() == null || row.iconVersion().isBlank()
                || row.icon512() == null || row.icon512().length == 0) {
            return Optional.empty();
        }
        String version = row.iconVersion();
        if (size == 512) {
            return Optional.of(new SiteIcon(row.icon512(), version));
        }
        if (size == 192 && row.icon192() != null && row.icon192().length > 0) {
            return Optional.of(new SiteIcon(row.icon192(), version));
        }
        String cacheKey = version + ":" + size;
        byte[] cached = scaledCache.get(cacheKey);
        if (cached != null) {
            return Optional.of(new SiteIcon(cached, version));
        }
        BufferedImage base = decodeImageSafely(row.icon512());
        byte[] resized = encodePng(resize(base, size));
        if (scaledCache.size() > 32) {
            scaledCache.clear();
        }
        scaledCache.put(cacheKey, resized);
        return Optional.of(new SiteIcon(resized, version));
    }

    /** Android 自适应图标（maskable）：将自定义图标居中缩放到安全区并铺不透明底色，防止边缘裁切与透明发黑 */
    public Optional<SiteIcon> maskableIcon(int size) {
        if (!SUPPORTED_MASKABLE_SIZES.contains(size)) {
            throw new DomainException(DomainException.ErrorKind.BAD_REQUEST, "不支持的自适应图标尺寸: " + size);
        }
        SiteIconRow row = store.icon().orElse(null);
        if (row == null || row.iconVersion() == null || row.iconVersion().isBlank()
                || row.icon512() == null || row.icon512().length == 0) {
            return Optional.empty();
        }
        String version = row.iconVersion();
        String cacheKey = "maskable:" + version + ":" + size;
        byte[] cached = scaledCache.get(cacheKey);
        if (cached != null) {
            return Optional.of(new SiteIcon(cached, version));
        }
        BufferedImage base = decodeImageSafely(row.icon512());
        byte[] png = encodePng(drawMaskable(base, size));
        if (scaledCache.size() > 32) {
            scaledCache.clear();
        }
        scaledCache.put(cacheKey, png);
        return Optional.of(new SiteIcon(png, version));
    }

    /** 默认静态图标路径（当未上传自定义站点图标时用于兜底重定向） */
    public String defaultStaticIconPath(int size) {
        return switch (size) {
            case 48 -> "/icon-48x48.png";
            case 64 -> "/icon-64x64.png";
            case 128 -> "/icon-128x128.png";
            case 180 -> "/apple-touch-icon.png";
            case 192 -> "/icon-192x192.png";
            case 256 -> "/icon-256x256.png";
            default -> "/icon-512x512.png";
        };
    }

    public String defaultStaticMaskableIconPath(int size) {
        return size <= 192 ? "/icon-maskable-192x192.png" : "/icon-maskable-512x512.png";
    }

    /** 构建动态 W3C Web App Manifest 对象，确保实例命名与自定义图标实时生效 */
    public Map<String, Object> manifest() {
        SiteView site = view();
        String name = site.name();
        String shortName = truncateCodePoints(name, SHORT_NAME_MAX_LENGTH);
        String tagline = branding.tagline();
        String description = (tagline != null && !tagline.isBlank())
                ? name + " · " + tagline
                : name;
        String maskable192 = site.customIcon()
                ? "/api/site/icon/maskable/192?v=" + site.iconVersion()
                : "/icon-maskable-192x192.png";
        String maskable512 = site.customIcon()
                ? "/api/site/icon/maskable/512?v=" + site.iconVersion()
                : "/icon-maskable-512x512.png";

        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("id", "/");
        manifest.put("name", name);
        manifest.put("short_name", shortName);
        manifest.put("description", description);
        manifest.put("start_url", "/");
        manifest.put("scope", "/");
        manifest.put("display", "standalone");
        manifest.put("background_color", "#ffffff");
        manifest.put("theme_color", "#101213");
        manifest.put("lang", "zh-CN");
        manifest.put("icons", List.of(
                iconEntry(site.iconUrl(), "192x192", "any"),
                iconEntry(site.icon512Url(), "512x512", "any"),
                iconEntry(maskable192, "192x192", "maskable"),
                iconEntry(maskable512, "512x512", "maskable")));
        return manifest;
    }

    private static Map<String, Object> iconEntry(String src, String sizes, String purpose) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("src", src);
        entry.put("sizes", sizes);
        entry.put("type", "image/png");
        entry.put("purpose", purpose);
        return entry;
    }

    private static BufferedImage decodeImageSafely(byte[] rawBytes) {
        try (ImageInputStream iis = ImageIO.createImageInputStream(new ByteArrayInputStream(rawBytes))) {
            if (iis == null) {
                throw new DomainException(DomainException.ErrorKind.BAD_REQUEST, "无法解析图片内容");
            }
            Iterator<ImageReader> readers = ImageIO.getImageReaders(iis);
            if (!readers.hasNext()) {
                throw new DomainException(DomainException.ErrorKind.BAD_REQUEST,
                        "不支持的图标格式，请使用 PNG、JPEG 或 GIF 图片");
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(iis, true, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if (width <= 0 || height <= 0
                        || width > MAX_IMAGE_DIMENSION || height > MAX_IMAGE_DIMENSION
                        || (long) width * height > MAX_IMAGE_PIXELS) {
                    throw new DomainException(DomainException.ErrorKind.BAD_REQUEST,
                            "图标分辨率超出限制（最大 " + MAX_IMAGE_DIMENSION + "×" + MAX_IMAGE_DIMENSION + "）");
                }
                BufferedImage img = reader.read(0);
                if (img == null) {
                    throw new DomainException(DomainException.ErrorKind.BAD_REQUEST, "图片解码失败，请更换文件重试");
                }
                return img;
            } finally {
                reader.dispose();
            }
        } catch (DomainException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            throw new DomainException(DomainException.ErrorKind.BAD_REQUEST, "无法读取图标文件，请确认图片未损坏", e);
        }
    }

    private static BufferedImage cropSquare(BufferedImage src) {
        int w = src.getWidth();
        int h = src.getHeight();
        int side = Math.min(w, h);
        int x = (w - side) / 2;
        int y = (h - side) / 2;
        BufferedImage out = new BufferedImage(side, side, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        try {
            g.drawImage(src, 0, 0, side, side, x, y, x + side, y + side, null);
        } finally {
            g.dispose();
        }
        return out;
    }

    private static BufferedImage resize(BufferedImage src, int targetSize) {
        if (src.getWidth() == targetSize && src.getHeight() == targetSize
                && src.getType() == BufferedImage.TYPE_INT_ARGB) {
            return src;
        }
        BufferedImage current = src;
        int currentSize = src.getWidth();
        // 多步半缩避免大图标直接缩小时出现锯齿
        while (currentSize / 2 >= targetSize) {
            int nextSize = currentSize / 2;
            current = drawScaled(current, nextSize);
            currentSize = nextSize;
        }
        if (currentSize != targetSize) {
            current = drawScaled(current, targetSize);
        }
        return current;
    }

    private static BufferedImage drawScaled(BufferedImage src, int size) {
        BufferedImage out = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_ALPHA_INTERPOLATION,
                    RenderingHints.VALUE_ALPHA_INTERPOLATION_QUALITY);
            g.drawImage(src, 0, 0, size, size, null);
        } finally {
            g.dispose();
        }
        return out;
    }

    private static BufferedImage drawMaskable(BufferedImage src, int size) {
        int inner = Math.round(size * 0.72f);
        int pad = (size - inner) / 2;
        BufferedImage scaled = resize(src, inner);
        BufferedImage out = new BufferedImage(size, size, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = out.createGraphics();
        try {
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, size, size);
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.drawImage(scaled, pad, pad, inner, inner, null);
        } finally {
            g.dispose();
        }
        return out;
    }

    private static byte[] encodePng(BufferedImage img) {
        try (ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            if (!ImageIO.write(img, "png", baos)) {
                throw new IllegalStateException("PNG 编码器不可用");
            }
            return baos.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("图标编码失败", e);
        }
    }

    private static String sha256Prefix(byte[] bytes) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
            return HexFormat.of().formatHex(digest).substring(0, 12);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String sanitizeName(String raw) {
        if (raw == null) {
            return null;
        }
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); ) {
            int cp = raw.codePointAt(i);
            if (!Character.isISOControl(cp)) {
                sb.appendCodePoint(cp);
            }
            i += Character.charCount(cp);
        }
        String stripped = sb.toString().strip();
        return stripped.isEmpty() ? null : stripped;
    }

    private static String normalizeNameOrNull(String value) {
        String clean = sanitizeName(value);
        if (clean == null) {
            return null;
        }
        return truncateCodePoints(clean, MAX_NAME_LENGTH);
    }

    private static String truncateCodePoints(String text, int maxCodePoints) {
        if (text == null || text.codePointCount(0, text.length()) <= maxCodePoints) {
            return text;
        }
        int endIndex = text.offsetByCodePoints(0, maxCodePoints);
        return text.substring(0, endIndex);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }
}
