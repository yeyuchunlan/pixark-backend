package com.yeyuchunlan.pixarkbackend.controller;

import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.yeyuchunlan.pixarkbackend.annotation.AuthCheck;
import com.yeyuchunlan.pixarkbackend.common.BaseResponse;
import com.yeyuchunlan.pixarkbackend.common.DeleteRequest;
import com.yeyuchunlan.pixarkbackend.common.ResultUtils;
import com.yeyuchunlan.pixarkbackend.config.GuestPictureProperties;
import com.yeyuchunlan.pixarkbackend.config.PictureUploadProperties;
import com.yeyuchunlan.pixarkbackend.constant.PictureCategoryConstant;
import com.yeyuchunlan.pixarkbackend.constant.UserConstant;
import com.yeyuchunlan.pixarkbackend.exception.BusinessException;
import com.yeyuchunlan.pixarkbackend.exception.ErrorCode;
import com.yeyuchunlan.pixarkbackend.exception.ThrowUtils;
import com.yeyuchunlan.pixarkbackend.manager.PictureCacheManager;
import com.yeyuchunlan.pixarkbackend.manager.PictureCursorCodec;
import com.yeyuchunlan.pixarkbackend.model.dto.picture.*;
import com.yeyuchunlan.pixarkbackend.model.entity.Picture;
import com.yeyuchunlan.pixarkbackend.model.entity.Space;
import com.yeyuchunlan.pixarkbackend.model.entity.User;
import com.yeyuchunlan.pixarkbackend.model.vo.picture.AiPictureInfoTaskVO;
import com.yeyuchunlan.pixarkbackend.model.vo.picture.ImageSearchTaskVO;
import com.yeyuchunlan.pixarkbackend.model.vo.picture.PictureCursorPageVO;
import com.yeyuchunlan.pixarkbackend.model.vo.picture.PictureTagCategory;
import com.yeyuchunlan.pixarkbackend.model.vo.picture.PictureUploadConfigVO;
import com.yeyuchunlan.pixarkbackend.model.vo.picture.PictureVO;
import com.yeyuchunlan.pixarkbackend.service.AiPictureInfoService;
import com.yeyuchunlan.pixarkbackend.service.ImageSearchTaskService;
import com.yeyuchunlan.pixarkbackend.service.PictureService;
import com.yeyuchunlan.pixarkbackend.service.SpaceService;
import com.yeyuchunlan.pixarkbackend.service.UserService;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.ArrayList;
import java.util.List;
import javax.annotation.Resource;
import javax.servlet.http.HttpServletRequest;

@RestController
@RequestMapping("/picture")
public class PictureController {

    @Resource
    private PictureService pictureService;
    @Resource
    private UserService userService;
    @Resource
    private SpaceService spaceService;
    @Resource
    private ImageSearchTaskService imageSearchTaskService;
    @Resource
    private PictureCacheManager pictureCacheManager;
    @Resource
    private PictureCursorCodec pictureCursorCodec;
    @Resource
    private GuestPictureProperties guestPictureProperties;
    @Resource
    private AiPictureInfoService aiPictureInfoService;
    @Resource
    private PictureUploadProperties pictureUploadProperties;





    /**
     * 上传图片（可重新上传）
     */
    @PostMapping("/upload")

    public BaseResponse<PictureVO> uploadPicture(
            @RequestPart("file") MultipartFile multipartFile,
            PictureUploadRequest pictureUploadRequest,
            HttpServletRequest request) {
        User loginUser = userService.getLoginUser(request);
        PictureVO pictureVO = pictureService.uploadPicture(multipartFile, pictureUploadRequest, loginUser);
        // 管理员上传公共图会直接过审（fillReviewParams），不清缓存的话新图最多 10 分钟不出现在首页
        if (pictureVO.getSpaceId() == null && userService.isAdmin(loginUser)) {
            pictureCacheManager.clearPublicGalleryCache();
        }
        return ResultUtils.success(pictureVO);
    }

