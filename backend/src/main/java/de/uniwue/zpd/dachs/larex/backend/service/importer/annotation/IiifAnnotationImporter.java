package de.uniwue.zpd.dachs.larex.backend.service.importer.annotation;

import com.maxnth.page4j.formats.Format;
import com.maxnth.page4j.formats.SourceImage;
import com.maxnth.page4j.pagexml.PageReadException;
import de.uniwue.zpd.dachs.larex.backend.config.IiifProperties;
import de.uniwue.zpd.dachs.larex.backend.entity.Page;
import de.uniwue.zpd.dachs.larex.backend.entity.PageXml;
import de.uniwue.zpd.dachs.larex.backend.entity.StoredFile.StoredFileType;
import de.uniwue.zpd.dachs.larex.backend.entity.XmlSchema;
import de.uniwue.zpd.dachs.larex.backend.repository.page.PageXmlRepository;
import de.uniwue.zpd.dachs.larex.backend.service.dataset.LinkedDatasetItemSync;
import de.uniwue.zpd.dachs.larex.backend.service.importer.IiifRemoteRequestThrottler;
import de.uniwue.zpd.dachs.larex.backend.service.importer.IiifRemoteUrlGuard;
import de.uniwue.zpd.dachs.larex.backend.service.page.PageFileWriteService;
import de.uniwue.zpd.dachs.larex.backend.service.page.indexing.PageFilterIndexService;
import de.uniwue.zpd.dachs.larex.backend.service.storage.HierarchicalFileStorageService;
import de.uniwue.zpd.dachs.larex.backend.service.version.PageXmlVersionService;
import de.uniwue.zpd.dachs.larex.backend.service.xml.OcrFormatToPageXml;
import de.uniwue.zpd.dachs.larex.backend.service.xml.PageXmlCanonicalizationService;
import de.uniwue.zpd.dachs.larex.backend.service.xml.PageXmlConversionService;
import de.uniwue.zpd.dachs.larex.backend.service.xml.PageXmlVersionGate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Service
public class IiifAnnotationImporter {

    private static final Logger log = LoggerFactory.getLogger(IiifAnnotationImporter.class);
    private static final Duration HTTP_TIMEOUT = Duration.ofSeconds(60);
    private static final int MAX_HTTP_ATTEMPTS = 3;
    private static final long SESSION_CACHE_BYTES = 64L * 1024 * 1024;
    private static final Map<String, String> REQUEST_HEADERS = Map.of(
            "Accept", "application/xml, text/xml, application/ld+json, application/json, text/html;q=0.8, */*;q=0.5",
            "User-Agent", "LAREX IIIF Import");
    public static final String PAGE_XML_VARIANT = "iiif";

    private final IiifRemoteUrlGuard urlGuard;
    private final IiifRemoteRequestThrottler throttler;
    private final ObjectMapper objectMapper;
    private final long maxAnnotationBytes;
    private final HierarchicalFileStorageService storage;
    private final PageXmlRepository pageXmlRepository;
    private final PageXmlCanonicalizationService canonicalization;
    private final PageXmlVersionService versions;
    private final LinkedDatasetItemSync linkedDatasetItemSync;
    private final PageFilterIndexService pageFilterIndexService;

    public IiifAnnotationImporter(IiifRemoteUrlGuard urlGuard,
                                  IiifRemoteRequestThrottler throttler,
                                  ObjectMapper objectMapper,
                                  IiifProperties properties,
                                  HierarchicalFileStorageService storage,
                                  PageXmlRepository pageXmlRepository,
                                  PageXmlCanonicalizationService canonicalization,
                                  PageXmlVersionService versions,
                                  LinkedDatasetItemSync linkedDatasetItemSync,
                                  PageFilterIndexService pageFilterIndexService) {
        this.urlGuard = urlGuard;
        this.throttler = throttler;
        this.objectMapper = objectMapper;
        this.maxAnnotationBytes = properties.getMaxAnnotationBytes();
        this.storage = storage;
        this.pageXmlRepository = pageXmlRepository;
        this.canonicalization = canonicalization;
        this.versions = versions;
        this.linkedDatasetItemSync = linkedDatasetItemSync;
        this.pageFilterIndexService = pageFilterIndexService;
    }

