package com.streamhub.video.config;

import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.redisson.config.Config;
import org.redisson.config.ReadMode;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class VideoCacheConfiguration {
    @Bean(destroyMethod = "shutdown")
    RedissonClient videoRedis(DataRedisConnectionDetails connection) {
        Config config = new Config().setCodec(StringCodec.INSTANCE)
                .setThreads(4).setNettyThreads(4)
                .setUsername(connection.getUsername()).setPassword(connection.getPassword());
        String scheme = connection.getSslBundle() == null ? "redis://" : "rediss://";
        if (connection.getCluster() != null) {
            var cluster = config.useClusterServers().setReadMode(ReadMode.MASTER)
                    .setMasterConnectionMinimumIdleSize(1).setSlaveConnectionMinimumIdleSize(1);
            for (var node : connection.getCluster().getNodes()) {
                cluster.addNodeAddress(scheme + node.host() + ":" + node.port());
            }
        } else {
            var node = connection.getStandalone();
            config.useSingleServer().setAddress(scheme + node.getHost() + ":" + node.getPort())
                    .setDatabase(node.getDatabase()).setConnectionMinimumIdleSize(1);
        }
        return Redisson.create(config);
    }
}
