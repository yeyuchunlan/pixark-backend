package com.yeyuchunlan.pixarkbackend.controller;

import cn.hutool.core.io.FileUtil;
import cn.hutool.core.util.RandomUtil;
import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.yeyuchunlan.pixarkbackend.annotation.AuthCheck;
import com.yeyuchunlan.pixarkbackend.common.BaseResponse;
import com.yeyuchunlan.pixarkbackend.common.DeleteRequest;
import com.yeyuchunlan.pixarkbackend.common.ResultUtils;
import com.yeyuchunlan.pixarkbackend.config.CosClientConfig;
import com.yeyuchunlan.pixarkbackend.constant.UserConstant;
import com.yeyuchunlan.pixarkbackend.exception.BusinessException;
import com.yeyuchunlan.pixarkbackend.exception.ErrorCode;
import com.yeyuchunlan.pixarkbackend.exception.ThrowUtils;
import com.yeyuchunlan.pixarkbackend.manager.CosManager;
import com.yeyuchunlan.pixarkbackend.manager.UserDeletionManager;
import com.yeyuchunlan.pixarkbackend.model.dto.user.*;
import com.yeyuchunlan.pixarkbackend.model.entity.User;
import com.yeyuchunlan.pixarkbackend.model.vo.user.LoginUserVO;
import com.yeyuchunlan.pixarkbackend.model.vo.user.UserVO;
import com.yeyuchunlan.pixarkbackend.service.UserService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.BeanUtils;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import javax.annotation.Resource;
import javax.servlet.http.HttpServletRequest;
import java.io.File;
import java.util.List;
import java.util.Set;

@Slf4j
@RestController
@RequestMapping("/user")
public class UserController {

    @Resource
    private UserService userService;
    @Resource
    private UserDeletionManager userDeletionManager;
    @Resource
    private CosManager cosManager;
    @Resource
    private CosClientConfig cosClientConfig;

    /** 头像大小上限：2MB */
    private static final long AVATAR_MAX_SIZE = 2 * 1024 * 1024L;

    /** 头像允许的扩展名 */
    private static final Set<String> AVATAR_ALLOWED_EXTS = Set.of("jpg", "jpeg", "png", "gif", "webp", "bmp");

    /**
     * 用户注册
     * @param userRegisterRequest 用户注册请求
     *
     */
    @PostMapping("/register")
    public BaseResponse<Long> userRegister(@RequestBody UserRegisterRequest userRegisterRequest) {
        ThrowUtils.throwIf(userRegisterRequest == null, ErrorCode.PARAMS_ERROR);
        String userAccount = userRegisterRequest.getUserAccount();
        String userPassword = userRegisterRequest.getUserPassword();
        String checkPassword = userRegisterRequest.getCheckPassword();
        long result = userService.userRegister(userAccount, userPassword, checkPassword);
        return ResultUtils.success(result);
    }

    /**
     * 用户登录
     * @param userLoginRequest 用户登录请求
     * @param request 请求
     * @return 登录用户信息
     */
    @PostMapping("/login")
    public BaseResponse<LoginUserVO> userLogin(@RequestBody UserLoginRequest userLoginRequest, HttpServletRequest request) {
        ThrowUtils.throwIf(userLoginRequest == null, ErrorCode.PARAMS_ERROR);
        String userAccount = userLoginRequest.getUserAccount();
        String userPassword = userLoginRequest.getUserPassword();
        LoginUserVO loginUserVO = userService.userLogin(userAccount, userPassword, request);
        return ResultUtils.success(loginUserVO);
    }

    /**
     * 获取当前登录用户
     * @param request 请求
     * @return (脱敏后)登录用户信息
     */
    @GetMapping("/get/login")
    public BaseResponse<LoginUserVO> getLoginUser(HttpServletRequest request) {
        ThrowUtils.throwIf(request == null, ErrorCode.PARAMS_ERROR);
        User loginUser = userService.getLoginUser(request);
        return ResultUtils.success(userService.getLoginUserVO(loginUser));
    }

    /**
     * 用户注销
     * @param request 请求
     * @return 是否注销成功
     */
    @PostMapping("/logout")
    public BaseResponse<Boolean> userLogout(HttpServletRequest request) {
        ThrowUtils.throwIf(request == null, ErrorCode.PARAMS_ERROR);
        boolean result = userService.userLogout(request);
        return ResultUtils.success(result);
    }


