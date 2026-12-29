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
import lombok.Data;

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

    public GroupDataSource(String groupName, DynamicDataSourceStrategy dynamicDataSourceStrategy) {
        this.groupName = groupName;
        this.dynamicDataSourceStrategy = dynamicDataSourceStrategy;
    }

    /**
     * add a new datasource to this group
     *
     * @param ds         the name of the datasource
     * @param dataSource datasource
     * @return the previous value associated with ds, or null if there was no mapping for ds.
     */
    public synchronized DataSource addDatasource(String ds, DataSource dataSource) {
        return dataSourceMap.put(ds, dataSource);
    }

    /**
     * @param ds the name of the datasource
     */
    public synchronized DataSource removeDatasource(String ds) {
        return dataSourceMap.remove(ds);
    }

    /**
     * determineDsKey
     *
     * @return the name of the datasource
     */
    public String determineDsKey() {
        List<String> names = new ArrayList<>(dataSourceMap.keySet());
        if (names.isEmpty()) {
            // 防御兼定位：对空集合取模会把底层策略的 / by zero 包装成带组名的明确异常
            throw new CannotFindDataSourceException("dynamic-datasource group [" + groupName + "] has no datasource");
        }
        return dynamicDataSourceStrategy.determineKey(names, this::weightOf);
    }

    private int weightOf(String name) {
        DataSource member = dataSourceMap.get(name);
        return member instanceof ItemDataSource ? ((ItemDataSource) member).getWeight() : 1;
    }

    /**
     * determineDataSource
     *
     * @return the datasource
     */
    public DataSource determineDataSource() {
        DataSource selected = dataSourceMap.get(determineDsKey());
        if (selected != null) {
            return selected;
        }
        // 选中后成员恰好被移除。仅在此时与组内增删互斥，按最新成员重新选一次。
        synchronized (this) {
            return dataSourceMap.get(determineDsKey());
        }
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