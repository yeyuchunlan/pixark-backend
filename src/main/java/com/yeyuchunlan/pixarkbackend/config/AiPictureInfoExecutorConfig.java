package com.yeyuchunlan.pixarkbackend.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.ThreadPoolExecutor;

/**
 * AI 生成图片信息的后台线程池。
 * 提交接口只负责把任务丢进池子并立刻返回，真正的百炼调用在这里串行排队执行，
 * 这样 1000 个并发点击也不会占满 Tomcat 线程。队列有界 + 拒绝策略 Abort，
 * 积压到上限时提交接口会收到 TaskRejectedException 并给用户友好提示。
 */
@Configuration
public class AiPictureInfoExecutorConfig {

    @Bean(name = "aiPictureInfoExecutor")
    public ThreadPoolTaskExecutor aiPictureInfoExecutor(AiPictureInfoProperties properties) {
        int concurrency = Math.max(1, properties.getConcurrency());
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(concurrency);
        executor.setMaxPoolSize(concurrency);
        executor.setQueueCapacity(Math.max(0, properties.getQueueCapacity()));
        executor.setThreadNamePrefix("ai-info-");
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
        // 停机时把手上的任务尽量跑完，Docker 默认给 10 秒，这里最多等 30 秒
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(30);
        // 作为 Spring Bean 返回，容器会自动调用 afterPropertiesSet 完成初始化，这里不要再手动 initialize
        return executor;
    }
}
