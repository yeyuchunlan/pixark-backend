package com.yeyuchunlan.pixarkbackend.model.dto.picture;

import lombok.Data;

import java.io.Serializable;
import java.util.List;

/**
 * 公共图库游标查询请求。
 * 排序固定为 createTime desc, id desc，不接受 sortField/sortOrder。
 */
@Data
public class PictureCursorQueryRequest implements Serializable {

    /**
     * 上一页返回的 nextCursor；首屏为空
     */
    private String cursor;

    /**
     * 每页条数，1~20
     */
    private int size = 20;

    /**
     * 搜索词（同时搜名称、简介）
     */
    private String searchText;

    /**
     * 分类
     */
    private String category;

    /**
     * 标签
     */
    private List<String> tags;

    /**
     * 创建用户 id（详情页相关图按作者过滤）
     */
    private Long userId;

    private static final long serialVersionUID = 1L;
}
