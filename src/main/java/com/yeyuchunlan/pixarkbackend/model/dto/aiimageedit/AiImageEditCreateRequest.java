package com.yeyuchunlan.pixarkbackend.model.dto.aiimageedit;

import lombok.Data;

import java.io.Serializable;

/**
 * AI 图片编辑任务创建请求
 */
@Data
public class AiImageEditCreateRequest implements Serializable {

    /**
     * 要编辑的图片 id
     */
    private Long pictureId;

    /**
     * 编辑指令，必填；长度上限由 ai-image-edit.prompt-max-length 控制
     */
    private String prompt;

    /**
     * 是否开启提示词智能改写，留空默认 true
     */
    private Boolean promptExtend;

    /**
     * 是否开启思考模式（更慢但质量更好），留空默认 true；promptExtend=false 时后端强制 false
     */
    private Boolean enableThinking;

    /**
     * 排除内容（反向提示词），留空使用后端默认词；长度上限由 ai-image-edit.negative-prompt-max-length 控制
     */
    private String negativePrompt;

    private static final long serialVersionUID = 1L;
}