    public record Target(String canvasId, String imageFilename, int imageWidth, int imageHeight,
                         Long canvasWidth, Long canvasHeight, double xResolution, double yResolution) {

        public Target(String canvasId, String imageFilename, int imageWidth, int imageHeight,
                      Long canvasWidth, Long canvasHeight) {
            this(canvasId, imageFilename, imageWidth, imageHeight, canvasWidth, canvasHeight, 0, 0);
        }

        SourceImage sourceImage() {
            return new SourceImage(imageWidth, imageHeight, xResolution, yResolution);
        }

        WebAnnotationToPage.Target forAnnotations() {
            return new WebAnnotationToPage.Target(canvasId, imageFilename, imageWidth, imageHeight, canvasWidth, canvasHeight);
        }
    }

    public enum Status { READY, NONE, FAILED }

    public record Prepared(Status status,
                           byte[] pageXml,
                           IiifAnnotationSource source,
                           String formatLabel,
                           int regionCount,
                           int lineCount,
                           String message) {

        public static Prepared none(String message) {
            return new Prepared(Status.NONE, null, null, null, 0, 0, message);
        }

        public static Prepared failed(String message) {
            return new Prepared(Status.FAILED, null, null, null, 0, 0, message);
        }

        public String summary() {
            return switch (status) {
                case READY -> formatLabel + " transcription (" + lineCount + " line" + (lineCount == 1 ? "" : "s") + ")";
                case NONE, FAILED -> message;
            };
        }
    }

    public static final class Session {
        private final Map<String, byte[]> documents = new LinkedHashMap<>(16, 0.75f, true);
        private long cachedBytes;

        Optional<byte[]> get(String url) {
            return Optional.ofNullable(documents.get(url));
        }

        void put(String url, byte[] document) {
            if (document.length > SESSION_CACHE_BYTES) {
                return;
            }
            byte[] previous = documents.put(url, document);
            cachedBytes += document.length - (previous == null ? 0 : previous.length);
            var iterator = documents.entrySet().iterator();
            while (cachedBytes > SESSION_CACHE_BYTES && iterator.hasNext()) {
                cachedBytes -= iterator.next().getValue().length;
                iterator.remove();
            }
        }
    }

    public Session session() {
        return new Session();
    }

    public Prepared prepare(Session session,
                            List<IiifAnnotationSource> sources,
                            IiifAnnotationSource.Selection selection,
                            Target target) {
        if (selection == IiifAnnotationSource.Selection.NONE) {
            return Prepared.none("Annotation import was not requested.");
        }
        List<IiifAnnotationSource> candidates = IiifAnnotationSource.candidates(sources, selection);
        if (candidates.isEmpty()) {
            return Prepared.none("No matching annotations are linked from this canvas.");
        }
        List<String> failures = new ArrayList<>();
        List<String> empty = new ArrayList<>();
        for (IiifAnnotationSource candidate : candidates) {
            try {
                Optional<Prepared> prepared = convert(candidate, document(session, candidate), selection, target);
                if (prepared.isPresent()) {
                    return prepared.get();
                }
                empty.add(candidate.describe());
            } catch (Exception e) {
                log.debug("Could not import {} for canvas {}", candidate.describe(), target.canvasId(), e);
                failures.add(candidate.describe() + ": " + message(e));
            }
        }
        if (failures.isEmpty()) {
            return Prepared.none("The linked annotations contain no text for this canvas.");
        }
        return Prepared.failed("Could not import annotations. " + String.join(" ", failures)
                + (empty.isEmpty() ? "" : " No text in: " + String.join(", ", empty) + "."));
    }

