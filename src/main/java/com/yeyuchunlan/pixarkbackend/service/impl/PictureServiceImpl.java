package com.yeyuchunlan.pixarkbackend.service.impl;

import cn.hutool.core.collection.CollUtil;
import cn.hutool.core.date.DateUtil;
import cn.hutool.core.util.ObjUtil;
import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONUtil;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.yeyuchunlan.pixarkbackend.config.CosClientConfig;
import com.yeyuchunlan.pixarkbackend.exception.BusinessException;
import com.yeyuchunlan.pixarkbackend.exception.ErrorCode;
import com.yeyuchunlan.pixarkbackend.exception.ThrowUtils;
import com.yeyuchunlan.pixarkbackend.manager.CosManager;
import com.yeyuchunlan.pixarkbackend.manager.FileManager;
import com.yeyuchunlan.pixarkbackend.manager.PictureBatchFetcher;
import com.yeyuchunlan.pixarkbackend.manager.PictureCursorCodec;
import com.yeyuchunlan.pixarkbackend.manager.upload.PictureUploadTemplate;
import com.yeyuchunlan.pixarkbackend.model.dto.file.UploadPictureResult;
import com.yeyuchunlan.pixarkbackend.model.dto.picture.*;
import com.yeyuchunlan.pixarkbackend.model.entity.Picture;
import com.yeyuchunlan.pixarkbackend.model.entity.Space;
import com.yeyuchunlan.pixarkbackend.model.entity.User;
import com.yeyuchunlan.pixarkbackend.model.enums.PictureBatchSourceEnum;
import com.yeyuchunlan.pixarkbackend.model.enums.PictureReviewStatusEnum;
import com.yeyuchunlan.pixarkbackend.model.vo.picture.PictureCursorPageVO;
import com.yeyuchunlan.pixarkbackend.model.vo.picture.PictureVO;
import com.yeyuchunlan.pixarkbackend.model.vo.user.UserVO;
import com.yeyuchunlan.pixarkbackend.service.PictureService;
import com.yeyuchunlan.pixarkbackend.mapper.PictureMapper;
import com.yeyuchunlan.pixarkbackend.service.SpaceService;
import com.yeyuchunlan.pixarkbackend.service.UserService;
import com.yeyuchunlan.pixarkbackend.utils.ColorSimilarUtils;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.BeanUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import javax.annotation.Resource;
import javax.servlet.http.HttpServletRequest;
import java.awt.*;
import java.util.*;
import java.util.List;
import java.util.stream.Collectors;

/**
 * @author him
 * @description 针对表【picture(图片)】的数据库操作Service实现
 * @createDate 2026-09-09 16:17:43
 */
