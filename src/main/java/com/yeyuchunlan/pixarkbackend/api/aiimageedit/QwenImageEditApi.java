package com.yeyuchunlan.pixarkbackend.api.aiimageedit;

import cn.hutool.core.util.StrUtil;
import cn.hutool.http.HttpRequest;
import cn.hutool.http.HttpResponse;
import cn.hutool.json.JSONArray;
import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import com.yeyuchunlan.pixarkbackend.api.aiimageedit.model.AiEditCreateTaskResult;
import com.yeyuchunlan.pixarkbackend.api.aiimageedit.model.AiEditQueryTaskResult;
import com.yeyuchunlan.pixarkbackend.api.aiimageedit.model.QwenImageEditRequest;
import com.yeyuchunlan.pixarkbackend.config.AiImageEditProperties;
import com.yeyuchunlan.pixarkbackend.exception.ErrorCode;
import com.yeyuchunlan.pixarkbackend.exception.ThrowUtils;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import javax.annotation.Resource;

/**
 * 阿里云百炼 千问图像编辑调用封装（异步 HTTP）。
 * 只负责发请求、解析 JSON、把错误码原样带回；额度与用户文案映射由 Service 承担。
 */
@Slf4j
@Component
public class QwenImageEditApi {

    private static final String SUBMIT_PATH = "/api/v1/services/aigc/image-generation/generation";
    private static final String QUERY_PATH = "/api/v1/tasks/";
    private static final int TIMEOUT_MILLIS = 15000;

    @Resource
    private AiImageEditProperties properties;

    /**
     * 提交异步编辑任务，立即返回 taskId
     */
    public AiEditCreateTaskResult createTask(QwenImageEditRequest request) {
        validateConfig();
        AiEditCreateTaskResult result = new AiEditCreateTaskResult();
        String url = buildBaseUrl() + SUBMIT_PATH;
        String body = buildSubmitBody(request).toString();
        try (HttpResponse response = HttpRequest.post(url)
                .header("Authorization", "Bearer " + properties.getApiKey())
                .header("X-DashScope-Async", "enable")
                .body(body, "application/json")
                .timeout(TIMEOUT_MILLIS)
                .execute()) {
            JSONObject json = JSONUtil.parseObj(response.body());
            if (response.getStatus() != 200) {
                result.setCode(StrUtil.blankToDefault(json.getStr("code"), "HTTP_" + response.getStatus()));
                result.setMessage(StrUtil.blankToDefault(json.getStr("message"), "AI 服务调用失败"));
                return result;
            }
            JSONObject output = json.getJSONObject("output");
            if (output != null) {
                result.setTaskId(output.getStr("task_id"));
                result.setTaskStatus(output.getStr("task_status"));
            }
            // 200 但没拿到 task_id，同样视为调用失败
            if (StrUtil.isBlank(result.getTaskId())) {
                result.setCode(StrUtil.blankToDefault(json.getStr("code"), "EmptyTaskId"));
                result.setMessage(StrUtil.blankToDefault(json.getStr("message"), "未返回任务 id"));
            }
        } catch (Exception e) {
            log.error("提交千问图像编辑任务失败, url = {}", url, e);
            result.setCode("HTTP_ERROR");
            result.setMessage("AI 服务连接失败，请稍后重试");
        }
        return result;
    }

    /**
     * 查询任务状态与结果图
     */
    public AiEditQueryTaskResult queryTask(String taskId) {
        validateConfig();
        AiEditQueryTaskResult result = new AiEditQueryTaskResult();
        String url = buildBaseUrl() + QUERY_PATH + taskId;
        try (HttpResponse response = HttpRequest.get(url)
                .header("Authorization", "Bearer " + properties.getApiKey())
                .timeout(TIMEOUT_MILLIS)
                .execute()) {
            JSONObject json = JSONUtil.parseObj(response.body());
            if (response.getStatus() != 200) {
                JSONObject output = json.getJSONObject("output");
                String code = output != null ? output.getStr("code") : json.getStr("code");
                String message = output != null ? output.getStr("message") : json.getStr("message");
                result.setCode(StrUtil.blankToDefault(code, "HTTP_" + response.getStatus()));
                result.setMessage(StrUtil.blankToDefault(message, "AI 服务调用失败"));
                return result;
            }
            JSONObject output = json.getJSONObject("output");
            if (output == null) {
                result.setCode("EmptyOutput");
                result.setMessage("未返回任务结果");
                return result;
            }
            result.setTaskStatus(output.getStr("task_status"));
            result.setCode(output.getStr("code"));
            result.setMessage(output.getStr("message"));
            result.setImageUrl(extractImageUrl(output));
            if (StrUtil.isBlank(result.getImageUrl()) && StrUtil.isNotBlank(output.getStr("message"))) {
                result.setFailReason(output.getStr("message"));
            }
        } catch (Exception e) {
            log.error("查询千问图像编辑任务失败, taskId = {}", taskId, e);
            result.setCode("HTTP_ERROR");
            result.setMessage("AI 服务连接失败，请稍后重试");
        }
        return result;
    }

    private JSONObject buildSubmitBody(QwenImageEditRequest request) {
        JSONArray content = new JSONArray();
        content.add(new JSONObject().set("image", request.getBaseImageUrl()));
        content.add(new JSONObject().set("text", request.getPrompt()));

        JSONObject message = new JSONObject();
        message.set("role", "user");
        message.set("content", content);

        JSONArray messages = new JSONArray();
        messages.add(message);

        JSONObject input = new JSONObject();
        input.set("messages", messages);

        JSONObject parameters = new JSONObject();
        parameters.set("n", 1);
        parameters.set("prompt_extend", request.isPromptExtend());
        // I2I 场景只能用 direct，传 agent 会返回 400
        parameters.set("prompt_extend_mode", "direct");
        parameters.set("enable_thinking", request.isEnableThinking());
        parameters.set("watermark", false);
        if (StrUtil.isNotBlank(request.getSize())) {
            parameters.set("size", request.getSize());
        }
        if (StrUtil.isNotBlank(request.getNegativePrompt())) {
            parameters.set("negative_prompt", request.getNegativePrompt());
        }

        JSONObject body = new JSONObject();
        body.set("model", properties.getModel());
        body.set("input", input);
        body.set("parameters", parameters);
        return body;
    }

    /**
     * 结果图在 output.choices[0].message.content[].image
     */
    private String extractImageUrl(JSONObject output) {
        JSONArray choices = output.getJSONArray("choices");
        if (choices == null || choices.isEmpty()) {
            return null;
        }
        JSONObject first = choices.getJSONObject(0);
        JSONObject msg = first == null ? null : first.getJSONObject("message");
        JSONArray content = msg == null ? null : msg.getJSONArray("content");
        if (content == null) {
            return null;
        }
        for (int i = 0; i < content.size(); i++) {
            JSONObject item = content.getJSONObject(i);
            if (item != null && StrUtil.isNotBlank(item.getStr("image"))) {
                return item.getStr("image");
            }
        }
        return null;
    }

    private String buildBaseUrl() {
        return StrUtil.removeSuffix(properties.getBaseUrl()
                .replace("{workspaceId}", StrUtil.nullToEmpty(properties.getWorkspaceId())), "/");
    }

    private void validateConfig() {
        ThrowUtils.throwIf(!StringUtils.hasText(properties.getApiKey()), ErrorCode.SYSTEM_ERROR, "AI 图片编辑未配置 api-key");
        ThrowUtils.throwIf(!StringUtils.hasText(properties.getWorkspaceId()), ErrorCode.SYSTEM_ERROR, "AI 图片编辑未配置 workspace-id");
    }
}