    /**
     * 通过 URL 上传图片（可重新上传）
     */
    @PostMapping("/upload/url")
    public BaseResponse<PictureVO> uploadPictureByUrl(
            @RequestBody PictureUploadRequest pictureUploadRequest,
            HttpServletRequest request) {
        User loginUser = userService.getLoginUser(request);
        String fileUrl = pictureUploadRequest.getFileUrl();
        PictureVO pictureVO = pictureService.uploadPicture(fileUrl, pictureUploadRequest, loginUser);
        if (pictureVO.getSpaceId() == null && userService.isAdmin(loginUser)) {
            pictureCacheManager.clearPublicGalleryCache();
        }
        return ResultUtils.success(pictureVO);
    }

    /**
     * 获取图片上传限制，供前端上传前校验
     *
     * @return 单文件上传上限（字节）
     */
    @GetMapping("/upload/config")
    public BaseResponse<PictureUploadConfigVO> getUploadConfig() {
        PictureUploadConfigVO uploadConfig = new PictureUploadConfigVO();
        uploadConfig.setMaxFileSizeBytes(Math.toIntExact(pictureUploadProperties.getMaxFileSize().toBytes()));
        return ResultUtils.success(uploadConfig);
    }

    /**
     * 删除图片
     */
    @PostMapping("/delete")
    public BaseResponse<Boolean> deletePicture(
            @RequestBody DeleteRequest deleteRequest,
            HttpServletRequest request) {
        if (deleteRequest == null || deleteRequest.getId() == null || deleteRequest.getId() <= 0) {
            throw new BusinessException(ErrorCode.PARAMS_ERROR);
        }
        User loginUser = userService.getLoginUser(request);
        long id = deleteRequest.getId();
        // 调用服务层方法删除图片
        Picture deletedPicture = pictureService.deletePicture(id, loginUser);
        // 列表缓存只覆盖公共图库的图，删私有空间的图不该把它打回冷启动
        if (deletedPicture.getSpaceId() == null) {
            pictureCacheManager.clearPublicGalleryCache();
        }
        return ResultUtils.success(true);
    }

    /**
     * 根据 id 获取图片（仅管理员可用）
     */
    @GetMapping("/get")
    @AuthCheck(mustRole = UserConstant.ADMIN_ROLE)
    public BaseResponse<Picture> getPictureById(long id, HttpServletRequest request) {
        ThrowUtils.throwIf(id <= 0, ErrorCode.PARAMS_ERROR);
        // 查询数据库
        Picture picture = pictureService.getById(id);
        ThrowUtils.throwIf(picture == null, ErrorCode.NOT_FOUND_ERROR);
        // 获取封装类
        return ResultUtils.success(picture);
    }

    /**
     * 根据 id 获取图片（封装类）
     */
    @GetMapping("/get/vo")
    public BaseResponse<PictureVO> getPictureVOById(long id, HttpServletRequest request) {
        ThrowUtils.throwIf(id <= 0, ErrorCode.PARAMS_ERROR);
        // 查询数据库
        Picture picture = pictureService.getById(id);
        ThrowUtils.throwIf(picture == null, ErrorCode.NOT_FOUND_ERROR);
        // 空间权限校验
        Long spaceId = picture.getSpaceId();
        if (spaceId != null) {
            User loginUser = userService.getLoginUser(request);
            pictureService.checkPictureAuth(loginUser, picture);
        }
        // 获取封装类
        return ResultUtils.success(pictureService.getPictureVO(picture, request));
    }

    /**
     * 分页获取图片列表（仅管理员可用）
     */
    @PostMapping("/list/page")
    @AuthCheck(mustRole = UserConstant.ADMIN_ROLE)
    public BaseResponse<Page<Picture>> listPictureByPage(@RequestBody PictureQueryRequest pictureQueryRequest) {
        pictureQueryRequest.normalizePage();
        long current = pictureQueryRequest.getCurrent();
        long size = pictureQueryRequest.getPageSize();
        // 查询数据库
        Page<Picture> picturePage = pictureService.page(new Page<>(current, size),
                pictureService.getQueryWrapper(pictureQueryRequest));
        return ResultUtils.success(picturePage);
    }

