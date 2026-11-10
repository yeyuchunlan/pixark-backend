package com.yeyuchunlan.pixarkbackend.controller;

import cn.hutool.core.util.StrUtil;
import com.yeyuchunlan.pixarkbackend.common.BaseResponse;
import com.yeyuchunlan.pixarkbackend.common.ResultUtils;
import com.yeyuchunlan.pixarkbackend.exception.ErrorCode;
import com.yeyuchunlan.pixarkbackend.exception.ThrowUtils;
import com.yeyuchunlan.pixarkbackend.manager.PictureCacheManager;
import com.yeyuchunlan.pixarkbackend.model.dto.aiimageedit.AiImageEditCreateRequest;
import com.yeyuchunlan.pixarkbackend.model.dto.aiimageedit.AiImageEditSaveRequest;
import com.yeyuchunlan.pixarkbackend.model.entity.User;
import com.yeyuchunlan.pixarkbackend.model.vo.picture.AiImageEditQuotaVO;
import com.yeyuchunlan.pixarkbackend.model.vo.picture.AiImageEditTaskVO;
import com.yeyuchunlan.pixarkbackend.model.vo.picture.PictureVO;
import com.yeyuchunlan.pixarkbackend.service.AiImageEditService;
import com.yeyuchunlan.pixarkbackend.service.UserService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import javax.annotation.Resource;
import javax.servlet.http.HttpServletRequest;

/**
 * AI 图片编辑接口
 * 与 PictureController 分开：AI 编辑是独立子领域（异步任务、额度扣减/退还、外部依赖），
 * 变更频率与失败模式都不同于图片 CRUD。根路径保持 /picture/ai/edit，接口 URL 与拆分前一致。
 */
@RestController
@RequestMapping("/picture/ai/edit")
public class AiImageEditController {

    @Resource
    private AiImageEditService aiImageEditService;

    @Resource
    private UserService userService;

    @Resource
    private PictureCacheManager pictureCacheManager;

    /**
     * 创建 AI 图片编辑任务（异步下发，需轮询查询接口获取结果）。
     * 受单用户频率、全局频率与 user.aiQuota 余额限制，任务下发失败或执行失败都会把余额退回去
     */
    @PostMapping("/create_task")
    public BaseResponse<AiImageEditTaskVO> createAiImageEditTask(@RequestBody AiImageEditCreateRequest aiImageEditCreateRequest,
                                                                 HttpServletRequest request) {
        ThrowUtils.throwIf(aiImageEditCreateRequest == null, ErrorCode.PARAMS_ERROR);
        User loginUser = userService.getLoginUser(request);
        AiImageEditTaskVO taskVO = aiImageEditService.createTask(aiImageEditCreateRequest, loginUser);
        return ResultUtils.success(taskVO);
    }

    /**
     * 查询 AI 图片编辑任务，仅任务提交人可查；返回的图片地址 24 小时后失效
     */
    @GetMapping("/get_task")
    public BaseResponse<AiImageEditTaskVO> getAiImageEditTask(String taskId, HttpServletRequest request) {
        ThrowUtils.throwIf(StrUtil.isBlank(taskId), ErrorCode.PARAMS_ERROR, "任务 id 不能为空");
        User loginUser = userService.getLoginUser(request);
        AiImageEditTaskVO taskVO = aiImageEditService.getTask(taskId, loginUser);
        return ResultUtils.success(taskVO);
    }

    /**
     * 保存 AI 图片编辑结果，replace 为 true 时覆盖原图（原图文件会被删除）
     */
    @PostMapping("/save")
    public BaseResponse<PictureVO> saveAiImageEditResult(@RequestBody AiImageEditSaveRequest aiImageEditSaveRequest,
                                                         HttpServletRequest request) {
        ThrowUtils.throwIf(aiImageEditSaveRequest == null, ErrorCode.PARAMS_ERROR);
        User loginUser = userService.getLoginUser(request);
        PictureVO pictureVO = aiImageEditService.saveTaskResult(aiImageEditSaveRequest, loginUser);
        // 管理员编辑公共图并直接过审入库时，不清缓存新图最多 10 分钟不出现在首页
        if (pictureVO.getSpaceId() == null && userService.isAdmin(loginUser)) {
            pictureCacheManager.clearPublicGalleryCache();
        }
        return ResultUtils.success(pictureVO);
    }

    /**
     * 查询当前用户的 AI 编辑额度余量（打开 AI 编辑弹窗时调用）
     */
    @GetMapping("/quota")
    public BaseResponse<AiImageEditQuotaVO> getAiImageEditQuota(HttpServletRequest request) {
        User loginUser = userService.getLoginUser(request);
        AiImageEditQuotaVO quotaVO = aiImageEditService.getQuota(loginUser);
        return ResultUtils.success(quotaVO);
    }

    }
