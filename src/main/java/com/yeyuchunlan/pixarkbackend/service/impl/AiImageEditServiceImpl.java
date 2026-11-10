package com.yeyuchunlan.pixarkbackend.service.impl;

import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yeyuchunlan.pixarkbackend.api.aiimageedit.QwenImageEditApi;
import com.yeyuchunlan.pixarkbackend.api.aiimageedit.model.AiEditCreateTaskResult;
import com.yeyuchunlan.pixarkbackend.api.aiimageedit.model.AiEditQueryTaskResult;
import com.yeyuchunlan.pixarkbackend.api.aiimageedit.model.QwenImageEditRequest;
import com.yeyuchunlan.pixarkbackend.config.AiImageEditProperties;
import com.yeyuchunlan.pixarkbackend.exception.BusinessException;
import com.yeyuchunlan.pixarkbackend.exception.ErrorCode;
import com.yeyuchunlan.pixarkbackend.exception.ThrowUtils;
import com.yeyuchunlan.pixarkbackend.model.dto.aiimageedit.AiImageEditCreateRequest;
import com.yeyuchunlan.pixarkbackend.model.dto.aiimageedit.AiImageEditSaveRequest;
import com.yeyuchunlan.pixarkbackend.model.dto.picture.PictureUploadRequest;
import com.yeyuchunlan.pixarkbackend.model.entity.Picture;
import com.yeyuchunlan.pixarkbackend.model.entity.User;
import com.yeyuchunlan.pixarkbackend.model.enums.AiImageEditTaskStatusEnum;
import com.yeyuchunlan.pixarkbackend.model.vo.picture.AiImageEditQuotaVO;
import com.yeyuchunlan.pixarkbackend.model.vo.picture.AiImageEditTaskVO;
import com.yeyuchunlan.pixarkbackend.model.vo.picture.PictureVO;
import com.yeyuchunlan.pixarkbackend.service.AiImageEditService;
import com.yeyuchunlan.pixarkbackend.service.PictureService;
import com.yeyuchunlan.pixarkbackend.service.UserService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import javax.annotation.Resource;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * AI 图片编辑服务实现（千问单提示框）。
 * 链路：校验图片与权限 -> 频率与额度校验 -> 下发百炼异步任务 -> 记录任务归属 -> 前端轮询 -> 服务端取回结果并复用上传链路入库。
 * 额度是持久权益，存 user.aiQuota（管理员发放，用完找管理员加）；任务归属是 24 小时就作废的临时数据，存 Redis。
 */
@Slf4j
@Service
public class AiImageEditServiceImpl implements AiImageEditService {

    /**
     * 任务归属记录：{userId, pictureId, prompt, resultUrl}
     */
    private static final String TASK_KEY_PREFIX = "pixark:aiEdit:task:";

    /**
     * 单用户提交频率计数，按分钟分桶：{userId}:{分钟序号}
     */
    private static final String RATE_KEY_PREFIX = "pixark:aiEdit:rate:";

    /**
     * 全局提交频率计数，按分钟分桶。模型限的是 RPM 而非并发数，所以不再跟踪在途任务
     */
    private static final String GLOBAL_RATE_KEY_PREFIX = "pixark:aiEdit:globalRate:";

    /**
     * 任务失败已退还额度的标记位后缀，保证反复轮询同一个失败任务只退一次
     */
    private static final String REFUNDED_KEY_SUFFIX = ":refunded";

    /**
     * 百炼侧 task_id 与结果图片 URL 的最长保留时间
     */
    private static final int ALIYUN_RESULT_KEEP_HOURS = 24;

    private static final int MIN_SIDE_PIXEL = 512;

    private static final int MAX_SIDE_PIXEL = 4096;

    /**
     * 百炼模型单图输入硬限制，不随上传上限（15MB）放宽
     */
    private static final long MAX_PIC_SIZE = 10 * 1024 * 1024L;

    /**
     * 接口支持的输入图格式（gif 不在其中）
     */
    private static final List<String> ALLOWED_INPUT_FORMATS =
            Arrays.asList("jpg", "jpeg", "png", "bmp", "tiff", "webp");

    @Resource
    private AiImageEditProperties aiImageEditProperties;

    @Resource
    private QwenImageEditApi qwenImageEditApi;

    @Resource
    private PictureService pictureService;

    @Resource
    private UserService userService;

    @Resource
    private StringRedisTemplate stringRedisTemplate;

