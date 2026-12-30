package org.fable.controller;

import org.fable.model.dto.HealthcheckResponse;
import org.fable.model.dto.response.SuccessResponse;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.util.ReflectionTestUtils;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class HealthcheckControllerTest {

    @Test
    void returns200UpWhenDatabaseConnectionIsValid() throws Exception {
        DataSource dataSource = mock(DataSource.class);
        Connection connection = mock(Connection.class);
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.isValid(2)).thenReturn(true);

        HealthcheckController controller = new HealthcheckController(dataSource);
        ReflectionTestUtils.setField(controller, "appVersion", "4.17.9");

        ResponseEntity<SuccessResponse<HealthcheckResponse>> response = controller.getPing();

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().getData().getStatus()).isEqualTo("UP");
    }

    @Test
    void returns503DownWhenDatabaseConnectionFails() throws Exception {
        DataSource dataSource = mock(DataSource.class);
        when(dataSource.getConnection()).thenThrow(new SQLException("Connection refused"));

        HealthcheckController controller = new HealthcheckController(dataSource);
        ReflectionTestUtils.setField(controller, "appVersion", "4.17.9");

        ResponseEntity<SuccessResponse<HealthcheckResponse>> response = controller.getPing();

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().getData().getStatus()).isEqualTo("DOWN");
        assertThat(response.getBody().getData().getMessage()).doesNotContain("Connection refused");
    }
}
