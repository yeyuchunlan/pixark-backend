package com.yeyuchunlan.pixarkbackend.model.vo.picture;

import lombok.Data;

import java.io.Serializable;
import java.util.List;

/**
 * AI 生成图片信息任务视图。
 * status 取值：PENDING（排队/生成中）、SUCCEEDED（成功）、FAILED（失败）。
 * 成功时带 name/introduction/category/tags，失败时带 failReason，前端据此回填或提示。
 */
@Data
public class AiPictureInfoTaskVO implements Serializable {

    /**
     * 任务 id，前端轮询时使用
     */
    private String taskId;

    /**
     * 任务状态：PENDING / SUCCEEDED / FAILED
     */
    private String status;

    /**
     * 图片名称
     */
    private String name;

    /**
     * 图片简介
     */
    private String introduction;

    /**
     * 图片分类，必定是字典内的值，模型给了字典外的值时置空
     */
    private String category;

    /**
     * 图片标签
     */
    private List<String> tags;

    /**
     * 失败原因，成功时为空
     */
    private String failReason;

    private static final long serialVersionUID = 1L;
}