    @Override
    public AiImageEditTaskVO createTask(AiImageEditCreateRequest aiImageEditCreateRequest, User loginUser) {
        ThrowUtils.throwIf(!aiImageEditProperties.isEnabled(), ErrorCode.OPERATION_ERROR, "AI 图片编辑功能未开启");
        ThrowUtils.throwIf(aiImageEditCreateRequest == null, ErrorCode.PARAMS_ERROR);
        ThrowUtils.throwIf(loginUser == null, ErrorCode.NO_AUTH_ERROR);
        Long pictureId = aiImageEditCreateRequest.getPictureId();
        ThrowUtils.throwIf(pictureId == null || pictureId <= 0, ErrorCode.PARAMS_ERROR, "图片 id 不合法");

        // 1. 图片存在且有权限（公共图库仅本人或管理员，私有空间仅空间创建人）
        Picture picture = pictureService.getById(pictureId);
        ThrowUtils.throwIf(picture == null, ErrorCode.NOT_FOUND_ERROR, "图片不存在");
        pictureService.checkPictureAuth(loginUser, picture);

        // 2. 提示词必填：空字符串会让百炼服务端抛异常，绝不能发出去
        String prompt = StrUtil.trimToEmpty(aiImageEditCreateRequest.getPrompt());
        int promptMaxLength = aiImageEditProperties.getPromptMaxLength();
        ThrowUtils.throwIf(StrUtil.isBlank(prompt), ErrorCode.PARAMS_ERROR, "请先描述你想要的修改");
        ThrowUtils.throwIf(prompt.length() > promptMaxLength, ErrorCode.PARAMS_ERROR,
                "提示词不能超过 " + promptMaxLength + " 个字符");

        // 3. 排除内容：用户输入优先，默认词只补剩余空间
        String negativePrompt = buildNegativePrompt(aiImageEditCreateRequest.getNegativePrompt());

        // 4. 输入图体检：不合规的图在本地就拦下，不消耗额度也不产生费用
        validPictureForAi(picture);

        // 5. 增强关闭时思考模式不生效，强制关掉避免白花耗时
        boolean promptExtend = aiImageEditCreateRequest.getPromptExtend() == null
                || aiImageEditCreateRequest.getPromptExtend();
        boolean enableThinking = promptExtend
                && (aiImageEditCreateRequest.getEnableThinking() == null || aiImageEditCreateRequest.getEnableThinking());

        // 6. 先拦频率（不消耗额度），再原子扣减余额；下发失败退还
        Long userId = loginUser.getId();
        checkSubmitRate(userId);
        checkGlobalRate();
        deductQuota(userId);
        try {
            QwenImageEditRequest apiRequest = new QwenImageEditRequest();
            apiRequest.setPrompt(prompt);
            apiRequest.setNegativePrompt(negativePrompt);
            apiRequest.setPromptExtend(promptExtend);
            apiRequest.setEnableThinking(enableThinking);
            apiRequest.setBaseImageUrl(resolveBaseImage(picture));
            apiRequest.setSize(buildOutputSize(picture));
            AiEditCreateTaskResult createResult = qwenImageEditApi.createTask(apiRequest);
            if (StrUtil.isNotBlank(createResult.getCode())) {
                throw new BusinessException(ErrorCode.OPERATION_ERROR,
                        toUserMessage(createResult.getCode(), createResult.getMessage()));
            }
            // 7. 记录任务归属，后续轮询与保存都以它为准
            JSONObject record = new JSONObject();
            record.set("userId", userId);
            record.set("pictureId", picture.getId());
            record.set("prompt", prompt);
            stringRedisTemplate.opsForValue().set(TASK_KEY_PREFIX + createResult.getTaskId(), record.toString(),
                    Duration.ofHours(Math.min(aiImageEditProperties.getTaskTtlHours(), ALIYUN_RESULT_KEEP_HOURS)));
            return toTaskVO(createResult.getTaskId(), createResult.getTaskStatus(), null, null);
        } catch (RuntimeException e) {
            refundQuota(userId);
            throw e;
        }
    }

