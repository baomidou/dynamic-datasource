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

import com.baomidou.dynamic.datasource.exception.CannotFindDataSourceException;
import com.baomidou.dynamic.datasource.strategy.DynamicDataSourceStrategy;
import lombok.AccessLevel;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.ToString;

import javax.sql.DataSource;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 组数据源
 *
 * @author TaoYu
 */
@Data
public class GroupDataSource {

    /**
     * 组名
     */
    private String groupName;

    private DynamicDataSourceStrategy dynamicDataSourceStrategy;

    private Map<String, DataSource> dataSourceMap = new ConcurrentHashMap<>();

    @Getter(AccessLevel.NONE)
    @EqualsAndHashCode.Exclude
    @ToString.Exclude
    private final GroupFailoverDataSource failover;

    public GroupDataSource(String groupName, DynamicDataSourceStrategy dynamicDataSourceStrategy) {
        this(groupName, dynamicDataSourceStrategy, null);
    }

    public GroupDataSource(String groupName, DynamicDataSourceStrategy dynamicDataSourceStrategy,
                           GroupFailoverConfig config) {
        this.groupName = groupName;
        this.dynamicDataSourceStrategy = dynamicDataSourceStrategy;
        this.failover = config != null && config.isEnabled()
                ? new GroupFailoverDataSource(this, config, System::nanoTime) : null;
    }

    /** 启用切换时延迟到取连接再选库，事务内仍复用已绑定的连接。 */
    public DataSource routingDataSource() {
        return failover == null ? determineDataSource() : failover;
    }

    /**
     * add a new datasource to this group
     *
     * @param ds         the name of the datasource
     * @param dataSource datasource
     * @return the previous value associated with ds, or null if there was no mapping for ds.
     */
    public DataSource addDatasource(String ds, DataSource dataSource) {
        DataSource previous = dataSourceMap.put(ds, dataSource);
        if (failover != null) {
            failover.forget(ds, previous);
        }
        return previous;
    }

    /**
     * @param ds the name of the datasource
     */
    public DataSource removeDatasource(String ds) {
        DataSource previous = dataSourceMap.remove(ds);
        if (failover != null) {
            failover.forget(ds, previous);
        }
        return previous;
    }

    /**
     * determineDsKey
     *
     * @return the name of the datasource
     */
    public String determineDsKey() {
        return determineDsKey(new ArrayList<>(dataSourceMap.keySet()));
    }

    String determineDsKey(List<String> names) {
        if (names.isEmpty()) {
            // 防御兼定位：对空集合取模会把底层策略的 / by zero 包装成带组名的明确异常
            throw new CannotFindDataSourceException("dynamic-datasource group [" + groupName + "] has no datasource");
        }
        return dynamicDataSourceStrategy.determineKey(names);
    }

    /**
     * determineDataSource
     *
     * @return the datasource
     */
    public DataSource determineDataSource() {
        return dataSourceMap.get(determineDsKey());
    }

    /**
     * size of this group
     *
     * @return the size of this group
     */
    public int size() {
        return dataSourceMap.size();
    }
}