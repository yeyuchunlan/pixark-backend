package com.yeyuchunlan.pixarkbackend.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.ThreadPoolExecutor;

/**
 * 以图搜图后台线程池：单线程串行爬百度，队列有界 + Abort 拒绝。
 */
@Configuration
public class ImageSearchExecutorConfig {

    @Bean(name = "imageSearchExecutor")
    public ThreadPoolTaskExecutor imageSearchExecutor(ImageSearchProperties properties) {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        // 线程数写死 1：同一时刻只能有一个任务打百度，这是保护逆向接口的硬约束，不做成可配
        executor.setCorePoolSize(1);
        executor.setMaxPoolSize(1);
        executor.setQueueCapacity(Math.max(0, properties.getQueueCapacity()));
        executor.setThreadNamePrefix("image-search-");
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
        // 停机时把手上的任务尽量跑完，Docker 默认给 10 秒，这里最多等 30 秒
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(30);
        // 作为 Spring Bean 返回，容器会自动调用 afterPropertiesSet 完成初始化，这里不要再手动 initialize
        return executor;
    }
}