@Service
@Slf4j
public class PictureServiceImpl extends ServiceImpl<PictureMapper, Picture>
        implements PictureService {

    @Resource
    private FileManager fileManager;
    @Resource
    private UserService userService;
    @Resource
    private PictureUploadTemplate filePictureUpload;
    @Resource
    private PictureUploadTemplate urlPictureUpload;
    @Resource
    private CosManager cosManager;
    @Resource
    private CosClientConfig cosClientConfig;
    @Resource
    private PictureBatchFetcher pictureBatchFetcher;
    @Resource
    private PictureCursorCodec pictureCursorCodec;
    @Resource
    private SpaceService spaceService;
    @Resource
    private TransactionTemplate transactionTemplate;


    // 注入自身代理，保证类内部调用 clearPictureFile 时 @Async 依然生效
    @Autowired
    @Lazy
    private PictureService self;

    /**
     * 允许排序的字段白名单（请求参数值 -> 数据库列名），防止 sortField 直接拼入 SQL
     */
    private static final Map<String, String> ALLOW_SORT_FIELD_MAP = Map.of(
            "createTime", "createTime",
            "editTime", "editTime",
            "updateTime", "updateTime",
            "id", "id",
            "name", "name",
            "picSize", "picSize"
    );


    /**
     * 上传图片
     *
     * @param inputSource          输入源
     * @param pictureUploadRequest 图片上传请求
     * @param loginUser            登录用户
     * @return 上传图片结果
     */
    @Override
    public PictureVO uploadPicture(Object inputSource, PictureUploadRequest pictureUploadRequest, User loginUser) {
        if (inputSource == null) {
            throw new BusinessException(ErrorCode.PARAMS_ERROR, "图片为空");
        }
        ThrowUtils.throwIf(loginUser == null, ErrorCode.NO_AUTH_ERROR);
        // 校验空间是否存在
        Long spaceId = pictureUploadRequest.getSpaceId();
        // 用于判断是新增还是更新（替换）图片
        Long pictureId = pictureUploadRequest.getId();
        if (spaceId != null) {
            Space space = spaceService.getById(spaceId);
            ThrowUtils.throwIf(space == null, ErrorCode.NOT_FOUND_ERROR, "空间不存在");
            // 必须空间创建人（管理员）才能上传
            if (!loginUser.getId().equals(space.getUserId())) {
                throw new BusinessException(ErrorCode.NO_AUTH_ERROR, "没有空间权限");
            }
            // 预检查（快速失败，避免无谓的 COS 上传）：仅"新增"时校验空间是否已满；
            // "替换"不增加数量，跳过数量/体积预检查。最终额度以事务内的原子扣减为准（防并发超卖）。
            if (pictureId == null) {
                if (space.getTotalCount() >= space.getMaxCount()) {
                    throw new BusinessException(ErrorCode.OPERATION_ERROR, "空间条数不足");
                }
                if (space.getTotalSize() >= space.getMaxSize()) {
                    throw new BusinessException(ErrorCode.OPERATION_ERROR, "空间大小不足");
                }
            }
        }
        // 如果是更新图片，需要校验图片是否存在
        Picture oldPicture = null;
        if (pictureId != null) {
            oldPicture = this.getById(pictureId);
            ThrowUtils.throwIf(oldPicture == null, ErrorCode.NOT_FOUND_ERROR, "图片不存在");
            // 仅本人或管理员可编辑
            if (!oldPicture.getUserId().equals(loginUser.getId()) && !userService.isAdmin(loginUser)) {
                throw new BusinessException(ErrorCode.NO_AUTH_ERROR);
            }
            // 校验空间是否一致
            // 没传 spaceId，则复用原有图片的 spaceId
            if (spaceId == null) {
                if (oldPicture.getSpaceId() != null) {
                    spaceId = oldPicture.getSpaceId();
                }
            } else {
                // 传了 spaceId，必须和原有图片一致
                if (ObjUtil.notEqual(spaceId, oldPicture.getSpaceId())) {
                    throw new BusinessException(ErrorCode.PARAMS_ERROR, "空间 id 不一致");
                }
            }
        }
        // 上传图片，得到信息
        // 按照用户 id 划分目录 => 按照空间划分目录
        String uploadPathPrefix;
        if (spaceId == null) {
            uploadPathPrefix = String.format("public/%s", loginUser.getId());
        } else {
            uploadPathPrefix = String.format("space/%s", spaceId);
        }
        // 根据 inputSource 类型区分上传方式
        PictureUploadTemplate pictureUploadTemplate = filePictureUpload;
        if (inputSource instanceof String) {
            pictureUploadTemplate = urlPictureUpload;
        }
        // 调用 FileManager 将用户上传的图片文件上传到腾讯云 COS 对象存储，并返回图片的详细信息
        UploadPictureResult uploadPictureResult = pictureUploadTemplate.uploadPicture(inputSource, uploadPathPrefix);
        // 构造要入库的图片信息
        Picture picture = new Picture();
        // 补充设置 spaceId
        picture.setSpaceId(spaceId);
        picture.setUrl(uploadPictureResult.getUrl());
        picture.setThumbnailUrl(uploadPictureResult.getThumbnailUrl());
        String picName = uploadPictureResult.getPicName();
        // 如果用户指定了图片名称，则使用用户指定的图片名称
        if (pictureUploadRequest != null && StrUtil.isNotBlank(pictureUploadRequest.getPicName())) {
            picName = pictureUploadRequest.getPicName();
        }
        picture.setName(picName);
        picture.setPicSize(uploadPictureResult.getPicSize());
        picture.setPicWidth(uploadPictureResult.getPicWidth());
        picture.setPicHeight(uploadPictureResult.getPicHeight());
        picture.setPicScale(uploadPictureResult.getPicScale());
        picture.setPicFormat(uploadPictureResult.getPicFormat());
        picture.setUserId(loginUser.getId());
        picture.setPicColor(uploadPictureResult.getPicColor());
        // 补充审核参数
        this.fillReviewParams(picture, loginUser, spaceId);
        // 如果 pictureId 不为空，表示更新，否则是新增
        if (pictureId != null) {
            // 如果是更新，需要补充 id 和编辑时间
            picture.setId(pictureId);
            picture.setEditTime(new Date());
        }
        // 开启事务：保存图片 + 原子更新空间额度（把额度校验写进 UPDATE 的 WHERE 条件，防并发超卖）
        Long finalSpaceId = spaceId;
        Picture finalOldPicture = oldPicture;
        PictureVO pictureVO;
        try {
            pictureVO = transactionTemplate.execute(status -> {
                boolean result = this.saveOrUpdate(picture);
                ThrowUtils.throwIf(!result, ErrorCode.OPERATION_ERROR, "图片上传失败");
                if (finalSpaceId != null) {
                    if (finalOldPicture == null) {
                        // 新增：仅当未超限时才扣减（totalCount<maxCount 且 totalSize+新图<=maxSize），超限则影响 0 行
                        boolean update = spaceService.lambdaUpdate()
                                .eq(Space::getId, finalSpaceId)
                                .apply("totalCount < maxCount")
                                .apply("totalSize + {0} <= maxSize", picture.getPicSize())
                                .setSql("totalSize = totalSize + " + picture.getPicSize())
                                .setSql("totalCount = totalCount + 1")
                                .update();
                        ThrowUtils.throwIf(!update, ErrorCode.OPERATION_ERROR, "空间额度不足");
                    } else {
                        // 替换：数量不变，体积按新旧差值原子调整（差值可为负；旧图 picSize 列可空，做 null 兜底）
                        long oldSize = finalOldPicture.getPicSize() == null ? 0L : finalOldPicture.getPicSize();
                        long sizeDelta = picture.getPicSize() - oldSize;
                        // 差值为 0 时无需更新，避免"值未变化"被驱动误判为更新失败
                        if (sizeDelta != 0) {
                            boolean update = spaceService.lambdaUpdate()
                                    .eq(Space::getId, finalSpaceId)
                                    .apply("totalSize + {0} <= maxSize", sizeDelta)
                                    .setSql("totalSize = totalSize + " + sizeDelta)
                                    .update();
                            ThrowUtils.throwIf(!update, ErrorCode.OPERATION_ERROR, "空间大小不足");
                        }
                    }
                }
                return PictureVO.objToVo(picture);
            });
        } catch (Exception e) {
            // 事务失败（如并发下额度不足）：清理本次已上传到 COS 的新文件，避免产生孤儿文件
            Picture uploaded = new Picture();
            uploaded.setUrl(uploadPictureResult.getUrl());
            uploaded.setThumbnailUrl(uploadPictureResult.getThumbnailUrl());
            self.clearPictureFile(uploaded);
            throw e;
        }
        // 重新上传时，清理被替换掉的旧图片文件（通过自身代理调用，保证 @Async 生效）
        if (oldPicture != null) {
            self.clearPictureFile(oldPicture);
        }
        return pictureVO;
    }


    /**
     * 将查询请求封装成QueryWrapper查询条件
     *
     * @param pictureQueryRequest 查询请求
     * @return 查询条件
     */
    @Override
    public QueryWrapper<Picture> getQueryWrapper(PictureQueryRequest pictureQueryRequest) {
        QueryWrapper<Picture> queryWrapper = new QueryWrapper<>();
        if (pictureQueryRequest == null) {
            return queryWrapper;
        }
        // 从对象中取值
        Long id = pictureQueryRequest.getId();
        String name = pictureQueryRequest.getName();
        String introduction = pictureQueryRequest.getIntroduction();
        String category = pictureQueryRequest.getCategory();
        List<String> tags = pictureQueryRequest.getTags();
        Long picSize = pictureQueryRequest.getPicSize();
        Integer picWidth = pictureQueryRequest.getPicWidth();
        Integer picHeight = pictureQueryRequest.getPicHeight();
        Double picScale = pictureQueryRequest.getPicScale();
        String picFormat = pictureQueryRequest.getPicFormat();
        String searchText = pictureQueryRequest.getSearchText();
        Long userId = pictureQueryRequest.getUserId();
        String sortField = pictureQueryRequest.getSortField();
        String sortOrder = pictureQueryRequest.getSortOrder();
        Integer reviewStatus = pictureQueryRequest.getReviewStatus();
        String reviewMessage = pictureQueryRequest.getReviewMessage();
        Long reviewerId = pictureQueryRequest.getReviewerId();
        Long spaceId = pictureQueryRequest.getSpaceId();
        boolean nullSpaceId = pictureQueryRequest.isNullSpaceId();
        Date startEditTime = pictureQueryRequest.getStartEditTime();
        Date endEditTime = pictureQueryRequest.getEndEditTime();

        // 从多字段中搜索
        if (StrUtil.isNotBlank(searchText)) {
            // 需要拼接查询条件
            queryWrapper.and(qw -> qw.like("name", searchText)
                    .or()
                    .like("introduction", searchText)
            );
        }
        queryWrapper.eq(ObjUtil.isNotEmpty(id), "id", id);
        queryWrapper.eq(ObjUtil.isNotEmpty(userId), "userId", userId);
        queryWrapper.like(StrUtil.isNotBlank(name), "name", name);
        queryWrapper.like(StrUtil.isNotBlank(introduction), "introduction", introduction);
        queryWrapper.like(StrUtil.isNotBlank(picFormat), "picFormat", picFormat);
        queryWrapper.eq(StrUtil.isNotBlank(category), "category", category);
        queryWrapper.eq(ObjUtil.isNotEmpty(picWidth), "picWidth", picWidth);
        queryWrapper.eq(ObjUtil.isNotEmpty(picHeight), "picHeight", picHeight);
        queryWrapper.eq(ObjUtil.isNotEmpty(picSize), "picSize", picSize);
        queryWrapper.eq(ObjUtil.isNotEmpty(picScale), "picScale", picScale);
        queryWrapper.eq(ObjUtil.isNotEmpty(reviewStatus), "reviewStatus", reviewStatus);
        queryWrapper.like(StrUtil.isNotBlank(reviewMessage), "reviewMessage", reviewMessage);
        queryWrapper.eq(ObjUtil.isNotEmpty(reviewerId), "reviewerId", reviewerId);
        queryWrapper.eq(ObjUtil.isNotEmpty(spaceId), "spaceId", spaceId);
        queryWrapper.isNull(nullSpaceId, "spaceId");
        queryWrapper.ge(ObjUtil.isNotEmpty(startEditTime), "editTime", startEditTime);
        queryWrapper.lt(ObjUtil.isNotEmpty(endEditTime), "editTime", endEditTime);
        // JSON 数组查询
        if (CollUtil.isNotEmpty(tags)) {
            for (String tag : tags) {
                queryWrapper.like("tags", "\"" + tag + "\"");
            }
        }
        // 排序：字段经白名单校验，非法字段忽略；Map.of 不允许 null 键查询，须先判空再查白名单；常量在前调用 equals 避免 sortOrder 为 null 时 NPE
        String sortColumn = StrUtil.isNotBlank(sortField) ? ALLOW_SORT_FIELD_MAP.get(sortField) : null;
        queryWrapper.orderBy(StrUtil.isNotEmpty(sortColumn), "ascend".equals(sortOrder), sortColumn);
        return queryWrapper;
    }


    /**
     * 获取单条封装类
     *
     * @param picture 图片
     * @param request 请求
     * @return 封装类
     */
    @Override
    public PictureVO getPictureVO(Picture picture, HttpServletRequest request) {
        // 对象转封装类
        PictureVO pictureVO = PictureVO.objToVo(picture);
        // 关联查询用户信息
        Long userId = picture.getUserId();
        if (userId != null && userId > 0) {
            User user = userService.getById(userId);
            UserVO userVO = userService.getUserVO(user);
            pictureVO.setUser(userVO);
        }
        return pictureVO;
    }


    /**
     * 分页获取图片封装对象
     * 将数据库查询到的 Picture 实体分页数据，转换为 PictureVO 分页数据，
     * 同时为每张图片关联查询并填充对应的用户信息。
     *
     * @param picturePage 图片实体分页数据（从数据库查询到的原始分页结果）
     * @param request     HTTP 请求对象（可用于获取当前登录用户等信息）
     * @return 图片封装对象的分页结果（包含用户信息的 VO 分页数据）
     */
    @Override
    public Page<PictureVO> getPictureVOPage(Page<Picture> picturePage, HttpServletRequest request) {
        // 从分页对象中获取当前页的图片实体列表
        List<Picture> pictureList = picturePage.getRecords();
        // 创建一个新的 PictureVO 分页对象，保留原分页的页码、每页大小、总记录数
        Page<PictureVO> pictureVOPage = new Page<>(picturePage.getCurrent(), picturePage.getSize(), picturePage.getTotal());
        // 如果当前页没有数据，直接返回空的分页对象，避免后续无意义的处理
        if (CollUtil.isEmpty(pictureList)) {
            return pictureVOPage;
        }
        // 将 Picture 实体列表转换为 PictureVO 封装对象列表
        List<PictureVO> pictureVOList = pictureList.stream().map(PictureVO::objToVo).collect(Collectors.toList());
        // 1. 关联查询用户信息：收集所有用户 ID，批量查询后按 ID 分组
        // 提取所有图片的 userId，放入 Set 中去重，避免重复查询同一个用户
        Set<Long> userIdSet = pictureList.stream().map(Picture::getUserId).collect(Collectors.toSet());
        // 根据去重后的 userId 集合批量查询用户，并按用户 ID 分组，方便后续快速查找
        Map<Long, List<User>> userIdUserListMap = userService.listByIds(userIdSet).stream()
                .collect(Collectors.groupingBy(User::getId));
        // 2. 填充信息：为每个图片 VO 设置对应的用户信息
        // 遍历每个图片 VO，根据 userId 从分组好的 Map 中查找对应用户，并设置到 VO 中
        pictureVOList.forEach(pictureVO -> {
            Long userId = pictureVO.getUserId();
            User user = null;
            // 如果该 userId 在用户 Map 中存在，则取出对应的用户对象
            if (userIdUserListMap.containsKey(userId)) {
                user = userIdUserListMap.get(userId).get(0);
            }
            // 将 User 实体转换为 UserVO，并设置到图片 VO 中
            pictureVO.setUser(userService.getUserVO(user));
        });
        // 将填充好用户信息的 VO 列表设置到分页对象中
        pictureVOPage.setRecords(pictureVOList);
        return pictureVOPage;
    }

    /**
     * 游标获取公共图库图片封装对象
     *
     * @param request     游标查询请求
     * @param httpRequest HTTP 请求对象
     * @return 游标分页结果
     */
    @Override
    public PictureCursorPageVO listPublicPictureVOByCursor(PictureCursorQueryRequest request,
                                                          HttpServletRequest httpRequest) {
        int size = request.getSize();
        ThrowUtils.throwIf(size < 1 || size > 20, ErrorCode.PARAMS_ERROR);
        PictureCursorCodec.Cursor cursor = pictureCursorCodec.decode(request.getCursor());

        // 复用分页接口的筛选条件构建，不设 sortField，排序在下面固定
        PictureQueryRequest filter = new PictureQueryRequest();
        filter.setSearchText(request.getSearchText());
        filter.setCategory(request.getCategory());
        filter.setTags(request.getTags());
        filter.setUserId(request.getUserId());
        filter.setReviewStatus(PictureReviewStatusEnum.PASS.getValue());
        filter.setNullSpaceId(true);
        QueryWrapper<Picture> queryWrapper = getQueryWrapper(filter);

        // keyset 锚点：上一页最后一条之后的数据（createTime 相同再按 id 比较）
        if (cursor.getId() != null) {
            queryWrapper.and(wrapper -> wrapper.lt("createTime", cursor.getCreateTime())
                    .or(orWrapper -> orWrapper.eq("createTime", cursor.getCreateTime())
                            .lt("id", cursor.getId())));
        }
        queryWrapper.orderByDesc("createTime").orderByDesc("id");

        // 多取一条探测 hasMore，关闭 count
        Page<Picture> probePage = page(new Page<>(1, size + 1, false), queryWrapper);
        List<Picture> rows = probePage.getRecords();
        boolean hasMore = rows.size() > size;
        List<Picture> pageRows = hasMore ? rows.subList(0, size) : rows;

        Page<Picture> picturePage = new Page<>(1, size, false);
        picturePage.setRecords(pageRows);
        List<PictureVO> records = getPictureVOPage(picturePage, httpRequest).getRecords();

        PictureCursorPageVO pageVO = new PictureCursorPageVO();
        pageVO.setRecords(records);
        pageVO.setHasMore(hasMore);
        if (hasMore && !records.isEmpty()) {
            Picture last = pageRows.get(pageRows.size() - 1);
            pageVO.setNextCursor(pictureCursorCodec.encode(DateUtil.formatDateTime(last.getCreateTime()),
                    last.getId(), cursor.getOffset() + pageRows.size()));
        }
        return pageVO;
    }


    /**
     * 校验图片
     *
     * @param picture 图片
     */
    @Override
    public void validPicture(Picture picture) {
        ThrowUtils.throwIf(picture == null, ErrorCode.PARAMS_ERROR, "图片不能为空");
        // 从对象中取值
        Long id = picture.getId();
        String url = picture.getUrl();
        String introduction = picture.getIntroduction();
        // 修改数据时，id 不能为空，有参数则校验
        ThrowUtils.throwIf(ObjUtil.isNull(id), ErrorCode.PARAMS_ERROR, "id 不能为空");
        if (StrUtil.isNotBlank(url)) {
            ThrowUtils.throwIf(url.length() > 1024, ErrorCode.PARAMS_ERROR, "url 过长");
        }
        if (StrUtil.isNotBlank(introduction)) {
            // 与 introduction varchar(512) 列宽对齐
            ThrowUtils.throwIf(introduction.length() > 512, ErrorCode.PARAMS_ERROR, "简介过长");
        }
        // tags 列为 varchar(512)，补充长度校验
        String tags = picture.getTags();
        if (StrUtil.isNotBlank(tags)) {
            ThrowUtils.throwIf(tags.length() > 512, ErrorCode.PARAMS_ERROR, "标签过长");
        }
    }

    /**
     * 图片审核
     *
     * @param pictureReviewRequest 图片审核请求
     * @param loginUser            登录用户
     */
    @Override
    public void doPictureReview(PictureReviewRequest pictureReviewRequest, User loginUser) {
        Long id = pictureReviewRequest.getId();
        Integer reviewStatus = pictureReviewRequest.getReviewStatus();
        PictureReviewStatusEnum reviewStatusEnum = PictureReviewStatusEnum.getEnumByValue(reviewStatus);
        if (id == null || reviewStatusEnum == null || PictureReviewStatusEnum.REVIEWING.equals(reviewStatusEnum)) {
            throw new BusinessException(ErrorCode.PARAMS_ERROR);
        }
        // 判断是否存在
        Picture oldPicture = this.getById(id);
        ThrowUtils.throwIf(oldPicture == null, ErrorCode.NOT_FOUND_ERROR);
        // 已是该状态
        if (oldPicture.getReviewStatus().equals(reviewStatus)) {
            throw new BusinessException(ErrorCode.PARAMS_ERROR, "请勿重复审核");
        }
        // 更新审核状态
        Picture updatePicture = new Picture();
        BeanUtils.copyProperties(pictureReviewRequest, updatePicture);
        updatePicture.setReviewerId(loginUser.getId());
        updatePicture.setReviewTime(new Date());
        boolean result = this.updateById(updatePicture);
        ThrowUtils.throwIf(!result, ErrorCode.OPERATION_ERROR);
    }


    /**
     * 填充审核参数
     *
     * @param picture   图片
     * @param loginUser 登录用户
     * @param spaceId   空间 id（非 null 表示私有空间，自动过审）
     **/
    @Override
    public void fillReviewParams(Picture picture, User loginUser, Long spaceId) {
        if (userService.isAdmin(loginUser) || spaceId != null) {
            picture.setReviewStatus(PictureReviewStatusEnum.PASS.getValue());
            picture.setReviewerId(loginUser.getId());
            picture.setReviewMessage(spaceId != null ? "私有空间自动过审" : "管理员自动过审");
            picture.setReviewTime(new Date());
        } else {
            picture.setReviewStatus(PictureReviewStatusEnum.REVIEWING.getValue());
        }
    }

    /**
     * 批量抓取和创建图片
     *
     * @param pictureUploadByBatchRequest 图片批量上传请求
     * @param loginUser                   登录用户
     * @return 成功创建的图片数
     */
    @Override
    public int uploadPictureByBatch(PictureUploadByBatchRequest pictureUploadByBatchRequest, User loginUser) {
        String searchText = pictureUploadByBatchRequest.getSearchText();
        // 格式化数量（count 为 null 时默认 10，并校验取值范围，避免拆箱 NPE）
        Integer count = ObjUtil.defaultIfNull(pictureUploadByBatchRequest.getCount(), 10);
        ThrowUtils.throwIf(count < 1 || count > 30, ErrorCode.PARAMS_ERROR, "数量需在 1~30 之间");
        // 图源留空默认 Pixabay，非法值直接拒绝
        String sourceValue = StrUtil.blankToDefault(pictureUploadByBatchRequest.getSource(),
                PictureBatchSourceEnum.PIXABAY.getValue());
        PictureBatchSourceEnum sourceEnum = PictureBatchSourceEnum.getEnumByValue(sourceValue);
        ThrowUtils.throwIf(sourceEnum == null, ErrorCode.PARAMS_ERROR, "不支持的图片来源");

        // 多取一些候选地址，个别下载失败时仍有机会凑够数量
        List<String> fileUrlList = pictureBatchFetcher.fetch(sourceEnum, searchText, count);
        log.info("批量创建图片, source = {}, searchText = {}, candidates = {}",
                sourceEnum.getValue(), searchText, fileUrlList.size());

        String namePrefix = pictureUploadByBatchRequest.getNamePrefix();
        if (StrUtil.isBlank(namePrefix)) {
            namePrefix = searchText;
        }
        int uploadCount = 0;
        for (String fileUrl : fileUrlList) {
            // 上传图片
            PictureUploadRequest pictureUploadRequest = new PictureUploadRequest();
            if (StrUtil.isNotBlank(namePrefix)) {
                // 设置图片名称，序号连续递增
                pictureUploadRequest.setPicName(namePrefix + (uploadCount + 1));
            }
            try {
                PictureVO pictureVO = this.uploadPicture(fileUrl, pictureUploadRequest, loginUser);
                log.info("图片上传成功, id = {}", pictureVO.getId());
                uploadCount++;
            } catch (Exception e) {
                log.error("图片上传失败", e);
                continue;
            }
            if (uploadCount >= count) {
                break;
            }
        }
        return uploadCount;
    }

    /**
     * 异步清理图片文件
     *
     * @param oldPicture 旧图片
     */
    @Async
    @Override
    public void clearPictureFile(Picture oldPicture) {
        // 判空，避免 url 为空时 substring 越界
        String pictureUrl = oldPicture.getUrl();
        if (StrUtil.isBlank(pictureUrl)) {
            return;
        }
        // 判断该图片是否还被其他记录使用（此处按“记录已删除后调用”的逻辑，count > 0 即表示仍被引用）
        long count = this.lambdaQuery()
                .eq(Picture::getUrl, pictureUrl)
                .count();
        if (count > 0) {
            return;
        }
        try {
            // url 形如 host + "/" + key，删除对象需要的是纯 key（存储路径）
            String key = pictureUrl.substring(cosClientConfig.getHost().length() + 1);
            cosManager.deleteObject(key);
            // 清理缩略图
            String thumbnailUrl = oldPicture.getThumbnailUrl();
            if (StrUtil.isNotBlank(thumbnailUrl)) {
                String thumbnailKey = thumbnailUrl.substring(cosClientConfig.getHost().length() + 1);
                cosManager.deleteObject(thumbnailKey);
            }
        } catch (Exception e) {
            // 异步线程中的异常不会影响主流程，但必须记录，避免静默失败
            log.error("清理图片文件失败, pictureUrl = {}", pictureUrl, e);
        }
    }


    /**
     * 检查图片权限
     *
     * @param loginUser 登录用户
     * @param picture   图片
     */
    @Override
    public void checkPictureAuth(User loginUser, Picture picture) {
        Long spaceId = picture.getSpaceId();
        if (spaceId == null) {
            // 公共图库，仅本人或管理员可操作
            if (!picture.getUserId().equals(loginUser.getId()) && !userService.isAdmin(loginUser)) {
                throw new BusinessException(ErrorCode.NO_AUTH_ERROR);
            }
        } else {
            // 私有空间，仅空间管理员可操作
            if (!picture.getUserId().equals(loginUser.getId())) {
                throw new BusinessException(ErrorCode.NO_AUTH_ERROR);
            }
        }
    }


    /**
     * 删除图片服务
     *
     * @param pictureId 图片id
     * @param loginUser 登录用户
     * @return 被删除的图片实体（调用方据此判断是否为公共图库图片）
     */
    @Override
    public Picture deletePicture(long pictureId, User loginUser) {
        //校验参数
        ThrowUtils.throwIf(pictureId <= 0, ErrorCode.PARAMS_ERROR);
        ThrowUtils.throwIf(loginUser == null, ErrorCode.NO_AUTH_ERROR);
        // 判断是否存在
        Picture oldPicture = this.getById(pictureId);
        ThrowUtils.throwIf(oldPicture == null, ErrorCode.NOT_FOUND_ERROR);
        // 校验权限
        checkPictureAuth(loginUser, oldPicture);
        // 开启事务
        transactionTemplate.execute(status -> {
            // 操作数据库
            boolean result = this.removeById(pictureId);
            ThrowUtils.throwIf(!result, ErrorCode.OPERATION_ERROR);
            // 释放额度
            Long spaceId = oldPicture.getSpaceId();
            if (spaceId != null) {
                boolean update = spaceService.lambdaUpdate()
                        .eq(Space::getId, spaceId)
                        .setSql("totalSize = totalSize - " + oldPicture.getPicSize())
                        .setSql("totalCount = totalCount - 1")
                        .update();
                ThrowUtils.throwIf(!update, ErrorCode.OPERATION_ERROR, "额度更新失败");
            }
            return true;
        });
        // 异步清理文件（通过自身代理调用，保证 @Async 生效）
        self.clearPictureFile(oldPicture);
        return oldPicture;
    }


    /**
     * 编辑图片服务
     * @param pictureEditRequest 编辑图片请求
     * @param loginUser 登录用户
     * @return 编辑前的图片实体（调用方据此判断是否为公共图库图片）
     */
    @Override
    public Picture editPicture(PictureEditRequest pictureEditRequest, User loginUser) {
        // 在此处将实体类和 DTO 进行转换
        Picture picture = new Picture();
        BeanUtils.copyProperties(pictureEditRequest, picture);
        // 注意将 list 转为 string（tags 为 null 时不覆盖原值，避免写成字符串 "null"）
        if (pictureEditRequest.getTags() != null) {
            picture.setTags(JSONUtil.toJsonStr(pictureEditRequest.getTags()));
        }
        // 设置编辑时间
        picture.setEditTime(new Date());
        // 数据校验
        this.validPicture(picture);
        // 判断是否存在
        long id = pictureEditRequest.getId();
        Picture oldPicture = this.getById(id);
        ThrowUtils.throwIf(oldPicture == null, ErrorCode.NOT_FOUND_ERROR);
        // 校验权限
        checkPictureAuth(loginUser, oldPicture);
        // 补充审核参数
        this.fillReviewParams(picture, loginUser, oldPicture.getSpaceId());
        // 操作数据库
        boolean result = this.updateById(picture);
        ThrowUtils.throwIf(!result, ErrorCode.OPERATION_ERROR);
        // updateById 走 NOT_NULL 策略不会写 null，打回待审时要把上一轮审核痕迹显式清掉，
        // 否则管理页会出现「待审核」旁边挂着「管理员操作通过」
        if (ObjUtil.equal(picture.getReviewStatus(), PictureReviewStatusEnum.REVIEWING.getValue())) {
            this.lambdaUpdate()
                    .eq(Picture::getId, id)
                    .set(Picture::getReviewMessage, null)
                    .set(Picture::getReviewerId, null)
                    .set(Picture::getReviewTime, null)
                    .update();
        }
        return oldPicture;
    }

    /**
     * 根据颜色搜索图片
     * @param spaceId 空间id
     * @param picColor 图片颜色
     * @param loginUser 登录用户
     * @return 图片列表
     */
    @Override
    public List<PictureVO> searchPictureByColor(Long spaceId, String picColor, User loginUser) {
        // 1. 校验参数
        ThrowUtils.throwIf(spaceId == null || StrUtil.isBlank(picColor), ErrorCode.PARAMS_ERROR);
        ThrowUtils.throwIf(loginUser == null, ErrorCode.NO_AUTH_ERROR);
        // 2. 校验空间权限
        Space space = spaceService.getById(spaceId);
        ThrowUtils.throwIf(space == null, ErrorCode.NOT_FOUND_ERROR, "空间不存在");
        if (!loginUser.getId().equals(space.getUserId())) {
            throw new BusinessException(ErrorCode.NO_AUTH_ERROR, "没有空间访问权限");
        }
        // 3. 查询该空间下所有图片（必须有主色调）
        List<Picture> pictureList = this.lambdaQuery()
                .eq(Picture::getSpaceId, spaceId)
                .isNotNull(Picture::getPicColor)
                .list();
        // 如果没有图片，直接返回空列表
        if (CollUtil.isEmpty(pictureList)) {
            return Collections.emptyList();
        }
        // 将目标颜色转为 Color 对象
        Color targetColor = Color.decode(picColor);
        // 4. 计算相似度并排序
        List<Picture> sortedPictures = pictureList.stream()
                .sorted(Comparator.comparingDouble(picture -> {
                    // 提取图片主色调
                    String hexColor = picture.getPicColor();
                    // 没有主色调的图片放到最后
                    if (StrUtil.isBlank(hexColor)) {
                        return Double.MAX_VALUE;
                    }
                    Color pictureColor = Color.decode(hexColor);
                    // 越大越相似
                    return -ColorSimilarUtils.calculateSimilarity(targetColor, pictureColor);
                }))
                // 取前 12 个
                .limit(12)
                .collect(Collectors.toList());

        // 转换为 PictureVO
        return sortedPictures.stream()
                .map(PictureVO::objToVo)
                .collect(Collectors.toList());
    }

    /**
     * 批量编辑图片
     * @param pictureEditByBatchRequest 编辑图片请求
     * @param loginUser 登录用户
     */
    @Transactional(rollbackFor = Exception.class)
    @Override
    public void editPictureByBatch(PictureEditByBatchRequest pictureEditByBatchRequest, User loginUser) {
        List<Long> pictureIdList = pictureEditByBatchRequest.getPictureIdList();
        Long spaceId = pictureEditByBatchRequest.getSpaceId();
        String category = pictureEditByBatchRequest.getCategory();
        List<String> tags = pictureEditByBatchRequest.getTags();

        // 1. 校验参数
        ThrowUtils.throwIf(spaceId == null || CollUtil.isEmpty(pictureIdList), ErrorCode.PARAMS_ERROR);
        ThrowUtils.throwIf(loginUser == null, ErrorCode.NO_AUTH_ERROR);
        // 2. 校验空间权限
        Space space = spaceService.getById(spaceId);
        ThrowUtils.throwIf(space == null, ErrorCode.NOT_FOUND_ERROR, "空间不存在");
        if (!loginUser.getId().equals(space.getUserId())) {
            throw new BusinessException(ErrorCode.NO_AUTH_ERROR, "没有空间访问权限");
        }

        // 3. 查询指定图片，仅选择需要的字段
        List<Picture> pictureList = this.lambdaQuery()
                .select(Picture::getId, Picture::getSpaceId)
                .eq(Picture::getSpaceId, spaceId)
                .in(Picture::getId, pictureIdList)
                .list();

        if (pictureList.isEmpty()) {
            return;
        }
        // 4. 更新分类和标签
        pictureList.forEach(picture -> {
            if (StrUtil.isNotBlank(category)) {
                picture.setCategory(category);
            }
            if (CollUtil.isNotEmpty(tags)) {
                picture.setTags(JSONUtil.toJsonStr(tags));
            }
        });
        // 批量重命名
        String nameRule = pictureEditByBatchRequest.getNameRule();
        fillPictureWithNameRule(pictureList, nameRule);

        // 5. 批量更新
        boolean result = this.updateBatchById(pictureList);
        ThrowUtils.throwIf(!result, ErrorCode.OPERATION_ERROR);
    }


    /**
     * nameRule 格式：图片{序号}
     *
     * @param pictureList
     * @param nameRule
     */
    private void fillPictureWithNameRule(List<Picture> pictureList, String nameRule) {
        if (CollUtil.isEmpty(pictureList) || StrUtil.isBlank(nameRule)) {
            return;
        }
        long count = 1;
        try {
            for (Picture picture : pictureList) {
                String pictureName = nameRule.replaceAll("\\{序号}", String.valueOf(count++));
                picture.setName(pictureName);
            }
        } catch (Exception e) {
            log.error("名称解析错误", e);
            throw new BusinessException(ErrorCode.OPERATION_ERROR, "名称解析错误");
        }
    }


}







