package top.wxw.wxwagent.agent;

import java.io.IOException;
import java.nio.file.Path;

/**
 * 图片处理工具方法。
 */
public final class ImageUtils {

    private ImageUtils() {
    }

    public static String imageToBase64(Path path) throws IOException {
        return cn.hutool.core.codec.Base64.encode(cn.hutool.core.io.FileUtil.readBytes(path.toFile()));
    }

    public static String detectMediaType(Path path) {
        String ext = cn.hutool.core.io.FileUtil.extName(path.getFileName().toString()).toLowerCase();
        return switch (ext) {
            case "png" -> "image/png";
            case "gif" -> "image/gif";
            case "webp" -> "image/webp";
            default -> "image/jpeg";
        };
    }
}
