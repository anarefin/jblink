package com.jblink.ledger.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

import com.jblink.ledger.persistence.repository.DatabaseHealthRepository;
import com.jblink.ledger.service.model.HealthStatus;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;

class HealthServiceImplTest {

  private final DataSource dataSource = mock(DataSource.class);
  private final HealthServiceImpl service =
      new HealthServiceImpl(new DatabaseHealthRepository(dataSource));

  @Test
  void upWhenTheDatabaseValidatesAConnection() throws SQLException {
    Connection connection = mock(Connection.class);
    given(connection.isValid(anyInt())).willReturn(true);
    given(dataSource.getConnection()).willReturn(connection);

    assertThat(service.databaseHealth()).isEqualTo(HealthStatus.UP);
  }

  @Test
  void downWhenTheConnectionIsNotValid() throws SQLException {
    Connection connection = mock(Connection.class);
    given(connection.isValid(anyInt())).willReturn(false);
    given(dataSource.getConnection()).willReturn(connection);

    assertThat(service.databaseHealth()).isEqualTo(HealthStatus.DOWN);
  }

  @Test
  void downWhenNoConnectionCanBeObtained() throws SQLException {
    given(dataSource.getConnection())
        .willThrow(new SQLTransientConnectionException("Connection is not available"));

    assertThat(service.databaseHealth()).isEqualTo(HealthStatus.DOWN);
  }
}
