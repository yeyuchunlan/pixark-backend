package com.yeyuchunlan.pixarkbackend.api.aipictureinfo;

import cn.hutool.core.util.StrUtil;
import cn.hutool.http.HttpRequest;
import cn.hutool.http.HttpResponse;
import cn.hutool.json.JSONArray;
import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import com.yeyuchunlan.pixarkbackend.api.aipictureinfo.model.AiPictureInfoResult;
import com.yeyuchunlan.pixarkbackend.config.AiPictureInfoProperties;
import com.yeyuchunlan.pixarkbackend.exception.BusinessException;
import com.yeyuchunlan.pixarkbackend.exception.ErrorCode;
import com.yeyuchunlan.pixarkbackend.exception.ThrowUtils;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 阿里云百炼 通义千问 VL 调用封装（OpenAI 兼容接口）。
 * 只负责发请求、解析 JSON、把错误翻译成用户能看懂的文案；
 * 长度截断、分类合法性等业务规则由 Service 层处理。
 * 使用同步 HTTP 而不是 SDK：这里需要显式控制超时，避免百炼抖动时后台线程被长期占住。
 */
@Slf4j
@Component
public class AliyunPictureInfoApi {

    /**
     * 系统提示词：约束输出结构与内容风格
     */
    private static final String SYSTEM_PROMPT =
            "你是图库网站的图片信息助手，文风要贴合图片类型：该专业时专业，该好玩时好玩。\n"
                    + "观察图片，先判断它属于哪一类，再按对应语气生成名称、简介、分类和标签。\n"
                    + "语气分档：\n"
                    + "- 表情包 / 梗图 / 搞笑二创：名称带情绪或梗，直接点出笑点（如“大肥鱼震惊脸”“就这？嫌弃脸”）；简介用轻松口语点出表情、动作和它传达的情绪，像朋友吐槽一样自然。\n"
                    + "- 插画 / 二次元 / 设计作品：名称有画面感和风格感；简介描述主体、画风、氛围，可带一点审美评价。\n"
                    + "- 摄影 / 风景 / 商品 / 文档：保持客观专业，描述主体、场景、色调、用途。\n"
                    + "只输出一个 JSON 对象，不要输出任何解释、前后缀或 Markdown 代码块。\n"
                    + "JSON 结构：{\"name\":\"图片名称\",\"introduction\":\"图片简介\",\"category\":\"分类\",\"tags\":[\"标签1\",\"标签2\",\"标签3\"]}\n"
                    + "要求：\n"
                    + "1. name 不超过 20 个字，具体、有记忆点，不要用“一张图片”“美丽的风景”这类空话；趣味类允许用梗和情绪词。\n"
                    + "2. introduction 30 到 80 个字，基于画面本身；趣味类可点出笑点/情绪，专业类客观描述。一律不要编造出处、作者、拍摄地点或人物身份。\n"
                    + "3. category 必须从用户给出的分类列表中选一个，不能自创。\n"
                    + "4. tags 给 3 到 5 个，每个不超过 6 个字，优先使用用户给出的参考标签；趣味类可补情绪/梗词（如“震惊”“摆烂”“嫌弃”）。\n"
                    + "5. 全部使用中文。";

    private final AiPictureInfoProperties properties;

    public AliyunPictureInfoApi(AiPictureInfoProperties properties) {
        this.properties = properties;
    }

    /**
     * 调用视觉理解模型生成图片信息
     *
     * @param imageUrl     图片地址，必须是百炼能访问到的公网地址
     * @param categoryList 允许使用的分类，用于提示词约束
     * @param tagList      参考标签，用于提示词约束
     * @return 模型返回的原始字段，未做业务校验
     */
    public AiPictureInfoResult generate(String imageUrl, List<String> categoryList, List<String> tagList) {
        validateConfig();
        ThrowUtils.throwIf(StrUtil.isBlank(imageUrl), ErrorCode.PARAMS_ERROR, "图片地址为空");

        String chatUrl = buildChatUrl();
        String requestBody = buildRequestBody(imageUrl, categoryList, tagList).toString();
        int status;
        String responseBody;
        try (HttpResponse response = HttpRequest.post(chatUrl)
                .header("Authorization", "Bearer " + properties.getApiKey())
                .body(requestBody, "application/json")
                .timeout(properties.getTimeoutMillis())
                .execute()) {
            status = response.getStatus();
            responseBody = response.body();
        } catch (Exception e) {
            log.error("调用百炼生成图片信息失败, url = {}", chatUrl, e);
            throw new BusinessException(ErrorCode.OPERATION_ERROR, "AI 服务连接失败，请稍后重试");
        }

        if (status != 200) {
            throw new BusinessException(ErrorCode.OPERATION_ERROR, toUserMessage(status, responseBody));
        }
        return parseResult(responseBody);
    }

    /**
     * 拼 OpenAI 兼容接口地址；配置里若仍是 {workspaceId} 模板，用业务空间 id 替换
     */
    private String buildChatUrl() {
        String baseUrl = properties.getBaseUrl()
                .replace("{workspaceId}", StrUtil.nullToEmpty(properties.getWorkspaceId()));
        return StrUtil.removeSuffix(baseUrl, "/") + "/chat/completions";
    }

    private JSONObject buildRequestBody(String imageUrl, List<String> categoryList, List<String> tagList) {
        JSONObject body = new JSONObject();
        body.set("model", properties.getModel());
        body.set("max_tokens", properties.getMaxTokens());
        // 低温度让输出更稳定，减少每次生成差异过大的情况
        body.set("temperature", 0.3);
        // 元数据生成不需要推理链：显式关闭思考模式，避免思考内容吃掉 max_tokens 导致最终 JSON 为空
        body.set("enable_thinking", false);
        body.set("messages", buildMessages(imageUrl, categoryList, tagList));
        return body;
    }

