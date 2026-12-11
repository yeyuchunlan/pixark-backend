package com.yeyuchunlan.pixarkbackend.manager;

import cn.hutool.core.util.HexUtil;
import cn.hutool.core.util.StrUtil;
import com.yeyuchunlan.pixarkbackend.exception.BusinessException;
import com.yeyuchunlan.pixarkbackend.exception.ErrorCode;
import lombok.AllArgsConstructor;
import lombok.Getter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Base64;

/**
 * 公共图库游标编解码。
 * 游标为 base64url("yyyy-MM-dd HH:mm:ss|id|offset|hmac")，末段是前三段的 HMAC-SHA256 签名：
 * offset 参与游客限额，必须防篡改；时间用字符串是因为 createTime 是秒级 datetime，往返无时区/精度偏差。
 * 签名密钥配置在 picture-cursor.secret。
 */
@Component
public class PictureCursorCodec {

    private static final String HMAC_ALGORITHM = "HmacSHA256";
    private static final DateTimeFormatter FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final String PART_SEPARATOR_REGEX = "\\|";

    private final SecretKeySpec signKey;

    public PictureCursorCodec(@Value("${picture-cursor.secret}") String secret) {
        this.signKey = new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), HMAC_ALGORITHM);
    }

    /**
     * 编码游标
     */
    public String encode(String createTime, long id, int offset) {
        String payload = createTime + "|" + id + "|" + offset;
        String raw = payload + "|" + sign(payload);
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * 解码游标；空游标表示首屏。签名不匹配一律按无效处理。
     */
    public Cursor decode(String cursor) {
        if (StrUtil.isBlank(cursor)) {
            return new Cursor(null, null, 0);
        }
        String raw;
        try {
            raw = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            throw new BusinessException(ErrorCode.PARAMS_ERROR, "游标无效");
        }
        String[] parts = raw.split(PART_SEPARATOR_REGEX, -1);
        if (parts.length != 4) {
            throw new BusinessException(ErrorCode.PARAMS_ERROR, "游标无效");
        }
        String payload = parts[0] + "|" + parts[1] + "|" + parts[2];
        // 常量时间比较，避免按字节提前返回泄露签名信息
        if (!MessageDigest.isEqual(sign(payload).getBytes(StandardCharsets.UTF_8),
                parts[3].getBytes(StandardCharsets.UTF_8))) {
            throw new BusinessException(ErrorCode.PARAMS_ERROR, "游标无效");
        }
        try {
            LocalDateTime.parse(parts[0], FORMATTER);
            long id = Long.parseLong(parts[1]);
            int offset = Integer.parseInt(parts[2]);
            if (id <= 0 || offset < 0) {
                throw new IllegalArgumentException();
            }
            return new Cursor(parts[0], id, offset);
        } catch (Exception e) {
            throw new BusinessException(ErrorCode.PARAMS_ERROR, "游标无效");
        }
    }

    private String sign(String payload) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(signKey);
            return HexUtil.encodeHexStr(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("游标签名失败", e);
        }
    }

    /**
     * 解码后的游标：上一页最后一条的排序键 + 已返回条数
     */
    @Getter
    @AllArgsConstructor
    public static class Cursor {
        /**
         * 上一页最后一条的 createTime，首屏为 null
         */
        private final String createTime;
        /**
         * 上一页最后一条的 id，首屏为 null
         */
        private final Long id;
        /**
         * 此前已返回给该会话的条数
         */
        private final int offset;
    }
}
