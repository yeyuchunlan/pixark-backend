package com.yeyuchunlan.pixarkbackend.service;

import com.yeyuchunlan.pixarkbackend.model.dto.picture.PictureAiInfoRequest;
import com.yeyuchunlan.pixarkbackend.model.entity.User;
import com.yeyuchunlan.pixarkbackend.model.vo.picture.AiPictureInfoTaskVO;

/**
 * AI 生成图片信息服务。
 * 提交是异步的：接口只负责校验、限频、入队并返回任务 id，模型调用在后台线程池执行，
 * 前端轮询查询任务结果。
 */
public interface AiPictureInfoService {

    /**
     * 创建生成任务
     *
     * @param pictureAiInfoRequest 请求参数
     * @param loginUser            当前登录用户
     * @return 任务信息，初始状态为 PENDING
     */
    AiPictureInfoTaskVO createTask(PictureAiInfoRequest pictureAiInfoRequest, User loginUser);

    /**
     * 查询任务结果
     *
     * @param taskId    任务 id
     * @param loginUser 当前登录用户，仅任务发起人可查
     * @return 任务信息
     */
    AiPictureInfoTaskVO getTask(String taskId, User loginUser);
}
