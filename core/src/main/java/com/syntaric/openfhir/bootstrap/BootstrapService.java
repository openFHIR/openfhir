package com.syntaric.openfhir.bootstrap;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.syntaric.openfhir.db.entity.BootstrapEntity;
import com.syntaric.openfhir.db.entity.FhirConnectContextEntity;
import com.syntaric.openfhir.db.entity.FhirConnectModelEntity;
import com.syntaric.openfhir.db.entity.OptEntity;
import com.syntaric.openfhir.db.repository.BootstrapRepository;
import com.syntaric.openfhir.fc.schema.context.FhirConnectContext;
import com.syntaric.openfhir.fc.schema.model.FhirConnectModel;
import com.syntaric.openfhir.manager.FhirConnectManager;
import com.syntaric.openfhir.manager.OptManager;
import com.syntaric.openfhir.producers.UserContextProducerInterface;
import com.syntaric.openfhir.rest.RequestValidationException;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.codec.digest.DigestUtils;
import org.apache.commons.io.FileUtils;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Scans the configured bootstrap directory and creates or updates the model mappers, context mappers and
 * operational templates it finds there.
 * <p>
 * Every applied file is recorded in the bootstrap ledger ({@link BootstrapEntity}) together with a SHA-256 hash of
 * its content and the id of the entity it created, which is what makes a re-run able to tell an unchanged file
 * (skip) from a changed one (update the very same entity, in place) from a new one (create).
 */
@Component
@Slf4j
public class BootstrapService {

    static final String MODEL_SUFFIX = ".yaml";
    static final String MODEL_SUFFIX2 = ".yml";
    static final String CONTEXT_SUFFIX = "context.yaml";
    static final String CONTEXT_SUFFIX2 = "context.yml";
    static final String OPT_SUFFIX = ".opt";

    @Value("${openfhir.bootstrap.dir:/app/bootstrap/}")
    private String bootstrapDir;

    @Value("${openfhir.bootstrap.recursively-open-directories:true}")
    private boolean recursivelyOpenDirectories;

    private final BootstrapRepository bootstrapRepository;
    private final FhirConnectManager fhirConnectManager;
    private final OptManager optManager;
    private final ObjectMapper yamlParser;
    private final UserContextProducerInterface userContextProducer;

    private final ReentrantLock lock = new ReentrantLock();

    /**
     * Whether the one-off startup scan has finished. The web server starts accepting requests before
     * {@link BootstrapRunner} (an {@link org.springframework.boot.ApplicationRunner}) has run, so without this a
     * caller can reach {@code POST /$bootstrap} while the startup scan still holds {@link #lock} and get a 409
     * back, or read a half-written ledger. Readiness checks gate on this. It is never reset: the startup scan runs
     * once per process, and later manual re-runs do not make the application un-ready.
     */
    private volatile boolean startupScanComplete = false;

    @Autowired
    public BootstrapService(final BootstrapRepository bootstrapRepository,
                            final FhirConnectManager fhirConnectManager,
                            final OptManager optManager,
                            final ObjectMapper yamlParser,
                            final UserContextProducerInterface userContextProducer) {
        this.bootstrapRepository = bootstrapRepository;
        this.fhirConnectManager = fhirConnectManager;
        this.optManager = optManager;
        this.yamlParser = yamlParser;
        this.userContextProducer = userContextProducer;
    }

    /**
     * Runs a full scan of the bootstrap directory.
     *
     * @param reqId request id, threaded through to the managers
     * @return summary of what was created, updated, left unchanged or failed
     * @throws BootstrapAlreadyRunningException if another scan is in progress
     */
    public BootstrapSummary runBootstrap(final String reqId) {
        if (!lock.tryLock()) {
            throw new BootstrapAlreadyRunningException("A bootstrap run is already in progress.");
        }
        try {
            return doRunBootstrap(reqId);
        } finally {
            lock.unlock();
        }
    }

    /**
     * Marks the startup scan as done, so {@link #isStartupScanComplete()} starts reporting the application ready.
     * Called by {@link BootstrapRunner} once, after the startup scan returns.
     */
    void markStartupScanComplete() {
        startupScanComplete = true;
    }

