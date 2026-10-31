package com.yeyuchunlan.pixarkbackend.service.impl;

import cn.hutool.core.util.IdUtil;
import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONArray;
import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import com.yeyuchunlan.pixarkbackend.api.aipictureinfo.AliyunPictureInfoApi;
import com.yeyuchunlan.pixarkbackend.api.aipictureinfo.model.AiPictureInfoResult;
import com.yeyuchunlan.pixarkbackend.config.AiPictureInfoProperties;
import com.yeyuchunlan.pixarkbackend.constant.PictureCategoryConstant;
import com.yeyuchunlan.pixarkbackend.exception.BusinessException;
import com.yeyuchunlan.pixarkbackend.exception.ErrorCode;
import com.yeyuchunlan.pixarkbackend.exception.ThrowUtils;
import com.yeyuchunlan.pixarkbackend.model.dto.picture.PictureAiInfoRequest;
import com.yeyuchunlan.pixarkbackend.model.entity.Picture;
import com.yeyuchunlan.pixarkbackend.model.entity.User;
import com.yeyuchunlan.pixarkbackend.model.vo.picture.AiPictureInfoTaskVO;
import com.yeyuchunlan.pixarkbackend.service.AiPictureInfoService;
import com.yeyuchunlan.pixarkbackend.service.PictureService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Service;

import javax.annotation.Resource;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * AI 生成图片信息服务实现。
 * 链路：校验图片与权限 -> 命中缓存直接复用 -> 频率/每日上限 -> 占去重位 -> 丢进线程池 -> 前端轮询。
 * 任务结果只放 Redis 不落库：它只是给表单填值的建议，用户不点创建就什么都不会发生。
 */
@Slf4j
@Service
public class AiPictureInfoServiceImpl implements AiPictureInfoService {

    /**
     * 任务记录：{userId, pictureId, status, name, introduction, category, tags, failReason}
     */
    private static final String TASK_KEY_PREFIX = "pixark:aiInfo:task:";

    /**
     * 去重索引：同一用户同一张图，在 TTL 内只生成一次
     */
    private static final String PICTURE_KEY_PREFIX = "pixark:aiInfo:picture:";

    /**
     * 提交频率计数，按分钟分桶
     */
    private static final String RATE_KEY_PREFIX = "pixark:aiInfo:rate:";

    /**
     * 每日提交计数，按用户和日期分桶
     */
    private static final String DAILY_KEY_PREFIX = "pixark:aiInfo:daily:";

    private static final String STATUS_PENDING = "PENDING";

    private static final String STATUS_SUCCEEDED = "SUCCEEDED";

    private static final String STATUS_FAILED = "FAILED";

    /**
     * 名称与简介的长度上限，防止模型输出超长内容撑爆表单
     */
    private static final int MAX_NAME_LENGTH = 40;

    private static final int MAX_INTRODUCTION_LENGTH = 200;

    /**
     * 标签数量与单个标签长度上限
     */
    private static final int MAX_TAG_COUNT = 5;

    private static final int MAX_TAG_LENGTH = 20;

    /**
     * PENDING 期间去重索引的存活秒数，略大于前端 60 秒的轮询窗口。
     * 任务成功后会把索引续到完整 TTL，供重复点击复用；任务丢失（如后端重启）时索引自然过期，用户可以重新生成
     */
    private static final long PICTURE_PENDING_TTL_SECONDS = 90;

    @Resource
    private AiPictureInfoProperties aiPictureInfoProperties;

    @Resource
    private AliyunPictureInfoApi aliyunPictureInfoApi;

    @Resource
    private PictureService pictureService;

    @Resource
    private StringRedisTemplate stringRedisTemplate;

    @Resource(name = "aiPictureInfoExecutor")
    private ThreadPoolTaskExecutor aiPictureInfoExecutor;

