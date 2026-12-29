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

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLNonTransientConnectionException;
import java.sql.SQLRecoverableException;
import java.sql.SQLTimeoutException;
import java.sql.SQLTransientConnectionException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;

/**
 * 仅在组内获取连接时切换。连接交给调用方后不代理 SQL，也不替换事务已持有的连接。
 */
final class GroupFailoverDataSource extends AbstractDataSource {

    private final GroupDataSource group;
    private final int threshold;
    private final long cooldownNanos;
    private final LongSupplier nanoTime;
    private final ConcurrentMap<String, Failure> failures = new ConcurrentHashMap<>();

    GroupFailoverDataSource(GroupDataSource group, GroupFailoverConfig config, LongSupplier nanoTime) {
        this.group = group;
        this.threshold = config.getFailureThreshold();
        this.cooldownNanos = config.getCooldown().toNanos();
        this.nanoTime = nanoTime;
    }

    @Override
    public Connection getConnection() throws SQLException {
        return acquire(DataSource::getConnection);
    }

    @Override
    public Connection getConnection(String username, String password) throws SQLException {
        return acquire(ds -> ds.getConnection(username, password));
    }

    private Connection acquire(Opener opener) throws SQLException {
        // 策略只看可用成员，避免把所有故障流量集中到同一个备用库。
        List<String> candidates = new ArrayList<>(group.getDataSourceMap().keySet());
        if (!failures.isEmpty()) {
            candidates.removeIf(this::quarantined);
        }
        SQLException first = null;
        while (!candidates.isEmpty()) {
            String name = group.determineDsKey(candidates);
            if (!candidates.remove(name)) {
                throw new SQLException("Strategy selected a datasource outside the candidate list");
            }
            DataSource pool = group.getDataSourceMap().get(name);
            if (pool == null) {
                continue;
            }
            Failure observed = failures.get(name);
            boolean probe = observed != null && observed.pool == pool && observed.count >= threshold;
            if (probe && (nanoTime.getAsLong() - observed.failedAt < cooldownNanos
                    || !observed.probing.compareAndSet(false, true))) {
                continue;
            }
            try {
                if (probe && failures.get(name) != observed) {
                    continue;
                }
                Connection connection = opener.open(pool);
                if (observed != null) {
                    failures.remove(name, observed);
                }
                return connection;
            } catch (SQLException error) {
                if (Thread.currentThread().isInterrupted() || !isConnectionFailure(error)) {
                    throw error;
                }
                if (cooldownNanos > 0) {
                    recordFailure(name, pool, observed);
                }
                if (first == null) {
                    first = error;
                } else if (first != error) {
                    first.addSuppressed(error);
                }
            } finally {
                if (probe) {
                    observed.probing.set(false);
                }
            }
        }
        if (first != null) {
            throw first;
        }
        throw new SQLTransientConnectionException("No available datasource in group [" + group.getGroupName() + "]");
    }

    private boolean quarantined(String name) {
        Failure failure = failures.get(name);
        return failure != null && failure.pool == group.getDataSourceMap().get(name) && failure.count >= threshold
                && (failure.probing.get() || nanoTime.getAsLong() - failure.failedAt < cooldownNanos);
    }

    private boolean isConnectionFailure(SQLException error) {
        String state = error.getSQLState();
        if (state != null && state.startsWith("28")) {
            return false;
        }
        return error instanceof SQLTransientConnectionException
                || error instanceof SQLNonTransientConnectionException
                || error instanceof SQLRecoverableException
                || error instanceof SQLTimeoutException
                || (state != null && state.startsWith("08"));
    }

    private void recordFailure(String name, DataSource pool, Failure observed) {
        failures.compute(name, (key, current) -> {
            // 旧连接池的迟到失败不能隔离同名替换的新池，也不能延长已开始的隔离期。
            if (group.getDataSourceMap().get(key) != pool
                    || (current != observed && current != null && current.pool == pool && current.count >= threshold)) {
                return current;
            }
            int count = 1;
            if (current != null && current.pool == pool) {
                count = current.count >= threshold ? threshold : current.count + 1;
            }
            return new Failure(pool, count, nanoTime.getAsLong());
        });
    }

    void forget(String name, DataSource previous) {
        if (previous != null) {
            failures.computeIfPresent(name, (key, current) -> current.pool == previous ? null : current);
        }
    }

    @Override
    public boolean isWrapperFor(Class<?> iface) throws SQLException {
        return super.isWrapperFor(iface) || group.determineDataSource().isWrapperFor(iface);
    }

    @Override
    public <T> T unwrap(Class<T> iface) throws SQLException {
        return iface.isInstance(this) ? iface.cast(this) : group.determineDataSource().unwrap(iface);
    }

    private interface Opener {
        Connection open(DataSource pool) throws SQLException;
    }

    private static final class Failure {
        final DataSource pool;
        final int count;
        final long failedAt;
        final AtomicBoolean probing = new AtomicBoolean();

        Failure(DataSource pool, int count, long failedAt) {
            this.pool = pool;
            this.count = count;
            this.failedAt = failedAt;
        }
    }
}