    private Optional<Prepared> convert(IiifAnnotationSource source,
                                       byte[] document,
                                       IiifAnnotationSource.Selection selection,
                                       Target target) throws IOException {
        if (source.kind() == IiifAnnotationSource.Kind.ANNOTATIONS) {
            JsonNode container = objectMapper.readTree(document);
            Optional<WebAnnotationToPage.Result> result = WebAnnotationToPage.convert(
                    container, target.forAnnotations(), source.describe());
            if (result.isEmpty()) {
                return Optional.empty();
            }
            byte[] pageXml = com.maxnth.page4j.pagexml.PageXml.create().write(result.get().page(), PageXmlConversionService.PRIMARY_VERSION);
            return ready(source, IiifAnnotationSource.Kind.ANNOTATIONS, pageXml, target);
        }

        IiifAnnotationSource.Kind detected = detect(document);
        if (!selection.acceptsDetected(detected)) {
            throw new IOException("The linked document is " + detected.label() + ", not the requested format.");
        }
        byte[] pageXml = detected == IiifAnnotationSource.Kind.PAGE_XML
                ? document
                : OcrFormatToPageXml.convert(document, imageFilename -> Optional.of(target.sourceImage())).pageXml();
        return ready(source, detected, pageXml, target);
    }

    private Optional<Prepared> ready(IiifAnnotationSource source,
                                     IiifAnnotationSource.Kind format,
                                     byte[] pageXml,
                                     Target target) throws IOException {
        PageXmlImageFit.Fitted fitted = PageXmlImageFit.fit(
                pageXml, target.imageFilename(), target.imageWidth(), target.imageHeight());
        if (fitted.regionCount() == 0 && fitted.lineCount() == 0) {
            return Optional.empty();
        }
        requireReadablePageXml(fitted.pageXml());
        return Optional.of(new Prepared(
                Status.READY,
                fitted.pageXml(),
                source,
                format.label(),
                fitted.regionCount(),
                fitted.lineCount(),
                null));
    }

    static void requireReadablePageXml(byte[] pageXml) throws IOException {
        try {
            PageXmlVersionGate.requireReadable(com.maxnth.page4j.pagexml.PageXml.create().read(pageXml));
        } catch (PageReadException | RuntimeException e) {
            throw new IOException("The PAGE XML could not be read: " + e.getMessage(), e);
        }
    }

    static IiifAnnotationSource.Kind detect(byte[] document) throws IOException {
        try {
            return switch (Format.detect(document)) {
                case PAGE_XML -> IiifAnnotationSource.Kind.PAGE_XML;
                case ALTO -> IiifAnnotationSource.Kind.ALTO;
                case FINE_READER -> IiifAnnotationSource.Kind.FINE_READER;
                case HOCR -> IiifAnnotationSource.Kind.HOCR;
                case METS -> throw new IOException("The linked document is METS, which holds no transcription itself.");
            };
        } catch (PageReadException e) {
            throw new IOException("The linked document is not PAGE XML, ALTO, FineReader XML or hOCR.", e);
        }
    }

    private byte[] document(Session session, IiifAnnotationSource source) throws IOException {
        if (source.inline()) {
            return source.inlineJson().getBytes(StandardCharsets.UTF_8);
        }
        Optional<byte[]> cached = session.get(source.url());
        if (cached.isPresent()) {
            return cached.get();
        }
        byte[] fetched = fetch(source.url());
        session.put(source.url(), fetched);
        return fetched;
    }

