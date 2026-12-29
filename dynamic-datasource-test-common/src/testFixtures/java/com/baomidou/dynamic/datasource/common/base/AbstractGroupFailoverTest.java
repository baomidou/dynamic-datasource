/*
 * Copyright © 2018 organization baomidou
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.baomidou.dynamic.datasource.common.base;

import com.baomidou.dynamic.datasource.DynamicRoutingDataSource;
import com.baomidou.dynamic.datasource.ds.AbstractDataSource;
import com.baomidou.dynamic.datasource.ds.GroupDataSource;
import com.baomidou.dynamic.datasource.spring.boot.autoconfigure.DynamicDataSourceProperties;
import com.baomidou.dynamic.datasource.toolkit.DynamicDataSourceContextHolder;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Boot 2/3/4 共用的 H2 组内切换、隔离与恢复测试。 */
@SpringBootTest(classes = AutoConfigurationApplication.class, webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {
                "spring.datasource.dynamic.strict=true",
                "spring.datasource.dynamic.group-failover.read.enabled=true",
                "spring.datasource.dynamic.group-failover.read.failure-threshold=1",
                "spring.datasource.dynamic.group-failover.read.cooldown=1s",
                "spring.datasource.dynamic.datasource.master.type=com.zaxxer.hikari.HikariDataSource",
                "spring.datasource.dynamic.datasource.master.url=jdbc:h2:mem:failover_master",
                "spring.datasource.dynamic.datasource.master.username=sa",
                "spring.datasource.dynamic.datasource.read_2.type=com.zaxxer.hikari.HikariDataSource",
                "spring.datasource.dynamic.datasource.read_2.url=jdbc:h2:mem:failover_backup",
                "spring.datasource.dynamic.datasource.read_2.username=sa"
        })
public abstract class AbstractGroupFailoverTest {

    @Autowired
    DataSource dataSource;

    @Autowired
    DynamicDataSourceProperties properties;

    @Test
    void quarantinesFailedMemberAndUsesFirstSuccessfulProbeAsTheConnection() throws Exception {
        DynamicRoutingDataSource router = (DynamicRoutingDataSource) dataSource;
        assertThat(properties.getGroupFailover().get("read").getCooldown()).isEqualTo(Duration.ofSeconds(1));
        RecoveringPool preferred = new RecoveringPool();
        router.addDataSource("read_1", preferred);
        GroupDataSource group = router.getGroupDataSources().get("read");
        group.setDynamicDataSourceStrategy(names -> names.contains("read_1") ? "read_1" : names.get(0));
        try {
            // 预热备用池，隔离时长不包含首次创建 H2 库的耗时。
            assertThat(urlFor("read_2")).isEqualTo("jdbc:h2:mem:failover_backup");
            assertThat(urlFor("read")).isEqualTo("jdbc:h2:mem:failover_backup");
            assertThat(preferred.attempts.get()).isEqualTo(1);
            assertThat(urlFor("read")).isEqualTo("jdbc:h2:mem:failover_backup");
            assertThat(preferred.attempts.get()).isEqualTo(1);

            // 直接指定库名时不允许切换到同组其他库。
            assertThatThrownBy(() -> urlFor("read_1")).isInstanceOf(SQLTransientConnectionException.class);
            preferred.available = true;
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            String url = urlFor("read");
            while ("jdbc:h2:mem:failover_backup".equals(url) && System.nanoTime() < deadline) {
                TimeUnit.MILLISECONDS.sleep(25);
                url = urlFor("read");
            }
            assertThat(url).isEqualTo("jdbc:h2:mem:failover_preferred");
            assertThat(preferred.attempts.get()).isEqualTo(3);
            assertThat(urlFor("read")).isEqualTo("jdbc:h2:mem:failover_preferred");
        } finally {
            router.removeDataSource("read_1");
        }
    }

    private String urlFor(String name) throws SQLException {
        DynamicDataSourceContextHolder.push(name);
        try (Connection connection = dataSource.getConnection()) {
            return connection.getMetaData().getURL();
        } finally {
            DynamicDataSourceContextHolder.poll();
        }
    }

    private static class RecoveringPool extends AbstractDataSource {
        private final AtomicInteger attempts = new AtomicInteger();
        private volatile boolean available;

        @Override
        public Connection getConnection() throws SQLException {
            attempts.incrementAndGet();
            if (!available) {
                throw new SQLTransientConnectionException("replica unavailable");
            }
            return DriverManager.getConnection("jdbc:h2:mem:failover_preferred");
        }

        @Override
        public Connection getConnection(String username, String password) throws SQLException {
            return getConnection();
        }
    }
}
