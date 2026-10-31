package com.yeyuchunlan.pixarkbackend.constant;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * 图片分类与标签的静态字典。
 * 表单的候选选项、图墙筛选项、AI 生成信息时的约束都从这里取，避免三处各写一份导致对不上。
 * 分类是闭选（只能从列表里选），标签是建议（允许用户自由输入）。
 */
public final class PictureCategoryConstant {

    /**
     * 分类列表，AI 生成分类时只能从中选一个
     */
    public static final List<String> CATEGORY_LIST = Collections.unmodifiableList(Arrays.asList(
            "风景", "人像", "动物", "建筑", "美食", "插画",
            "动漫", "游戏", "表情包", "科技", "运动", "其他"));

    /**
     * 标签建议列表，AI 生成标签时优先从这里选
     */
    public static final List<String> TAG_LIST = Collections.unmodifiableList(Arrays.asList(
            "壁纸", "头像", "海报", "高清",
            "可爱", "清新", "极简", "复古", "胶片", "黑白",
            "夜景", "城市", "海边", "氛围感", "治愈"));

    private PictureCategoryConstant() {
    }
}
