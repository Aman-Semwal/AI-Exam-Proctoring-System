package com.proctor.proctorbackend.bulkimport;

import com.proctor.proctorbackend.common.enums.Role;
import com.proctor.proctorbackend.common.exception.BadRequestException;
import com.proctor.proctorbackend.common.scan.ClamAvScanner;
import com.proctor.proctorbackend.common.scan.FileScanUnavailableException;
import com.proctor.proctorbackend.organization.Organization;
import com.proctor.proctorbackend.organization.OrganizationRepository;
import com.proctor.proctorbackend.user.User;
import com.proctor.proctorbackend.user.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.mock.web.MockMultipartFile;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class BulkImportServiceImplTest {

    private static final String EMAIL = "admin@x.com";

    @Mock BulkImportJobRepository jobRepository;
    @Mock OrganizationRepository organizationRepository;
    @Mock UserRepository userRepository;
    @Mock ApplicationEventPublisher eventPublisher;
    @Mock ClamAvScanner scanner;
    @InjectMocks BulkImportServiceImpl service;

    final MockMultipartFile file =
            new MockMultipartFile("file", "users.xlsx", "application/octet-stream", new byte[]{9, 8, 7});

    @BeforeEach
    void setUp() {
        Organization org = Organization.builder().id(5L).build();
        User admin = User.builder().email(EMAIL).role(Role.ORG_ADMIN).organization(org).build();
        when(organizationRepository.findById(5L)).thenReturn(Optional.of(org));
        when(userRepository.findByEmail(EMAIL)).thenReturn(Optional.of(admin));
    }

    @Test
    void infectedFile_isRejected_noJobQueued() {
        doThrow(new BadRequestException("This file looks unsafe and was blocked."))
                .when(scanner).scan(new byte[]{9, 8, 7});

        assertThatThrownBy(() -> service.submitJob(5L, file, EMAIL))
                .isInstanceOf(BadRequestException.class)
                .hasMessage("This file looks unsafe and was blocked.");
        verify(jobRepository, never()).save(any());
        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    void scannerDown_isRejected_noJobQueued() {
        doThrow(new FileScanUnavailableException("down", null)).when(scanner).scan(any());

        assertThatThrownBy(() -> service.submitJob(5L, file, EMAIL))
                .isInstanceOf(FileScanUnavailableException.class);
        verify(jobRepository, never()).save(any());
    }

    @Test
    void cleanFile_isQueued() {
        when(jobRepository.save(any())).thenAnswer(inv -> {
            BulkImportJob j = inv.getArgument(0);
            j.setId(1L);
            return j;
        });

        service.submitJob(5L, file, EMAIL);

        verify(scanner).scan(new byte[]{9, 8, 7});
        verify(eventPublisher).publishEvent(any(BulkImportJobSubmittedEvent.class));
    }
}