    /**
     * 分页获取私有空间图片列表（封装类）
     * 公共图库请走下面的游标接口
     */
    @PostMapping("/list/page/vo")
    public BaseResponse<Page<PictureVO>> listPictureVOByPage(@RequestBody PictureQueryRequest pictureQueryRequest,
                                                             HttpServletRequest request) {
        pictureQueryRequest.normalizePage();
        long current = pictureQueryRequest.getCurrent();
        long size = pictureQueryRequest.getPageSize();
        // 限制爬虫
        ThrowUtils.throwIf(size > 20, ErrorCode.PARAMS_ERROR);
        Long spaceId = pictureQueryRequest.getSpaceId();
        ThrowUtils.throwIf(spaceId == null, ErrorCode.PARAMS_ERROR, "spaceId 不能为空");
        // 空间权限校验
        User loginUser = userService.getLoginUser(request);
        Space space = spaceService.getById(spaceId);
        ThrowUtils.throwIf(space == null, ErrorCode.NOT_FOUND_ERROR, "空间不存在");
        if (!loginUser.getId().equals(space.getUserId())) {
            throw new BusinessException(ErrorCode.NO_AUTH_ERROR, "没有空间权限");
        }
        // 私有空间直接查库，不走缓存
        Page<Picture> picturePage = pictureService.page(new Page<>(current, size),
                pictureService.getQueryWrapper(pictureQueryRequest));
        return ResultUtils.success(pictureService.getPictureVOPage(picturePage, request));
    }

    /**
     * 游标获取公共图库图片列表（封装类）
     * 固定按 createTime desc, id desc 排序；游客在返回前按额度裁剪
     */
    @PostMapping("/list/cursor/vo")
    public BaseResponse<PictureCursorPageVO> listPublicPictureVOByCursor(
            @RequestBody PictureCursorQueryRequest pictureCursorQueryRequest,
            HttpServletRequest request) {
        boolean guest = request.getSession().getAttribute(UserConstant.USER_LOGIN_STATE) == null;
        String cacheKey = pictureCacheManager.buildCursorCacheKey(pictureCursorQueryRequest);
        PictureCursorPageVO cachedPage = pictureCacheManager.getCursorPage(cacheKey);
        if (cachedPage != null) {
            return ResultUtils.success(guest ? limitForGuestCursor(cachedPage, pictureCursorQueryRequest.getCursor()) : cachedPage);
        }
        PictureCursorPageVO page = pictureService.listPublicPictureVOByCursor(pictureCursorQueryRequest, request);
        pictureCacheManager.putCursorPage(cacheKey, page);
        return ResultUtils.success(guest ? limitForGuestCursor(page, pictureCursorQueryRequest.getCursor()) : page);
    }

    /**
     * 游客每次查询只能拿到公共图库的前 N 张（N 配在 guest-picture.view-limit）。
     * 额度按游标里的累计条数计算；缓存里存的是未裁剪整页，
     * 命中后裁剪的是反序列化新实例，不影响缓存。
     */
    private PictureCursorPageVO limitForGuestCursor(PictureCursorPageVO page, String cursor) {
        int offset = pictureCursorCodec.decode(cursor).getOffset();
        long allow = guestPictureProperties.getViewLimit() - offset;
        List<PictureVO> records = page.getRecords();
        if (records == null || records.isEmpty() || records.size() <= allow) {
            return page;
        }
        PictureCursorPageVO limitedPage = new PictureCursorPageVO();
        limitedPage.setRecords(allow <= 0 ? new ArrayList<>() : new ArrayList<>(records.subList(0, (int) allow)));
        limitedPage.setTruncated(true);
        limitedPage.setHasMore(false);
        return limitedPage;
    }