    @Override
    public AiPictureInfoTaskVO createTask(PictureAiInfoRequest pictureAiInfoRequest, User loginUser) {
        ThrowUtils.throwIf(!aiPictureInfoProperties.isEnabled(), ErrorCode.OPERATION_ERROR,
                "AI 生成图片信息功能未开启");
        ThrowUtils.throwIf(pictureAiInfoRequest == null || pictureAiInfoRequest.getPictureId() == null
                        || pictureAiInfoRequest.getPictureId() <= 0,
                ErrorCode.PARAMS_ERROR, "图片 id 不合法");
        ThrowUtils.throwIf(loginUser == null, ErrorCode.NO_AUTH_ERROR);

        // 1. 图片存在且有权限：公共图库仅本人或管理员，私有空间仅空间创建人
        Picture picture = pictureService.getById(pictureAiInfoRequest.getPictureId());
        ThrowUtils.throwIf(picture == null, ErrorCode.NOT_FOUND_ERROR, "图片不存在");
        pictureService.checkPictureAuth(loginUser, picture);
        ThrowUtils.throwIf(StrUtil.isBlank(picture.getUrl()), ErrorCode.PARAMS_ERROR, "图片地址为空，无法生成");

        Long userId = loginUser.getId();
        String pictureKey = PICTURE_KEY_PREFIX + userId + ":" + picture.getId();

        // 2. 命中缓存直接返回：同一张图重复点击、多标签页都不会重复花钱
        String cachedTaskId = stringRedisTemplate.opsForValue().get(pictureKey);
        if (StrUtil.isNotBlank(cachedTaskId)) {
            JSONObject cachedRecord = readRecord(cachedTaskId);
            if (cachedRecord != null) {
                return toVO(cachedTaskId, cachedRecord);
            }
            // 任务记录已过期但索引还在，删掉脏索引后重新生成
            stringRedisTemplate.delete(pictureKey);
        }

        // 3. 限频与每日上限
        checkSubmitRate(userId);

        String taskId = IdUtil.fastSimpleUUID();
        // 4. 先抢去重位：并发双击时只有一个请求能创建任务，另一个复用同一个 taskId。
        // PENDING 期间索引只活 90 秒，任务丢了（重启）也不会把这张图锁住一小时
        Boolean created = stringRedisTemplate.opsForValue().setIfAbsent(pictureKey, taskId,
                Duration.ofSeconds(PICTURE_PENDING_TTL_SECONDS));
        if (!Boolean.TRUE.equals(created)) {
            String winnerTaskId = stringRedisTemplate.opsForValue().get(pictureKey);
            if (StrUtil.isBlank(winnerTaskId)) {
                throw new BusinessException(ErrorCode.OPERATION_ERROR, "任务创建中，请稍后重试");
            }
            JSONObject winnerRecord = readRecord(winnerTaskId);
            if (winnerRecord != null) {
                return toVO(winnerTaskId, winnerRecord);
            }
            AiPictureInfoTaskVO pending = new AiPictureInfoTaskVO();
            pending.setTaskId(winnerTaskId);
            pending.setStatus(STATUS_PENDING);
            return pending;
        }

        // 5. 写任务记录后丢进线程池，接口立刻返回
        JSONObject record = new JSONObject();
        record.set("userId", userId);
        record.set("pictureId", picture.getId());
        record.set("status", STATUS_PENDING);
        writeRecord(taskId, record);

        try {
            String imageUrl = picture.getUrl();
            aiPictureInfoExecutor.execute(() -> executeTask(taskId, imageUrl));
        } catch (TaskRejectedException e) {
            // 队列满：撤销占位，让用户稍后可以重试
            stringRedisTemplate.delete(TASK_KEY_PREFIX + taskId);
            stringRedisTemplate.delete(pictureKey);
            log.warn("AI 生成图片信息队列已满, userId = {}, pictureId = {}", userId, picture.getId());
            throw new BusinessException(ErrorCode.OPERATION_ERROR, "当前使用人数较多，请稍后重试");
        }
        return toVO(taskId, record);
    }

    @Override
    public AiPictureInfoTaskVO getTask(String taskId, User loginUser) {
        ThrowUtils.throwIf(StrUtil.isBlank(taskId), ErrorCode.PARAMS_ERROR, "任务 id 不能为空");
        ThrowUtils.throwIf(loginUser == null, ErrorCode.NO_AUTH_ERROR);
        JSONObject record = readRecord(taskId);
        ThrowUtils.throwIf(record == null, ErrorCode.NOT_FOUND_ERROR, "任务不存在或已过期");
        Long ownerId = record.getLong("userId");
        ThrowUtils.throwIf(ownerId == null || !ownerId.equals(loginUser.getId()),
                ErrorCode.NO_AUTH_ERROR, "无权查看该任务");
        return toVO(taskId, record);
    }

    /**
     * 后台任务体：调用百炼、校验结果、写回 Redis。
     * 任何异常都必须被吃掉并写成 FAILED，否则线程池线程会被中断，任务永远停在 PENDING。
     */
    private void executeTask(String taskId, String imageUrl) {
        JSONObject record = readRecord(taskId);
        if (record == null) {
            // 任务记录已过期或被删，直接放弃
            return;
        }
        try {
            AiPictureInfoResult result = aliyunPictureInfoApi.generate(imageUrl,
                    PictureCategoryConstant.CATEGORY_LIST, PictureCategoryConstant.TAG_LIST);
            normalizeResult(result);
            record.set("status", STATUS_SUCCEEDED);
            record.set("name", result.getName());
            record.set("introduction", result.getIntroduction());
            record.set("category", result.getCategory());
            record.set("tags", result.getTags() == null ? new JSONArray() : JSONUtil.parseArray(result.getTags()));
            writeRecord(taskId, record);
            // 成功后把去重索引续到完整 TTL，重复点击直接复用这次结果
            stringRedisTemplate.expire(PICTURE_KEY_PREFIX + record.getLong("userId") + ":" + record.getLong("pictureId"),
                    Duration.ofMinutes(aiPictureInfoProperties.getTaskTtlMinutes()));
        } catch (BusinessException e) {
            log.warn("AI 生成图片信息失败, taskId = {}, pictureId = {}, reason = {}",
                    taskId, record.getLong("pictureId"), e.getMessage());
            markFailed(taskId, record, e.getMessage());
        } catch (Exception e) {
            log.error("AI 生成图片信息异常, taskId = {}, pictureId = {}", taskId, record.getLong("pictureId"), e);
            markFailed(taskId, record, "AI 生成失败，请稍后重试");
        }
    }

