package com.yeyuchunlan.pixarkbackend.model.enums;

import cn.hutool.core.util.StrUtil;
import lombok.Getter;

/**
 * 批量创建图片的图源枚举。
 * Pixabay / Pexels 是图库 API，图片无水印；Bing 是网页抓取兜底，结果可能带水印。
 */
@Getter
public enum PictureBatchSourceEnum {

    PIXABAY("Pixabay", "pixabay"),
    PEXELS("Pexels", "pexels"),
    BING("Bing（可能带水印）", "bing");

    /**
     * 展示文案
     */
    private final String text;

    /**
     * 前端传值
     */
    private final String value;

    PictureBatchSourceEnum(String text, String value) {
        this.text = text;
        this.value = value;
    }

    /**
     * 根据 value 获取枚举，找不到返回 null 由调用方处理
     */
    public static PictureBatchSourceEnum getEnumByValue(String value) {
        if (StrUtil.isBlank(value)) {
            return null;
        }
        for (PictureBatchSourceEnum sourceEnum : PictureBatchSourceEnum.values()) {
            if (sourceEnum.value.equalsIgnoreCase(value)) {
                return sourceEnum;
            }
        }
        return null;
    }
}
