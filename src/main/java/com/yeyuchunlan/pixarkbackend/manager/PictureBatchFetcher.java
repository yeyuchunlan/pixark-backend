package com.yeyuchunlan.pixarkbackend.manager;

import cn.hutool.core.util.StrUtil;
import cn.hutool.core.util.URLUtil;
import cn.hutool.http.HttpRequest;
import cn.hutool.http.HttpResponse;
import cn.hutool.json.JSONArray;
import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import com.yeyuchunlan.pixarkbackend.config.PictureBatchSourceProperties;
import com.yeyuchunlan.pixarkbackend.exception.BusinessException;
import com.yeyuchunlan.pixarkbackend.exception.ErrorCode;
import com.yeyuchunlan.pixarkbackend.exception.ThrowUtils;
import com.yeyuchunlan.pixarkbackend.model.enums.PictureBatchSourceEnum;
import lombok.extern.slf4j.Slf4j;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 批量创建图片的图源抓取器。
 * Pixabay / Pexels 走官方免费 API，图片无水印；Bing 走网页抓取兜底，结果可能带水印。
 * 只负责拿到一批可下载的图片地址，下载、压缩、入库仍复用现有上传链路。
 */
@Slf4j
@Component
public class PictureBatchFetcher {

    /**
     * 随机取前几页的结果：热门图每次搜索顺序固定，固定第一页会让反复批量导入同一批图
     */
    private static final int RANDOM_PAGE_MAX = 3;

    /**
     * Pixabay 单页上限
     */
    private static final int PIXABAY_MAX_PER_PAGE = 200;

    /**
     * Pexels 单页上限
     */
    private static final int PEXELS_MAX_PER_PAGE = 80;

    private final PictureBatchSourceProperties properties;

    public PictureBatchFetcher(PictureBatchSourceProperties properties) {
        this.properties = properties;
    }

    /**
     * 按来源抓取一批图片地址。
     * 会多取一些候选（count 的两倍），由调用方按顺序上传，失败的自然跳过。
     *
     * @param source     图源
     * @param searchText 搜索词
     * @param count      目标数量
     * @return 打乱后的图片地址列表
     */
    public List<String> fetch(PictureBatchSourceEnum source, String searchText, int count) {
        ThrowUtils.throwIf(source == null, ErrorCode.PARAMS_ERROR, "不支持的图片来源");
        ThrowUtils.throwIf(StrUtil.isBlank(searchText), ErrorCode.PARAMS_ERROR, "搜索词不能为空");

        int perPage = Math.max(count * 2, 3);
        List<String> urls;
        switch (source) {
            case PIXABAY:
                urls = fetchPixabay(searchText, perPage);
                break;
            case PEXELS:
                urls = fetchPexels(searchText, perPage);
                break;
            case BING:
                urls = fetchBing(searchText);
                break;
            default:
                throw new BusinessException(ErrorCode.PARAMS_ERROR, "不支持的图片来源");
        }
        ThrowUtils.throwIf(urls.isEmpty(), ErrorCode.OPERATION_ERROR, "没有找到符合条件的图片，请换个关键词");
        // 同一页的结果顺序固定，打乱后每次导入的子集不同
        Collections.shuffle(urls);
        return urls;
    }

    /**
     * Pixabay：取 fullHDURL（1920px），没有就退回 largeImageURL（1280px）、webformatURL
     */
    private List<String> fetchPixabay(String searchText, int perPage) {
        String apiKey = properties.getPixabayApiKey();
        ThrowUtils.throwIf(StrUtil.isBlank(apiKey), ErrorCode.OPERATION_ERROR, "未配置 Pixabay API Key");

        int page = ThreadLocalRandom.current().nextInt(1, RANDOM_PAGE_MAX + 1);
        String url = "https://pixabay.com/api/?key=" + URLUtil.encode(apiKey)
                + "&q=" + URLUtil.encode(searchText)
                + "&image_type=photo&safesearch=true&order=popular"
                + "&per_page=" + Math.min(perPage, PIXABAY_MAX_PER_PAGE)
                + "&page=" + page;

        JSONObject response = JSONUtil.parseObj(get(url, null, "Pixabay"));
        JSONArray hits = response.getJSONArray("hits");
        Set<String> urls = new LinkedHashSet<>();
        if (hits != null) {
            for (int i = 0; i < hits.size(); i++) {
                JSONObject hit = hits.getJSONObject(i);
                // imageSize 是原图大小，不代表下面这些缩放后的地址，所以这里不做 5MB 预筛
                String imageUrl = StrUtil.blankToDefault(hit.getStr("fullHDURL"),
                        StrUtil.blankToDefault(hit.getStr("largeImageURL"), hit.getStr("webformatURL")));
                if (StrUtil.isNotBlank(imageUrl)) {
                    urls.add(imageUrl);
                }
            }
        }
        return new ArrayList<>(urls);
    }

