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
package com.baomidou.dynamic.datasource.strategy;

import com.baomidou.dynamic.datasource.creator.DataSourceProperty;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.ToIntFunction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WeightedDynamicDataSourceStrategyTest {

    private final DynamicDataSourceStrategy strategy = new WeightedDynamicDataSourceStrategy();
    private final List<String> names = Arrays.asList("a", "b");
    private final ToIntFunction<String> weights = name -> "a".equals(name) ? 3 : 1;

    @Test
    void smoothsTrafficRatherThanSendingOneBurstPerMember() {
        List<String> picks = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            picks.add(strategy.determineKey(names, weights));
        }
        assertThat(picks).containsExactly("a", "a", "b", "a", "a", "a", "b", "a");
    }

    @Test
    void tracksScoresByNameAndHandlesLargeWeights() {
        ToIntFunction<String> large = name -> Integer.MAX_VALUE;
        assertThat(strategy.determineKey(Arrays.asList("a", "b", "c"), large)).isEqualTo("a");
        assertThat(strategy.determineKey(Arrays.asList("c", "a", "b"), large)).isEqualTo("b");
        assertThat(strategy.determineKey(Arrays.asList("b", "c", "a"), large)).isEqualTo("c");
    }

    @Test
    void defaultsToEqualWeightsAndRejectsInvalidConfiguration() {
        DataSourceProperty property = new DataSourceProperty();
        assertThat(property.getWeight()).isEqualTo(1);
        assertThat(strategy.determineKey(names)).isEqualTo("a");
        assertThat(strategy.determineKey(names)).isEqualTo("b");
        assertThatThrownBy(() -> property.setWeight(0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> property.setWeight(-1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> strategy.determineKey(names, name -> 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> strategy.determineKey(Collections.emptyList()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void preservesLegacyStrategiesWithoutReadingWeights() {
        DynamicDataSourceStrategy custom = keys -> keys.get(1);
        assertThat(custom.determineKey(names, name -> {
            throw new AssertionError("Legacy strategies must not require weights");
        })).isEqualTo("b");
    }

    @Test
    void concurrentCallsShareOneSchedulePerGroup() throws Exception {
        int workers = 8;
        ExecutorService pool = Executors.newFixedThreadPool(workers);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Integer>> results = new ArrayList<>();
        try {
            for (int i = 0; i < workers; i++) {
                results.add(pool.submit(() -> {
                    start.await();
                    int count = 0;
                    for (int j = 0; j < 1000; j++) {
                        if ("a".equals(strategy.determineKey(names, weights))) {
                            count++;
                        }
                    }
                    return count;
                }));
            }
            start.countDown();
            int total = 0;
            for (Future<Integer> result : results) {
                total += result.get(10, TimeUnit.SECONDS);
            }
            assertThat(total).isEqualTo(6000);
        } finally {
            pool.shutdownNow();
        }
    }
}
