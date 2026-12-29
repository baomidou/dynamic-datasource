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
import com.baomidou.dynamic.datasource.creator.DataSourceProperty;
import com.baomidou.dynamic.datasource.spring.boot.autoconfigure.DynamicDataSourceProperties;
import com.baomidou.dynamic.datasource.spring.boot.autoconfigure.DynamicDataSourceRefresher;
import com.baomidou.dynamic.datasource.toolkit.DynamicDataSourceContextHolder;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 通过实际连接的 H2 地址验证 Boot 2/3/4 上权重配置、分组路由与配置刷新。
 */
@SpringBootTest(classes = AutoConfigurationApplication.class, webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {
                "spring.datasource.dynamic.strict=true",
                "spring.datasource.dynamic.strategy=com.baomidou.dynamic.datasource.strategy.WeightedDynamicDataSourceStrategy",
                "spring.datasource.dynamic.datasource.master.url=jdbc:h2:mem:weight_master",
                "spring.datasource.dynamic.datasource.master.username=sa",
                "spring.datasource.dynamic.datasource.master.type=com.zaxxer.hikari.HikariDataSource",
                "spring.datasource.dynamic.datasource.read_1.url=jdbc:h2:mem:weight_first",
                "spring.datasource.dynamic.datasource.read_1.username=sa",
                "spring.datasource.dynamic.datasource.read_1.type=com.zaxxer.hikari.HikariDataSource",
                "spring.datasource.dynamic.datasource.read_1.weight=3",
                "spring.datasource.dynamic.datasource.read_2.url=jdbc:h2:mem:weight_second",
                "spring.datasource.dynamic.datasource.read_2.username=sa",
                "spring.datasource.dynamic.datasource.read_2.type=com.zaxxer.hikari.HikariDataSource"
        })
public abstract class AbstractWeightedRoutingTest {

    @Autowired
    DataSource dataSource;

    @Autowired
    DynamicDataSourceProperties properties;

    @Autowired
    DynamicDataSourceRefresher refresher;

    @Test
    void changingOnlyWeightShouldRebalanceWithoutRecreatingThePool() throws SQLException {
        DynamicRoutingDataSource router = (DynamicRoutingDataSource) dataSource;
        DataSource original = router.getDataSource("read_1");
        assertThat(urlFor("read_2")).isEqualTo("jdbc:h2:mem:weight_second");
        assertDistribution(750, 250);

        Map<String, DataSourceProperty> replacement = new LinkedHashMap<>(properties.getDatasource());
        DataSourceProperty first = new DataSourceProperty();
        first.setUrl("jdbc:h2:mem:weight_first");
        first.setUsername("sa");
        first.setType(properties.getDatasource().get("read_1").getType());
        replacement.put("read_1", first);
        try {
            assertThat(refresher.refresh(replacement).getUpdated()).containsExactly("read_1");
            assertThat(router.getDataSource("read_1")).isSameAs(original);
            assertThat(refresher.refresh(replacement).isChanged()).isFalse();
            assertDistribution(2, 2);
        } finally {
            refresher.refresh(properties.getDatasource());
        }
    }

    private void assertDistribution(int first, int second) throws SQLException {
        int firstCount = 0;
        int secondCount = 0;
        for (int i = 0; i < first + second; i++) {
            String url = urlFor("read");
            if ("jdbc:h2:mem:weight_first".equals(url)) {
                firstCount++;
            } else if ("jdbc:h2:mem:weight_second".equals(url)) {
                secondCount++;
            }
        }
        assertThat(firstCount).isEqualTo(first);
        assertThat(secondCount).isEqualTo(second);
    }

    private String urlFor(String name) throws SQLException {
        DynamicDataSourceContextHolder.push(name);
        try (Connection connection = dataSource.getConnection()) {
            return connection.getMetaData().getURL();
        } finally {
            DynamicDataSourceContextHolder.poll();
        }
    }
}
