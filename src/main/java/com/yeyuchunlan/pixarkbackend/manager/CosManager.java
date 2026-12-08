package com.yeyuchunlan.pixarkbackend.manager;

import cn.hutool.core.io.FileUtil;
import cn.hutool.core.util.StrUtil;
import com.qcloud.cos.COSClient;
import com.qcloud.cos.model.COSObject;
import com.qcloud.cos.model.COSObjectSummary;
import com.qcloud.cos.model.DeleteObjectsRequest;
import com.qcloud.cos.model.DeleteObjectsRequest.KeyVersion;
import com.qcloud.cos.model.GetObjectRequest;
import com.qcloud.cos.model.ListObjectsRequest;
import com.qcloud.cos.model.ObjectListing;
import com.qcloud.cos.model.PutObjectRequest;
import com.qcloud.cos.model.PutObjectResult;
import com.qcloud.cos.model.ciModel.persistence.PicOperations;
import com.yeyuchunlan.pixarkbackend.config.CosClientConfig;
import org.springframework.stereotype.Component;

import javax.annotation.Resource;
import java.io.File;
import java.util.ArrayList;
import java.util.List;

@Component
public class CosManager {

    @Resource
    private CosClientConfig cosClientConfig;

    @Resource
    private COSClient cosClient;

    // ... 一些操作 COS 的方法
    /**
     * 上传对象
     *
     * @param key  唯一键
     * @param file 文件
     */
    public PutObjectResult putObject(String key, File file) {

        PutObjectRequest putObjectRequest = new PutObjectRequest(cosClientConfig.getBucket(), key, file);
        return cosClient.putObject(putObjectRequest);
    }

    /**
     * 下载对象
     *
     * @param key 唯一键
     */
    public COSObject getObject(String key) {
        GetObjectRequest getObjectRequest = new GetObjectRequest(cosClientConfig.getBucket(), key);
        return cosClient.getObject(getObjectRequest);
    }


    /**
     * 上传对象（附带图片信息）
     *
     * @param key  唯一键
     * @param file 文件
     */
    public PutObjectResult putPictureObject(String key, File file) {
        PutObjectRequest putObjectRequest = new PutObjectRequest(cosClientConfig.getBucket(), key,
                file);
        // 对图片进行处理（获取基本信息也被视作为一种处理）
        PicOperations picOperations = new PicOperations();
        // 1 表示返回原图信息
        picOperations.setIsPicInfo(1);
        List<PicOperations.Rule> rules = new ArrayList<>();
        // 原图如果已经是 webp，则跳过转码：
        // 1. 避免有损格式二次转码带来的画质损失；
        // 2. 避免压缩图 key 与原图 key 相同导致覆盖原图
        String suffix = FileUtil.getSuffix(key);
        if (!"webp".equalsIgnoreCase(suffix)) {
            // 图片压缩（转成 webp 格式）
            String webpKey = FileUtil.mainName(key) + ".webp";
            PicOperations.Rule compressRule = new PicOperations.Rule();
            // auto-orient：按原图 exif 信息摆正方向（转 webp 会丢失 exif，避免竖图变横）
            // quality/90：显式指定质量，兼顾清晰度与体积；如需强制使用该质量可写成 quality/90!
            compressRule.setRule("imageMogr2/auto-orient/format/webp/quality/90");
            compressRule.setBucket(cosClientConfig.getBucket());
            compressRule.setFileId(webpKey);
            rules.add(compressRule);
        }
        // 缩略图处理，仅对 > 20 KB 的图片生成缩略图
        if (file.length() > 20 * 1024) {
            PicOperations.Rule thumbnailRule = new PicOperations.Rule();
            thumbnailRule.setBucket(cosClientConfig.getBucket());
            String thumbnailKey = FileUtil.mainName(key) + "_thumbnail." + FileUtil.getSuffix(key);
            thumbnailRule.setFileId(thumbnailKey);
            // 缩放规则 /thumbnail/<Width>x<Height>>（如果大于原图宽高，则不处理）
            thumbnailRule.setRule(String.format("imageMogr2/thumbnail/%sx%s>", 256, 256));
            rules.add(thumbnailRule);
        }
        // 构造处理参数
        picOperations.setRules(rules);
        putObjectRequest.setPicOperations(picOperations);
        return cosClient.putObject(putObjectRequest);
    }
    /**
     * 删除对象
     *
     * @param key 唯一键
     */
    public void deleteObject(String key) {
        cosClient.deleteObject(cosClientConfig.getBucket(), key);
    }

    /**
     * 按完整访问 URL 删除对象，URL 不属于本存储桶时静默跳过
     *
     * @param url 完整访问 URL，如 https://host/avatar/1/abc.jpg
     */
    public void deleteObjectByUrl(String url) {
        String host = cosClientConfig.getHost();
        if (StrUtil.isBlank(url) || !url.startsWith(host + "/")) {
            return;
        }
        deleteObject(url.substring(host.length() + 1));
    }

    /**
     * 删除指定前缀下的所有对象
     *
     * @param prefix 对象键前缀，如 avatar/1/
     */
    public void deleteObjectsByPrefix(String prefix) {
        ListObjectsRequest listRequest = new ListObjectsRequest()
                .withBucketName(cosClientConfig.getBucket())
                .withPrefix(prefix);
        List<KeyVersion> keys = new ArrayList<>();
        ObjectListing listing;
        do {
            listing = cosClient.listObjects(listRequest);
            for (COSObjectSummary summary : listing.getObjectSummaries()) {
                keys.add(new KeyVersion(summary.getKey()));
            }
            listRequest.setMarker(listing.getNextMarker());
        } while (listing.isTruncated());
        if (keys.isEmpty()) {
            return;
        }
        cosClient.deleteObjects(new DeleteObjectsRequest(cosClientConfig.getBucket()).withKeys(keys));
    }

}

