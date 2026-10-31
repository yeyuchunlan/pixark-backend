package com.yeyuchunlan.pixarkbackend.api.aipictureinfo.model;

import lombok.Data;

import java.util.List;

/**
 * 百炼返回的图片信息原始结果，只做 JSON 字段映射，长度、分类合法性等业务校验在 Service 层完成。
 */
@Data
public class AiPictureInfoResult {

    /**
     * 图片名称
     */
    private String name;

    /**
     * 图片简介
     */
    private String introduction;

    /**
     * 图片分类
     */
    private String category;

    /**
     * 图片标签
     */
    private List<String> tags;
}