    /**
     * 我上传的公共图片分页（仅本人，含待审核与被拒绝，供普通用户跟审核进度）
     */
    @PostMapping("/my/list/page/vo")
    public BaseResponse<Page<PictureVO>> listMyPictureVOByPage(@RequestBody PictureQueryRequest pictureQueryRequest,
                                                               HttpServletRequest request) {
        pictureQueryRequest.normalizePage();
        long current = pictureQueryRequest.getCurrent();
        long size = pictureQueryRequest.getPageSize();
        // 限制爬虫
        ThrowUtils.throwIf(size > 20, ErrorCode.PARAMS_ERROR);
        User loginUser = userService.getLoginUser(request);
        // 归属以登录态为准，前端传什么 userId 都无效；只列公共图库，空间图在空间页看
        pictureQueryRequest.setUserId(loginUser.getId());
        pictureQueryRequest.setNullSpaceId(true);
        // 个人数据不接公共图库缓存：量小、且审核状态变化频繁
        Page<Picture> picturePage = pictureService.page(new Page<>(current, size),
                pictureService.getQueryWrapper(pictureQueryRequest));
        return ResultUtils.success(pictureService.getPictureVOPage(picturePage, request));
    }

    /**
     * 编辑图片（给用户和管理员使用）
     *
     * @param pictureEditRequest 图片编辑请求
     *
     */
    @PostMapping("/edit")
    public BaseResponse<Boolean> editPicture(@RequestBody PictureEditRequest pictureEditRequest, HttpServletRequest request) {
        if (pictureEditRequest == null || pictureEditRequest.getId() == null || pictureEditRequest.getId() <= 0) {
            throw new BusinessException(ErrorCode.PARAMS_ERROR);
        }
        User loginUser = userService.getLoginUser(request);
        // 调用服务层方法编辑图片
        Picture oldPicture = pictureService.editPicture(pictureEditRequest, loginUser);
        // 只有公共图库的图会被列表缓存覆盖；编辑后它要么文案变了，要么被打回待审需要从列表摘掉
        if (oldPicture.getSpaceId() == null) {
            pictureCacheManager.clearPublicGalleryCache();
        }
        return ResultUtils.success(true);
    }

    /**
     * 获取图片标签和分类（封装类）
     *
     */
    @GetMapping("/tag_category")
    public BaseResponse<PictureTagCategory> listPictureTagCategory() {
        PictureTagCategory pictureTagCategory = new PictureTagCategory();
        // 静态字典统一放常量类：表单选项、图墙筛选、AI 生成约束共用一份
        pictureTagCategory.setTagList(PictureCategoryConstant.TAG_LIST);
        pictureTagCategory.setCategoryList(PictureCategoryConstant.CATEGORY_LIST);
        return ResultUtils.success(pictureTagCategory);
    }

    /**
     * 图片审核（仅管理员可用）
     *
     * @param pictureReviewRequest 图片审核请求
     * @return 响应
     */
    @PostMapping("/review")
    @AuthCheck(mustRole = UserConstant.ADMIN_ROLE)
    public BaseResponse<Boolean> doPictureReview(@RequestBody PictureReviewRequest pictureReviewRequest,
                                                 HttpServletRequest request) {
        ThrowUtils.throwIf(pictureReviewRequest == null, ErrorCode.PARAMS_ERROR);
        User loginUser = userService.getLoginUser(request);
        pictureService.doPictureReview(pictureReviewRequest, loginUser);
        // 清除公共图库缓存，确保审核结果及时展示
        pictureCacheManager.clearPublicGalleryCache();
        return ResultUtils.success(true);
    }

     /**
     * 上传图片（批量）（仅管理员可用）
     *
     * @param pictureUploadByBatchRequest 图片上传请求
     * @return 响应
     */
    @PostMapping("/upload/batch")
    @AuthCheck(mustRole = UserConstant.ADMIN_ROLE)
    public BaseResponse<Integer> uploadPictureByBatch(
            @RequestBody PictureUploadByBatchRequest pictureUploadByBatchRequest,
            HttpServletRequest request
    ) {
        ThrowUtils.throwIf(pictureUploadByBatchRequest == null, ErrorCode.PARAMS_ERROR);
        User loginUser = userService.getLoginUser(request);
        int uploadCount = pictureService.uploadPictureByBatch(pictureUploadByBatchRequest, loginUser);
        // 清除公共图库缓存
        pictureCacheManager.clearPublicGalleryCache();
        return ResultUtils.success(uploadCount);
    }

