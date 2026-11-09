package com.yeyuchunlan.pixarkbackend.model.vo.picture;

import lombok.Data;

/**
 * 图片上传限制，供前端上传前校验。
 */
@Data
public class PictureUploadConfigVO {

    /**
     * 单文件上传上限（字节）
     */
    private int maxFileSizeBytes;
}