    /**
     * Whether the startup bootstrap scan has finished, i.e. whether the bootstrap ledger is fully written and
     * {@code POST /$bootstrap} can be served without colliding with the startup scan.
     */
    public boolean isStartupScanComplete() {
        return startupScanComplete;
    }

    /**
     * All bootstrap ledger entries of the logged-in tenant, i.e. the files that have been bootstrapped so far and
     * which entity each of them created.
     */
    public List<BootstrapEntity> allOfTenant() {
        final String tenant = userContextProducer.getAuthContext().getTenant();
        if (tenant == null) {
            return List.of();
        }
        final List<BootstrapEntity> all = bootstrapRepository.findAllByTenant(tenant);
        return all == null ? List.of() : all;
    }

    private BootstrapSummary doRunBootstrap(final String reqId) {
        final BootstrapSummary summary = BootstrapSummary.builder().files(new ArrayList<>()).build();
        if (bootstrapDir == null) {
            log.debug("No bootstrap dir defined.");
            return summary;
        }
        final File root = new File(bootstrapDir);
        if (!root.isDirectory()) {
            log.warn("Defined bootstrap directory '{}' is not a directory.", bootstrapDir);
            return summary;
        }
        if (root.listFiles() == null) {
            log.warn("No files in the bootstrap dir. Aborting.");
            return summary;
        }

        final String tenant = userContextProducer.getAuthContext().getTenant();
        final Set<String> seenPaths = new HashSet<>();
        runFolder(root, root, tenant, reqId, summary, seenPaths);

        logOrphans(tenant, seenPaths);
        log.info("Bootstrap finished: {} created, {} updated, {} unchanged, {} ignored, {} failed",
                 summary.getCreated(), summary.getUpdated(), summary.getUnchanged(), summary.getIgnored(),
                 summary.getFailed());
        return summary;
    }

    private void runFolder(final File root, final File folder, final String tenant, final String reqId,
                           final BootstrapSummary summary, final Set<String> seenPaths) {
        for (final File file : Objects.requireNonNull(folder.listFiles())) {
            final String fileName = file.getName();
            if (fileName.isEmpty()) {
                continue;
            }
            if (file.isDirectory()) {
                if (!recursivelyOpenDirectories) {
                    log.warn(
                            "Found a folder {} in a bootstrap.dir location, set 'openfhir.bootstrap.recursively-open-directories' to true if you want openFHIR to look into sub-folders",
                            fileName);
                } else {
                    runFolder(root, file, tenant, reqId, summary, seenPaths);
                }
                continue;
            }
            final FileType fileType = classify(fileName);
            if (fileType == null) {
                log.warn(
                        "Found file '{}' doesn't match any pattern. If you want it to be bootstrapped, it has to end with {} or {} or {}",
                        fileName, MODEL_SUFFIX, CONTEXT_SUFFIX, OPT_SUFFIX);
                continue;
            }
            final String relativePath = relativePath(root, file);
            seenPaths.add(relativePath);
            summary.add(apply(file, relativePath, fileType, tenant, reqId));
        }
    }

    /**
     * Maps a file name onto the type of thing it bootstraps, or null when the file is not one openFHIR
     * bootstraps. {@code protected} so a distribution that bootstraps further file types can recognise them here
     * rather than running a parallel scan of its own.
     */
    protected FileType classify(final String fileName) {
        if (fileName.endsWith(CONTEXT_SUFFIX) || fileName.endsWith(CONTEXT_SUFFIX2)) {
            return FileType.CONTEXT;
        }
        if (fileName.endsWith(MODEL_SUFFIX) || fileName.endsWith(MODEL_SUFFIX2)) {
            return FileType.MODEL;
        }
        if (fileName.endsWith(OPT_SUFFIX)) {
            return FileType.OPT;
        }
        return null;
    }

    /**
     * Path of the file relative to the bootstrap dir, with separators normalized to '/' so the ledger key is
     * stable across platforms.
     */
    protected String relativePath(final File root, final File file) {
        final Path relative = root.toPath().toAbsolutePath().normalize()
                .relativize(file.toPath().toAbsolutePath().normalize());
        return relative.toString().replace(File.separatorChar, '/');
    }