    /**
     * 视觉模型的 user 消息是一个数组：先图片，再文字指令
     */
    private JSONArray buildMessages(String imageUrl, List<String> categoryList, List<String> tagList) {
        JSONArray messages = new JSONArray();

        JSONObject systemMessage = new JSONObject();
        systemMessage.set("role", "system");
        systemMessage.set("content", SYSTEM_PROMPT);
        messages.add(systemMessage);

        JSONObject imageUrlObject = new JSONObject();
        imageUrlObject.set("url", imageUrl);
        JSONObject imagePart = new JSONObject();
        imagePart.set("type", "image_url");
        imagePart.set("image_url", imageUrlObject);

        JSONObject textPart = new JSONObject();
        textPart.set("type", "text");
        textPart.set("text", buildUserPrompt(categoryList, tagList));

        JSONArray content = new JSONArray();
        content.add(imagePart);
        content.add(textPart);

        JSONObject userMessage = new JSONObject();
        userMessage.set("role", "user");
        userMessage.set("content", content);
        messages.add(userMessage);
        return messages;
    }

    private String buildUserPrompt(List<String> categoryList, List<String> tagList) {
        return "分类列表：" + String.join("、", categoryList) + "\n"
                + "参考标签：" + String.join("、", tagList) + "\n"
                + "请为这张图片生成信息。";
    }

    /**
     * 从响应里取 choices[0].message.content，再从中抠出 JSON 对象。
     * content 可能是字符串，也可能是分段数组，两种都兼容。
     */
    private AiPictureInfoResult parseResult(String responseBody) {
        try {
            JSONObject responseJson = JSONUtil.parseObj(responseBody);
            JSONArray choices = responseJson.getJSONArray("choices");
            ThrowUtils.throwIf(choices == null || choices.isEmpty(),
                    ErrorCode.OPERATION_ERROR, "AI 未返回生成结果");
            JSONObject message = choices.getJSONObject(0).getJSONObject("message");
            String content = extractText(message == null ? null : message.get("content"));
            JSONObject data = JSONUtil.parseObj(extractJsonObject(content));

            AiPictureInfoResult result = new AiPictureInfoResult();
            result.setName(data.getStr("name"));
            result.setIntroduction(data.getStr("introduction"));
            result.setCategory(data.getStr("category"));
            JSONArray tags = data.getJSONArray("tags");
            if (tags != null) {
                result.setTags(tags.toList(String.class));
            }
            return result;
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            log.error("解析百炼生成图片信息失败, response = {}", responseBody, e);
            throw new BusinessException(ErrorCode.OPERATION_ERROR, "AI 返回内容格式不正确，请重试");
        }
    }

    /**
     * content 兼容两种形态：纯字符串，或 [{type:"text", text:"..."}] 分段数组
     */
    private String extractText(Object content) {
        if (content == null) {
            return "";
        }
        if (content instanceof CharSequence) {
            return content.toString();
        }
        if (content instanceof JSONArray) {
            StringBuilder text = new StringBuilder();
            for (Object item : (JSONArray) content) {
                if (item instanceof JSONObject) {
                    String part = ((JSONObject) item).getStr("text");
                    if (StrUtil.isNotBlank(part)) {
                        text.append(part);
                    }
                }
            }
            return text.toString();
        }
        return content.toString();
    }

    /**
     * 取最外层的一对花括号，兼容模型偶尔包 Markdown 代码块或加前后缀的情况
     */
    private String extractJsonObject(String content) {
        String text = StrUtil.trim(content);
        int start = text == null ? -1 : text.indexOf('{');
        int end = text == null ? -1 : text.lastIndexOf('}');
        ThrowUtils.throwIf(start < 0 || end <= start,
                ErrorCode.OPERATION_ERROR, "AI 返回内容格式不正确，请重试");
        return text.substring(start, end + 1);
    }

    /**
     * 把百炼错误码翻译成用户文案；详细错误只进日志，不暴露给前端
     */
    private String toUserMessage(int status, String responseBody) {
        String code = null;
        String message = null;
        try {
            JSONObject error = JSONUtil.parseObj(responseBody).getJSONObject("error");
            if (error != null) {
                code = error.getStr("code");
                message = error.getStr("message");
            }
        } catch (Exception ignored) {
            // 非 JSON 错误响应，按状态码兜底
        }
        log.error("百炼生成图片信息接口返回错误, status = {}, code = {}, message = {}", status, code, message);

        String lowerCode = StrUtil.nullToEmpty(code).toLowerCase();
        if (status == 429 || lowerCode.startsWith("throttling") || lowerCode.contains("rate_limit")) {
            return "AI 服务繁忙，请稍后重试";
        }
        if (status == 401 || status == 403 || "invalid_api_key".equals(lowerCode)) {
            return "AI 服务暂不可用，请联系管理员";
        }
        if (lowerCode.contains("datainspectionfailed")) {
            return "图片内容可能包含敏感信息，无法生成";
        }
        if (lowerCode.contains("model_not_found")) {
            return "AI 模型暂不可用，请联系管理员";
        }
        return "AI 服务调用失败，请稍后重试";
    }

    private void validateConfig() {
        ThrowUtils.throwIf(StrUtil.isBlank(properties.getApiKey()),
                ErrorCode.SYSTEM_ERROR, "AI 生成图片信息未配置 api-key");
        // 只有用专属域名模板时才需要业务空间 id；换成通用域名后可以不配
        if (properties.getBaseUrl().contains("{workspaceId}")) {
            ThrowUtils.throwIf(StrUtil.isBlank(properties.getWorkspaceId()),
                    ErrorCode.SYSTEM_ERROR, "AI 生成图片信息未配置 workspace-id");
        }
    }
}
