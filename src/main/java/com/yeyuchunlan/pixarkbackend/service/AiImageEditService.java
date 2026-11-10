package com.yeyuchunlan.pixarkbackend.service;

import com.yeyuchunlan.pixarkbackend.model.dto.aiimageedit.AiImageEditCreateRequest;
import com.yeyuchunlan.pixarkbackend.model.dto.aiimageedit.AiImageEditSaveRequest;
import com.yeyuchunlan.pixarkbackend.model.entity.User;
import com.yeyuchunlan.pixarkbackend.model.vo.picture.AiImageEditQuotaVO;
import com.yeyuchunlan.pixarkbackend.model.vo.picture.AiImageEditTaskVO;
import com.yeyuchunlan.pixarkbackend.model.vo.picture.PictureVO;

/**
 * AI 图片编辑服务
 */
public interface AiImageEditService {

    /**
     * 创建 AI 图片编辑任务（异步下发，不等待出图）
     *
     * @param aiImageEditCreateRequest 编辑请求
     * @param loginUser                登录用户
     * @return 任务信息，前端据此轮询
     */
    AiImageEditTaskVO createTask(AiImageEditCreateRequest aiImageEditCreateRequest, User loginUser);

    /**
     * 查询 AI 图片编辑任务，仅任务提交人可查
     *
     * @param taskId    任务 id
     * @param loginUser 登录用户
     * @return 任务状态与结果预览地址
     */
    AiImageEditTaskVO getTask(String taskId, User loginUser);

    /**
     * 保存 AI 图片编辑结果到平台
     *
     * @param aiImageEditSaveRequest 保存请求
     * @param loginUser              登录用户
     * @return 保存后的图片信息
     */
    PictureVO saveTaskResult(AiImageEditSaveRequest aiImageEditSaveRequest, User loginUser);

    /**
     * 查询当前用户的 AI 编辑额度余量，供前端在打开弹窗时展示
     *
     * @param loginUser 登录用户
     * @return 剩余额度（user.aiQuota，用完需管理员发放）
     */
    AiImageEditQuotaVO getQuota(User loginUser);
}