    /**
     * Whole create / update / skip decision for one file: hash it, look the ledger up, apply it if it is new or
     * has changed, and record what happened. {@code protected} so a distribution that adds a file type can route
     * that one type elsewhere and delegate the rest here, instead of duplicating the ledger logic.
     */
    protected BootstrapFileResult apply(final File file, final String relativePath, final FileType fileType,
                                        final String tenant, final String reqId) {
        final String fileName = file.getName();
        try {
            final String contents = FileUtils.readFileToString(file, StandardCharsets.UTF_8);
            final String hash = DigestUtils.sha256Hex(contents);
            final BootstrapEntity existing = resolveExisting(relativePath, fileName, contents, fileType, tenant);

            if (existing != null && hash.equals(existing.getContentHash())) {
                if (StringUtils.isNotBlank(existing.getPath()) && !relativePath.equals(existing.getPath())) {
                    // an adopted row whose file moved: migrate the ledger path even though nothing was
                    // re-applied, so the next run matches by path again instead of re-adopting and
                    // reporting the old path as an orphan
                    saveLedgerEntry(existing, relativePath, fileName, hash, existing.getEntityId(), fileType,
                                    tenant);
                }
                log.info("Bootstrap: UNCHANGED {} -> {} {}", relativePath, existing.getEntityType(),
                         existing.getEntityId());
                return BootstrapFileResult.builder()
                        .path(relativePath)
                        .outcome(Outcome.UNCHANGED.name())
                        .entityType(existing.getEntityType())
                        .entityId(existing.getEntityId())
                        .build();
            }

            final Outcome outcome = existing == null ? Outcome.CREATED : Outcome.UPDATED;
            final String targetId = existing == null ? null : resolveTargetId(existing, contents, fileType);
            final String entityId = upsert(contents, fileType, targetId, reqId);

            saveLedgerEntry(existing, relativePath, fileName, hash, entityId, fileType, tenant);

            if (outcome == Outcome.CREATED) {
                log.info("Bootstrap: CREATED   {} -> {} {}", relativePath, fileType, entityId);
            } else {
                log.info("Bootstrap: UPDATED   {} -> {} {} (content changed since {})", relativePath, fileType,
                         entityId, existing.getDate());
            }
            return BootstrapFileResult.builder()
                    .path(relativePath)
                    .outcome(outcome.name())
                    .entityType(fileType.name())
                    .entityId(entityId)
                    .build();
        } catch (final Exception e) {
            final String reason = reason(e);
            log.error("Bootstrap: FAILED    {} : {}", relativePath, reason, e);
            return BootstrapFileResult.builder()
                    .path(relativePath)
                    .outcome(Outcome.FAILED.name())
                    .entityType(fileType.name())
                    .message(reason)
                    .build();
        }
    }

    /**
     * Why a file failed. A refusal by the validation carries its reasons in a list next to a message that only
     * says which check refused, so both are given: the scan at startup has no caller to answer with the list.
     */
    private static String reason(final Exception e) {
        if (e instanceof RequestValidationException refusal && !refusal.getMessages().isEmpty()
                && !refusal.getMessages().equals(List.of(String.valueOf(e.getMessage())))) {
            return String.valueOf(e.getMessage()).replaceFirst("[.,:;\\s]+$", "") + ": "
                    + String.join("; ", refusal.getMessages());
        }
        return e.getMessage();
    }

