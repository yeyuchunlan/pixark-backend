package com.yeyuchunlan.pixarkbackend.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;


/**
 * AI 图片编辑（阿里云百炼 千问 qwen-image-3.0）配置。
 * 百炼密钥由本段自己持有，写在 application-local.yml（已被 .gitignore 忽略）或从环境变量注入。
 */
@Configuration
@ConfigurationProperties(prefix = "ai-image-edit")
@Data
public class AiImageEditProperties {

    /**
     * 功能总开关，关闭时相关接口直接拒绝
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
     * 接入地址模板。官方已建议从 dashscope.aliyuncs.com 迁移到业务空间专属域名，旧域名仍可用
     */
    private String baseUrl = "https://{workspaceId}.cn-beijing.maas.aliyuncs.com";

    /**
     * 模型名称
     */
    private String model = "qwen-image-3.0";

    
    
    /**
     * 单用户每分钟最多可提交的任务数，挡脚本刷额度；配成 0 或负数表示不限
     */
    private int submitRatePerMinute = 3;

    /**
     * 任务记录在 Redis 中的存活小时数。必须小于等于 24，百炼的 task_id 与结果图片 URL 均只保留 24 小时
     */
    private int taskTtlHours = 23;

    /**
     * 提示词最大长度（字符）
     */
    private int promptMaxLength = 800;

    /**
     * 排除内容最大长度（字符），模型限制 500
     */
    private int negativePromptMaxLength = 500;

    /**
     * 用户未填排除内容时使用的默认词；不放"文字/水印"，避免误伤加字需求
     */
    private String defaultNegativePrompt = "低画质, 模糊, 变形, 多余手指, 噪点";

    /**
     * 全局每分钟最多提交次数，低于模型 RPM 留余量；0 或负数表示不限
     */
    private int globalRatePerMinute = 18;

    /**
     * 输出长边上限（像素），qwen-image-3.0 最大 2048
     */
    private int outputMaxSide = 2048;
}
