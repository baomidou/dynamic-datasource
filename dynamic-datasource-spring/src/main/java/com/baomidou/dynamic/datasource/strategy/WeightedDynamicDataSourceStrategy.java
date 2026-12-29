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

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.ToIntFunction;

/**
 * 组内平滑加权轮询。每个组持有独立的策略实例，成员或权重变化时从新的一轮开始。
 */
public class WeightedDynamicDataSourceStrategy implements DynamicDataSourceStrategy {

    private Map<String, Member> members = Collections.emptyMap();

    @Override
    public String determineKey(List<String> dsNames) {
        return determineKey(dsNames, name -> 1);
    }

    @Override
    public synchronized String determineKey(List<String> dsNames, ToIntFunction<String> weightOf) {
        if (dsNames.isEmpty()) {
            throw new IllegalArgumentException("At least one datasource is required");
        }
        if (!matches(dsNames, weightOf)) {
            Map<String, Member> next = new LinkedHashMap<>();
            for (String name : dsNames) {
                next.put(name, new Member(name, weightOf.applyAsInt(name)));
            }
            members = next;
        }

        // 分数相同时沿用本轮首次取得的成员顺序，避免后续枚举顺序变化影响轮询。
        long total = 0;
        Member selected = null;
        for (Member member : members.values()) {
            total += member.weight;
            member.current += member.weight;
            if (selected == null || member.current > selected.current) {
                selected = member;
            }
        }
        selected.current -= total;
        return selected.name;
    }

    private boolean matches(List<String> dsNames, ToIntFunction<String> weightOf) {
        if (members.size() != dsNames.size()) {
            return false;
        }
        for (String name : dsNames) {
            Member member = members.get(name);
            if (member == null || member.weight != weightOf.applyAsInt(name)) {
                return false;
            }
        }
        return true;
    }

    private static final class Member {
        private final String name;
        private final int weight;
        private long current;

        private Member(String name, int weight) {
            if (weight <= 0) {
                throw new IllegalArgumentException("Datasource weight must be positive: " + name);
            }
            this.name = name;
            this.weight = weight;
        }
    }
}