    /**
     * Finds the ledger row a file owns, trying in order: its relative path, its bare filename (which adopts
     * pathless legacy rows, written before paths were tracked, so they are upgraded rather than duplicated), and
     * its natural key (which recovers the row of a file that moved or was renamed, so the file updates the
     * entity it bootstrapped instead of colliding with it on create). A natural-key row is adopted only when no
     * file still sits at its old path, and never for an entity no ledger row points at; both fail loudly on
     * create. The occupancy check reads the node's own filesystem: nodes sharing one bootstrap directory
     * converge, divergent ones already cannot share a path-keyed ledger.
     */
    protected BootstrapEntity resolveExisting(final String relativePath, final String fileName, final String contents,
                                              final FileType fileType, final String tenant) {
        // first link: the exact relative path, the common case on a re-run; the lookup is tenant-scoped at the
        // repository, so it is skipped when there is no tenant
        if (tenant != null) {
            final List<BootstrapEntity> byPath = bootstrapRepository.findByPathAndTenant(relativePath, tenant);
            if (byPath != null && !byPath.isEmpty()) {
                return byPath.get(0);
            }
        }
        // second link: the bare filename, which can only adopt pathless legacy rows (filters below) — a pathed
        // row belongs to a different file of the same name, so a miss falls through to the natural key
        final List<BootstrapEntity> byFile = bootstrapRepository.findByFile(fileName);
        if (byFile != null) {
            final BootstrapEntity byName = byFile.stream()
                    // a legacy row has no path at all; a row that has one belongs to a different file of the same name
                    .filter(entity -> StringUtils.isBlank(entity.getPath()))
                    // ...and no organisation either, so a row belonging to another tenant is never adopted
                    .filter(entity -> StringUtils.isBlank(entity.getOrganisation())
                            || entity.getOrganisation().equals(tenant))
                    .findFirst()
                    .orElse(null);
            if (byName != null) {
                return byName;
            }
        }
        // only the natural-key link needs these; the path and filename links above work without them
        if (bootstrapDir == null || tenant == null) {
            return null;
        }
        // best-effort: a file whose natural key cannot be resolved falls through to the ordinary create
        // path, which reports the real error
        final String entityId;
        try {
            entityId = findEntityIdByNaturalKey(contents, fileType);
        } catch (final Exception e) {
            log.warn("Bootstrap: could not resolve the natural key of {} to check for a moved ledger row: {}",
                     relativePath, e.getMessage());
            return null;
        }
        if (entityId == null) {
            // no entity answers to this file's natural key: a genuinely new file, nothing to adopt
            return null;
        }
        // tenant-scoped at the repository, so another tenant's row is never a candidate
        final List<BootstrapEntity> rows = bootstrapRepository.findAllByTenant(tenant);
        if (rows == null) {
            return null;
        }
        // a candidate is this entity's row that still carries a path (pathless legacy rows were handled by the
        // filename link above) and does not belong to another file type
        for (final BootstrapEntity row : rows) {
            if (!entityId.equals(row.getEntityId()) || StringUtils.isBlank(row.getPath())) {
                continue;
            }
            if (StringUtils.isNotBlank(row.getEntityType()) && !fileType.name().equals(row.getEntityType())) {
                continue;
            }
            if (new File(bootstrapDir, row.getPath()).exists()) {
                // a file still sits at the row's path: it owns the row, and this one is a duplicate, not a move
                continue;
            }
            log.info("Bootstrap: {} matches entity {} whose ledger row was at {} — adopting the row for the moved file",
                     relativePath, entityId, row.getPath());
            return row;
        }
        // nothing adoptable: the create path runs, and its uniqueness guard decides loudly
        return null;
    }

    /**
     * Id to update in place. For rows written by this feature that is simply the stored entity id; for legacy rows
     * it has to be recovered from the file's natural key, otherwise the create path would trip over the uniqueness
     * guards. A null result means "create" — correct when the entity was deleted out from under the ledger.
     */
    private String resolveTargetId(final BootstrapEntity existing, final String contents, final FileType fileType)
            throws Exception {
        if (StringUtils.isNotBlank(existing.getEntityId())) {
            return existing.getEntityId();
        }
        return findEntityIdByNaturalKey(contents, fileType);
    }

