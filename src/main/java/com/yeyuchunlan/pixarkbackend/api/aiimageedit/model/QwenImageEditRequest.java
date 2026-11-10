package com.yeyuchunlan.pixarkbackend.api.aiimageedit.model;

import lombok.Data;

/**
 * 千问图像编辑请求（单提示框）。
 */
@Data
public class QwenImageEditRequest {

    /**
     * 用户编辑指令
     */
    private String prompt;

    /**
     * 排除内容，已由 Service 拼接默认词并截断到上限
     */
    private String negativePrompt;

    /**
     * 提示词智能改写
     */
    private boolean promptExtend = true;

    /**
     * 思考模式，仅在 promptExtend=true 时生效
     */
    private boolean enableThinking = true;

    /**
     * 原图地址
     */
    private String baseImageUrl;

    /**
     * 输出尺寸（如 2048*1536），为空则交给模型 auto
     */
    private String size;
}