    /**
     * 创建用户（仅管理员）
     */
    @PostMapping("/add")
    @AuthCheck(mustRole = UserConstant.ADMIN_ROLE)
    public BaseResponse<Long> addUser(@RequestBody UserAddRequest userAddRequest) {
        ThrowUtils.throwIf(userAddRequest == null, ErrorCode.PARAMS_ERROR);
        User user = new User();
        BeanUtils.copyProperties(userAddRequest, user);
        // 默认密码 12345678
        final String DEFAULT_PASSWORD = "12345678";
        String encryptPassword = userService.getEncryptPassword(DEFAULT_PASSWORD);
        user.setUserPassword(encryptPassword);
        boolean result = userService.save(user);
        ThrowUtils.throwIf(!result, ErrorCode.OPERATION_ERROR);
        return ResultUtils.success(user.getId());
    }

    /**
     * 根据 id 获取用户（仅管理员）
     */
    @GetMapping("/get")
    @AuthCheck(mustRole = UserConstant.ADMIN_ROLE)
    public BaseResponse<User> getUserById(long id) {
        ThrowUtils.throwIf(id <= 0, ErrorCode.PARAMS_ERROR);
        User user = userService.getById(id);
        ThrowUtils.throwIf(user == null, ErrorCode.NOT_FOUND_ERROR);
        return ResultUtils.success(user);
    }

    /**
     * 根据 id 获取脱敏后的用户信息
     *
     */
    @GetMapping("/get/vo")
    public BaseResponse<UserVO> getUserVOById(long id) {
        BaseResponse<User> response = getUserById(id);
        User user = response.getData();
        return ResultUtils.success(userService.getUserVO(user));
    }

    /**
     * 删除用户（仅管理员）
     */
    @PostMapping("/delete")
    @AuthCheck(mustRole = UserConstant.ADMIN_ROLE)
    public BaseResponse<Boolean> deleteUser(@RequestBody DeleteRequest deleteRequest, HttpServletRequest request) {
        if (deleteRequest == null || deleteRequest.getId() == null || deleteRequest.getId() <= 0) {
            throw new BusinessException(ErrorCode.PARAMS_ERROR);
        }
        User loginUser = userService.getLoginUser(request);
        userDeletionManager.deleteUser(deleteRequest.getId(), loginUser);
        return ResultUtils.success(true);
    }

    /**
     * 更新用户（仅管理员）
     */
    @PostMapping("/update")
    @AuthCheck(mustRole = UserConstant.ADMIN_ROLE)
    public BaseResponse<Boolean> updateUser(@RequestBody UserUpdateRequest userUpdateRequest) {
        if (userUpdateRequest == null || userUpdateRequest.getId() == null) {
            throw new BusinessException(ErrorCode.PARAMS_ERROR);
        }
        User user = new User();
        BeanUtils.copyProperties(userUpdateRequest, user);
        boolean result = userService.updateById(user);
        ThrowUtils.throwIf(!result, ErrorCode.OPERATION_ERROR);
        return ResultUtils.success(true);
    }

