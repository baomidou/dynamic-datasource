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
package com.baomidou.dynamic.datasource.ds;

import lombok.Getter;
import lombok.Setter;

import java.time.Duration;

/**
 * 仅对显式启用的组，在获取 JDBC 连接时尝试其他成员。
 */
@Getter
public class GroupFailoverConfig {

    @Setter
    private boolean enabled;

    private int failureThreshold = 3;

    private Duration cooldown = Duration.ofSeconds(30);

    public void setFailureThreshold(int failureThreshold) {
        if (failureThreshold < 1) {
            throw new IllegalArgumentException("failureThreshold must be positive");
        }
        this.failureThreshold = failureThreshold;
    }

    public void setCooldown(Duration cooldown) {
        if (cooldown == null || cooldown.isNegative()) {
            throw new IllegalArgumentException("cooldown must be non-negative");
        }
        this.cooldown = cooldown;
    }
}