    /**
     * The id of the entity the file's natural key addresses — the model mapper name, the context template id
     * (or name, for a sub-context), the OPT template id — or null when no such entity exists. Protected so a
     * distribution can resolve the natural keys of further file types it bootstraps.
     */
    protected String findEntityIdByNaturalKey(final String contents, final FileType fileType) throws Exception {
        switch (fileType) {
            case MODEL -> {
                final FhirConnectModel model = yamlParser.readValue(contents, FhirConnectModel.class);
                final List<FhirConnectModelEntity> found = fhirConnectManager.findModelsByNames(
                        List.of(model.getMetadata().getName()));
                return found == null || found.isEmpty() ? null : found.get(0).getId();
            }
            case CONTEXT -> {
                final FhirConnectContext context = yamlParser.readValue(contents, FhirConnectContext.class);
                // a sub-context is identified by its name: it may share its template id with its parent
                final FhirConnectContextEntity found = context.getContext().isSubContext()
                        ? fhirConnectManager.findContextByName(context.getMetadata().getName())
                        : fhirConnectManager.findContextByTemplateId(context.getContext().getTemplate().getId());
                return found == null ? null : found.getId();
            }
            case OPT -> {
                // templateIdOf already normalizes exactly the way OptService.upsert does when persisting
                final OptEntity found = optManager.byTemplateIdAndOrganization(optManager.templateIdOf(contents));
                return found == null ? null : found.getId();
            }
            default -> {
                return null;
            }
        }
    }

    private String upsert(final String contents, final FileType fileType, final String targetId, final String reqId)
            throws Exception {
        return switch (fileType) {
            case MODEL -> fhirConnectManager
                    .upsertModelMapper(yamlParser.readValue(contents, FhirConnectModel.class), targetId, reqId)
                    .getId();
            case CONTEXT -> fhirConnectManager
                    .upsertContextMapper(yamlParser.readValue(contents, FhirConnectContext.class), targetId, reqId)
                    .getId();
            // OptService.upsert returns a copy with redacted content, but the id on it is the real one
            case OPT -> optManager.upsert(contents, targetId, reqId).getId();
            // classify() never returns CONCEPTMAP here, so this arm is unreachable in core; a distribution that
            // does bootstrap concept maps overrides apply() and never routes them through this method
            case CONCEPTMAP -> throw new IllegalStateException(
                    "Concept maps are not bootstrapped by this distribution.");
        };
    }

    protected void saveLedgerEntry(final BootstrapEntity existing, final String relativePath, final String fileName,
                                   final String hash, final String entityId, final FileType fileType,
                                   final String tenant) {
        final Date now = new Date();
        final BootstrapEntity entry = BootstrapEntity.builder()
                // reuse the row id on update so the entry is updated, not duplicated; new rows get
                // their id from the store (Mongo ObjectId / @UuidGenerator on postgres) — assigning
                // one up front turns the JPA save into a merge of a detached entity, which
                // Hibernate 6.6+ refuses to resurrect (StaleObjectStateException)
                .id(existing == null ? null : existing.getId())
                .file(fileName)
                .path(relativePath)
                .contentHash(hash)
                .entityId(entityId)
                .entityType(fileType.name())
                .date(now)
                .build();
        // the UserBasedEntity fields are not part of the generated builder, so they are set here
        entry.setOrganisation(tenant);
        entry.setUser(userContextProducer.getAuthContext().getUserId());
        entry.setCreated(existing == null || existing.getCreated() == null ? now : existing.getCreated());
        entry.setUpdated(now);
        bootstrapRepository.save(entry);
    }

    private void logOrphans(final String tenant, final Set<String> seenPaths) {
        if (tenant == null) {
            return;
        }
        final List<BootstrapEntity> all = bootstrapRepository.findAllByTenant(tenant);
        if (all == null || all.isEmpty()) {
            return;
        }
        final List<String> orphans = all.stream()
                .map(BootstrapEntity::getPath)
                .filter(StringUtils::isNotBlank)
                .filter(path -> !seenPaths.contains(path))
                .distinct()
                .collect(Collectors.toList());
        if (orphans.isEmpty()) {
            return;
        }
        log.warn("Bootstrap: {} previously bootstrapped file(s) no longer present on disk: {}. "
                         + "Their entities remain in the engine.", orphans.size(), orphans);
    }

    /**
     * What a bootstrapped file produces. {@code CONCEPTMAP} is never returned by {@link #classify(String)} here —
     * terminology is not a core feature — but it lives in this enum so the ledger's {@code entityType} and the
     * {@link BootstrapSummary} breakdown speak one vocabulary across distributions.
     */
    public enum FileType {
        MODEL, CONTEXT, OPT, CONCEPTMAP
    }

    enum Outcome {
        CREATED, UPDATED, UNCHANGED, FAILED, IGNORED
    }
}
