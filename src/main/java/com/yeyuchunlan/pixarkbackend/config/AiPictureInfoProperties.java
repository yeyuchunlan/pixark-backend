package com.yeyuchunlan.pixarkbackend.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * AI 生成图片信息（阿里云百炼 通义千问 VL）配置。
 * 与 AI 图片编辑共用同一个百炼 API Key 和业务空间，生产环境由环境变量注入。
 */
@Configuration
@ConfigurationProperties(prefix = "ai-picture-info")
@Data
public class AiPictureInfoProperties {

    /**
     * 功能总开关，关闭时接口直接拒绝
     */
    private boolean enabled = true;

    /**
     * 百炼 API Key（Authorization: Bearer {apiKey}），必须是华北2（北京）地域的 Key
     */
    private String apiKey;

    /**
     * 业务空间 id，用于替换 baseUrl 中的 {workspaceId}
     */
    private String workspaceId;

    /**
     * OpenAI 兼容接口地址模板，与 AI 图片编辑保持同一个专属域名
     */
    private String baseUrl = "https://{workspaceId}.cn-beijing.maas.aliyuncs.com/compatible-mode/v1";

    /**
     * 视觉理解模型名称。
     * qwen-vl-plus 已在 2026-07-13 下线，改用官方推荐的 qwen3-vl-plus；
     * 想省钱可以换成 qwen3-vl-flash
     */
    private String model = "qwen3-vl-plus";

    /**
     * 后台同时调用百炼的任务数，等于线程池大小。
     * 这是真正的并发上限，由百炼账号的模型并发额度决定，不要盲目调大
     */
    private int concurrency = 4;

    /**
     * 等待队列容量，积压超过这个数就直接拒绝，保护后端不被拖垮
     */
    private int queueCapacity = 2000;

    /**
     * 单次调用百炼的超时时间（毫秒），超时按失败处理，避免线程被长期占用
     */
    private int timeoutMillis = 30000;

    /**
     * 输出 token 上限，只生成四个字段，400 足够
     */
    private int maxTokens = 400;

    /**
     * 单用户每分钟最多提交几次，这是防脚本刷的频次闸；0 或负数为不限
     */
    private int submitRatePerMinute = 10;

    /**
     * 单用户每天最多提交几次，控制成本；0 或负数为不限
     */
    private int dailyLimit = 30;

    /**
     * 任务记录在 Redis 中保留的分钟数，也就是同一张图的结果缓存时长
     */
    private int taskTtlMinutes = 60;
}
