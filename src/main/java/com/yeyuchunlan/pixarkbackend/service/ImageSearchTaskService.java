package com.yeyuchunlan.pixarkbackend.service;

import com.yeyuchunlan.pixarkbackend.model.entity.User;
import com.yeyuchunlan.pixarkbackend.model.vo.picture.ImageSearchTaskVO;

/**
 * 以图搜图任务服务：接口只负责提交与查状态，真正的爬取由单线程池串行执行。
 */
public interface ImageSearchTaskService {

    /**
     * 创建任务并丢进后台线程池
     */
    ImageSearchTaskVO createTask(Long pictureId, String provider, User loginUser);

    /**
     * 查询任务，仅提交人可查
     */
    ImageSearchTaskVO getTask(String taskId, User loginUser);
}