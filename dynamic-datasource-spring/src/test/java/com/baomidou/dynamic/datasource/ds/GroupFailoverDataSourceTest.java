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

import com.baomidou.dynamic.datasource.DynamicRoutingDataSource;
import com.baomidou.dynamic.datasource.strategy.LoadBalanceDynamicDataSourceStrategy;
import com.baomidou.dynamic.datasource.toolkit.DynamicDataSourceContextHolder;
import com.baomidou.dynamic.datasource.tx.ConnectionFactory;
import com.baomidou.dynamic.datasource.tx.TransactionContext;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLInvalidAuthorizationSpecException;
import java.sql.SQLTimeoutException;
import java.sql.SQLTransientConnectionException;
import java.time.Duration;
import java.util.Collections;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class GroupFailoverDataSourceTest {

    private final AtomicLong now = new AtomicLong();
    private final GroupFailoverConfig config = new GroupFailoverConfig();
    private final DataSource primary = mock(DataSource.class);
    private final DataSource backup = mock(DataSource.class);
    private final Connection first = mock(Connection.class);
    private final Connection second = mock(Connection.class);

    private DataSource group(int threshold) throws SQLException {
        GroupDataSource group = new GroupDataSource("read", names -> names.contains("read_1") ? "read_1" : names.get(0));
        group.addDatasource("read_1", primary);
        group.addDatasource("read_2", backup);
        when(backup.getConnection()).thenReturn(second);
        config.setFailureThreshold(threshold);
        config.setCooldown(Duration.ofNanos(10));
        return new GroupFailoverDataSource(group, config, now::get);
    }

    @Test
    void countsOnlyConsecutiveFailuresAndExtendsCooldownAfterFailedProbe() throws SQLException {
        DataSource routed = group(2);
        when(primary.getConnection()).thenThrow(new SQLTimeoutException()).thenReturn(first)
                .thenThrow(new SQLException("down", "08006"), new SQLTimeoutException(), new SQLTimeoutException())
                .thenReturn(first);
        assertThat(routed.getConnection()).isSameAs(second);
        assertThat(routed.getConnection()).isSameAs(first);
        assertThat(routed.getConnection()).isSameAs(second);
        assertThat(routed.getConnection()).isSameAs(second);
        now.set(9);
        assertThat(routed.getConnection()).isSameAs(second);
        verify(primary, times(4)).getConnection();
        now.set(10);
        assertThat(routed.getConnection()).isSameAs(second);
        now.set(19);
        assertThat(routed.getConnection()).isSameAs(second);
        verify(primary, times(5)).getConnection();
        now.set(20);
        assertThat(routed.getConnection()).isSameAs(first);
        assertThat(routed.getConnection()).isSameAs(first);
    }

    @Test
    void onlyOneCallerProbesWithoutBlockingHealthyConnections() throws Exception {
        DataSource routed = group(1);
        CountDownLatch probing = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        when(primary.getConnection()).thenThrow(new SQLTransientConnectionException()).thenAnswer(call -> {
            probing.countDown();
            assertThat(release.await(10, TimeUnit.SECONDS)).isTrue();
            return first;
        });
        assertThat(routed.getConnection()).isSameAs(second);
        now.set(10);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Connection> probe = pool.submit(() -> routed.getConnection());
            assertThat(probing.await(5, TimeUnit.SECONDS)).isTrue();
            Future<Connection> concurrent = pool.submit(() -> routed.getConnection());
            assertThat(concurrent.get(5, TimeUnit.SECONDS)).isSameAs(second);
            verify(primary, times(2)).getConnection();
            release.countDown();
            assertThat(probe.get(5, TimeUnit.SECONDS)).isSameAs(first);
            assertThat(routed.getConnection()).isSameAs(first);
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void triesEachMemberOnceAndRetainsErrorsWhenAllFail() throws SQLException {
        DataSource routed = group(1);
        SQLException unavailable = new SQLTransientConnectionException();
        SQLException timeout = new SQLTimeoutException();
        when(primary.getConnection()).thenThrow(unavailable);
        when(backup.getConnection()).thenThrow(timeout);
        assertThatThrownBy(() -> routed.getConnection()).isSameAs(unavailable);
        assertThat(unavailable.getSuppressed()).containsExactly(timeout);
        assertThatThrownBy(() -> routed.getConnection()).isInstanceOf(SQLTransientConnectionException.class)
                .hasMessageContaining("read");
        verify(primary).getConnection();
        verify(backup).getConnection();
    }

    @Test
    void forwardsCredentialsAndDoesNotRetryRejectedLogins() throws SQLException {
        DataSource routed = group(1);
        String user = "reader";
        String password = java.util.UUID.randomUUID().toString();
        SQLException rejected = new SQLInvalidAuthorizationSpecException("denied", "28000");
        when(primary.getConnection(user, password)).thenThrow(rejected, new SQLTransientConnectionException());
        when(backup.getConnection(user, password)).thenReturn(second);
        assertThatThrownBy(() -> routed.getConnection(user, password)).isSameAs(rejected);
        verify(backup, never()).getConnection(user, password);
        assertThat(routed.getConnection(user, password)).isSameAs(second);
        verify(backup).getConnection(user, password);
    }

    @Test
    void defaultIsDisabledAndZeroCooldownOnlyRetriesWithinTheRequest() throws SQLException {
        GroupDataSource disabled = new GroupDataSource("read", keys -> "read_1", config);
        disabled.addDatasource("read_1", primary);
        assertThat(disabled.routingDataSource()).isSameAs(primary);
        config.setEnabled(true);
        config.setFailureThreshold(1);
        config.setCooldown(Duration.ZERO);
        GroupDataSource enabled = new GroupDataSource("read", keys -> keys.contains("read_1") ? "read_1" : keys.get(0), config);
        enabled.addDatasource("read_1", primary);
        enabled.addDatasource("read_2", backup);
        when(primary.getConnection()).thenThrow(new SQLTimeoutException()).thenReturn(first);
        when(backup.getConnection()).thenReturn(second);
        assertThat(enabled.routingDataSource().getConnection()).isSameAs(second);
        assertThat(enabled.routingDataSource().getConnection()).isSameAs(first);
    }

    @Test
    void replacementDoesNotInheritOldPoolQuarantine() throws SQLException {
        config.setEnabled(true);
        config.setFailureThreshold(1);
        GroupDataSource group = new GroupDataSource("read", names -> "read_1", config);
        group.addDatasource("read_1", primary);
        when(primary.getConnection()).thenThrow(new SQLTimeoutException());
        DataSource routed = group.routingDataSource();
        assertThatThrownBy(() -> routed.getConnection()).isInstanceOf(SQLTimeoutException.class);
        group.removeDatasource("read_1");
        group.addDatasource("read_1", backup);
        when(backup.getConnection()).thenReturn(second);
        assertThat(routed.getConnection()).isSameAs(second);
    }

    @Test
    void primaryGroupReusesTheBoundConnectionAndNeverRetriesStatementErrors() throws Exception {
        DynamicRoutingDataSource router = new DynamicRoutingDataSource(Collections.emptyList());
        config.setEnabled(true);
        router.setGroupFailover(Collections.singletonMap("read", config));
        router.setPrimary("read");
        router.addDataSource("read_1", primary);
        router.addDataSource("read_2", backup);
        router.getGroupDataSources().get("read").setDynamicDataSourceStrategy(names ->
                names.contains("read_1") ? "read_1" : names.get(0));
        when(primary.getConnection()).thenThrow(new SQLTransientConnectionException());
        when(backup.getConnection()).thenReturn(second);
        when(second.createStatement()).thenThrow(new SQLTimeoutException());
        String xid = TransactionContext.bind("group-failover");
        try {
            Connection bound = router.getConnection();
            assertThatThrownBy(bound::createStatement).isInstanceOf(SQLTimeoutException.class);
            assertThat(router.getConnection()).isSameAs(bound);
            verify(primary).getConnection();
            verify(backup).getConnection();
        } finally {
            TransactionContext.remove();
            ConnectionFactory.notify(xid, false);
        }
        verify(second).rollback();
        DynamicDataSourceContextHolder.push("read_1");
        try {
            assertThatThrownBy(() -> router.getConnection()).isInstanceOf(SQLTransientConnectionException.class);
            verify(backup).getConnection();
        } finally {
            DynamicDataSourceContextHolder.poll();
        }
    }

    @Test
    void balancesAcrossHealthyMembersDuringQuarantine() throws SQLException {
        config.setEnabled(true);
        config.setFailureThreshold(1);
        GroupDataSource group = new GroupDataSource("read", new LoadBalanceDynamicDataSourceStrategy(), config);
        group.addDatasource("read_1", primary);
        when(primary.getConnection()).thenThrow(new SQLTimeoutException());
        DataSource routed = group.routingDataSource();
        assertThatThrownBy(() -> routed.getConnection()).isInstanceOf(SQLTimeoutException.class);
        DataSource other = mock(DataSource.class);
        when(backup.getConnection()).thenReturn(second);
        when(other.getConnection()).thenReturn(first);
        group.addDatasource("read_2", backup);
        group.addDatasource("read_3", other);
        for (int i = 0; i < 20; i++) {
            routed.getConnection();
        }
        verify(primary, times(1)).getConnection();
        verify(backup, times(10)).getConnection();
        verify(other, times(10)).getConnection();
    }

    @Test
    void rejectsInvalidSettings() {
        assertThatThrownBy(() -> config.setFailureThreshold(0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> config.setCooldown(Duration.ofSeconds(-1))).isInstanceOf(IllegalArgumentException.class);
    }
}
