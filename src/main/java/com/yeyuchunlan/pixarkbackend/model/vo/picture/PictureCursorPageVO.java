package com.yeyuchunlan.pixarkbackend.model.vo.picture;

import lombok.Data;

import java.io.Serializable;
import java.util.List;

/**
 * 公共图库游标分页结果。
 * 不返回 total：hasMore 由探测多取一条得出。
 */
@Data
public class PictureCursorPageVO implements Serializable {

    /**
     * 当前页图片
     */
    private List<PictureVO> records;

    /**
     * 下一页游标；hasMore 为 false 时为空
     */
    private String nextCursor;

    /**
     * 是否还有下一页
     */
    private boolean hasMore;

    /**
     * 库里有图但游客额度已用完
     */
    private boolean truncated;

    private static final long serialVersionUID = 1L;
}
