package com.proctor.proctorbackend.common.scan;

import com.proctor.proctorbackend.common.exception.GlobalExceptionHandler;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import static org.assertj.core.api.Assertions.assertThat;

class FileScanUnavailableHandlerTest {

    @Test
    void scannerDown_is503_withPlainMessage() {
        var res = new GlobalExceptionHandler()
                .handleFileScanUnavailable(new FileScanUnavailableException("ClamAV unreachable", null));

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(res.getBody().getMessage())
                .isEqualTo("Files can't be checked for viruses right now. Please try again in a few minutes.");
    }
}