    /**
     * Pexels：取 large2x（约 1880px），没有就退回 large
     */
    private List<String> fetchPexels(String searchText, int perPage) {
        String apiKey = properties.getPexelsApiKey();
        ThrowUtils.throwIf(StrUtil.isBlank(apiKey), ErrorCode.OPERATION_ERROR, "未配置 Pexels API Key");

        int page = ThreadLocalRandom.current().nextInt(1, RANDOM_PAGE_MAX + 1);
        String url = "https://api.pexels.com/v1/search?query=" + URLUtil.encode(searchText)
                + "&per_page=" + Math.min(perPage, PEXELS_MAX_PER_PAGE)
                + "&page=" + page
                + "&size=large";

        JSONObject response = JSONUtil.parseObj(get(url, apiKey, "Pexels"));
        JSONArray photos = response.getJSONArray("photos");
        Set<String> urls = new LinkedHashSet<>();
        if (photos != null) {
            for (int i = 0; i < photos.size(); i++) {
                JSONObject src = photos.getJSONObject(i).getJSONObject("src");
                if (src == null) {
                    continue;
                }
                String imageUrl = StrUtil.blankToDefault(src.getStr("large2x"), src.getStr("large"));
                if (StrUtil.isNotBlank(imageUrl)) {
                    urls.add(imageUrl);
                }
            }
        }
        return new ArrayList<>(urls);
    }

    /**
     * Bing 网页抓取兜底：解析异步搜索页里的 murl，保留原有逻辑。
     * 结果来自各站长页面，可能带水印，只作为 Pixabay/Pexels 不可用时的退路
     */
    private List<String> fetchBing(String searchText) {
        String fetchUrl = "https://cn.bing.com/images/async?q=" + URLUtil.encode(searchText) + "&mmasync=1";
        Document document;
        try {
            document = Jsoup.connect(fetchUrl).get();
        } catch (IOException e) {
            log.error("获取 Bing 图片页失败", e);
            throw new BusinessException(ErrorCode.OPERATION_ERROR, "获取页面失败");
        }
        Element div = document.getElementsByClass("dgControl").first();
        ThrowUtils.throwIf(div == null, ErrorCode.OPERATION_ERROR, "获取元素失败");

        Elements imgElementList = div.select(".iusc");
        Set<String> urls = new LinkedHashSet<>();
        for (Element imgElement : imgElementList) {
            String fileUrl;
            try {
                fileUrl = JSONUtil.parseObj(imgElement.attr("m")).getStr("murl");
            } catch (Exception e) {
                log.error("解析 Bing 图片数据失败", e);
                continue;
            }
            if (StrUtil.isBlank(fileUrl)) {
                continue;
            }
            // 原始地址可能带转义查询串，Bing 来源保持原有的截断处理
            int questionMarkIndex = fileUrl.indexOf("?");
            if (questionMarkIndex > -1) {
                fileUrl = fileUrl.substring(0, questionMarkIndex);
            }
            urls.add(fileUrl);
        }
        return new ArrayList<>(urls);
    }

    /**
     * 发起 GET 请求并按状态码翻译成用户能看懂的错误。
     * Pixabay 的 Key 在 URL 里，异常日志不打印 URL，避免密钥进日志
     */
    private String get(String url, String authorization, String sourceName) {
        HttpRequest request = HttpRequest.get(url).timeout(properties.getTimeoutMillis());
        if (StrUtil.isNotBlank(authorization)) {
            request.header("Authorization", authorization);
        }

        int status;
        String body;
        try (HttpResponse response = request.execute()) {
            status = response.getStatus();
            body = response.body();
        } catch (Exception e) {
            log.error("{} 图库接口连接失败, error = {}", sourceName, e.getClass().getSimpleName());
            throw new BusinessException(ErrorCode.OPERATION_ERROR, "图库接口调用失败，请稍后重试");
        }

        if (status == 200) {
            return body;
        }
        if (status == 429) {
            throw new BusinessException(ErrorCode.OPERATION_ERROR, "图库接口调用过于频繁，请稍后再试");
        }
        if (status == 400 || status == 401 || status == 403) {
            log.error("{} 图库接口鉴权或参数错误, status = {}", sourceName, status);
            throw new BusinessException(ErrorCode.OPERATION_ERROR, sourceName + " API Key 无效或未配置");
        }
        log.error("{} 图库接口返回异常, status = {}", sourceName, status);
        throw new BusinessException(ErrorCode.OPERATION_ERROR, "图库接口调用失败，请稍后重试");
    }
}