    /**
     * 编辑个人信息（登录用户修改自己的昵称 / 头像 / 简介，不能改账号、密码、角色）
     * file 可选：传了就上传新头像并覆盖请求里的 userAvatar，不传则沿用请求里的 userAvatar
     * 顺序是校验资料 → 上传 COS → 写库：校验不过不会在 COS 留文件，写库失败会回滚刚上传的文件
     * 返回当前生效的头像 URL，前端用它刷新本地登录态
     */
    @PostMapping("/edit")
    public BaseResponse<String> editUser(@RequestPart("user") UserEditRequest userEditRequest,
                                         @RequestPart(value = "file", required = false) MultipartFile file,
                                         HttpServletRequest request) {
        if (userEditRequest == null) {
            throw new BusinessException(ErrorCode.PARAMS_ERROR);
        }
        // 1. 先校验资料，校验不过就不上传
        String userName = userEditRequest.getUserName();
        if (StrUtil.isNotBlank(userName) && userName.length() > 30) {
            throw new BusinessException(ErrorCode.PARAMS_ERROR, "昵称过长");
        }
        String userProfile = userEditRequest.getUserProfile();
        if (StrUtil.isNotBlank(userProfile) && userProfile.length() > 512) {
            throw new BusinessException(ErrorCode.PARAMS_ERROR, "简介过长");
        }
        User loginUser = userService.getLoginUser(request);
        String oldAvatarUrl = loginUser.getUserAvatar();

        // 2. 上传头像（可选）
        String avatarUrl = userEditRequest.getUserAvatar();
        String uploadedKey = null;
        if (file != null && !file.isEmpty()) {
            uploadedKey = uploadAvatar(file, loginUser.getId());
            avatarUrl = cosClientConfig.getHost() + "/" + uploadedKey;
        }

        // 3. 写库，失败就删掉刚上传的文件，保持 COS 与数据库一致
        User user = new User();
        BeanUtils.copyProperties(userEditRequest, user);
        user.setUserAvatar(avatarUrl);
        // 强制只改登录用户自己，不信任前端传 id
        user.setId(loginUser.getId());
        boolean saved = false;
        try {
            saved = userService.updateById(user);
        } finally {
            if (!saved && uploadedKey != null) {
                try {
                    cosManager.deleteObject(uploadedKey);
                } catch (Exception e) {
                    log.warn("回滚新上传的头像失败, key = {}", uploadedKey, e);
                }
            }
        }
        ThrowUtils.throwIf(!saved, ErrorCode.OPERATION_ERROR);

        // 4. 写库成功后再删旧头像：删失败不影响本次保存
        if (uploadedKey != null || !StrUtil.equals(avatarUrl, oldAvatarUrl)) {
            try {
                cosManager.deleteObjectByUrl(oldAvatarUrl);
            } catch (Exception e) {
                log.warn("清理旧头像失败, url = {}", oldAvatarUrl, e);
            }
        }
        return ResultUtils.success(avatarUrl);
    }

    /**
     * 上传头像文件到 COS
     *
     * @param file   裁剪后的头像文件
     * @param userId 登录用户 id
     * @return COS 对象 key
     */
    private String uploadAvatar(MultipartFile file, long userId) {
        ThrowUtils.throwIf(file.getSize() > AVATAR_MAX_SIZE, ErrorCode.PARAMS_ERROR, "头像大小不能超过 2MB");
        String contentType = file.getContentType();
        ThrowUtils.throwIf(StrUtil.isBlank(contentType) || !contentType.startsWith("image/"),
                ErrorCode.PARAMS_ERROR, "仅支持上传图片文件");
        String filename = file.getOriginalFilename();
        String ext = StrUtil.isBlank(filename) ? "" : FileUtil.extName(filename).toLowerCase();
        ThrowUtils.throwIf(!AVATAR_ALLOWED_EXTS.contains(ext), ErrorCode.PARAMS_ERROR, "图片格式不支持");
        String key = String.format("avatar/%s/%s.%s", userId, RandomUtil.randomString(16), ext);
        File tempFile = null;
        try {
            tempFile = File.createTempFile("avatar_", "." + ext);
            file.transferTo(tempFile);
            cosManager.putObject(key, tempFile);
            return key;
        } catch (Exception e) {
            log.error("avatar upload error, key = {}", key, e);
            throw new BusinessException(ErrorCode.SYSTEM_ERROR, "头像上传失败");
        } finally {
            if (tempFile != null && !tempFile.delete()) {
                log.error("temp avatar file delete error, key = {}", key);
            }
        }
    }

    /**
     * 分页获取用户封装列表（仅管理员）
     *
     * @param userQueryRequest 查询请求参数
     */
    @PostMapping("/list/page/vo")
    @AuthCheck(mustRole = UserConstant.ADMIN_ROLE)
    public BaseResponse<Page<UserVO>> listUserVOByPage(@RequestBody UserQueryRequest userQueryRequest) {
        ThrowUtils.throwIf(userQueryRequest == null, ErrorCode.PARAMS_ERROR);
        userQueryRequest.normalizePage();
        long current = userQueryRequest.getCurrent();
        long pageSize = userQueryRequest.getPageSize();
        Page<User> userPage = userService.page(new Page<>(current, pageSize),
                userService.getQueryWrapper(userQueryRequest));
        Page<UserVO> userVOPage = new Page<>(current, pageSize, userPage.getTotal());
        List<UserVO> userVOList = userService.getUserVOList(userPage.getRecords());
        userVOPage.setRecords(userVOList);
        return ResultUtils.success(userVOPage);
    }







}