    @Override
    public AiImageEditTaskVO getTask(String taskId, User loginUser) {
        ThrowUtils.throwIf(StrUtil.isBlank(taskId), ErrorCode.PARAMS_ERROR, "任务 id 不能为空");
        ThrowUtils.throwIf(loginUser == null, ErrorCode.NO_AUTH_ERROR);
        JSONObject record = getTaskRecord(taskId, loginUser);

        AiEditQueryTaskResult queryResult = qwenImageEditApi.queryTask(taskId);
        AiImageEditTaskStatusEnum statusEnum = AiImageEditTaskStatusEnum.getEnumByValue(queryResult.getTaskStatus());
        // 任务本身失败/取消时，错误码属于任务结果而非接口调用失败，要作为失败原因返回给前端
        boolean taskLevelFailure = statusEnum == AiImageEditTaskStatusEnum.FAILED
                || statusEnum == AiImageEditTaskStatusEnum.CANCELED;
        if (StrUtil.isNotBlank(queryResult.getCode()) && !taskLevelFailure) {
            throw new BusinessException(ErrorCode.OPERATION_ERROR,
                    toUserMessage(queryResult.getCode(), queryResult.getMessage()));
        }

        String imageUrl = queryResult.getImageUrl();
        String failReason = null;
        if (statusEnum == AiImageEditTaskStatusEnum.SUCCEEDED && StrUtil.isNotBlank(imageUrl)) {
            // 回写结果地址：保存时由服务端自己取，不接受前端传入
            record.set("resultUrl", imageUrl);
            rewriteTaskRecord(taskId, record);
        } else if (taskLevelFailure) {
            failReason = toUserMessage(queryResult.getCode(), queryResult.getMessage());
            // 任务级失败不产生费用，把占用的额度退回去；标记位保证反复轮询同一个失败任务只退一次
            refundQuotaOnce(taskId, loginUser.getId());
        } else if (StrUtil.isNotBlank(queryResult.getFailReason())) {
            // 任务成功但个别图片失败
            failReason = queryResult.getFailReason();
        }
        return toTaskVO(taskId, statusEnum.getValue(), imageUrl, failReason);
    }

    @Override
    public PictureVO saveTaskResult(AiImageEditSaveRequest aiImageEditSaveRequest, User loginUser) {
        ThrowUtils.throwIf(aiImageEditSaveRequest == null, ErrorCode.PARAMS_ERROR);
        ThrowUtils.throwIf(loginUser == null, ErrorCode.NO_AUTH_ERROR);
        String taskId = aiImageEditSaveRequest.getTaskId();
        ThrowUtils.throwIf(StrUtil.isBlank(taskId), ErrorCode.PARAMS_ERROR, "任务 id 不能为空");
        JSONObject record = getTaskRecord(taskId, loginUser);

        String resultUrl = record.getStr("resultUrl");
        // 前端还没轮询到成功就点保存时，服务端再查一次，不依赖前端回传地址
        if (StrUtil.isBlank(resultUrl)) {
            AiEditQueryTaskResult queryResult = qwenImageEditApi.queryTask(taskId);
            AiImageEditTaskStatusEnum statusEnum = AiImageEditTaskStatusEnum.getEnumByValue(queryResult.getTaskStatus());
            boolean taskLevelFailure = statusEnum == AiImageEditTaskStatusEnum.FAILED
                    || statusEnum == AiImageEditTaskStatusEnum.CANCELED;
            if (taskLevelFailure) {
                // 用户不轮询直接点保存时，这是退还额度的唯一机会
                refundQuotaOnce(taskId, loginUser.getId());
            }
            if (taskLevelFailure || StrUtil.isNotBlank(queryResult.getCode())) {
                throw new BusinessException(ErrorCode.OPERATION_ERROR,
                        toUserMessage(queryResult.getCode(), queryResult.getMessage()));
            }
            resultUrl = queryResult.getImageUrl();
        }
        ThrowUtils.throwIf(StrUtil.isBlank(resultUrl), ErrorCode.OPERATION_ERROR, "任务尚未完成，请稍后再试");

        Picture oldPicture = pictureService.getById(record.getLong("pictureId"));
        ThrowUtils.throwIf(oldPicture == null, ErrorCode.NOT_FOUND_ERROR, "原图不存在");
        // 与 createTask 对称：结果要落回这张图所属的空间，入库前再核一次权限
        pictureService.checkPictureAuth(loginUser, oldPicture);

        boolean replace = Boolean.TRUE.equals(aiImageEditSaveRequest.getReplace());
        PictureUploadRequest uploadRequest = new PictureUploadRequest();
        // 沿用原图所属空间，保证结果落回同一个库/空间；替换模式下上传链路会校验空间一致性
        uploadRequest.setSpaceId(oldPicture.getSpaceId());
        uploadRequest.setPicName(buildSavePicName(aiImageEditSaveRequest.getPicName(), oldPicture.getName(), replace));
        if (replace) {
            // 走替换分支：数量不变、体积按差值原子调整，原图文件会被异步删除
            uploadRequest.setId(oldPicture.getId());
        }
        // 复用既有上传链路：空间额度校验与原子扣减、压缩/缩略图、审核参数、失败清理都在里面
        PictureVO pictureVO = pictureService.uploadPicture(resultUrl, uploadRequest, loginUser);
        // 结果已入库，百炼临时地址不再需要，删除记录防止重复保存重复扣额度
        stringRedisTemplate.delete(TASK_KEY_PREFIX + taskId);
        log.info("AI 图片编辑结果保存成功, taskId = {}, pictureId = {}, replace = {}, userId = {}",
                taskId, pictureVO.getId(), replace, loginUser.getId());
        return pictureVO;
    }

