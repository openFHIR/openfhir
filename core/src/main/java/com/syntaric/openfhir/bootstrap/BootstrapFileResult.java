package com.syntaric.openfhir.bootstrap;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Outcome of bootstrapping a single file, as reported by {@link BootstrapService#runBootstrap(String)}.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class BootstrapFileResult {

    /**
     * Path of the file relative to the configured bootstrap dir, separators normalized to '/'.
     */
    private String path;

    /**
     * CREATED, UPDATED, UNCHANGED, FAILED or IGNORED.
     */
    private String outcome;

    /**
     * MODEL, CONTEXT or OPT; null on IGNORED and on a FAILED file that was never classified.
     */
    private String entityType;

    /**
     * Engine-assigned id of the created/updated/unchanged entity; null on FAILED and IGNORED.
     */
    private String entityId;

    /**
     * Failure or skip reason; null unless the outcome is FAILED or IGNORED.
     */
    private String message;
}
