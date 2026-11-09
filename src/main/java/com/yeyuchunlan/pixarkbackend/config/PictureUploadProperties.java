package com.yeyuchunlan.pixarkbackend.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.unit.DataSize;

/**
 * 图片上传配置。
 */
@Configuration
@ConfigurationProperties(prefix = "picture-upload")
@Data
public class PictureUploadProperties {

    /**
     * 单文件上传上限，Java 校验与 multipart 共用此值
     */
    private DataSize maxFileSize = DataSize.ofMegabytes(15);
}