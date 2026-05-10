package top.wxw.wxwagent.gui;

import cn.hutool.core.codec.Base64;
import cn.hutool.core.io.FileUtil;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Emoji 工具类：Twemoji SVG 渲染和数据 URI 缓存。
 */
public final class EmojiUtils {

    private static final Path EMOJI_SVG_DIR = Paths.get("vendor/twemoji-svg").toAbsolutePath();
    private static final Map<String, String> DATA_URI_CACHE = new ConcurrentHashMap<>();

    private EmojiUtils() {}

    /** 从本地 SVG 文件加载 emoji data URI，首次加载后缓存。 */
    private static String getEmojiDataUri(String codepoint) {
        return DATA_URI_CACHE.computeIfAbsent(codepoint, cp -> {
            try {
                byte[] bytes = FileUtil.readBytes(EMOJI_SVG_DIR.resolve(cp + ".svg").toFile());
                return "data:image/svg+xml;base64," + Base64.encode(bytes);
            } catch (Exception e) {
                return "";
            }
        });
    }

    /** 将文本中的 emoji 字符替换为 Twemoji &lt;img&gt; 标签（内嵌 data URI）。 */
    public static String replaceEmojiInText(String text) {
        if (text == null || text.isEmpty()) return text;
        StringBuilder out = new StringBuilder();
        int len = text.length();
        for (int i = 0; i < len; i++) {
            int cp = text.codePointAt(i);
            if (isEmojiCodePoint(cp)) {
                int start = i;
                i += Character.charCount(cp) - 1;
                while (i + 1 < len) {
                    int nextCp = text.codePointAt(i + 1);
                    if (nextCp >= 0xFE00 && nextCp <= 0xFE0F) {
                        i++;
                        i += Character.charCount(nextCp) - 1;
                    } else {
                        break;
                    }
                }
                String emoji = text.substring(start, i + 1);
                String codepoint = Integer.toHexString(emoji.codePointAt(0));
                String dataUri = getEmojiDataUri(codepoint);
                if (!dataUri.isEmpty()) {
                    out.append("<img class=\"emoji\" draggable=\"false\" src=\"").append(dataUri)
                            .append("\" alt=\"").append(emoji).append("\">");
                } else {
                    out.append(emoji);
                }
            } else {
                out.appendCodePoint(cp);
                i += Character.charCount(cp) - 1;
            }
        }
        return out.toString();
    }

    private static boolean isEmojiCodePoint(int cp) {
        return (cp >= 0x1F000 && cp <= 0x1FFFF)
                || (cp >= 0x2600 && cp <= 0x27BF)
                || (cp >= 0x2300 && cp <= 0x23FF)
                || (cp >= 0x2B00 && cp <= 0x2BFF)
                || (cp >= 0x25AA && cp <= 0x25AB)
                || cp == 0x25B6 || cp == 0x25C0
                || (cp >= 0x25FB && cp <= 0x25FE)
                || (cp >= 0x2934 && cp <= 0x2935)
                || cp == 0xA9 || cp == 0xAE
                || cp == 0x2122 || cp == 0x2139
                || cp == 0x24C2
                || cp == 0x3030 || cp == 0x303D
                || cp == 0x3297 || cp == 0x3299;
    }
}