    @Override
    public AiImageEditQuotaVO getQuota(User loginUser) {
        ThrowUtils.throwIf(loginUser == null, ErrorCode.NO_AUTH_ERROR);
        // 必须回表查：登录态里的 User 是登录那一刻的快照，管理员刚发放的额度不会自动出现在里面
        User current = userService.getById(loginUser.getId());
        ThrowUtils.throwIf(current == null, ErrorCode.NOT_FOUND_ERROR, "用户不存在");
        AiImageEditQuotaVO vo = new AiImageEditQuotaVO();
        vo.setRemaining(current.getAiQuota() == null ? 0 : current.getAiQuota());
        return vo;
    }

    // region 校验与参数组装

    /**
     * 输入图体检，规则来自接口约束：格式白名单、宽高 [512,4096]、大小 <= 10MB
     */
    private void validPictureForAi(Picture picture) {
        ThrowUtils.throwIf(StrUtil.isBlank(picture.getUrl()), ErrorCode.PARAMS_ERROR, "图片地址为空，无法进行 AI 编辑");
        String picFormat = StrUtil.trim(picture.getPicFormat());
        ThrowUtils.throwIf(StrUtil.isBlank(picFormat) || !ALLOWED_INPUT_FORMATS.contains(picFormat.toLowerCase()),
                ErrorCode.PARAMS_ERROR, "图片格式不支持，仅支持 jpg / jpeg / png / bmp / tiff / webp");
        Long picSize = picture.getPicSize();
        ThrowUtils.throwIf(picSize != null && picSize > MAX_PIC_SIZE, ErrorCode.PARAMS_ERROR, "图片大小不能超过 10MB");
        Integer picWidth = picture.getPicWidth();
        Integer picHeight = picture.getPicHeight();
        // 宽高可能为 null 或 0（历史数据），这类图无法判断是否合规，直接拦下
        ThrowUtils.throwIf(!isValidSide(picWidth) || !isValidSide(picHeight), ErrorCode.PARAMS_ERROR,
                "图片宽高需在 " + MIN_SIDE_PIXEL + " 到 " + MAX_SIDE_PIXEL + " 像素之间");
    }

    private boolean isValidSide(Integer side) {
        return side != null && side >= MIN_SIDE_PIXEL && side <= MAX_SIDE_PIXEL;
    }

    /**
     * 排除内容：接口已校验用户输入 <= 上限；默认词整段补在剩余空间里，放不下就只保留用户输入
     */
    private String buildNegativePrompt(String userNegative) {
        int max = aiImageEditProperties.getNegativePromptMaxLength();
        String user = StrUtil.trimToEmpty(userNegative);
        ThrowUtils.throwIf(user.length() > max, ErrorCode.PARAMS_ERROR, "排除内容不能超过 " + max + " 个字符");
        String defaultNeg = StrUtil.trimToEmpty(aiImageEditProperties.getDefaultNegativePrompt());
        if (StrUtil.isBlank(user)) {
            return defaultNeg.length() > max ? defaultNeg.substring(0, max) : defaultNeg;
        }
        if (StrUtil.isBlank(defaultNeg)) {
            return user;
        }
        String combined = user + ", " + defaultNeg;
        return combined.length() <= max ? combined : user;
    }

