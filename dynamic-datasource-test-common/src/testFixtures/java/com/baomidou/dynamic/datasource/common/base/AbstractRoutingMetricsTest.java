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
import com.baomidou.dynamic.datasource.toolkit.DynamicDataSourceContextHolder;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import javax.sql.DataSource;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(classes = AutoConfigurationApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.MOCK,
        properties = {
                "spring.datasource.dynamic.primary=master",
                "spring.datasource.dynamic.datasource.master.type=com.zaxxer.hikari.HikariDataSource",
                "spring.datasource.dynamic.datasource.master.driver-class-name=org.h2.Driver",
                "spring.datasource.dynamic.datasource.master.url=jdbc:h2:mem:route_metrics_master",
                "spring.datasource.dynamic.datasource.master.username=sa",
                "spring.datasource.dynamic.datasource.slave_1.type=com.zaxxer.hikari.HikariDataSource",
                "spring.datasource.dynamic.datasource.slave_1.driver-class-name=org.h2.Driver",
                "spring.datasource.dynamic.datasource.slave_1.url=jdbc:h2:mem:route_metrics_slave1",
                "spring.datasource.dynamic.datasource.slave_1.username=sa",
                "spring.datasource.dynamic.datasource.slave_2.type=com.zaxxer.hikari.HikariDataSource",
                "spring.datasource.dynamic.datasource.slave_2.driver-class-name=org.h2.Driver",
                "spring.datasource.dynamic.datasource.slave_2.url=jdbc:h2:mem:route_metrics_slave2",
                "spring.datasource.dynamic.datasource.slave_2.username=sa",
                "spring.datasource.dynamic.hikari-metrics.enabled=false"
        })
public abstract class AbstractRoutingMetricsTest {

    @Autowired
    private DataSource dataSource;
    @Autowired
    private MeterRegistry registry;

    @Test
    public void countsResolvedRoutesByMemberAndGroup() {
        DynamicRoutingDataSource routing = (DynamicRoutingDataSource) dataSource;
        double first = count("slave_1", "slave");
        double second = count("slave_2", "slave");
        int firstRoutes = 0;
        int secondRoutes = 0;

        DynamicDataSourceContextHolder.push("slave");
        try {
            for (int i = 0; i < 4; i++) {
                DataSource selected = routing.determineDataSource();
                if (selected == routing.getDataSources().get("slave_1")) {
                    firstRoutes++;
                } else if (selected == routing.getDataSources().get("slave_2")) {
                    secondRoutes++;
                }
            }
        } finally {
            DynamicDataSourceContextHolder.poll();
        }
        assertThat(firstRoutes).isEqualTo(2);
        assertThat(secondRoutes).isEqualTo(2);
        assertThat(count("slave_1", "slave") - first).isEqualTo(firstRoutes);
        assertThat(count("slave_2", "slave") - second).isEqualTo(secondRoutes);

        double explicit = count("slave_1", "");
        double primary = count("master", "");
        DynamicDataSourceContextHolder.push("slave_1");
        try {
            assertThat(routing.determineDataSource()).isSameAs(routing.getDataSources().get("slave_1"));
        } finally {
            DynamicDataSourceContextHolder.poll();
        }
        assertThat(routing.determineDataSource()).isSameAs(routing.getDataSources().get("master"));
        assertThat(count("slave_1", "") - explicit).isEqualTo(1);
        assertThat(count("master", "") - primary).isEqualTo(1);
    }

    private double count(String datasource, String group) {
        Counter counter = registry.find("dynamic-datasource.routes").tags("datasource", datasource, "group", group).counter();
        return counter == null ? 0 : counter.count();
    }
}
