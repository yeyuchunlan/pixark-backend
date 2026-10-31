package com.yeyuchunlan.pixarkbackend.model.dto.picture;

import lombok.Data;

/**
 * AI 生成图片信息请求。
 * 只接受图片 id，不接受任意 URL，避免被当成"任意地址打模型"的付费入口。
 */
@Data
public class PictureAiInfoRequest {

    /**
     * 图片 id
     */
    private Long pictureId;
}