    /**
     * 按输入图比例算输出尺寸，长边取配置上限；极端长图交给模型 auto。
     * qwen-image-3.0 的 1K/2K 同价，默认走 2K 对"让图更清晰"更有利
     */
    private String buildOutputSize(Picture picture) {
        Integer width = picture.getPicWidth();
        Integer height = picture.getPicHeight();
        if (width == null || height == null || width <= 0 || height <= 0) {
            return null;
        }
        int longSide = Math.max(width, height);
        int shortSide = Math.min(width, height);
        if (longSide / (double) shortSide > 8) {
            return null;
        }
        int targetLong = aiImageEditProperties.getOutputMaxSide();
        int targetShort = (int) Math.round(targetLong * (shortSide / (double) longSide));
        if (targetShort < MIN_SIDE_PIXEL) {
            return null;
        }
        return width >= height ? targetLong + "*" + targetShort : targetShort + "*" + targetLong;
    }

    /**
     * 取输入图地址，原样使用库里的 url（前端能正常显示，说明该地址本身就是可访问的对象地址，
     * 其中的重复斜杠可能属于 COS 对象键本身，规范化反而会 404，因此这里不做任何改写）。
     * 当前 COS 桶公开可读，直接传 URL；将来若启用 CDN 防盗链，只需在此改为「COS 私有读 + base64 data URI」，其余逻辑不用动。
     */
    private String resolveBaseImage(Picture picture) {
        return picture.getUrl();
    }

    private String buildSavePicName(String requestName, String oldName, boolean replace) {
        String customName = StrUtil.trim(requestName);
        if (StrUtil.isNotBlank(customName)) {
            return customName;
        }
        // 替换原图时保留原名，避免反复编辑把名字后缀越加越长
        if (replace) {
            return StrUtil.blankToDefault(oldName, "AI编辑图片");
        }
        return StrUtil.blankToDefault(oldName, "AI编辑图片") + "_AI编辑";
    }

    // endregion

    // region Redis 任务记录、提交限流与额度扣减

    /**
     * 读取任务记录并校验归属：任务 id 虽然是随机 uuid，但越权拿别人的生成结果仍然不该被允许
     */
    private JSONObject getTaskRecord(String taskId, User loginUser) {
        String json = stringRedisTemplate.opsForValue().get(TASK_KEY_PREFIX + taskId);
        ThrowUtils.throwIf(StrUtil.isBlank(json), ErrorCode.NOT_FOUND_ERROR, "任务不存在或已过期");
        JSONObject record = JSONUtil.parseObj(json);
        Long ownerId = record.getLong("userId");
        ThrowUtils.throwIf(ownerId == null || !ownerId.equals(loginUser.getId()), ErrorCode.NO_AUTH_ERROR, "无权操作该任务");
        return record;
    }

    /**
     * 回写记录时沿用原有剩余过期时间，避免每次轮询都把有效期续成 23 小时
     */
    private void rewriteTaskRecord(String taskId, JSONObject record) {
        String key = TASK_KEY_PREFIX + taskId;
        Long remainSeconds = stringRedisTemplate.getExpire(key, TimeUnit.SECONDS);
        Duration ttl = (remainSeconds != null && remainSeconds > 0)
                ? Duration.ofSeconds(remainSeconds)
                : Duration.ofHours(Math.min(aiImageEditProperties.getTaskTtlHours(), ALIYUN_RESULT_KEEP_HOURS));
        stringRedisTemplate.opsForValue().set(key, record.toString(), ttl);
    }

    /**
     * 单用户提交频率护栏：按分钟分桶计数。超限时不回滚计数——固定窗口本来就该只放 N 个进去
     */
    private void checkSubmitRate(Long userId) {
        int limit = aiImageEditProperties.getSubmitRatePerMinute();
        if (limit <= 0) {
            return;
        }
        String key = RATE_KEY_PREFIX + userId + ":" + (System.currentTimeMillis() / 60_000L);
        Long count = stringRedisTemplate.opsForValue().increment(key);
        stringRedisTemplate.expire(key, Duration.ofSeconds(120));
        ThrowUtils.throwIf(count != null && count > limit, ErrorCode.OPERATION_ERROR,
                "提交太频繁，每分钟最多 " + limit + " 次，请稍后再试");
    }

