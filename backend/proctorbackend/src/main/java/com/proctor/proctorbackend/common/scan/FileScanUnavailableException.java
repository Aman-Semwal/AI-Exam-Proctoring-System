package com.proctor.proctorbackend.common.scan;

/** The virus scanner could not give a verdict; the upload is refused rather than let through. */
public class FileScanUnavailableException extends RuntimeException {
    public FileScanUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
