package de.uniwue.zpd.dachs.larex.backend.service.image.source;

import de.uniwue.zpd.dachs.larex.backend.entity.Library;
import de.uniwue.zpd.dachs.larex.backend.entity.Page;
import de.uniwue.zpd.dachs.larex.backend.entity.PageImage;
import de.uniwue.zpd.dachs.larex.backend.entity.Project;
import de.uniwue.zpd.dachs.larex.backend.repository.page.PageImageRepository;
import de.uniwue.zpd.dachs.larex.backend.service.page.PageWriteGuard;
import de.uniwue.zpd.dachs.larex.backend.service.storage.HierarchicalFileStorageService;
import de.uniwue.zpd.dachs.larex.backend.service.storage.WorkspaceQuotaGuardService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.transaction.PlatformTransactionManager;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class LinkedImageMaterializerTest {

    @TempDir
    Path tempDir;

    private final PageImageSourceService sources = mock(PageImageSourceService.class);
    private final HierarchicalFileStorageService storage = mock(HierarchicalFileStorageService.class);
    private final WorkspaceQuotaGuardService quota = mock(WorkspaceQuotaGuardService.class);
    private final PageImageRepository repository = mock(PageImageRepository.class);
    private final LinkedImageMaterializer materializer = new LinkedImageMaterializer(
            sources, storage, quota, repository, mock(PageWriteGuard.class), mock(PlatformTransactionManager.class));

    @Test
    void storesTheFetchedImageAndTurnsTheRowIntoAManagedImage() throws Exception {
        PageImage image = linkedImage();
        Path fetched = Files.write(tempDir.resolve("fetched.jpg"), new byte[1234]);
        when(repository.findById("image-1")).thenReturn(Optional.of(image));
        when(sources.materializationFile(image)).thenReturn(fetched);
        when(quota.reserveBytesOrThrow("ws", 1234L, "Downloading a linked image into LAREX")).thenReturn(1234L);
        when(storage.storeFromPath(eq(fetched), anyString(), anyString(), eq("ws"), eq("project"), any(), eq("user"), anyBoolean()))
                .thenReturn(stored());

        boolean materialized = materializer.materialize("image-1", "user", false);

        assertThat(materialized).isTrue();
        assertThat(image.isRemote()).isFalse();
        assertThat(image.getFilePath()).isEqualTo("ws/project/img/a.jpg");
        assertThat(image.getFileSize()).isEqualTo(1234L);
        assertThat(image.getRemoteUrl()).isEqualTo("https://iiif.example/a/full/full/0/default.jpg");
        verify(quota).syncUsageAndReleaseReservation("ws", 1234L);
        verify(repository).save(image);
    }

    @Test
    void leavesManagedImagesAlone() throws Exception {
        PageImage image = linkedImage();
        image.setSourceKind(PageImage.SourceKind.MANAGED);
        image.setFilePath("ws/project/img/b.jpg");
        when(repository.findById("image-1")).thenReturn(Optional.of(image));

        assertThat(materializer.materialize("image-1", "user", false)).isFalse();
        verify(sources, never()).localFile(any());
        verify(quota, never()).reserveBytesOrThrow(anyString(), anyLong(), anyString());
    }

    @Test
    void discardsTheStoredFileWhenTheImageChangedMeanwhile() throws Exception {
        PageImage image = linkedImage();
        PageImage replaced = linkedImage();
        replaced.setRemoteUrl("https://iiif.example/other/full/full/0/default.jpg");
        Path fetched = Files.write(tempDir.resolve("fetched.jpg"), new byte[10]);
        when(repository.findById("image-1")).thenReturn(Optional.of(image), Optional.of(replaced));
        when(sources.materializationFile(image)).thenReturn(fetched);
        when(storage.storeFromPath(any(), anyString(), anyString(), anyString(), anyString(), any(), anyString(), anyBoolean()))
                .thenReturn(stored());

        assertThat(materializer.materialize("image-1", "user", false)).isFalse();
        verify(storage).deleteStoredFiles(List.of("ws/project/img/a.jpg"));
        verify(repository, never()).save(any());
    }

    private static HierarchicalFileStorageService.StoredFileDescriptor stored() {
        return new HierarchicalFileStorageService.StoredFileDescriptor("uuid", "ws/project/img/a.jpg", "a.jpg",
                "image/jpeg", "jpg", 1234L, "sha", de.uniwue.zpd.dachs.larex.backend.entity.StoredFile.StoredFileType.IMG, null);
    }

    private static PageImage linkedImage() {
        Library library = new Library();
        library.setWorkspaceId("ws");
        Project project = new Project();
        project.setId("project");
        project.setLibrary(library);
        Page page = new Page();
        page.setId("page-1");
        page.setProject(project);
        PageImage image = new PageImage("page.iiif.jpg", null, "image/jpeg", 0L, "iiif", "page", page);
        image.setSourceKind(PageImage.SourceKind.REMOTE);
        image.setRemoteUrl("https://iiif.example/a/full/full/0/default.jpg");
        image.setWidth(100);
        image.setHeight(200);
        return image;
    }
}
