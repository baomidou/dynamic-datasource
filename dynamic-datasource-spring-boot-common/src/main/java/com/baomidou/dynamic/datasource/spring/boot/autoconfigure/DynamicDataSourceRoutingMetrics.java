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
package com.baomidou.dynamic.datasource.spring.boot.autoconfigure;

import com.baomidou.dynamic.datasource.DynamicRoutingDataSource;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

import javax.sql.DataSource;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Counts successful routing decisions, not query executions or connection acquisitions.
 */
final class DynamicDataSourceRoutingMetrics {

    private static final String NAME = "dynamic-datasource.routes";
    private final MeterRegistry registry;
    private final Map<String, Counter> direct = new ConcurrentHashMap<>();
    private final Map<String, Map<String, Counter>> groups = new ConcurrentHashMap<>();

    DynamicDataSourceRoutingMetrics(DataSource dataSource, MeterRegistry registry) {
        this.registry = registry;
        if (dataSource instanceof DynamicRoutingDataSource) {
            ((DynamicRoutingDataSource) dataSource).setRoutingDecisionListener(this::record);
        }
    }

    private void record(String datasource, String group) {
        // Cache counters by tag values to avoid tag allocation on repeated routes.
        Map<String, Counter> counters = group.isEmpty() ? direct :
                groups.computeIfAbsent(group, ignored -> new ConcurrentHashMap<>());
        Counter counter = counters.get(datasource);
        if (counter == null) {
            counter = counters.computeIfAbsent(datasource,
                    name -> registry.counter(NAME, "datasource", name, "group", group));
        }
        counter.increment();
    }
}
