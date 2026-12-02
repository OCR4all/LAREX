package de.uniwue.zpd.dachs.larex.backend.entity;

import jakarta.persistence.*;
import org.hibernate.annotations.OnDelete;
import org.hibernate.annotations.OnDeleteAction;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

import java.time.LocalDateTime;

@Entity
@Table(name = "page_images")
@EntityListeners(AuditingEntityListener.class)
public class PageImage {

    public enum SourceKind {
        MANAGED,
        REMOTE
    }

    @Enumerated(EnumType.STRING)
    @Column(name = "source_kind", length = 16, nullable = false)
    private SourceKind sourceKind = SourceKind.MANAGED;

    @Column(name = "remote_url", columnDefinition = "TEXT")
    private String remoteUrl;

    @Column(name = "remote_service_url", columnDefinition = "TEXT")
    private String remoteServiceUrl;

    @Column(name = "remote_service_version", length = 8)
    private String remoteServiceVersion;

    @Column(name = "width")
    private Integer width;

    @Column(name = "height")
    private Integer height;

    public SourceKind getSourceKind() { return sourceKind == null ? SourceKind.MANAGED : sourceKind; }
    public void setSourceKind(SourceKind sourceKind) { this.sourceKind = sourceKind; }
    public boolean isRemote() { return getSourceKind() == SourceKind.REMOTE; }
    public String getRemoteUrl() { return remoteUrl; }
    public void setRemoteUrl(String remoteUrl) { this.remoteUrl = remoteUrl; }
    public String getRemoteServiceUrl() { return remoteServiceUrl; }
    public void setRemoteServiceUrl(String remoteServiceUrl) { this.remoteServiceUrl = remoteServiceUrl; }
    public String getRemoteServiceVersion() { return remoteServiceVersion; }
    public void setRemoteServiceVersion(String remoteServiceVersion) { this.remoteServiceVersion = remoteServiceVersion; }
    public Integer getWidth() { return width; }
    public void setWidth(Integer width) { this.width = width; }
    public Integer getHeight() { return height; }
    public void setHeight(Integer height) { this.height = height; }

    @Enumerated(EnumType.STRING)
    @Column(name = "image_type", length = 16, updatable = false)
    private ImageType imageType;

    public ImageType getImageType() { return imageType; }
    public void setImageType(ImageType imageType) { this.imageType = imageType; }

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private String id;

    @Column(nullable = false)
    private String fileName;

    private String filePath;

    @Column(nullable = false)
    private String mimeType;

    private Long fileSize;

    @Column(nullable = false)
    private String variant;

    @Column(nullable = false)
    private String baseName;

    @Column(name = "thumbnail_path")
    private String thumbnailPath;

    @CreatedDate
    @Column(nullable = false, updatable = false)
    private LocalDateTime created;

    @LastModifiedDate
    @Column(nullable = false)
    private LocalDateTime updated;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "page_id", nullable = false)
    @OnDelete(action = OnDeleteAction.CASCADE)
    private Page page;

    public PageImage() {}

    public PageImage(String fileName, String filePath, String mimeType, Long fileSize, String variant, String baseName, Page page) {
        this.fileName = fileName;
        this.filePath = filePath;
        this.mimeType = mimeType;
        this.fileSize = fileSize;
        this.variant = variant;
        this.baseName = baseName;
        this.page = page;
    }

    public static PageImage linkedCopy(PageImage source, Page page) {
        PageImage copy = new PageImage(source.getFileName(), null, source.getMimeType(), 0L,
                source.getVariant(), source.getBaseName(), page);
        copy.setSourceKind(SourceKind.REMOTE);
        copy.setRemoteUrl(source.getRemoteUrl());
        copy.setRemoteServiceUrl(source.getRemoteServiceUrl());
        copy.setRemoteServiceVersion(source.getRemoteServiceVersion());
        copy.setWidth(source.getWidth());
        copy.setHeight(source.getHeight());
        copy.setImageType(source.getImageType());
        return copy;
    }

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getFileName() {
        return fileName;
    }

    public void setFileName(String fileName) {
        this.fileName = fileName;
    }

    public String getFilePath() {
        return filePath;
    }

    public void setFilePath(String filePath) {
        this.filePath = filePath;
    }

    public String getMimeType() {
        return mimeType;
    }

    public void setMimeType(String mimeType) {
        this.mimeType = mimeType;
    }

    public Long getFileSize() {
        return fileSize;
    }

    public void setFileSize(Long fileSize) {
        this.fileSize = fileSize;
    }

    public String getVariant() {
        return variant;
    }

    public void setVariant(String variant) {
        this.variant = variant;
    }

    public String getBaseName() {
        return baseName;
    }

    public void setBaseName(String baseName) {
        this.baseName = baseName;
    }

    public String getThumbnailPath() {
        return thumbnailPath;
    }

    public void setThumbnailPath(String thumbnailPath) {
        this.thumbnailPath = thumbnailPath;
    }

    public LocalDateTime getCreated() {
        return created;
    }

    public void setCreated(LocalDateTime created) {
        this.created = created;
    }

    public LocalDateTime getUpdated() {
        return updated;
    }

    public void setUpdated(LocalDateTime updated) {
        this.updated = updated;
    }

    public Page getPage() {
        return page;
    }

    public void setPage(Page page) {
        this.page = page;
    }
}