    private byte[] fetch(String url) throws IOException {
        URI uri;
        try {
            uri = new URI(url);
        } catch (URISyntaxException e) {
            throw new IOException("The annotation URL is invalid.", e);
        }
        for (int attempt = 0; attempt < MAX_HTTP_ATTEMPTS; attempt++) {
            throttler.awaitDownloadRequestSlot(url);
            try (IiifRemoteUrlGuard.RemoteResponse response = urlGuard.get(uri, REQUEST_HEADERS, HTTP_TIMEOUT)) {
                int status = response.statusCode();
                if (status >= 200 && status < 300) {
                    if (response.contentLength() > maxAnnotationBytes) {
                        throw new IOException(tooLarge());
                    }
                    byte[] bytes = response.body().readNBytes(Math.toIntExact(Math.min(maxAnnotationBytes + 1, Integer.MAX_VALUE - 8)));
                    if (bytes.length > maxAnnotationBytes) {
                        throw new IOException(tooLarge());
                    }
                    return bytes;
                }
                if (throttler.isRateLimitResponse(status, response.headers()) && attempt < MAX_HTTP_ATTEMPTS - 1) {
                    throttler.deferAfterRateLimit(url, response.headers(), attempt);
                    continue;
                }
                throw new IOException("The server answered HTTP " + status + ".");
            } catch (IllegalArgumentException e) {
                throw new IOException(e.getMessage(), e);
            }
        }
        throw new IOException("The server is rate limiting requests (HTTP 429).");
    }

    private String tooLarge() {
        return "The annotation document is larger than the allowed " + (maxAnnotationBytes / 1_048_576) + " MiB.";
    }

    public String store(Page page,
                        Prepared prepared,
                        String userId,
                        boolean replaceExisting,
                        PageFileWriteService.FileChanges changes) throws IOException {
        if (prepared.status() != Status.READY) {
            return prepared.summary();
        }
        Optional<PageXml> existing = pageXmlRepository.findByPage_Id(page.getId());
        if (existing.isPresent() && !replaceExisting) {
            return "Kept the page's existing PAGE XML instead of the " + prepared.formatLabel() + " transcription.";
        }
        String workspaceId = page.getProject().getLibrary().getWorkspaceId();
        String fileName = page.getName() + ".xml";
        Path temp = Files.createTempFile("larex-iiif-annotations-", ".xml");
        HierarchicalFileStorageService.StoredFileDescriptor stored;
        try {
            Files.write(temp, prepared.pageXml());
            stored = storage.storeFromPath(temp, fileName, "application/xml", workspaceId,
                    page.getProject().getId(), StoredFileType.XML, userId, true);
        } finally {
            Files.deleteIfExists(temp);
        }
        changes.stored(stored.storagePath());

        PageXml pageXml;
        if (existing.isPresent()) {
            pageXml = existing.get();
            versions.createVersion(pageXml.getId(), userId, "Before IIIF annotation import");
            changes.replaced(pageXml.getFilePath());
            pageXml.setFileName(stored.originalFilename());
            pageXml.setFilePath(stored.storagePath());
            pageXml.setMimeType(stored.mimeType());
            pageXml.setFileSize(stored.sizeBytes());
            pageXml.setSchema(XmlSchema.PAGE_XML);
            pageXml.setSchemaVersion(null);
        } else {
            pageXml = new PageXml(
                    stored.originalFilename(),
                    stored.storagePath(),
                    stored.mimeType(),
                    stored.sizeBytes(),
                    PAGE_XML_VARIANT,
                    page.getName(),
                    XmlSchema.PAGE_XML,
                    null,
                    page);
        }
        pageXml = pageXmlRepository.save(pageXml);
        canonicalization.canonicalizeAtIngest(pageXml, userId, "IIIF annotation import", existing.isEmpty());
        linkedDatasetItemSync.relink(pageXml);
        return "Added " + prepared.summary() + ".";
    }

    public void index(Page page) {
        try {
            pageFilterIndexService.indexPageFromXml(page);
        } catch (RuntimeException e) {
            log.warn("Failed to index page {} after IIIF annotation import: {}", page.getId(), e.getMessage());
        }
    }

    private static String message(Exception e) {
        String message = e.getMessage();
        if (message == null || message.isBlank()) {
            return "the document could not be read.";
        }
        return message.endsWith(".") ? message : message + ".";
    }
}
