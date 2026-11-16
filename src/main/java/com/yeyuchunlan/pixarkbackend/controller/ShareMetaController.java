package com.yeyuchunlan.pixarkbackend.controller;

import cn.hutool.core.date.DateUtil;
import cn.hutool.core.io.FileUtil;
import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import com.yeyuchunlan.pixarkbackend.model.entity.Picture;
import com.yeyuchunlan.pixarkbackend.model.enums.PictureReviewStatusEnum;
import com.yeyuchunlan.pixarkbackend.service.PictureService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.HtmlUtils;

import javax.annotation.Resource;
import javax.servlet.http.HttpServletRequest;
import java.io.File;
import java.util.regex.Matcher;

/**
 * 分享页 meta 注入：Nginx 把 /picture/{id} 的 HTML 请求转来这里，读前端入口并注入每图标题/OG/JSON-LD，
 * 爬虫与 IM 分享卡片不执行 JS，只能靠服务端注入拿到图片信息；非公共过审图原样返回入口，交给 SPA 自己处理。
 */
@RestController
@RequestMapping("/share")
public class ShareMetaController {

    @Resource
    private PictureService pictureService;

    @Value("${pixark.www-root:}")
    private String wwwRoot;

    @GetMapping(value = "/picture/{id}", produces = "text/html;charset=UTF-8")
    public String pictureSharePage(@PathVariable long id, HttpServletRequest request) {
        String html = readShell();
        Picture picture = pictureService.getById(id);
        if (picture == null || picture.getSpaceId() != null
                || !Integer.valueOf(PictureReviewStatusEnum.PASS.getValue()).equals(picture.getReviewStatus())) {
            return html;
        }
        String name = HtmlUtils.htmlEscape(picture.getName());
        String title = name + " · PixArk.cloud";
        String desc = HtmlUtils.htmlEscape(StrUtil.blankToDefault(picture.getIntroduction(),
                picture.getName() + " —— 在 PixArk.cloud 查看高清原图"));
        // og:image 用 jpg 缩略图：微信等 IM 对 webp 原图缩略支持不稳，jpg 出图率更高
        String image = HtmlUtils.htmlEscape(StrUtil.blankToDefault(picture.getThumbnailUrl(), picture.getUrl()));
        String proto = StrUtil.blankToDefault(request.getHeader("X-Forwarded-Proto"), "https");
        String shareUrl = HtmlUtils.htmlEscape(proto + "://" + request.getHeader("Host") + "/picture/" + id);
        html = html.replaceFirst("<title>[^<]*</title>", Matcher.quoteReplacement("<title>" + title + "</title>"));
        html = html.replaceFirst("<meta property=\"og:title\" content=\"[^\"]*\" */>",
                Matcher.quoteReplacement("<meta property=\"og:title\" content=\"" + title + "\" />"));
        html = html.replaceFirst("<meta property=\"og:description\" content=\"[^\"]*\" */>",
                Matcher.quoteReplacement("<meta property=\"og:description\" content=\"" + desc + "\" />"));
        html = html.replaceFirst("<meta property=\"og:image\" content=\"[^\"]*\" */>",
                Matcher.quoteReplacement("<meta property=\"og:image\" content=\"" + image + "\" />"));
        html = html.replaceFirst("<meta name=\"description\" content=\"[^\"]*\" */>",
                Matcher.quoteReplacement("<meta name=\"description\" content=\"" + desc + "\" />"));

        StringBuilder head = new StringBuilder();
        head.append("<meta property=\"og:url\" content=\"").append(shareUrl).append("\" />\n");
        head.append("<meta name=\"twitter:card\" content=\"summary_large_image\" />\n");
        head.append("<script type=\"application/ld+json\">").append(buildJsonLd(picture)).append("</script>\n");
        return html.replace("</head>", head + "</head>");
    }

    private String buildJsonLd(Picture picture) {
        JSONObject ld = JSONUtil.createObj()
                .set("@context", "https://schema.org")
                .set("@type", "ImageObject")
                .set("name", picture.getName())
                .set("description", StrUtil.blankToDefault(picture.getIntroduction(), picture.getName()))
                .set("contentUrl", picture.getUrl())
                .set("thumbnailUrl", StrUtil.blankToDefault(picture.getThumbnailUrl(), picture.getUrl()));
        if (picture.getPicFormat() != null) {
            ld.set("encodingFormat", picture.getPicFormat());
        }
        if (picture.getPicWidth() != null) {
            ld.set("width", picture.getPicWidth());
        }
        if (picture.getPicHeight() != null) {
            ld.set("height", picture.getPicHeight());
        }
        if (picture.getCreateTime() != null) {
            ld.set("uploadDate", DateUtil.formatDate(picture.getCreateTime()));
        }
        // 名称/简介是用户输入，防止 </script> 提前闭合标签
        return ld.toString().replace("</", "<\\/");
    }

    private String readShell() {
        if (StrUtil.isNotBlank(wwwRoot)) {
            File shell = new File(wwwRoot, "index.html");
            if (shell.isFile()) {
                return FileUtil.readUtf8String(shell);
            }
        }
        // 入口缺失（未部署前端）时给最小页，不能把请求弹回 /picture/{id}，否则 Nginx 与后端互相转圈
        return "<!DOCTYPE html><html lang=\"zh-CN\"><head><meta charset=\"UTF-8\" /><title>PixArk.cloud</title></head>"
                + "<body><p>前端资源未部署，请访问 <a href=\"/\">PixArk.cloud 首页</a></p></body></html>";
    }
}