    /**
     * 创建 AI 生成图片信息任务（异步入队，前端轮询下面的 GET 接口取结果）
     *
     * @param pictureAiInfoRequest 请求参数
     * @return 任务信息
     */
    @PostMapping("/ai/info")
    public BaseResponse<AiPictureInfoTaskVO> createAiPictureInfo(
            @RequestBody PictureAiInfoRequest pictureAiInfoRequest,
            HttpServletRequest request) {
        ThrowUtils.throwIf(pictureAiInfoRequest == null, ErrorCode.PARAMS_ERROR);
        User loginUser = userService.getLoginUser(request);
        return ResultUtils.success(aiPictureInfoService.createTask(pictureAiInfoRequest, loginUser));
    }

    /**
     * 查询 AI 生成图片信息任务结果（仅任务发起人可查）
     *
     * @param taskId 任务 id
     * @return 任务信息
     */
    @GetMapping("/ai/info")
    public BaseResponse<AiPictureInfoTaskVO> getAiPictureInfo(
            @RequestParam("taskId") String taskId,
            HttpServletRequest request) {
        User loginUser = userService.getLoginUser(request);
        return ResultUtils.success(aiPictureInfoService.getTask(taskId, loginUser));
    }

    /**
     * 创建以图搜图任务（异步入队，前端轮询 get_task 取结果）。
     * 消费者并发度为 1，所以同一时刻只有一个任务在爬百度
     */
    @PostMapping("/search/create_task")
    public BaseResponse<ImageSearchTaskVO> createImageSearchTask(@RequestBody SearchPictureByPictureRequest searchPictureByPictureRequest,
                                                                HttpServletRequest request) {
        // 登录校验：任何已登录用户可调用（未登录 getLoginUser 抛 NOT_LOGIN）
        User loginUser = userService.getLoginUser(request);
        ThrowUtils.throwIf(searchPictureByPictureRequest == null, ErrorCode.PARAMS_ERROR);
        ImageSearchTaskVO taskVO = imageSearchTaskService.createTask(searchPictureByPictureRequest.getPictureId(),
                searchPictureByPictureRequest.getProvider(), loginUser);
        return ResultUtils.success(taskVO);
    }

    /**
     * 查询以图搜图任务，仅提交人可查；结果只在 Redis 里保留 image-search.task-ttl-minutes 分钟
     */
    @GetMapping("/search/get_task")
    public BaseResponse<ImageSearchTaskVO> getImageSearchTask(String taskId, HttpServletRequest request) {
        ThrowUtils.throwIf(StrUtil.isBlank(taskId), ErrorCode.PARAMS_ERROR, "任务 id 不能为空");
        User loginUser = userService.getLoginUser(request);
        ImageSearchTaskVO taskVO = imageSearchTaskService.getTask(taskId, loginUser);
        return ResultUtils.success(taskVO);
    }

    /**
     * 颜色搜索（从个人空间搜索图片）
     */
    @PostMapping("/search/color")
    public BaseResponse<List<PictureVO>> searchPictureByColor(@RequestBody SearchPictureByColorRequest searchPictureByColorRequest, HttpServletRequest request) {
        ThrowUtils.throwIf(searchPictureByColorRequest == null, ErrorCode.PARAMS_ERROR);
        String picColor = searchPictureByColorRequest.getPicColor();
        Long spaceId = searchPictureByColorRequest.getSpaceId();
        User loginUser = userService.getLoginUser(request);
        List<PictureVO> result = pictureService.searchPictureByColor(spaceId, picColor, loginUser);
        return ResultUtils.success(result);
    }

    /**
     * 批量编辑图片（在个人空间中使用）
     *
     * @param pictureEditByBatchRequest 图片批量编辑请求
     * @return 响应
     */
    @PostMapping("/edit/batch")
    public BaseResponse<Boolean> editPictureByBatch(@RequestBody PictureEditByBatchRequest pictureEditByBatchRequest, HttpServletRequest request) {
        ThrowUtils.throwIf(pictureEditByBatchRequest == null, ErrorCode.PARAMS_ERROR);
        User loginUser = userService.getLoginUser(request);
        pictureService.editPictureByBatch(pictureEditByBatchRequest, loginUser);
        return ResultUtils.success(true);
    }

}