    /**
     * 失败写终态，同时删掉去重索引：失败不占位，用户可以立刻再点一次
     */
    private void markFailed(String taskId, JSONObject record, String reason) {
        record.set("status", STATUS_FAILED);
        record.set("failReason", StrUtil.blankToDefault(reason, "AI 生成失败，请稍后重试"));
        writeRecord(taskId, record);

        Long userId = record.getLong("userId");
        Long pictureId = record.getLong("pictureId");
        if (userId != null && pictureId != null) {
            stringRedisTemplate.delete(PICTURE_KEY_PREFIX + userId + ":" + pictureId);
        }
    }

    // region 结果校验与限流

    /**
     * 对模型输出做业务校验：名称必须有，长度截断，分类必须是字典内的值，标签去重限量
     */
    private void normalizeResult(AiPictureInfoResult result) {
        ThrowUtils.throwIf(result == null || StrUtil.isBlank(result.getName()),
                ErrorCode.OPERATION_ERROR, "AI 未返回有效的图片名称");

        result.setName(truncate(result.getName(), MAX_NAME_LENGTH));
        result.setIntroduction(truncate(result.getIntroduction(), MAX_INTRODUCTION_LENGTH));

        String category = StrUtil.trim(result.getCategory());
        result.setCategory(category != null && PictureCategoryConstant.CATEGORY_LIST.contains(category)
                ? category : null);

        List<String> tags = new ArrayList<>();
        if (result.getTags() != null) {
            for (String tag : result.getTags()) {
                String value = truncate(tag, MAX_TAG_LENGTH);
                if (StrUtil.isNotBlank(value) && !tags.contains(value)) {
                    tags.add(value);
                }
                if (tags.size() >= MAX_TAG_COUNT) {
                    break;
                }
            }
        }
        result.setTags(tags.isEmpty() ? null : tags);
    }

    /**
     * 截断超长文本，空白返回 null
     */
    private String truncate(String value, int maxLength) {
        String trimmed = StrUtil.trim(value);
        if (StrUtil.isBlank(trimmed)) {
            return null;
        }
        return trimmed.length() <= maxLength ? trimmed : trimmed.substring(0, maxLength);
    }

    /**
     * 提交频率与每日上限。按分钟/按天分桶计数，桶号写在 key 里，漏设过期也会随桶号自然作废
     */
    private void checkSubmitRate(Long userId) {
        int perMinute = aiPictureInfoProperties.getSubmitRatePerMinute();
        if (perMinute > 0) {
            String key = RATE_KEY_PREFIX + userId + ":" + (System.currentTimeMillis() / 60_000L);
            Long count = stringRedisTemplate.opsForValue().increment(key);
            stringRedisTemplate.expire(key, Duration.ofSeconds(120));
            ThrowUtils.throwIf(count != null && count > perMinute, ErrorCode.OPERATION_ERROR,
                    "生成太频繁，每分钟最多 " + perMinute + " 次，请稍后再试");
        }

        int dailyLimit = aiPictureInfoProperties.getDailyLimit();
        if (dailyLimit > 0) {
            String key = DAILY_KEY_PREFIX + userId + ":" + LocalDate.now();
            Long count = stringRedisTemplate.opsForValue().increment(key);
            stringRedisTemplate.expire(key, Duration.ofHours(26));
            ThrowUtils.throwIf(count != null && count > dailyLimit, ErrorCode.OPERATION_ERROR,
                    "今日 AI 生成次数已用完，请明天再试");
        }
    }

    // endregion

    // region Redis 任务记录

    private JSONObject readRecord(String taskId) {
        String json = stringRedisTemplate.opsForValue().get(TASK_KEY_PREFIX + taskId);
        if (StrUtil.isBlank(json)) {
            return null;
        }
        try {
            return JSONUtil.parseObj(json);
        } catch (Exception e) {
            log.warn("AI 生成图片信息任务记录解析失败, taskId = {}", taskId);
            return null;
        }
    }

    private void writeRecord(String taskId, JSONObject record) {
        stringRedisTemplate.opsForValue().set(TASK_KEY_PREFIX + taskId, record.toString(),
                Duration.ofMinutes(aiPictureInfoProperties.getTaskTtlMinutes()));
    }

    private AiPictureInfoTaskVO toVO(String taskId, JSONObject record) {
        AiPictureInfoTaskVO vo = new AiPictureInfoTaskVO();
        vo.setTaskId(taskId);
        vo.setStatus(StrUtil.blankToDefault(record.getStr("status"), STATUS_PENDING));
        vo.setName(record.getStr("name"));
        vo.setIntroduction(record.getStr("introduction"));
        vo.setCategory(record.getStr("category"));
        JSONArray tags = record.getJSONArray("tags");
        if (tags != null) {
            vo.setTags(tags.toList(String.class));
        }
        vo.setFailReason(record.getStr("failReason"));
        return vo;
    }

    // endregion
}