    /**
     * 全局提交频率护栏：模型 RPM 是整个 API Key 共用的，单用户限频挡不住多人同时刷。
     * 固定分钟桶只限总量、不防突发，极端集中提交仍可能被供应商按 RPS 拒绝，由错误码映射兜底
     */
    private void checkGlobalRate() {
        int limit = aiImageEditProperties.getGlobalRatePerMinute();
        if (limit <= 0) {
            return;
        }
        String key = GLOBAL_RATE_KEY_PREFIX + (System.currentTimeMillis() / 60_000L);
        Long count = stringRedisTemplate.opsForValue().increment(key);
        stringRedisTemplate.expire(key, Duration.ofSeconds(120));
        ThrowUtils.throwIf(count != null && count > limit, ErrorCode.OPERATION_ERROR,
                "当前 AI 改图请求较多，请稍后再试");
    }

    /**
     * 扣一次额度。余额条件写在 SQL 里而不是"先查再改"，否则并发下两个请求会同时通过校验、把余额扣成负数。
     * 影响行数为 0 就说明余额不足。
     */
    private void deductQuota(Long userId) {
        boolean deducted = userService.update(new UpdateWrapper<User>()
                .setSql("aiQuota = aiQuota - 1")
                .eq("id", userId)
                .ge("aiQuota", 1));
        ThrowUtils.throwIf(!deducted, ErrorCode.OPERATION_ERROR, "AI 编辑额度不足，请联系管理员发放");
    }

    /**
     * 退还一次额度。只在确实扣过之后调用，所以不需要上限保护。
     */
    private void refundQuota(Long userId) {
        try {
            userService.update(new UpdateWrapper<User>()
                    .setSql("aiQuota = aiQuota + 1")
                    .eq("id", userId));
        } catch (Exception e) {
            log.error("退还 AI 编辑额度失败, userId = {}", userId, e);
        }
    }

    /**
     * 任务级失败（FAILED / CANCELED）退还额度。前端每 2 秒轮询一次，失败状态会被反复读到，
     * 所以用 SETNX 标记位抢占：只有抢到的那个请求执行退还，多标签页并发也不会重复退。
     * 先占标记再退款是刻意的方向选择——退款自身失败只会让用户少一次额度（管理员可补），
     * 反过来则会白送额度。
     */
    private void refundQuotaOnce(String taskId, Long userId) {
        String markKey = TASK_KEY_PREFIX + taskId + REFUNDED_KEY_SUFFIX;
        Boolean first = stringRedisTemplate.opsForValue().setIfAbsent(markKey, "1",
                Duration.ofHours(Math.min(aiImageEditProperties.getTaskTtlHours(), ALIYUN_RESULT_KEEP_HOURS)));
        if (Boolean.TRUE.equals(first)) {
            refundQuota(userId);
            log.info("AI 编辑任务失败，已退还额度, taskId = {}, userId = {}", taskId, userId);
        }
    }

    // endregion

    /**
     * 把百炼错误码翻译成用户能看懂的文案；原始错误只记日志，不暴露给前端
     */
    private String toUserMessage(String code, String message) {
        if (StrUtil.isBlank(code)) {
            return "AI 服务调用失败，请稍后重试";
        }
        log.error("AI 图片编辑接口返回错误, code = {}, message = {}", code, message);
        switch (code) {
            case "InvalidParameter":
                return "请求参数不符合要求，请检查图片与提示词";
            case "DataInspectionFailed":
                return "图片或提示词可能包含敏感内容，请修改后重试";
            case "IPInfringementSuspect":
                return "输入内容涉嫌侵权，请更换图片";
            case "Arrearage":
                return "AI 服务余额不足，请联系管理员";
            case "InternalError":
                return "AI 服务异常，请稍后重试";
            case "InvalidApiKey":
            case "AccessDenied":
            case "Unauthorized":
                return "AI 服务暂不可用，请联系管理员";
            default:
                if (code.startsWith("Throttling")) {
                    return "AI 服务繁忙，请稍后重试";
                }
                if (code.startsWith("HTTP_") || "EmptyTaskId".equals(code) || "EmptyOutput".equals(code)) {
                    return "AI 服务暂时不可用，请稍后重试";
                }
                return "AI 服务调用失败，请稍后重试";
        }
    }

    private AiImageEditTaskVO toTaskVO(String taskId, String taskStatus, String imageUrl, String failReason) {
        AiImageEditTaskStatusEnum statusEnum = AiImageEditTaskStatusEnum.getEnumByValue(taskStatus);
        AiImageEditTaskVO vo = new AiImageEditTaskVO();
        vo.setTaskId(taskId);
        vo.setTaskStatus(statusEnum.getValue());
        vo.setStatusText(statusEnum.getText());
        vo.setImageUrl(imageUrl);
        vo.setFailReason(failReason);
        return vo;
    }
}
