package com.yeyuchunlan.pixarkbackend.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * 批量创建图片的图源配置。
 * Pixabay / Pexels 的 Key 免费注册获取，生产环境由 .env 注入，不写进仓库。
 * Bing 走网页抓取，不需要 Key，作为兜底图源。
 */
@Configuration
@ConfigurationProperties(prefix = "picture-batch-source")
@Data
public class PictureBatchSourceProperties {

    /**
     * Pixabay 免费 API Key
     */
    private String pixabayApiKey;

    /**
     * Pexels 免费 API Key
     */
    private String pexelsApiKey;

    /**
     * 调用图库接口的超时时间（毫秒），超时按失败处理，避免管理员请求被长时间挂住
     */
    private int timeoutMillis = 10000;
}
